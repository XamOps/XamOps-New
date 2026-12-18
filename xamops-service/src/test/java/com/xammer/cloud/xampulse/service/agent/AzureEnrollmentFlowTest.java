package com.xammer.cloud.xampulse.service.agent;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpAgentCredential;
import com.xammer.cloud.xampulse.dto.agent.EnrollPending;
import com.xammer.cloud.xampulse.dto.agent.EnrollRequest;
import com.xammer.cloud.xampulse.dto.agent.EnrollResponse;
import com.xammer.cloud.xampulse.dto.agent.StsRequest;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentCredentialRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpLogSourceRepository;
import com.xammer.cloud.xampulse.service.azure.AzureAttestationVerifier;
import com.xammer.cloud.xampulse.service.azure.AzureIssuerCertificates;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import com.xammer.cloud.xampulse.service.setup.InstanceCandidateService;
import com.xammer.cloud.xampulse.service.stream.TicketStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Azure VM enrolment end to end with in-memory rows: the switch, nonce binding, what the proof and Azure must say, and
 * that the AWS path does not change. The proof check itself is AzureAttestationVerifierTest.
 */
class AzureEnrollmentFlowTest {

    private static final String SUB = "11111111-2222-4333-8444-555555555555";
    private static final String VM = "0a1b2c3d-0000-4000-8000-00000000abcd";
    private static final String HOST = "az-" + VM;
    private static final String LOCATION = "centralindia";
    private static final String PROOF = "MIIKproof";

    private final Map<String, String> store = new HashMap<>();
    private final TicketStore tickets = new TicketStore() {
        public void put(String k, String v, Duration ttl) { store.put(k, v); }
        public Optional<String> getAndDelete(String k) { return Optional.ofNullable(store.remove(k)); }
        public Optional<String> get(String k) { return Optional.ofNullable(store.get(k)); }
        public boolean putIfAbsent(String k, String v, Duration ttl) { return store.putIfAbsent(k, v) == null; }
    };
    private final EnrollmentNonceService nonces = new EnrollmentNonceService(tickets);
    private final StsIdentityVerifier sts = mock(StsIdentityVerifier.class);
    private final AzureAttestationVerifier azureVerifier = mock(AzureAttestationVerifier.class);
    private final AzureVmDirectory vms = mock(AzureVmDirectory.class);
    private final CloudAccountRepository accounts = mock(CloudAccountRepository.class);
    private final XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
    private final XpAccountRegionRepository regions = mock(XpAccountRegionRepository.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final XpAgentCredentialRepository credentials = mock(XpAgentCredentialRepository.class);
    private final XpLogSourceRepository sources = mock(XpLogSourceRepository.class);
    private final InstanceCandidateService candidates = mock(InstanceCandidateService.class);
    private final List<XpAgent> agentRows = new ArrayList<>();
    private final List<XpAgentCredential> credRows = new ArrayList<>();
    private final AtomicLong ids = new AtomicLong(100);
    private final AgentEnrollmentFlowTest.MutableClock clock = new AgentEnrollmentFlowTest.MutableClock(Instant.parse("2026-12-17T10:00:00Z"));
    private final XamPulseProperties props = new XamPulseProperties();
    private AgentTokenService tokens;
    private AgentEnrollmentService enrollment;
    private CloudAccount account;
    private XpAccountConfig cfg;
    private XpAccountRegion plan;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(256);
        KeyPair kp = g.generateKeyPair();
        tokens = new AgentTokenService(kp.getPrivate(), kp.getPublic(), "xamops-xampulse", "k1", clock);

        account = new CloudAccount();
        account.setId(7L);
        account.setProvider("Azure");
        account.setAzureSubscriptionId(SUB.toUpperCase()); // as typed at onboarding: the lookup ignores case
        when(accounts.findAllByAzureSubscriptionIdIgnoreCase(anyString())).thenAnswer(i ->
                account.getAzureSubscriptionId().equalsIgnoreCase(i.getArgument(0)) ? List.of(account) : List.of());
        cfg = new XpAccountConfig();
        cfg.setCloudAccountId(7L);
        cfg.setState("CONNECTED");
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(cfg));
        plan = new XpAccountRegion();
        plan.setCloudAccountId(7L);
        plan.setRegion(LOCATION);
        plan.setTargetMode("INSTANCES");
        plan.setTargetInstanceIdsJson("[\"" + HOST + "\"]");
        when(regions.findByCloudAccountId(7L)).thenAnswer(i -> List.of(plan));
        when(sources.findByCloudAccountId(anyLong())).thenReturn(List.of());
        when(vms.lookup(any(), anyString())).thenReturn(new AzureVmDirectory.Found(vm(LOCATION)));

