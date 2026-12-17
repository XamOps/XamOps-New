package com.xammer.cloud.xampulse.service.agent;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpAgentCredential;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.dto.agent.EnrollPending;
import com.xammer.cloud.xampulse.dto.agent.EnrollRequest;
import com.xammer.cloud.xampulse.dto.agent.EnrollResponse;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentCredentialRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.service.azure.AzureAttestationVerifier;
import com.xammer.cloud.xampulse.service.azure.AzureIssuerCertificates;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import com.xammer.cloud.xampulse.service.setup.InstanceCandidateService;
import com.xammer.cloud.xampulse.service.setup.SetupStateMachine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Turns an identity proof into per-instance credentials, or says no. The answers are deliberately thin: success,
 * pending (202, the inventory has not seen the instance yet), or rejected (403 with no reason). The reason is logged
 * for operators and never sent, so a probe learns nothing about which accounts or instances exist.
 */
@Service("xpAgentEnrollmentService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class AgentEnrollmentService {

    private static final Logger log = LoggerFactory.getLogger(AgentEnrollmentService.class);
    static final Duration REFRESH_TTL = Duration.ofDays(30);
    private static final Set<XpAccountState> ACTIVE = EnumSet.of(XpAccountState.PLANNED, XpAccountState.DEPLOYING,
            XpAccountState.VERIFYING, XpAccountState.CONNECTED, XpAccountState.DEGRADED);
    static final int MAX_ENROLLS_PER_INSTANCE_PER_MINUTE = 6;

    public sealed interface Result permits Success, Pending, Rejected, TooMany {}
    public record Success(EnrollResponse body) implements Result {}
    public record Pending(EnrollPending body) implements Result {}
    public record Rejected() implements Result {}
    public record TooMany() implements Result {}

    private final EnrollmentNonceService nonces;
    private final StsIdentityVerifier verifier;
    private final CloudAccountRepository accounts;
    private final XpAccountConfigRepository configs;
    private final XpAccountRegionRepository regions;
    private final XpAgentRepository agents;
    private final XpAgentCredentialRepository credentials;
    private final AgentTokenService tokens;
    private final AgentConfigService configService;
    private final InstanceCandidateService candidates;
    private final AuditService audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Cache<String, AtomicInteger> perInstance = Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(1)).maximumSize(50_000).build();
    private com.xammer.cloud.xampulse.service.insight.EventWriter events;

    private AzureAttestationVerifier azureVerifier;
    private AzureVmDirectory azureVms;
    private XamPulseProperties properties;
    private TransactionTemplate transactions;

    /**
     * Enrolment writes in a transaction it opens itself, not one around the whole call: an Azure enrolment checks its
     * proof (which can fetch a certificate from Microsoft) before it touches the database. Absent in unit tests, which
     * then run without one.
     */
    @org.springframework.beans.factory.annotation.Autowired
    public void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** Azure VM enrolment; it answers only while {@code xampulse.azure.enabled} is on. Absent in some tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAzure(AzureAttestationVerifier azureVerifier, AzureVmDirectory azureVms, XamPulseProperties properties) {
        this.azureVerifier = azureVerifier;
        this.azureVms = azureVms;
        this.properties = properties;
    }

    /** True when Azure VMs may enrol: the flag is on and the verifier and the VM lookup are present. */
    public boolean azureEnabled() {
        return properties != null && properties.getAzure().isEnabled() && azureVerifier != null && azureVms != null;
    }

    /** The timeline (a server joining shows as a change on its charts and its services' APM charts); absent in some tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEvents(com.xammer.cloud.xampulse.service.insight.EventWriter events) {
        this.events = events;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AgentEnrollmentService(EnrollmentNonceService nonces, StsIdentityVerifier verifier, CloudAccountRepository accounts,
                                  XpAccountConfigRepository configs, XpAccountRegionRepository regions, XpAgentRepository agents,
                                  XpAgentCredentialRepository credentials, AgentTokenService tokens, AgentConfigService configService,
                                  InstanceCandidateService candidates, AuditService audit) {
        this(nonces, verifier, accounts, configs, regions, agents, credentials, tokens, configService, candidates, audit, Clock.systemUTC());
    }

    AgentEnrollmentService(EnrollmentNonceService nonces, StsIdentityVerifier verifier, CloudAccountRepository accounts,
                           XpAccountConfigRepository configs, XpAccountRegionRepository regions, XpAgentRepository agents,
                           XpAgentCredentialRepository credentials, AgentTokenService tokens, AgentConfigService configService,
                           InstanceCandidateService candidates, AuditService audit, Clock clock) {
        this.nonces = nonces;
        this.verifier = verifier;
        this.accounts = accounts;
        this.configs = configs;
        this.regions = regions;
        this.agents = agents;
        this.credentials = credentials;
        this.tokens = tokens;
        this.configService = configService;
        this.candidates = candidates;
        this.audit = audit;
        this.clock = clock;
    }

    public Result enroll(EnrollRequest req, String ip) {
        if (req != null && req.azure()) {
            return enrollAzure(req, ip);
        }
        return inTransaction(() -> enrollAws(req, ip));
    }

    /** An EC2 instance, all in one transaction as before Azure came. */
    private Result enrollAws(EnrollRequest req, String ip) {
        if (req == null || req.region() == null || !req.region().matches("^[a-z]{2}(-[a-z]+)+-\\d$")) {
            return new Rejected();
        }
        if (!nonces.consume(req.nonce(), req.region())) {
            log.info("XamPulse enrol refused: nonce unknown, used or for another region");
            return new Rejected();
        }
        StsIdentityVerifier.Identity id;
        try {
            id = verifier.verify(req);
        } catch (StsIdentityVerifier.Rejected r) {
            log.info("XamPulse enrol refused: {}", r.getMessage());
            return new Rejected();
        }
        AtomicInteger n = perInstance.get(id.accountId() + "/" + id.instanceId(), k -> new AtomicInteger());
        if (n.incrementAndGet() > MAX_ENROLLS_PER_INSTANCE_PER_MINUTE) {
            return new TooMany();
        }

        Decision d = decide(id.accountId(), req.region(), id.instanceId());
        if (d.outcome == Outcome.OUT) {
            log.info("XamPulse enrol refused: instance not in scope (account {} region {})", id.accountId(), req.region());
            return new Rejected();
        }
        if (d.outcome == Outcome.PENDING) {
            return new Pending(new EnrollPending(60, "PENDING_TAG_SYNC"));
        }
        return admit(d.account, id.instanceId(), req.region(), req, ip);
    }

    /**
     * An Azure VM: the attested document from its metadata service proves the vmId and subscription, and the VM must be
     * one the account's plan names ({@code az-<vmId>}) in the region Azure says it is in. Azure is asked only after the
     * proof checks out and only for an account whose plan names this VM. Nothing here waits on Azure while it holds a
     * database connection: the proof is checked before the first query, the VM lookup only reads a list that is kept
     * up to date in the background, and only the writes run in a transaction.
     */
    private Result enrollAzure(EnrollRequest req, String ip) {
        if (!azureEnabled()) {
            log.info("XamPulse enrol refused: Azure enrolment is switched off");
            return new Rejected();
        }
        if (!nonces.consume(req.nonce(), EnrollmentNonceService.AZURE)) {
            log.info("XamPulse enrol refused: Azure nonce unknown, used or issued for AWS");
            return new Rejected();
        }
        AzureAttestationVerifier.Identity id;
        try {
            id = azureVerifier.verify(req.attestation(), req.nonce());
        } catch (AzureAttestationVerifier.Rejected r) {
            log.info("XamPulse enrol refused: Azure proof: {}", r.getMessage());
            return new Rejected();
        } catch (AzureIssuerCertificates.Unavailable u) {
            log.warn("XamPulse enrol deferred: Azure proof could not be checked now: {}", u.getMessage());
            return new Pending(new EnrollPending(60, "PENDING_VERIFICATION"));
        }
        String instanceId = HostIds.forAzureVm(id.vmId());
        AtomicInteger n = perInstance.get("azure:" + id.subscriptionId() + "/" + instanceId, k -> new AtomicInteger());
        if (n.incrementAndGet() > MAX_ENROLLS_PER_INSTANCE_PER_MINUTE) {
            return new TooMany();
        }
        AzureDecision d = decideAzure(id.subscriptionId(), instanceId, id.vmId());
        if (d.outcome() == Outcome.OUT) {
            log.info("XamPulse enrol refused: Azure VM not in scope (subscription {})", id.subscriptionId());
            return new Rejected();
        }
        if (d.outcome() == Outcome.PENDING) {
            return new Pending(new EnrollPending(60, "PENDING_AZURE_SYNC"));
        }
        return inTransaction(() -> admit(d.account(), instanceId, d.region(), req, ip));
    }

    private Result inTransaction(Supplier<Result> work) {
        return transactions == null ? work.get() : transactions.execute(status -> work.get());
    }

    /** Creates or reactivates the agent row and issues fresh credentials; the instance is already proven and in scope. */
    private Result admit(CloudAccount account, String instanceId, String region, EnrollRequest req, String ip) {
        Instant now = clock.instant();
        Long accountId = account.getId();
        XpAgent agent = agents.findByCloudAccountIdAndInstanceId(accountId, instanceId).orElseGet(() -> {
            XpAgent a = new XpAgent();
            a.setCloudAccountId(accountId);
            a.setInstanceId(instanceId);
            a.setCollectionLevel("T1");
            a.setConfigVersion(1);
            return a;
        });
        boolean first = agent.getId() == null;
        if ("PAUSED".equals(agent.getState()) || "REVOKED".equals(agent.getState())) {
            log.info("XamPulse enrol refused: agent paused or revoked (account {})", accountId);
            return new Rejected();
        }
        agent.setRegion(region);
        agent.setState("ACTIVE");
        agent.setAgentVersion(clip(req.agentVersion(), 32));
        agent.setOs(clip(req.os(), 16));
        agent.setLastSeenAt(now);
        agent.setGoneAt(null); // enrolling again means the server is running: alert checks watch it again
        agent.setPendingCommand(null);
        agent = agents.save(agent);

        // A new enrolment replaces every earlier credential of this instance.
        for (XpAgentCredential c : credentials.findByAgentId(agent.getId())) {
            if (c.getRevokedAt() == null) {
                c.setRevokedAt(now);
                credentials.save(c);
            }
        }
        String refresh = newRefreshToken();
        saveCredential(agent.getId(), UUID.randomUUID(), refresh, now);
        String access = tokens.issue(instanceId, accountId);
        audit.recordForUser(null, accountId, first ? "agent.enroll" : "agent.re-enroll", instanceId, ip);
        if (first && events != null) {
            try {
                events.record(accountId, "AGENT", instanceId, "XamPulse agent connected",
                        "Agent " + (agent.getAgentVersion() == null ? "" : agent.getAgentVersion() + " ") + "enrolled: this server's data starts here.", now);
            } catch (Exception e) {
                log.debug("XamPulse enrol: timeline event not written: {}", e.getMessage());
            }
        }
        return new Success(new EnrollResponse(access, refresh, now.plus(AgentTokenService.TTL).toString(), configService.render(agent)));
    }

    enum Outcome { IN, PENDING, OUT }

    record Decision(Outcome outcome, CloudAccount account) {}

    /** First connection of this AWS account whose plan covers the instance. */
    Decision decide(String awsAccountId, String region, String instanceId) {
        boolean pending = false;
        CloudAccount pendingAccount = null;
        for (CloudAccount a : accounts.findByAwsAccountId(awsAccountId)) {
            Optional<XpAccountConfig> cfg = configs.findByCloudAccountId(a.getId());
            if (cfg.isEmpty() || !ACTIVE.contains(SetupStateMachine.parse(cfg.get().getState()))) {
                continue;
            }
            Optional<XpAccountRegion> row = regions.findByCloudAccountIdAndRegion(a.getId(), region);
            if (row.isEmpty()) {
                continue;
            }
            String mode = String.valueOf(row.get().getTargetMode());
            if ("INSTANCES".equals(mode)) {
                if (InstanceCandidateService.targetIds(row.get()).contains(instanceId)) {
                    return new Decision(Outcome.IN, a);
                }
                continue;
            }
            if ("TAG".equals(mode) && InstanceCandidateService.targetIds(row.get()).contains(instanceId)) {
                return new Decision(Outcome.IN, a); // added by id next to the tag rule
            }
            // Tag and all-managed targeting: the inventory first. It can take a long while to show a new instance (an
            // Auto Scaling group scaling out) or a tag that was just added, so when it does not confirm the instance,
            // AWS is asked about this one instance, as the desired-state answer does. Safe here: AWS has just proven
            // the caller is this instance, and the lookups are cached and capped per account.
            var found = candidates.inventoryLookup(a.getId(), instanceId);
            if (found.isPresent() && region.equals(found.get().seen().region())
                    && InstanceCandidateService.inScope(row.get(), found.get().seen(), found.get().ssmManaged())) {
                return new Decision(Outcome.IN, a);
            }
            var live = candidates.liveLookup(a, instanceId, region, "ALL_MANAGED".equals(mode));
            if (live.isPresent() && InstanceCandidateService.inScope(row.get(), live.get().seen(), live.get().ssmManaged())) {
                return new Decision(Outcome.IN, a);
            }
            pending = true;
            pendingAccount = a;
        }
        return pending ? new Decision(Outcome.PENDING, pendingAccount) : new Decision(Outcome.OUT, null);
    }

    record AzureDecision(Outcome outcome, CloudAccount account, String region) {}

    /**
     * First connected Azure account of this subscription whose plan names the VM, in the region Azure lists it in.
     * Pending while the VM list is being read or cannot be read; out when no plan names the VM, Azure does not list it
     * in the subscription, or every plan that names it is for another region.
     */
    AzureDecision decideAzure(String subscriptionId, String instanceId, String vmId) {
        boolean pending = false;
        CloudAccount pendingAccount = null;
        for (CloudAccount a : accounts.findAllByAzureSubscriptionIdIgnoreCase(subscriptionId)) {
            if (!XpClouds.isAzure(a)) {
                continue;
            }
            Optional<XpAccountConfig> cfg = configs.findByCloudAccountId(a.getId());
            if (cfg.isEmpty() || !ACTIVE.contains(SetupStateMachine.parse(cfg.get().getState()))) {
                continue;
            }
            List<XpAccountRegion> rows = regions.findByCloudAccountId(a.getId()).stream()
                    .filter(r -> InstanceCandidateService.targetIds(r).contains(instanceId))
                    .toList();
            if (rows.isEmpty()) {
                continue;
            }
            AzureVmDirectory.Lookup found = azureVms.lookup(a, vmId);
            if (found instanceof AzureVmDirectory.Missing) {
                continue;
            }
            if (!(found instanceof AzureVmDirectory.Found f) || f.vm().location() == null) {
                pending = true;
                pendingAccount = a;
                continue;
            }
            for (XpAccountRegion r : rows) {
                if (f.vm().location().equalsIgnoreCase(r.getRegion())) {
                    return new AzureDecision(Outcome.IN, a, r.getRegion());
                }
            }
        }
        return pending ? new AzureDecision(Outcome.PENDING, pendingAccount, null) : new AzureDecision(Outcome.OUT, null, null);
    }

    String newRefreshToken() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    void saveCredential(Long agentId, UUID family, String refreshToken, Instant now) {
        XpAgentCredential c = new XpAgentCredential();
        c.setAgentId(agentId);
        c.setFamilyId(family);
        c.setRefreshHash(sha256Hex(refreshToken));
        c.setIssuedAt(now);
        c.setExpiresAt(now.plus(REFRESH_TTL));
        credentials.save(c);
    }

    public static String sha256Hex(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.replaceAll("[\\p{Cntrl}]", "");
        return t.length() > max ? t.substring(0, max) : t;
    }
}
