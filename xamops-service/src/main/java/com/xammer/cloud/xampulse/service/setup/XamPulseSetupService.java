package com.xammer.cloud.xampulse.service.setup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.*;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentCredentialRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import software.amazon.awssdk.services.sts.StsClient;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Onboarding: turns a validated plan into persisted state and CloudFormation quick-create links, and answers the
 * setup overview. Every method takes the already-authorised {@link CloudAccount}; tenancy is enforced by the
 * controllers through {@code XamPulseAccessGuard} and every repository call here carries the cloud account id.
 */
@Service("xpSetupService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseSetupService {

    private static final ObjectMapper JSON = new ObjectMapper();
    /** Settings key for application tracing: "off" turns it off, anything else (or nothing) leaves it on. */
    static final String APP_TRACING = "appTracing";
    static final String TRACE_HEADERS = "traceHeaders";

    private final XpAccountConfigRepository configs;
    private final XpAccountRegionRepository regions;
    private final XpAgentRepository agents;
    private final XpAgentCredentialRepository credentials;
    private final SetupPlanValidator validator;
    private final RetentionPolicyService retention;
    private final BucketSnippetService snippets;
    private final XamPulseTemplateService templates;
    private final ExternalIdService externalIds;
    private final TrustPanelService trust;
    private final CustomerCostEstimator cost;
    private final InstanceCandidateService candidates;
    private final LogSourceService sources;
    private final XamPulseProperties props;
    private final StsClient sts;
    private final AuditService audit;
    private volatile String hostAccountId;

    public XamPulseSetupService(XpAccountConfigRepository configs, XpAccountRegionRepository regions, XpAgentRepository agents,
                                XpAgentCredentialRepository credentials, SetupPlanValidator validator, RetentionPolicyService retention,
                                BucketSnippetService snippets, XamPulseTemplateService templates, ExternalIdService externalIds,
                                TrustPanelService trust, CustomerCostEstimator cost, InstanceCandidateService candidates,
                                LogSourceService sources, XamPulseProperties props, StsClient sts, AuditService audit) {
        this.configs = configs;
        this.regions = regions;
        this.agents = agents;
        this.credentials = credentials;
        this.validator = validator;
        this.retention = retention;
        this.snippets = snippets;
        this.templates = templates;
        this.externalIds = externalIds;
        this.trust = trust;
        this.cost = cost;
        this.candidates = candidates;
        this.sources = sources;
        this.props = props;
        this.sts = sts;
        this.audit = audit;
    }

    /** Reads the deployed stack for {@link #restoreDeployedTarget}; absent in tests that do not restore. */
    private StackReader stackReader;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStackReader(StackReader stackReader) {
        this.stackReader = stackReader;
    }

    // ------------------------------------------------------------------ overview

    @Transactional(readOnly = true)
    public XpSetupOverview overview(CloudAccount account) {
        Optional<XpAccountConfig> cfg = configs.findByCloudAccountId(account.getId());
        XpAccountState state = cfg.map(c -> SetupStateMachine.parse(c.getState())).orElse(XpAccountState.NOT_SET_UP);
        List<XpInstanceCandidate> all = candidates.candidates(account);
        Map<String, XpAccountRegion> rows = regions.findByCloudAccountId(account.getId()).stream()
                .collect(Collectors.toMap(XpAccountRegion::getRegion, r -> r, (a, b) -> a));

        Map<String, List<XpInstanceCandidate>> byRegion = new TreeMap<>();
        all.forEach(c -> byRegion.computeIfAbsent(String.valueOf(c.region()), k -> new ArrayList<>()).add(c));
        rows.keySet().forEach(r -> byRegion.computeIfAbsent(r, k -> new ArrayList<>()));

        List<XpSetupRegion> regionOut = new ArrayList<>();
        for (Map.Entry<String, List<XpInstanceCandidate>> e : byRegion.entrySet()) {
            XpAccountRegion row = rows.get(e.getKey());
            int covered = (int) e.getValue().stream().filter(c -> c.inScope() && "running".equals(c.state())).count();
            int reporting = (int) e.getValue().stream().filter(c -> "ACTIVE".equals(c.agent().status())).count();
            List<String> targetIds = row != null && (row.getTargetMode() == null || "INSTANCES".equals(row.getTargetMode())
                    || "TAG".equals(row.getTargetMode())) ? targetIdsOf(row) : null;
            regionOut.add(new XpSetupRegion(e.getKey(), e.getValue().size(), row == null ? "NONE" : XpTargetState.stackState(row.getState()),
                    row == null ? "INSTANCES" : row.getTargetMode(), covered, reporting, row != null, targetIds,
                    row != null && "TAG".equals(row.getTargetMode()) ? row.getObserveTagKey() : null,
                    row != null && "TAG".equals(row.getTargetMode()) ? row.getObserveTagValue() : null,
                    row != null && XpTargetState.pending(row), XpTargetState.revision(row)));
        }
        int total = all.size();
        int running = (int) all.stream().filter(c -> "running".equals(c.state())).count();
        int ssm = (int) all.stream().filter(c -> Boolean.TRUE.equals(c.ssmManaged())).count();
        int inScope = (int) all.stream().filter(XpInstanceCandidate::inScope).count();
        int enrolled = (int) all.stream().filter(c -> Set.of("ACTIVE", "STALE").contains(c.agent().status())).count();
        int reporting = (int) all.stream().filter(c -> "ACTIVE".equals(c.agent().status())).count();
        int notCovered = (int) all.stream().filter(c -> "running".equals(c.state()) && !c.inScope()).count();
        int coverage = running == 0 ? 0 : (int) Math.round(100.0 * reporting / running);
        Instant last = all.stream().map(c -> c.agent().lastSeenAt()).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);

        XpBucketRef bucket = cfg.filter(c -> c.getBucketName() != null)
                .map(c -> new XpBucketRef(c.getBucketName(), c.getBucketRegion(), c.getBucketMode())).orElse(null);
        return new XpSetupOverview(state, false, cfg.map(XpAccountConfig::getHomeRegion).orElse(null), bucket, regionOut,
                new XpSetupInstances(total, ssm, inScope, enrolled, reporting, notCovered), coverage, last,
                com.xammer.cloud.xampulse.service.platform.XpClouds.isAzure(account)
                        ? new XpSetupOverview.XpArchiveStatus("OFF", 0, null, null) // S3 only; Azure Blob is planned
                        : archiveStatus(cfg.orElse(null)), cfg.map(XamPulseSetupService::appTracingOf).orElse(true),
                cfg.map(XamPulseSetupService::traceHeadersOf).orElse(false));
    }

    private XpSetupOverview.XpArchiveStatus archiveStatus(XpAccountConfig c) {
        if (!props.getArchive().isEnabled()) {
            return new XpSetupOverview.XpArchiveStatus("OFF", 0, null, null);
        }
        int failures = c == null ? 0 : c.getArchiveFailures();
        boolean failing = failures >= props.getArchive().getFailureThreshold();
        return new XpSetupOverview.XpArchiveStatus(failing ? "FAILING" : "OK", failures,
                c == null ? null : c.getArchiveLastError(), c == null ? null : c.getArchiveWatermark());
    }

    // ------------------------------------------------------------------ plan

    @Transactional
    public XpSetupPlanResponse plan(CloudAccount account, XpSetupPlanRequest req, ClientUserDetails user, String ip) {
        String aws = account.getAwsAccountId();
        SetupPlanValidator.Validated v = validator.validate(req, aws);
        retention.validateOrThrow(req.retention());
        // Fail before anything is stored if the environment cannot produce working links.
        templates.templateUrl(templates.template(false));
        templates.releaseBaseUrl();
        templates.desiredStateUrl();
        xamopsAccountId();

        XpAccountConfig cfg = configs.findByCloudAccountIdForUpdate(account.getId()).orElseGet(() -> {
            XpAccountConfig c = new XpAccountConfig();
            c.setCloudAccountId(account.getId());
            c.setState(XpAccountState.NOT_SET_UP.name());
            c.setCreatedAt(Instant.now());
            return c;
        });
        XpAccountState state = SetupStateMachine.parse(cfg.getState());
        boolean live = EnumSet.of(XpAccountState.DEPLOYING, XpAccountState.VERIFYING, XpAccountState.CONNECTED, XpAccountState.DEGRADED).contains(state);
        if (live && !sameStorage(cfg, req, v.bucketName())) {
            throw XamPulseException.conflict("The bucket, key and home region cannot change while XamPulse is set up."
                    + " Disconnect first, or update retention and regions on the same bucket.");
        }
        // Captured before anything is overwritten: what the deployed stacks were planned with.
        final XpRetention previousRetention = live ? retentionOf(cfg) : null;
        final boolean stackOwnsBucket = "CREATE".equals(req.bucket().mode());

        String kmsMode = kmsParam(req.kms().mode());
        String keyArn = "CUSTOMER_KEY".equals(req.kms().mode()) ? req.kms().keyArn() : null;
        cfg.setClientId(account.getClient() == null ? null : account.getClient().getId());
        cfg.setBucketMode(req.bucket().mode());
        cfg.setBucketName(v.bucketName());
        cfg.setBucketRegion(req.bucket().region());
        cfg.setKmsKeyArn(keyArn);
        cfg.setHomeRegion(req.homeRegion());
        cfg.setStackName(templates.stackName(aws));
        cfg.setHotDays(req.retention().hotDays());
        cfg.setIaAfterDays(req.retention().iaAfterDays());
        cfg.setGlacierIrAfterDays(req.retention().glacierIrAfterDays());
        cfg.setExpireAfterDays(req.retention().expireAfterDays());
        cfg.setSettingsJson(withSetting(cfg.getSettingsJson(), "kmsMode", kmsMode)); // keeps the other settings
        String externalId = externalIds.getOrCreate(cfg);
        XamPulseTemplateService.Template globalTpl = templates.template(false);
        XamPulseTemplateService.Template regionalTpl = templates.template(true);
        cfg.setTemplateVersion(XamPulseTemplateService.TEMPLATE_VERSION);
        cfg.setTemplateSha256(globalTpl.sha256());
        if (state == XpAccountState.NOT_SET_UP || state == XpAccountState.DISCONNECTED || state == XpAccountState.PLANNED) {
            cfg.setState(SetupStateMachine.move(state, XpAccountState.PLANNED).name());
        }
        cfg.setUpdatedAt(Instant.now());
        cfg = configs.save(cfg);
        if (state == XpAccountState.DISCONNECTED) {
            allowReEnrolment(account.getId());
        }

        // Region rows and stack links.
        List<XpStackLink> stacks = new ArrayList<>();
        Map<String, XpSetupPlanRequest.RegionSelection> byRegion = new LinkedHashMap<>();
        req.regions().forEach(r -> byRegion.put(r.region(), r));
        XpSetupPlanRequest.RegionSelection home = byRegion.get(req.homeRegion());
        XpSetupPlanRequest.RegionSelection persistedHome = home == null
                ? new XpSetupPlanRequest.RegionSelection(req.homeRegion(), "INSTANCES", List.of(), null, null, null)
                : home;
        Optional<XpAccountRegion> homeCurrent = live ? regions.findByCloudAccountIdAndRegion(account.getId(), req.homeRegion()) : Optional.empty();
        Optional<XpAccountRegion> homeLive = homeCurrent.filter(r -> "OK".equals(XpTargetState.stackState(r.getState())));
        boolean homeTargetChanged = homeCurrent.map(r -> !sameTarget(r, persistedHome)).orElse(true);
        Map<String, String> homeBefore = homeLive.map(r -> mutableParams(selectionOf(r), previousRetention, stackOwnsBucket)).orElse(Map.of());
        stacks.add(stackLink(req.homeRegion(), "GLOBAL", cfg.getStackName(), homeLive, templates.templateUrl(globalTpl),
                withGrant(globalParams(aws, cfg, req, externalId, kmsMode, keyArn, home, v.chunks().getOrDefault(req.homeRegion(), List.of())),
                        account, true),
                homeBefore, withGrant(mutableParams(home, req.retention(), stackOwnsBucket), account, true)));
        upsertRegion(account.getId(), req.homeRegion(), "GLOBAL", cfg.getStackName(), globalTpl, persistedHome,
                live && homeTargetChanged);
        for (XpSetupPlanRequest.RegionSelection r : req.regions()) {
            if (r.region().equals(req.homeRegion())) {
                continue;
            }
            String name = templates.regionalStackName(aws, r.region());
            Optional<XpAccountRegion> current = live ? regions.findByCloudAccountIdAndRegion(account.getId(), r.region()) : Optional.empty();
            Optional<XpAccountRegion> regLive = current.filter(row -> "OK".equals(XpTargetState.stackState(row.getState())));
            boolean targetChanged = current.map(row -> !sameTarget(row, r)).orElse(true);
            Map<String, String> regBefore = regLive.map(row -> mutableParams(selectionOf(row), null, false)).orElse(Map.of());
            stacks.add(stackLink(r.region(), "REGIONAL", name, regLive, templates.templateUrl(regionalTpl),
                    regionalParams(r, v.chunks().getOrDefault(r.region(), List.of())), regBefore, mutableParams(r, null, false)));
            upsertRegion(account.getId(), r.region(), "REGIONAL", name, regionalTpl, r, live && targetChanged);
        }
        if (req.sources() != null) {
            sources.replace(account.getId(), sourceViews(req.sources()));
        } else if (sources.list(account.getId()).isEmpty()) {
            sources.replace(account.getId(), List.of(new XpLogSourceView(null, "SYSTEM", List.of(), null, true, List.of())));
        }

        int instanceCount = v.chunks().values().stream().mapToInt(l -> l.stream().mapToInt(List::size).sum()).sum();
        XpSetupPreview preview = new XpSetupPreview(
                resources(req), List.of(
                "s3:PutObject, s3:GetObject, s3:AbortMultipartUpload on bucket/xamops-xampulse/*",
                "s3:ListBucket with prefix xamops-xampulse/*, s3:GetBucketLocation",
                "kms:GenerateDataKey, kms:Decrypt on the archive key (when one is used)",
                "No s3:DeleteObject. No access key is created."),
                trust.panel(cfg, globalTpl.sha256()).neverCollected(),
                "EXISTING".equals(req.bucket().mode())
                        ? snippets.forExistingBucket(v.bucketName(), aws, templates.resourceSuffix(), keyArn, req.retention()) : null,
                cost.estimate(instanceCount, req.retention(), "CREATE".equals(req.kms().mode())),
                trust.connectionRoleGrants(), globalTpl.sha256(), templates.templateUrl(globalTpl));
        audit.record(user, account.getId(), "setup.plan", "bucket=" + v.bucketName() + " regions=" + byRegion.keySet(), ip);
        return new XpSetupPlanResponse(UUID.randomUUID().toString(), preview, stacks, v.warnings());
    }

    /** Adds or changes one additional region after the account is set up. */
    @Transactional
    public XpStackLink regionPlan(CloudAccount account, String region, XpRegionPlanRequest req, ClientUserDetails user, String ip) {
        if (region == null || !SetupPlanValidator.REGION.matcher(region).matches()) {
            throw XamPulseException.invalid("That is not a valid AWS region.");
        }
        XpAccountConfig cfg = configs.findByCloudAccountIdForUpdate(account.getId()).orElseThrow(XamPulseException::notSetUp);
        if (SetupStateMachine.parse(cfg.getState()) == XpAccountState.NOT_SET_UP || SetupStateMachine.parse(cfg.getState()) == XpAccountState.DISCONNECTED) {
            throw XamPulseException.notSetUp();
        }
        if (req == null) {
            throw XamPulseException.invalid("Choose a target rule.");
        }
        List<String> errors = new ArrayList<>();
        List<List<String>> chunks = validator.target(region, req.targetMode(), req.instanceIds(), req.tagKey(), req.tagValue(),
                req.confirmAllManaged(), errors);
        if (!errors.isEmpty()) {
            throw new XamPulseException("XP_INVALID_REQUEST", 400, errors.get(0), Map.of("errors", errors));
        }
        XpSetupPlanRequest.RegionSelection sel = new XpSetupPlanRequest.RegionSelection(region, req.targetMode(), req.instanceIds(),
                req.tagKey(), req.tagValue(), req.confirmAllManaged());
        Optional<XpAccountRegion> current = regions.findByCloudAccountIdAndRegion(account.getId(), region);
        if (current.isPresent() && (req.expectedTargetRevision() == null
                || !req.expectedTargetRevision().equals(XpTargetState.revision(current.get())))) {
            throw XamPulseException.conflict("The target changed after this Manage draft was opened. Refresh Setup and review the current target before replacing it.");
        }
        if (current.isPresent()) {
            XpAccountRegion row = current.get();
            String stackState = XpTargetState.stackState(row.getState());
            if ("DEPLOYING".equals(stackState)) {
                throw XamPulseException.conflict("The AWS stack is still deploying. Wait for it to finish, refresh Setup, and then manage the target.");
            }
            if ("FAILED".equals(stackState)) {
                throw XamPulseException.conflict("The existing AWS stack failed. Repair or delete that stack in AWS, refresh Setup, and then manage the target.");
            }
            if (XpTargetState.pending(row)) {
                if (!sameTarget(row, sel)) {
                    throw XamPulseException.conflict("A Manage target replacement is already pending. Apply it in AWS or restore the deployed target before starting another replacement.");
                }
                XpStackLink link = pendingStackLink(account, cfg, row, sel, chunks);
                audit.record(user, account.getId(), "setup.region-plan", "region=" + region + " mode=" + req.targetMode(), ip);
                return link;
            }
        }

        String aws = account.getAwsAccountId();
        Optional<XpAccountRegion> live = current.filter(r -> "OK".equals(XpTargetState.stackState(r.getState())));
        Map<String, String> before = live.map(r -> mutableParams(selectionOf(r), null, false)).orElse(Map.of());
        boolean home = region.equals(cfg.getHomeRegion());
        XamPulseTemplateService.Template tpl = templates.template(!home);
        String kind = home ? "GLOBAL" : "REGIONAL";
        String name = home ? cfg.getStackName() : templates.regionalStackName(aws, region);
        Map<String, String> after = mutableParams(sel, null, false);
        XpStackLink link;
        if (home) {
            XpSetupPlanRequest asPlan = new XpSetupPlanRequest(
                    new XpSetupPlanRequest.Bucket(cfg.getBucketMode(), cfg.getBucketName(), cfg.getBucketRegion()),
                    new XpSetupPlanRequest.Kms(kmsModeOf(cfg), cfg.getKmsKeyArn()), cfg.getHomeRegion(), List.of(sel), retentionOf(cfg), null);
            link = stackLink(region, kind, name, live, templates.templateUrl(tpl),
                    withGrant(globalParams(aws, cfg, asPlan, externalIds.getOrCreate(cfg), kmsParam(kmsModeOf(cfg)), cfg.getKmsKeyArn(), sel, chunks),
                            account, true),
                    before, withGrant(after, account, true));
        } else {
            link = stackLink(region, kind, name, live, templates.templateUrl(tpl), regionalParams(sel, chunks), before, after);
        }
        upsertRegion(account.getId(), region, kind, name, tpl, sel, true);
        audit.record(user, account.getId(), "setup.region-plan", "region=" + region + " mode=" + req.targetMode(), ip);
        return link;
    }

    /**
     * Discards a pending Manage replacement: the region's saved target becomes again exactly what its AWS stack runs,
     * read from the stack's parameters. Nothing changes in AWS.
     *
     * <p>A saved replacement is the target agents are judged by from the moment it is saved (desired state, enrolment),
     * while the stack keeps installing on its old targets until someone applies it. A replacement that is never applied
     * therefore leaves servers the stack targets being told SKIP; this is the way back without a stack update.
     */
    @Transactional
    public XpTargetRestoreResult restoreDeployedTarget(CloudAccount account, String region, XpTargetRestoreRequest req,
                                                       ClientUserDetails user, String ip) {
        if (region == null || !SetupPlanValidator.REGION.matcher(region).matches()) {
            throw XamPulseException.invalid("That is not a valid AWS region.");
        }
        XpAccountConfig cfg = configs.findByCloudAccountIdForUpdate(account.getId()).orElseThrow(XamPulseException::notSetUp);
        XpAccountState state = SetupStateMachine.parse(cfg.getState());
        if (state == XpAccountState.NOT_SET_UP || state == XpAccountState.DISCONNECTED) {
            throw XamPulseException.notSetUp();
        }
        XpAccountRegion row = regions.findByCloudAccountIdAndRegion(account.getId(), region).orElseThrow(XamPulseException::notFound);
        if (req == null || req.expectedTargetRevision() == null || !req.expectedTargetRevision().equals(XpTargetState.revision(row))) {
            throw XamPulseException.conflict("The target changed after this page was loaded. Refresh Setup and review the current target before restoring.");
        }
        if (!XpTargetState.pending(row)) {
            throw XamPulseException.conflict("No replacement is pending in " + region + ": the saved target is already the one AWS runs.");
        }
        if (stackReader == null) {
            throw XamPulseException.conflict("XamOps cannot read the AWS stack right now. Try again later, or apply the pending replacement in AWS.");
        }
        StackReader.Stack stack = stackReader.describe(account, region, row.getStackName()).orElseThrow(() -> XamPulseException.conflict(
                "There is no XamPulse stack in " + region + " to restore from. Apply the pending replacement in AWS to create it."));
        String observed = StackReader.rowState(stack.status());
        if ("DEPLOYING".equals(observed)) {
            throw XamPulseException.conflict("The AWS stack is still deploying. Wait for it to finish, refresh Setup, and then restore.");
        }
        if (!"OK".equals(observed)) {
            throw XamPulseException.conflict("The AWS stack in " + region + " is not healthy (" + stack.status()
                    + "). Repair it in AWS, refresh Setup, and then restore.");
        }
        XpSetupPlanRequest.RegionSelection deployed = XpTargetState.deployedSelection(region, stack.parameters())
                .orElseThrow(() -> XamPulseException.conflict("XamOps cannot read a target rule from the stack's parameters in "
                        + region + ". Apply the pending replacement in AWS instead."));
        List<String> errors = new ArrayList<>();
        validator.target(region, deployed.targetMode(), deployed.instanceIds(), deployed.tagKey(), deployed.tagValue(),
                deployed.confirmAllManaged(), errors);
        if (!errors.isEmpty()) {
            throw XamPulseException.conflict("The stack's target cannot be restored as it is (" + errors.get(0)
                    + "). Apply the pending replacement in AWS instead.");
        }
        // Never store a target the stack watcher would still call pending: that restore would not have restored.
        XpAccountRegion probe = new XpAccountRegion();
        setTarget(probe, deployed);
        if (!XpTargetState.deployedTargetMatches(probe, stack.parameters())) {
            throw XamPulseException.conflict("The stack's target in " + region
                    + " cannot be restored exactly. Apply the pending replacement in AWS instead.");
        }
        setTarget(row, deployed);
        row.setState(observed);
        row.setStackId(stack.stackId());
        row.setLastError(null);
        String version = stack.outputs().get("TemplateVersion"); // as the stack watcher records it
        if (version != null) {
            row.setTemplateVersion(version);
        }
        regions.save(row);
        audit.record(user, account.getId(), "setup.region-restore", "region=" + region + " mode=" + deployed.targetMode(), ip);
        return new XpTargetRestoreResult(region, deployed.targetMode(), XpTargetState.targetIds(row), row.getObserveTagKey(),
                row.getObserveTagValue());
    }

    /**
     * Adds instances to the persisted target scope without invoking the replacement semantics of {@link #regionPlan}.
     * The account row lock serialises additions across every region of one account, so each explicit target union starts
     * from the result of the preceding committed addition.
     */
    @Transactional
    public XpAddInstancesResponse addInstances(CloudAccount account, XpAddInstancesRequest req,
                                               ClientUserDetails user, String ip) {
        XpAccountConfig cfg = configs.findByCloudAccountIdForUpdate(account.getId())
                .orElseThrow(XamPulseException::notSetUp);
        XpAccountState state = SetupStateMachine.parse(cfg.getState());
        if (state == XpAccountState.NOT_SET_UP || state == XpAccountState.DISCONNECTED) {
            throw XamPulseException.notSetUp();
        }
        if (req == null || req.instanceIds() == null || req.instanceIds().isEmpty()) {
            throw XamPulseException.invalid("Select at least one instance to add.");
        }
        if (req.instanceIds().size() > SetupPlanValidator.MAX_IDS_PER_REGION) {
            throw XamPulseException.invalid("No more than " + SetupPlanValidator.MAX_IDS_PER_REGION
                    + " instances can be added at once.");
        }

        List<String> requestedIds = new ArrayList<>(new LinkedHashSet<>(req.instanceIds()));
        Map<String, XpInstanceCandidate> candidateById = new LinkedHashMap<>();
        for (XpInstanceCandidate candidate : candidates.candidates(account)) {
            if (candidate.instanceId() != null) {
                candidateById.putIfAbsent(candidate.instanceId(), candidate);
            }
        }
        Map<String, XpAccountRegion> rowByRegion = new LinkedHashMap<>();
        for (XpAccountRegion row : regions.findByCloudAccountId(account.getId())) {
            rowByRegion.putIfAbsent(row.getRegion(), row);
        }

        Map<String, Boolean> scopeBefore = new HashMap<>();
        int retainedInScope = 0;
        for (XpInstanceCandidate candidate : candidateById.values()) {
            boolean covered = candidateInScope(rowByRegion.get(candidate.region()), candidate);
            scopeBefore.put(candidate.instanceId(), covered);
            if (covered) {
                retainedInScope++;
            }
        }

        List<String> errors = new ArrayList<>();
        Set<String> byId = req.byInstanceId() == null ? Set.of() : new LinkedHashSet<>(req.byInstanceId());
        for (String id : byId) {
            if (!requestedIds.contains(id)) {
                errors.add(id + " is marked to be added by instance id but is not one of the selected instances.");
            }
        }
        Map<String, List<String>> idsByRegion = new LinkedHashMap<>();
        int alreadyInScope = 0;
        int selectedNew = 0;
        for (String instanceId : requestedIds) {
            if (instanceId == null || !SetupPlanValidator.INSTANCE_ID.matcher(instanceId).matches()) {
                errors.add(String.valueOf(instanceId) + " is not a valid EC2 instance id.");
                continue;
            }
            XpInstanceCandidate candidate = candidateById.get(instanceId);
            if (candidate == null) {
                errors.add(instanceId + " is not a discovered instance in this account.");
                continue;
            }
            if (candidate.region() == null || !SetupPlanValidator.REGION.matcher(candidate.region()).matches()) {
                errors.add(instanceId + " does not have a valid AWS region.");
                continue;
            }
            boolean covered = Boolean.TRUE.equals(scopeBefore.get(instanceId));
            if (covered) {
                alreadyInScope++;
            } else {
                selectedNew++;
                if (!"running".equalsIgnoreCase(candidate.state())) {
                    errors.add(instanceId + " must be running before it can be added.");
                }
                if (Boolean.FALSE.equals(candidate.ssmManaged())) {
                    errors.add(instanceId + " must be online in AWS Systems Manager before it can be added.");
                } else if (candidate.ssmManaged() == null) {
                    errors.add(instanceId + " cannot be added because Systems Manager eligibility could not be confirmed. Check the recorded SSM permission gap and retry discovery.");
                }
            }
            idsByRegion.computeIfAbsent(candidate.region(), ignored -> new ArrayList<>()).add(instanceId);
        }

        Map<String, List<String>> mergedExplicitIds = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : idsByRegion.entrySet()) {
            XpAccountRegion row = rowByRegion.get(entry.getKey());
            String mode = row == null || row.getTargetMode() == null ? "INSTANCES" : row.getTargetMode();
            // Explicit targets take every selected instance by id; a tag rule only those chosen to be added by id.
            List<String> additions = "INSTANCES".equals(mode) ? entry.getValue()
                    : "TAG".equals(mode) ? entry.getValue().stream().filter(byId::contains).toList() : List.of();
            if (!additions.isEmpty()) {
                List<String> merged = XpTargetState.unionTargetIds(row, additions);
                if (merged.size() > SetupPlanValidator.MAX_IDS_PER_REGION) {
                    errors.add(entry.getKey() + " would have more than " + SetupPlanValidator.MAX_IDS_PER_REGION
                            + " instances added by id. Use the tag or all-managed targeting instead.");
                }
                mergedExplicitIds.put(entry.getKey(), merged);
            }
        }
        if (!errors.isEmpty()) {
            throw new XamPulseException("XP_INVALID_REQUEST", 400, errors.get(0), Map.of("errors", List.copyOf(errors)));
        }
        for (String region : idsByRegion.keySet()) {
            XpAccountRegion row = rowByRegion.get(region);
            if (XpTargetState.pending(row)) {
                throw XamPulseException.conflict("A Manage target replacement is pending in " + region
                        + ". Apply it in AWS or restore the deployed target before adding EC2 instances.");
            }
            String stackState = row == null ? "NONE" : XpTargetState.stackState(row.getState());
            if ("DEPLOYING".equals(stackState)) {
                throw XamPulseException.conflict("The AWS stack in " + region
                        + " is still deploying. Wait for it to finish, refresh Setup, and then add the instance.");
            }
            if ("FAILED".equals(stackState)) {
                throw XamPulseException.conflict("The existing AWS stack in " + region
                        + " failed. Repair or delete that stack in AWS, refresh Setup, and then add the instance.");
            }
            if (row != null && "TAG".equals(row.getTargetMode())
                    && (row.getObserveTagKey() == null || row.getObserveTagKey().isBlank())) {
                // No key means no tag to ask for and a stack link with an empty key; nothing is written.
                throw XamPulseException.conflict("The tag rule in " + region
                        + " has no tag key, so there is no tag to add. Set the tag rule in Manage existing, then add the instance.");
            }
        }

        List<XpAddInstancesResponse.RegionAction> actions = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : idsByRegion.entrySet()) {
            String region = entry.getKey();
            List<String> selected = List.copyOf(entry.getValue());
            XpAccountRegion row = rowByRegion.get(region);
            String mode = row == null || row.getTargetMode() == null ? "INSTANCES" : row.getTargetMode();
            switch (mode) {
                case "TAG" -> {
                    List<String> addById = selected.stream().filter(byId::contains).toList();
                    List<String> addByTag = selected.stream().filter(id -> !byId.contains(id)).toList();
                    boolean needsTag = addByTag.stream().anyMatch(id -> !Boolean.TRUE.equals(scopeBefore.get(id)));
                    boolean needsStackApproval = "NONE".equals(XpTargetState.stackState(row.getState()));
                    if (!addById.isEmpty()) {
                        // Added by id next to the tag rule: the tag key and value, and every instance the rule
                        // already covers, stay as they are; only the id list grows (new ids go last).
                        List<String> merged = mergedExplicitIds.get(region);
                        if (!targetIdsOf(row).equals(merged)) {
                            row.setTargetInstanceIdsJson(write(merged));
                            regions.save(row);
                        }
                        XpStackLink stackLink = additiveStackLink(account, cfg, row, selectionOf(row), chunk(merged));
                        if (needsTag) {
                            actions.add(new XpAddInstancesResponse.RegionAction(region, XpAddInstancesResponse.ActionKind.APPLY_TAG,
                                    addByTag, row.getObserveTagKey(), row.getObserveTagValue(), null));
                        }
                        actions.add(new XpAddInstancesResponse.RegionAction(region, XpAddInstancesResponse.ActionKind.APPROVE_STACK,
                                addById, null, null, stackLink));
                    } else if (needsTag || needsStackApproval) {
                        XpSetupPlanRequest.RegionSelection selection = selectionOf(row);
                        XpStackLink stackLink = needsStackApproval
                                ? additiveStackLink(account, cfg, row, selection, chunk(targetIdsOf(row))) : null;
                        XpAddInstancesResponse.ActionKind kind = needsTag && needsStackApproval
                                ? XpAddInstancesResponse.ActionKind.APPLY_TAG_AND_APPROVE_STACK
                                : needsTag ? XpAddInstancesResponse.ActionKind.APPLY_TAG
                                : XpAddInstancesResponse.ActionKind.APPROVE_STACK;
                        actions.add(new XpAddInstancesResponse.RegionAction(region, kind, selected,
                                row.getObserveTagKey(), row.getObserveTagValue(), stackLink));
                    }
                }
                case "ALL_MANAGED" -> {
                    if ("NONE".equals(XpTargetState.stackState(row.getState()))) {
                        XpSetupPlanRequest.RegionSelection selection = selectionOf(row);
                        actions.add(new XpAddInstancesResponse.RegionAction(region,
                                XpAddInstancesResponse.ActionKind.APPROVE_STACK, selected, null, null,
                                additiveStackLink(account, cfg, row, selection, List.of())));
                    }
                }
                default -> {
                    List<String> merged = mergedExplicitIds.get(region);
                    if (row == null) {
                        row = newExplicitRegion(account, cfg, region, merged);
                        regions.save(row);
                        rowByRegion.put(region, row);
                    } else {
                        List<String> storedIds = targetIdsOf(row);
                        if (!"INSTANCES".equals(row.getTargetMode()) || !storedIds.equals(merged)) {
                            row.setTargetMode("INSTANCES");
                            row.setTargetInstanceIdsJson(write(merged));
                            regions.save(row);
                        }
                    }
                    XpSetupPlanRequest.RegionSelection selection = new XpSetupPlanRequest.RegionSelection(
                            region, "INSTANCES", merged, null, null, null);
                    actions.add(new XpAddInstancesResponse.RegionAction(region,
                            XpAddInstancesResponse.ActionKind.APPROVE_STACK, selected, null, null,
                            additiveStackLink(account, cfg, row, selection, chunk(merged))));
                }
            }
        }

        audit.record(user, account.getId(), "setup.instances-add",
                "count=" + requestedIds.size() + " regions=" + idsByRegion.keySet(), ip);
        return new XpAddInstancesResponse(retainedInScope, selectedNew, alreadyInScope,
                retainedInScope + selectedNew, actions);
    }

    // ------------------------------------------------------------------ collection control

    @Transactional
    public XpInstanceCandidate updateCollection(CloudAccount account, String instanceId, XpCollectionUpdate update,
                                                ClientUserDetails user, String ip) {
        // An EC2 instance or an Azure VM: the collection level and the pause work the same on both.
        if (!com.xammer.cloud.xampulse.service.platform.HostIds.isHost(instanceId)) {
            throw XamPulseException.notFound();
        }
        if (update == null || (update.level() != null && !Set.of("T0", "T1", "T2").contains(update.level()))) {
            throw XamPulseException.invalid("level must be T0, T1 or T2.");
        }
        if (update.sources() != null && !update.sources().isEmpty()) {
            throw XamPulseException.invalid("Per-instance source selection is not available. Edit the account's sources instead.");
        }
        XpAgent agent = agents.findByCloudAccountIdAndInstanceId(account.getId(), instanceId).orElseThrow(XamPulseException::notFound);
        if ("REVOKED".equals(agent.getState())) {
            throw XamPulseException.conflict("This instance was disconnected. Plan the setup again to cover it.");
        }
        if (!update.enabled()) {
            agent.setState("PAUSED");
            agent.setPendingCommand("UNINSTALL");
            revokeCredentials(agent.getId());
        } else if ("PAUSED".equals(agent.getState())) {
            agent.setState("PENDING"); // may enrol again at the next install-document run
            agent.setPendingCommand(null);
        }
        if (update.level() != null && !update.level().equals(agent.getCollectionLevel())) {
            agent.setCollectionLevel(update.level());
            agent.setConfigVersion(agent.getConfigVersion() + 1);
            if (update.enabled() && !"UNINSTALL".equals(agent.getPendingCommand())) {
                agent.setPendingCommand("RELOAD_CONFIG");
            }
        }
        agents.save(agent);
        audit.record(user, account.getId(), "setup.collection", instanceId + " enabled=" + update.enabled() + " level=" + update.level(), ip);
        return candidates.candidates(account).stream().filter(c -> c.instanceId().equals(instanceId)).findFirst()
                .orElseThrow(XamPulseException::notFound);
    }

    // ------------------------------------------------------------------ helpers

    void revokeCredentials(Long agentId) {
        credentials.findByAgentId(agentId).forEach(c -> {
            if (c.getRevokedAt() == null) {
                c.setRevokedAt(Instant.now());
                credentials.save(c);
            }
        });
    }

    private void allowReEnrolment(Long accountId) {
        for (XpAgent a : agents.findByCloudAccountId(accountId)) {
            if ("REVOKED".equals(a.getState())) {
                a.setState("PENDING");
                a.setPendingCommand(null);
                agents.save(a);
            }
        }
    }

    private static boolean candidateInScope(XpAccountRegion row, XpInstanceCandidate candidate) {
        return InstanceCandidateService.inScope(row,
                new InstanceCandidateService.Seen(candidate.instanceId(), candidate.name(), candidate.region(),
                        candidate.state(), candidate.tags(), candidate.platform()),
                Boolean.TRUE.equals(candidate.ssmManaged()));
    }

    private static boolean sameTarget(XpAccountRegion row, XpSetupPlanRequest.RegionSelection selection) {
        return selection == null || XpTargetState.sameTarget(row, selection.targetMode(), selection.instanceIds(),
                selection.tagKey(), selection.tagValue());
    }

    private static List<String> targetIdsOf(XpAccountRegion row) {
        return XpTargetState.targetIds(row);
    }

    private XpAccountRegion newExplicitRegion(CloudAccount account, XpAccountConfig cfg, String region, List<String> instanceIds) {
        boolean home = Objects.equals(region, cfg.getHomeRegion());
        XamPulseTemplateService.Template template = templates.template(!home);
        XpAccountRegion row = new XpAccountRegion();
        row.setCloudAccountId(account.getId());
        row.setRegion(region);
        row.setKind(home ? "GLOBAL" : "REGIONAL");
        row.setStackName(home ? cfg.getStackName() : templates.regionalStackName(account.getAwsAccountId(), region));
        row.setTemplateVersion(XamPulseTemplateService.TEMPLATE_VERSION);
        row.setTemplateSha256(template.sha256());
        row.setState("NONE");
        row.setTargetMode("INSTANCES");
        row.setTargetInstanceIdsJson(write(instanceIds));
        return row;
    }

    private XpStackLink pendingStackLink(CloudAccount account, XpAccountConfig cfg, XpAccountRegion row,
                                         XpSetupPlanRequest.RegionSelection selection, List<List<String>> chunks) {
        if (!"OK".equals(XpTargetState.stackState(row.getState()))) {
            return additiveStackLink(account, cfg, row, selection, chunks);
        }
        String region = row.getRegion();
        boolean home = Objects.equals(region, cfg.getHomeRegion());
        String kind = row.getKind() == null ? (home ? "GLOBAL" : "REGIONAL") : row.getKind();
        String defaultName = home ? cfg.getStackName() : templates.regionalStackName(account.getAwsAccountId(), region);
        String stackName = row.getStackName() == null || row.getStackName().isBlank() ? defaultName : row.getStackName();
        String stackId = row.getStackId() == null || row.getStackId().isBlank() ? stackName : row.getStackId();
        return XpStackLink.update(region, kind, stackName, templates.updateStackUrl(region, stackId),
                withGrant(completeTargetParams(selection, chunks), account, home), templates.templateUrl(templates.template(!home)));
    }

    private static Map<String, String> completeTargetParams(XpSetupPlanRequest.RegionSelection selection,
                                                             List<List<String>> chunks) {
        Map<String, String> parameters = new LinkedHashMap<>(targetParams(selection, chunks));
        for (int index = 0; index < 10; index++) {
            parameters.putIfAbsent(index == 0 ? "InstanceIds" : "InstanceIds" + (index + 1), "");
        }
        // A rule that is not a tag rule leaves ObserveTagKey/Value as they are: they are unused then, and the
        // template's pattern rejects an empty value, so asking for "" would make AWS refuse the update.
        return parameters;
    }

    /**
     * Adds the one-time grant to a home-stack link: approving it in AWS with XamOpsConnectionRoleName set lets XamOps
     * apply later target changes itself (TargetUpdateManagedPolicy). Regional stacks have no such parameter.
     */
    static Map<String, String> withGrant(Map<String, String> parameters, CloudAccount account, boolean home) {
        String role = XamPulseStackApplyService.connectionRoleName(account);
        if (!home || role.isEmpty()) {
            return parameters;
        }
        Map<String, String> out = new LinkedHashMap<>(parameters);
        out.put(XamPulseStackApplyService.GRANT_PARAMETER, role);
        return out;
    }

    /** Add always returns the complete target parameters; a repeated request can therefore resume an unapproved update. */
    private XpStackLink additiveStackLink(CloudAccount account, XpAccountConfig cfg, XpAccountRegion row,
                                          XpSetupPlanRequest.RegionSelection selection, List<List<String>> chunks) {
        String region = row.getRegion();
        boolean home = Objects.equals(region, cfg.getHomeRegion());
        String kind = row.getKind() == null ? (home ? "GLOBAL" : "REGIONAL") : row.getKind();
        String defaultName = home ? cfg.getStackName() : templates.regionalStackName(account.getAwsAccountId(), region);
        String stackName = row.getStackName() == null || row.getStackName().isBlank() ? defaultName : row.getStackName();
        String stackState = XpTargetState.stackState(row.getState());
        if ("OK".equals(stackState)) {
            String stackId = row.getStackId() == null || row.getStackId().isBlank() ? stackName : row.getStackId();
            return XpStackLink.update(region, kind, stackName, templates.updateStackUrl(region, stackId),
                    withGrant(targetParams(selection, chunks), account, home), templates.templateUrl(templates.template(!home)));
        }
        if ("DEPLOYING".equals(stackState)) {
            throw XamPulseException.conflict("The AWS stack in " + region + " is still deploying. Wait for it to finish and retry.");
        }
        if ("FAILED".equals(stackState)) {
            throw XamPulseException.conflict("The existing AWS stack in " + region + " failed. Repair or delete it in AWS before retrying.");
        }

        XamPulseTemplateService.Template template = templates.template(!home);
        Map<String, String> parameters;
        if (home) {
            XpSetupPlanRequest asPlan = new XpSetupPlanRequest(
                    new XpSetupPlanRequest.Bucket(cfg.getBucketMode(), cfg.getBucketName(), cfg.getBucketRegion()),
                    new XpSetupPlanRequest.Kms(kmsModeOf(cfg), cfg.getKmsKeyArn()), cfg.getHomeRegion(),
                    List.of(selection), retentionOf(cfg), null);
            parameters = withGrant(globalParams(account.getAwsAccountId(), cfg, asPlan, externalIds.getOrCreate(cfg),
                    kmsParam(kmsModeOf(cfg)), cfg.getKmsKeyArn(), selection, chunks), account, true);
        } else {
            parameters = regionalParams(selection, chunks);
        }
        return XpStackLink.create(region, kind, stackName,
                templates.quickCreateUrl(region, templates.templateUrl(template), stackName, parameters));
    }

    private XpAccountRegion upsertRegion(Long accountId, String region, String kind, String stackName,
                                                XamPulseTemplateService.Template tpl, XpSetupPlanRequest.RegionSelection sel,
                                                boolean pendingTargetChange) {
        XpAccountRegion row = regions.findByCloudAccountIdAndRegion(accountId, region).orElseGet(() -> {
            XpAccountRegion r = new XpAccountRegion();
            r.setCloudAccountId(accountId);
            r.setRegion(region);
            r.setState("NONE");
            return r;
        });
        row.setKind(kind);
        row.setStackName(stackName);
        row.setTemplateVersion(XamPulseTemplateService.TEMPLATE_VERSION);
        row.setTemplateSha256(tpl.sha256());
        if (sel != null) {
            setTarget(row, sel);
        } else if (row.getTargetMode() == null) {
            row.setTargetMode("INSTANCES");
        }
        if (pendingTargetChange) {
            row.setState(XpTargetState.markPending(row.getState()));
        }
        return regions.save(row);
    }

    /** Stores a target rule on its region row, the one way every writer does. */
    private void setTarget(XpAccountRegion row, XpSetupPlanRequest.RegionSelection sel) {
        row.setTargetMode(sel.targetMode());
        boolean idList = "INSTANCES".equals(sel.targetMode()) || "TAG".equals(sel.targetMode());
        row.setTargetInstanceIdsJson(idList && sel.instanceIds() != null && !sel.instanceIds().isEmpty()
                ? write(new ArrayList<>(new LinkedHashSet<>(sel.instanceIds()))) : null);
        row.setObserveTagKey("TAG".equals(sel.targetMode()) ? sel.tagKey() : null);
        row.setObserveTagValue("TAG".equals(sel.targetMode()) ? (sel.tagValue() == null || sel.tagValue().isEmpty() ? "true" : sel.tagValue()) : null);
    }

    Map<String, String> globalParams(String awsAccountId, XpAccountConfig cfg, XpSetupPlanRequest req, String externalId, String kmsMode,
                                     String keyArn, XpSetupPlanRequest.RegionSelection home, List<List<String>> homeChunks) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("XamOpsAccountId", xamopsAccountId());
        p.put("XamOpsPrincipalRoleName", props.getSetup().getPrincipalRoleName());
        p.put("PulseExternalId", externalId);
        p.put("BucketMode", req.bucket().mode());
        p.put("BucketName", cfg.getBucketName());
        p.put("KmsMode", kmsMode);
        p.put("KmsKeyArn", keyArn == null ? "" : keyArn);
        p.put("IncludeRegionalResources", home == null ? "false" : "true");
        p.putAll(targetParams(home, homeChunks));
        p.put("ReleaseBaseUrl", templates.releaseBaseUrl());
        p.put("DesiredStateUrl", templates.desiredStateUrl());
        if ("CREATE".equals(req.bucket().mode())) {
            p.putAll(retention.createModeParameters(req.retention()));
        }
        return p;
    }

    Map<String, String> regionalParams(XpSetupPlanRequest.RegionSelection sel, List<List<String>> chunks) {
        Map<String, String> p = new LinkedHashMap<>(targetParams(sel, chunks));
        p.put("ReleaseBaseUrl", templates.releaseBaseUrl());
        p.put("DesiredStateUrl", templates.desiredStateUrl());
        return p;
    }

    static Map<String, String> targetParams(XpSetupPlanRequest.RegionSelection sel, List<List<String>> chunks) {
        Map<String, String> p = new LinkedHashMap<>();
        if (sel == null) {
            p.put("TargetMode", "InstanceIds");
            return p;
        }
        switch (sel.targetMode()) {
            case "ALL_MANAGED" -> p.put("TargetMode", "AllManaged");
            case "TAG" -> {
                p.put("TargetMode", "Tag");
                p.put("ObserveTagKey", sel.tagKey());
                p.put("ObserveTagValue", sel.tagValue() == null || sel.tagValue().isEmpty() ? "true" : sel.tagValue());
                putChunks(p, chunks); // instances added by id next to the tag rule
            }
            default -> {
                p.put("TargetMode", "InstanceIds");
                putChunks(p, chunks);
            }
        }
        return p;
    }

    private static void putChunks(Map<String, String> p, List<List<String>> chunks) {
        for (int i = 0; chunks != null && i < chunks.size() && i < 10; i++) {
            p.put(i == 0 ? "InstanceIds" : "InstanceIds" + (i + 1), String.join(",", chunks.get(i)));
        }
    }

    private static boolean sameStorage(XpAccountConfig cfg, XpSetupPlanRequest req, String resolvedName) {
        return Objects.equals(cfg.getBucketName(), resolvedName) && Objects.equals(cfg.getBucketMode(), req.bucket().mode())
                && Objects.equals(cfg.getHomeRegion(), req.homeRegion()) && Objects.equals(cfg.getBucketRegion(), req.bucket().region())
                && Objects.equals(cfg.getKmsKeyArn(), "CUSTOMER_KEY".equals(req.kms().mode()) ? req.kms().keyArn() : null)
                && Objects.equals(kmsModeOf(cfg), req.kms().mode());
    }

    static String kmsParam(String apiMode) {
        return switch (apiMode) {
            case "CUSTOMER_KEY" -> "CustomerKey";
            case "AWS_MANAGED" -> "AwsManaged";
            default -> "CreateKey";
        };
    }

    private static Map<String, String> settingsOf(String json) {
        try {
            return new LinkedHashMap<>(JSON.readValue(json == null || json.isBlank() ? "{}" : json, new TypeReference<Map<String, String>>() {}));
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    static String withSetting(String json, String key, String value) {
        Map<String, String> m = settingsOf(json);
        m.put(key, value);
        return write(m);
    }

    /** API-style KMS mode recovered from the stored settings. */
    static String kmsModeOf(XpAccountConfig cfg) {
        return switch (settingsOf(cfg.getSettingsJson()).getOrDefault("kmsMode", "CreateKey")) {
            case "CustomerKey" -> "CUSTOMER_KEY";
            case "AwsManaged" -> "AWS_MANAGED";
            default -> "CREATE";
        };
    }

    /** Application tracing (the eBPF tracer on covered Linux servers): on unless an administrator turned it off. */
    public static boolean appTracingOf(XpAccountConfig cfg) {
        return !"off".equals(settingsOf(cfg.getSettingsJson()).get(APP_TRACING));
    }

    /**
     * Turns application tracing on or off for the account. Takes effect at each server's next install-document run
     * (at most 30 minutes): the installer asks desired-state with feature=ebpf and installs or removes the tracer.
     */
    @Transactional
    public XpAppTracing setAppTracing(CloudAccount account, boolean enabled, ClientUserDetails user, String ip) {
        XpAccountConfig cfg = configs.findByCloudAccountId(account.getId())
                .orElseThrow(() -> XamPulseException.conflict("Connect the account first."));
        cfg.setSettingsJson(withSetting(cfg.getSettingsJson(), APP_TRACING, enabled ? "on" : "off"));
        cfg.setUpdatedAt(Instant.now());
        configs.save(cfg);
        audit.record(user, account.getId(), "setup.app-tracing", "enabled=" + enabled, ip);
        return new XpAppTracing(enabled);
    }

    /**
     * Connected traces: the tracer adds a W3C traceparent header to the plain-HTTP requests the account's services send,
     * so one request is followed across them. Off unless an administrator turned it on: it changes outgoing traffic.
     */
    public static boolean traceHeadersOf(XpAccountConfig cfg) {
        return "on".equals(settingsOf(cfg.getSettingsJson()).get(TRACE_HEADERS));
    }

    /** Takes effect at each server's next install-document run (at most 30 minutes), which restarts only the tracer. */
    @Transactional
    public XpTraceHeaders setTraceHeaders(CloudAccount account, boolean enabled, ClientUserDetails user, String ip) {
        XpAccountConfig cfg = configs.findByCloudAccountId(account.getId())
                .orElseThrow(() -> XamPulseException.conflict("Connect the account first."));
        cfg.setSettingsJson(withSetting(cfg.getSettingsJson(), TRACE_HEADERS, enabled ? "on" : "off"));
        cfg.setUpdatedAt(Instant.now());
        configs.save(cfg);
        audit.record(user, account.getId(), "setup.trace-headers", "enabled=" + enabled, ip);
        return new XpTraceHeaders(enabled);
    }

    private static XpRetention retentionOf(XpAccountConfig c) {
        return new XpRetention(c.getHotDays(), c.getIaAfterDays(), c.getGlacierIrAfterDays(), c.getExpireAfterDays());
    }

    // ------------------------------------------------------------------ create vs update links

    /**
     * The parameters that change between deployments: targeting, plus lifecycle days when the stack owns the bucket.
     * Everything else (bucket, key, home region, external id, URLs) is fixed while the account is set up.
     */
    private Map<String, String> mutableParams(XpSetupPlanRequest.RegionSelection sel, XpRetention ret, boolean stackOwnsBucket) {
        Map<String, String> p = new LinkedHashMap<>(targetParams(sel, sel == null ? List.of() : chunk(sel.instanceIds())));
        if (stackOwnsBucket && ret != null) {
            p.putAll(retention.createModeParameters(ret));
        }
        return p;
    }

    /** What the deployed stack was planned with, read from the region row before it is overwritten. */
    static XpSetupPlanRequest.RegionSelection selectionOf(XpAccountRegion row) {
        List<String> ids = new ArrayList<>();
        if (row.getTargetInstanceIdsJson() != null && !row.getTargetInstanceIdsJson().isBlank()) {
            try {
                ids = JSON.readValue(row.getTargetInstanceIdsJson(), new TypeReference<List<String>>() {});
            } catch (Exception e) {
                ids = new ArrayList<>(InstanceCandidateService.targetIds(row));
            }
        }
        return new XpSetupPlanRequest.RegionSelection(row.getRegion(), row.getTargetMode() == null ? "INSTANCES" : row.getTargetMode(),
                ids, row.getObserveTagKey(), row.getObserveTagValue(), Boolean.TRUE);
    }

    /** Same grouping as the validator (de-duplicated, insertion order, 50 per chunk). */
    static List<List<String>> chunk(List<String> ids) {
        return ids == null ? List.of() : SetupPlanValidator.chunk(new ArrayList<>(new LinkedHashSet<>(ids)));
    }

    /** Parameters whose value differs; an instance-id chunk that is no longer needed is cleared with "". */
    static Map<String, String> changedParams(Map<String, String> before, Map<String, String> after) {
        Map<String, String> out = new LinkedHashMap<>();
        after.forEach((k, v) -> {
            if (!Objects.equals(before.get(k), v)) {
                out.put(k, v);
            }
        });
        before.keySet().stream().filter(k -> k.startsWith("InstanceIds") && !after.containsKey(k)).forEach(k -> out.put(k, ""));
        return out;
    }

    /**
     * Quick-create link when the stack does not exist; otherwise the console's Update stack link plus the parameters
     * the customer must change ({@code before} is what the stack was deployed with, {@code after} the new plan).
     */
    private XpStackLink stackLink(String region, String kind, String stackName, Optional<XpAccountRegion> live, String templateUrl,
                                  Map<String, String> createParams, Map<String, String> before, Map<String, String> after) {
        if (live.isPresent()) {
            String id = live.get().getStackId() != null && !live.get().getStackId().isBlank() ? live.get().getStackId() : stackName;
            return XpStackLink.update(region, kind, stackName, templates.updateStackUrl(region, id), changedParams(before, after), templateUrl);
        }
        return XpStackLink.create(region, kind, stackName, templates.quickCreateUrl(region, templateUrl, stackName, createParams));
    }

    private static List<XpLogSourceView> sourceViews(XpSetupPlanRequest.Sources s) {
        List<XpLogSourceView> out = new ArrayList<>();
        out.add(new XpLogSourceView(null, "SYSTEM", List.of(), null, s.system(), List.of()));
        out.add(new XpLogSourceView(null, "DOCKER", List.of(), null, s.docker(), List.of()));
        if (s.custom() != null) {
            for (XpSetupPlanRequest.CustomSource c : s.custom()) {
                out.add(new XpLogSourceView(null, "CUSTOM", List.of(c.path()), c.parser(), true, List.of()));
            }
        }
        return out;
    }

    private static List<String> resources(XpSetupPlanRequest req) {
        List<String> r = new ArrayList<>();
        r.add("IAM role XamOpsXamPulseArchiveRole (trusts the XamOps role, requires your ExternalId, cannot delete objects)");
        if ("CREATE".equals(req.bucket().mode())) {
            r.add("S3 bucket (private, versioned, SSE-KMS, lifecycle rules for xamops-xampulse/)");
            r.add("S3 bucket policy (TLS only, encrypted writes, archive prefix readable only by the archive role and account root)");
            if ("CREATE".equals(req.kms().mode())) {
                r.add("KMS key and alias (rotation on)");
            }
        } else {
            r.add("Nothing on your existing bucket. Apply the snippets below yourself.");
        }
        r.add("Systems Manager document XamOps-XamPulse-Install-Linux and an association that runs it every 30 minutes on the instances you chose");
        return r;
    }

    private String xamopsAccountId() {
        String configured = props.getSetup().getXamopsAccountId();
        if (configured != null && configured.matches("^\\d{12}$")) {
            return configured;
        }
        String cached = hostAccountId;
        if (cached == null) {
            try {
                cached = sts.getCallerIdentity().account();
            } catch (RuntimeException e) {
                throw XamPulseException.conflict("The XamOps AWS account id is not configured (xampulse.setup.xamops-account-id).");
            }
            hostAccountId = cached;
        }
        return cached;
    }

    private static String write(Object o) {
        try {
            return JSON.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Heartbeat younger than this counts as reporting. */
    public static final Duration REPORTING_WINDOW = InstanceCandidateService.STALE_AFTER;
}