        when(agents.findByCloudAccountIdAndInstanceId(anyLong(), anyString())).thenAnswer(i ->
                agentRows.stream().filter(x -> x.getCloudAccountId().equals(i.getArgument(0)) && x.getInstanceId().equals(i.getArgument(1))).findFirst());
        when(agents.save(any())).thenAnswer(i -> {
            XpAgent x = i.getArgument(0);
            if (x.getId() == null) {
                x.setId(ids.incrementAndGet());
                agentRows.add(x);
            }
            return x;
        });
        when(credentials.findByAgentId(anyLong())).thenAnswer(i -> credRows.stream().filter(c -> c.getAgentId().equals(i.getArgument(0))).toList());
        when(credentials.save(any())).thenAnswer(i -> {
            XpAgentCredential c = i.getArgument(0);
            if (c.getId() == null) {
                c.setId(ids.incrementAndGet());
                credRows.add(c);
            }
            return c;
        });
        props.getGateway().setPublicUrl("https://live.example.com");
        props.getAzure().setEnabled(true);
        AgentConfigService configService = new AgentConfigService(sources, props);
        enrollment = new AgentEnrollmentService(nonces, sts, accounts, configs, regions, agents, credentials, tokens, configService,
                candidates, mock(AuditService.class), clock);
        enrollment.setAzure(azureVerifier, vms, props);
        when(azureVerifier.verify(anyString(), anyString())).thenReturn(new AzureAttestationVerifier.Identity(VM, SUB, "server"));
    }

    private static AzureVmDirectory.AzureVm vm(String location) {
        return new AzureVmDirectory.AzureVm(VM, "xp-web-1", "rg", location, "Standard_B2s", "Linux", "/subscriptions/s/vm", Map.of(), "running");
    }

    private static EnrollRequest azure(String nonce) {
        return new EnrollRequest(nonce, null, null, "1.9.0", "linux", "amd64", "xp-web-1", "azure", PROOF);
    }

    private AgentEnrollmentService.Result enroll() {
        return enrollment.enroll(azure(nonces.issueAzure()), "10.0.0.4");
    }

    // ------------------------------------------------------------------ admitted

    @Test
    void aVmThePlanNamesGetsCredentialsForItsAzureHostId() {
        var r = enroll();
        EnrollResponse res = assertInstanceOf(AgentEnrollmentService.Success.class, r).body();
        var claims = tokens.verify(res.accessToken()).orElseThrow();
        assertEquals(HOST, claims.instanceId(), "ingest stamps this id on every record");
        assertEquals(7L, claims.tenantId());
        XpAgent a = agentRows.get(0);
        assertEquals(HOST, a.getInstanceId());
        assertEquals(LOCATION, a.getRegion(), "the region Azure lists the VM in");
        assertEquals("ACTIVE", a.getState());
        assertEquals("1.9.0", a.getAgentVersion());
        assertEquals(1, credRows.size());
        assertEquals("https://live.example.com/xampulse-ingest", res.config().gatewayUrl());
        verify(azureVerifier).verify(eq(PROOF), anyString());
        verifyNoInteractions(sts);
    }

    @Test
    void theRegionTheAgentSendsIsIgnored() {
        String n = nonces.issueAzure();
        var r = enrollment.enroll(new EnrollRequest(n, "us-east-1", null, "1.9.0", "linux", "amd64", "h", "azure", PROOF), "ip");
        assertInstanceOf(AgentEnrollmentService.Success.class, r);
        assertEquals(LOCATION, agentRows.get(0).getRegion());
    }

    @Test
    void theTenDigitNonceWorksToo() {
        String n = nonces.issueAzureDigits();
        assertTrue(n.matches("^[0-9]{10}$"));
        assertInstanceOf(AgentEnrollmentService.Success.class, enrollment.enroll(azure(n), "ip"));
    }

    @Test
    void enrollingAgainReplacesTheCredentialAndKeepsOneAgent() {
        assertInstanceOf(AgentEnrollmentService.Success.class, enroll());
        assertInstanceOf(AgentEnrollmentService.Success.class, enroll());
        assertEquals(1, agentRows.size());
        assertEquals(2, credRows.size());
        assertEquals(1, credRows.stream().filter(c -> c.getRevokedAt() == null).count());
    }

    @Test
    void aPausedOrRevokedVmStaysOut() {
        assertInstanceOf(AgentEnrollmentService.Success.class, enroll());
        agentRows.get(0).setState("REVOKED");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        agentRows.get(0).setState("PAUSED");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
    }

    @Test
    void enrolmentsPerVmAreCapped() {
        for (int i = 0; i < AgentEnrollmentService.MAX_ENROLLS_PER_INSTANCE_PER_MINUTE; i++) {
            assertInstanceOf(AgentEnrollmentService.Success.class, enroll());
        }
        assertInstanceOf(AgentEnrollmentService.TooMany.class, enroll());
    }

    // ------------------------------------------------------------------ switch and nonces

    @Test
    void withTheSwitchOffNothingIsCheckedOrAsked() {
        props.getAzure().setEnabled(false);
        assertFalse(enrollment.azureEnabled());
        String n = nonces.issueAzure();
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enrollment.enroll(azure(n), "ip"));
        verifyNoInteractions(azureVerifier, vms);
        assertTrue(agentRows.isEmpty());
    }

    @Test
    void withoutTheAzureBeansAzureIsOff() {
        AgentEnrollmentService bare = new AgentEnrollmentService(nonces, sts, accounts, configs, regions, agents, credentials, tokens,
                new AgentConfigService(sources, props), candidates, mock(AuditService.class), clock);
        assertFalse(bare.azureEnabled());
        assertInstanceOf(AgentEnrollmentService.Rejected.class, bare.enroll(azure(nonces.issueAzure()), "ip"));
    }

    @Test
    void nonceBindingsNeverMix() {
        String awsNonce = nonces.issue("ap-south-1");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enrollment.enroll(azure(awsNonce), "ip"), "an AWS nonce for Azure");
        verifyNoInteractions(azureVerifier);

        String azureNonce = nonces.issueAzure();
        EnrollRequest awsReq = new EnrollRequest(azureNonce, "ap-south-1",
                new StsRequest("https://sts.ap-south-1.amazonaws.com/", "POST", Map.of(), "b"), "1.0.0", "linux", "amd64", "h");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enrollment.enroll(awsReq, "ip"), "an Azure nonce for AWS");
        verifyNoInteractions(sts);

        assertFalse(nonces.consume(nonces.issueAzureDigits(), "ap-south-1"), "the digit form is Azure-only");
        assertFalse(nonces.consume("0123456789", "ap-south-1"));
    }

    @Test
    void aTenDigitNonceNeverReplacesOneThatIsStillOutstanding() {
        Map<String, String> held = new HashMap<>();
        int[] tries = {0};
        int[] collisions = {1};
        TicketStore colliding = new TicketStore() {
            public void put(String k, String v, Duration ttl) { held.put(k, v); }
            public Optional<String> getAndDelete(String k) { return Optional.ofNullable(held.remove(k)); }
            public Optional<String> get(String k) { return Optional.ofNullable(held.get(k)); }
            public boolean putIfAbsent(String k, String v, Duration ttl) {
                tries[0]++;
                if (collisions[0]-- > 0) {
                    return false; // another agent holds this one
                }
                return held.putIfAbsent(k, v) == null;
            }
        };
        EnrollmentNonceService n = new EnrollmentNonceService(colliding);
        String nonce = n.issueAzureDigits();
        assertEquals(2, tries[0], "a repeat is drawn again, not overwritten");
        assertTrue(n.consume(nonce, EnrollmentNonceService.AZURE));

        collisions[0] = Integer.MAX_VALUE;
        assertThrows(IllegalStateException.class, n::issueAzureDigits, "never loops forever");
    }

    @Test
    void aNonceWorksOnce() {
        String n = nonces.issueAzure();
        assertInstanceOf(AgentEnrollmentService.Success.class, enrollment.enroll(azure(n), "ip"));
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enrollment.enroll(azure(n), "ip"));
        verify(azureVerifier, times(1)).verify(anyString(), anyString());
    }

    // ------------------------------------------------------------------ proof

    @Test
    void aProofThatDoesNotCheckOutIsA403AndAzureIsNotAsked() {
        when(azureVerifier.verify(anyString(), anyString())).thenThrow(new AzureAttestationVerifier.Rejected("signature does not verify"));
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        verifyNoInteractions(vms);
        assertTrue(agentRows.isEmpty() && credRows.isEmpty());
    }

    @Test
    void aProofThatCannotBeCheckedNowMeansTryAgain() {
        when(azureVerifier.verify(anyString(), anyString())).thenThrow(new AzureIssuerCertificates.Unavailable("fetch failed"));
        var p = assertInstanceOf(AgentEnrollmentService.Pending.class, enroll());
        assertEquals(new EnrollPending(60, "PENDING_VERIFICATION"), p.body());
        assertTrue(agentRows.isEmpty());
    }

    // ------------------------------------------------------------------ scope

    @Test
    void aVmNoPlanNamesIsA403AndAzureIsNotAsked() {
        plan.setTargetInstanceIdsJson("[\"az-0a1b2c3d-0000-4000-8000-00000000ffff\", \"i-0123456789abcdef0\"]");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        verifyNoInteractions(vms);
        assertTrue(agentRows.isEmpty());
    }

    @Test
    void aSubscriptionNobodyConnectedIsA403() {
        when(azureVerifier.verify(anyString(), anyString()))
                .thenReturn(new AzureAttestationVerifier.Identity(VM, "99999999-2222-4333-8444-555555555555", "server"));
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        verifyNoInteractions(vms);
    }

    @Test
    void anAccountThatIsNotAzureOrNotSetUpDoesNotCount() {
        account.setProvider("AWS");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        account.setProvider("Azure");
        cfg.setState("DISCONNECTED");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.empty());
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        verifyNoInteractions(vms);
    }

    @Test
    void aVmInAnotherRegionThanThePlanIsA403() {
        when(vms.lookup(any(), anyString())).thenReturn(new AzureVmDirectory.Found(vm("westeurope")));
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        assertTrue(agentRows.isEmpty());
    }

    @Test
    void whileAzureIsStillBeingAskedTheAgentTriesAgain() {
        when(vms.lookup(any(), anyString())).thenReturn(new AzureVmDirectory.NotYet());
        var p = assertInstanceOf(AgentEnrollmentService.Pending.class, enroll());
        assertEquals("PENDING_AZURE_SYNC", p.body().reason());
        assertTrue(agentRows.isEmpty() && credRows.isEmpty());
    }

    @Test
    void aVmAzureDoesNotListInTheSubscriptionIsA403() {
        when(vms.lookup(any(), anyString())).thenReturn(new AzureVmDirectory.Missing());
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enroll());
        assertTrue(agentRows.isEmpty() && credRows.isEmpty());
    }

    @Test
    void theLookupIsForTheProvenVmInTheMatchingAccount() {
        assertInstanceOf(AgentEnrollmentService.Success.class, enroll());
        verify(vms).lookup(same(account), eq(VM));
    }

    // ------------------------------------------------------------------ transactions

    /** Records whether a transaction was open at each step. */
    private final List<String> steps = new ArrayList<>();
    private final boolean[] open = {false};

    private void recordTransactions() {
        enrollment.setTransactionManager(new PlatformTransactionManager() {
            public TransactionStatus getTransaction(TransactionDefinition d) {
                open[0] = true;
                return new SimpleTransactionStatus();
            }
            public void commit(TransactionStatus st) { open[0] = false; }
            public void rollback(TransactionStatus st) { open[0] = false; }
        });
    }

    @Test
    void theProofAndTheVmLookupRunOutsideTheTransactionAndTheWritesInsideIt() {
        recordTransactions();
        when(azureVerifier.verify(anyString(), anyString())).thenAnswer(i -> {
            steps.add("verify in transaction: " + open[0]);
            return new AzureAttestationVerifier.Identity(VM, SUB, "server");
        });
        when(vms.lookup(any(), anyString())).thenAnswer(i -> {
            steps.add("lookup in transaction: " + open[0]);
            return new AzureVmDirectory.Found(vm(LOCATION));
        });
        when(accounts.findAllByAzureSubscriptionIdIgnoreCase(anyString())).thenAnswer(i -> {
            steps.add("accounts read");
            return List.of(account);
        });
        doAnswer(i -> {
            steps.add("agent saved in transaction: " + open[0]);
            XpAgent x = i.getArgument(0);
            x.setId(ids.incrementAndGet());
            agentRows.add(x);
            return x;
        }).when(agents).save(any());

        assertInstanceOf(AgentEnrollmentService.Success.class, enroll());
        assertEquals(List.of("verify in transaction: false", "accounts read", "lookup in transaction: false",
                "agent saved in transaction: true"), steps, "a certificate fetch never holds a database connection");
        assertFalse(open[0], "committed");
    }

    @Test
    void theAwsPathStillRunsInOneTransaction() {
        recordTransactions();
        when(sts.verify(any())).thenAnswer(i -> {
            steps.add("sts in transaction: " + open[0]);
            throw new StsIdentityVerifier.Rejected("not this test's concern");
        });
        EnrollRequest awsReq = new EnrollRequest(nonces.issue("ap-south-1"), "ap-south-1",
                new StsRequest("https://sts.ap-south-1.amazonaws.com/", "POST", Map.of(), "b"), "1.8.1", "linux", "amd64", "h");
        assertInstanceOf(AgentEnrollmentService.Rejected.class, enrollment.enroll(awsReq, "ip"));
        assertEquals(List.of("sts in transaction: true"), steps);
        assertFalse(open[0]);
    }

    private static <T> T eq(T v) {
        return org.mockito.ArgumentMatchers.eq(v);
    }

    private static <T> T same(T v) {
        return org.mockito.ArgumentMatchers.same(v);
    }
}
