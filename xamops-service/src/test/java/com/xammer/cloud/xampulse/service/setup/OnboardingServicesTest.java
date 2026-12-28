package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sts.StsClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Plan generation, region plans, collection control, the stack watcher and the checklist, with in-memory repositories. */
class OnboardingServicesTest {

    private static final String AWS = "123456789012";
    private final XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
    private final XpAccountRegionRepository regions = mock(XpAccountRegionRepository.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final XpAgentCredentialRepository credentials = mock(XpAgentCredentialRepository.class);
    private final LogSourceService sources = mock(LogSourceService.class);
    private final InstanceCandidateService candidates = mock(InstanceCandidateService.class);
    private final AuditService audit = mock(AuditService.class);
    private final StsClient sts = mock(StsClient.class);
    private final Map<String, XpAccountRegion> regionRows = new HashMap<>();
    private XpAccountConfig stored;
    private XamPulseSetupService service;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        XamPulseProperties props = new XamPulseProperties();
        props.getSetup().setTemplateBaseUrl("https://templates.example.com/xampulse");
        props.getSetup().setApiBaseUrl("https://live.example.com");
        props.getSetup().setReleaseBaseUrl("https://releases.example.com/xampulse");
        props.getSetup().setXamopsAccountId("111122223333");
        XamPulseTemplateService templates = new XamPulseTemplateService(props);
        SetupPlanValidator validator = new SetupPlanValidator();
        RetentionPolicyService retention = new RetentionPolicyService(validator);
        service = new XamPulseSetupService(configs, regions, agents, credentials, validator, retention, new BucketSnippetService(retention),
                templates, new ExternalIdService(), new TrustPanelService(props), new CustomerCostEstimator(), candidates, sources, props, sts,
                audit);
        account = new CloudAccount();
        account.setId(7L);
        account.setAwsAccountId(AWS);
        when(configs.findByCloudAccountId(7L)).thenAnswer(i -> Optional.ofNullable(stored));
        when(configs.findByCloudAccountIdForUpdate(7L)).thenAnswer(i -> Optional.ofNullable(stored));
        when(configs.save(any())).thenAnswer(i -> {
            stored = i.getArgument(0);
            return stored;
        });
        when(regions.findByCloudAccountIdAndRegion(any(), any())).thenAnswer(i -> Optional.ofNullable(regionRows.get((String) i.getArgument(1))));
        when(regions.findByCloudAccountId(7L)).thenAnswer(i -> new ArrayList<>(regionRows.values()));
        when(regions.save(any())).thenAnswer(i -> {
            XpAccountRegion r = i.getArgument(0);
            regionRows.put(r.getRegion(), r);
            return r;
        });
        when(sources.list(7L)).thenReturn(List.of());
    }

    private static List<String> ids(int n) {
        return IntStream.range(0, n).mapToObj(i -> String.format("i-%017x", i + 1)).toList();
    }

    private XpSetupPlanRequest planCreate(XpSetupPlanRequest.RegionSelection... sel) {
        return new XpSetupPlanRequest(new XpSetupPlanRequest.Bucket("CREATE", null, "ap-south-1"), new XpSetupPlanRequest.Kms("CREATE", null),
                "ap-south-1", List.of(sel), new XpRetention(14, 30, 90, 365), null);
    }

    private static XpSetupPlanRequest.RegionSelection inst(String region, int n) {
        return new XpSetupPlanRequest.RegionSelection(region, "INSTANCES", ids(n), null, null, null);
    }

    private static XpInstanceCandidate candidate(String instanceId, String region, String state, Boolean ssmManaged,
                                                 Map<String, String> tags) {
        return new XpInstanceCandidate(instanceId, instanceId, region, "LINUX", state, tags, ssmManaged, false,
                "T1", new XpAgentInfo(null, null, "NONE"));
    }

    private static XpAddInstancesResponse.RegionAction action(XpAddInstancesResponse response, String region) {
        return response.actions().stream().filter(a -> region.equals(a.region())).findFirst().orElseThrow();
    }

    private static Map<String, String> params(String url) {
        Map<String, String> out = new HashMap<>();
        String q = url.substring(url.indexOf('?', url.indexOf('#')) + 1);
        for (String kv : q.split("&")) {
            int eq = kv.indexOf('=');
            out.put(kv.substring(0, eq), java.net.URLDecoder.decode(kv.substring(eq + 1), java.nio.charset.StandardCharsets.UTF_8));
        }
        return out;
    }

    // ------------------------------------------------------------------ plan

    @Test
    void aPlanPersistsPlannedStateAndBuildsOneLinkPerStack() {
        XpSetupPlanResponse res = service.plan(account, planCreate(inst("ap-south-1", 2), inst("eu-west-1", 60),
                new XpSetupPlanRequest.RegionSelection("us-east-1", "TAG", null, "xamops:observe", "true", null)), null, "1.1.1.1");

        assertEquals("PLANNED", stored.getState());
        assertEquals("xamops-xampulse-123456789012-ap-south-1", stored.getBucketName());
        assertEquals("CREATE", stored.getBucketMode());
        assertEquals("XamOpsXamPulse-123456789012", stored.getStackName());
        assertEquals(14, stored.getHotDays());
        assertNotNull(stored.getArchiveExternalIdEnc());
        assertEquals(3, res.stacks().size());

        XpStackLink global = res.stacks().get(0);
        assertEquals("GLOBAL", global.kind());
        assertEquals("ap-south-1", global.region());
        Map<String, String> g = params(global.quickCreateUrl());
        assertEquals("https://templates.example.com/xampulse/xamops-xampulse.yml", g.get("templateURL"));
        assertEquals("XamOpsXamPulse-123456789012", g.get("stackName"));
        assertEquals("111122223333", g.get("param_XamOpsAccountId"));
        assertEquals("CREATE", g.get("param_BucketMode"));
        assertEquals("CreateKey", g.get("param_KmsMode"));
        assertEquals("true", g.get("param_IncludeRegionalResources"));
        assertEquals("InstanceIds", g.get("param_TargetMode"));
        assertEquals(String.join(",", ids(2)), g.get("param_InstanceIds"));
        assertEquals("30", g.get("param_IaAfterDays"));
        assertEquals("90", g.get("param_GlacierIrAfterDays"));
        assertEquals("365", g.get("param_ExpireAfterDays"));
        assertEquals(stored.getArchiveExternalIdEnc(), g.get("param_PulseExternalId"));
        assertEquals("https://live.example.com/api/v1/agent/xampulse/desired-state", g.get("param_DesiredStateUrl"));

        XpStackLink eu = res.stacks().get(1);
        assertEquals("REGIONAL", eu.kind());
        assertEquals("XamOpsXamPulseRegion-123456789012-eu-west-1", eu.stackName());
        Map<String, String> e = params(eu.quickCreateUrl());
        assertEquals("https://templates.example.com/xampulse/xamops-xampulse-region.yml", e.get("templateURL"));
        assertEquals(50, e.get("param_InstanceIds").split(",").length, "first chunk holds 50 ids");
        assertEquals(10, e.get("param_InstanceIds2").split(",").length);
        assertNull(e.get("param_PulseExternalId"), "regional stacks carry no secret");
        assertNull(e.get("param_BucketName"));

        Map<String, String> u = params(res.stacks().get(2).quickCreateUrl());
        assertEquals("Tag", u.get("param_TargetMode"));
        assertEquals("xamops:observe", u.get("param_ObserveTagKey"));

        assertEquals("GLOBAL", regionRows.get("ap-south-1").getKind());
        assertEquals("REGIONAL", regionRows.get("eu-west-1").getKind());
        assertEquals("TAG", regionRows.get("us-east-1").getTargetMode());
        assertEquals("NONE", regionRows.get("eu-west-1").getState());
        assertEquals(res.preview().templateSha256(), regionRows.get("ap-south-1").getTemplateSha256());
    }

    @Test
    void theExternalIdAppearsOnlyInsideTheQuickCreateLink() {
        XpSetupPlanResponse res = service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        String secret = stored.getArchiveExternalIdEnc();
        assertTrue(res.stacks().get(0).quickCreateUrl().contains(secret));
        assertFalse(res.preview().toString().contains(secret));
        assertFalse(res.warnings().toString().contains(secret));
    }

    @Test
    void theExternalIdIsKeptAcrossReplans() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        String first = stored.getArchiveExternalIdEnc();
        service.plan(account, planCreate(inst("ap-south-1", 3)), null, "ip");
        assertEquals(first, stored.getArchiveExternalIdEnc());
    }

    @Test
    void connectedTracesAreOffByDefaultAndKeptAcrossAReplan() {
        assertThrows(XamPulseException.class, () -> service.setTraceHeaders(account, true, null, "ip"), "needs a connected account");
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        assertFalse(XamPulseSetupService.traceHeadersOf(stored));
        assertEquals(Boolean.FALSE, service.overview(account).traceHeaders());
        service.setTraceHeaders(account, true, null, "ip");
        service.plan(account, planCreate(inst("ap-south-1", 3)), null, "ip");
        assertTrue(XamPulseSetupService.traceHeadersOf(stored), "a replan keeps it");
        assertTrue(XamPulseSetupService.appTracingOf(stored), "and does not touch application tracing");
        assertEquals(Boolean.TRUE, service.overview(account).traceHeaders());
    }

    @Test
    void applicationTracingIsOnByDefaultAndAReplanKeepsAnAdministratorsChoice() {
        assertThrows(XamPulseException.class, () -> service.setAppTracing(account, false, null, "ip"), "needs a connected account");
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        assertTrue(XamPulseSetupService.appTracingOf(stored));
        assertEquals(Boolean.TRUE, service.overview(account).appTracing());
        service.setAppTracing(account, false, null, "ip");
        service.plan(account, planCreate(inst("ap-south-1", 3)), null, "ip");
        assertFalse(XamPulseSetupService.appTracingOf(stored), "a replan does not turn it back on");
        assertEquals("CREATE", XamPulseSetupService.kmsModeOf(stored), "and the KMS mode is still read");
        assertEquals(Boolean.FALSE, service.overview(account).appTracing());
        service.setAppTracing(account, true, null, "ip");
        assertTrue(XamPulseSetupService.appTracingOf(stored));
    }

    @Test
    void withoutAHomeRegionSelectionTheGlobalStackSkipsRegionalResources() {
        XpSetupPlanResponse res = service.plan(account, planCreate(inst("eu-west-1", 1)), null, "ip");
        Map<String, String> g = params(res.stacks().get(0).quickCreateUrl());
        assertEquals("false", g.get("param_IncludeRegionalResources"));
        assertNull(g.get("param_InstanceIds"));
    }

    @Test
    void existingBucketPlansCarryCustomerSnippetsAndNoRetentionParameters() {
        XpSetupPlanRequest req = new XpSetupPlanRequest(new XpSetupPlanRequest.Bucket("EXISTING", "company-logs", "ap-south-1"),
                new XpSetupPlanRequest.Kms("CUSTOMER_KEY", "arn:aws:kms:ap-south-1:123456789012:key/abc-123"), "ap-south-1",
                List.of(inst("ap-south-1", 1)), new XpRetention(14, 30, 90, 365), null);
        XpSetupPlanResponse res = service.plan(account, req, null, "ip");
        assertNotNull(res.preview().customerSnippets());
        assertNotNull(res.preview().customerSnippets().kmsGrant());
        assertTrue(res.preview().customerSnippets().bucketPolicy().contains("company-logs"));
        Map<String, String> g = params(res.stacks().get(0).quickCreateUrl());
        assertEquals("EXISTING", g.get("param_BucketMode"));
        assertEquals("CustomerKey", g.get("param_KmsMode"));
        assertEquals("arn:aws:kms:ap-south-1:123456789012:key/abc-123", g.get("param_KmsKeyArn"));
        assertNull(g.get("param_IaAfterDays"), "an existing bucket's lifecycle is the customer's");
        assertTrue(res.preview().resources().stream().anyMatch(r -> r.contains("Nothing on your existing bucket")));
    }

    @Test
    void thePreviewShowsGrantsHashAndCostBeforeDeploy() {
        XpSetupPlanResponse res = service.plan(account, planCreate(inst("ap-south-1", 10)), null, "ip");
        assertEquals(64, res.preview().templateSha256().length());
        assertEquals("https://templates.example.com/xampulse/xamops-xampulse.yml", res.preview().templateUrl());
        assertTrue(res.preview().iamActions().stream().anyMatch(a -> a.contains("No s3:DeleteObject")));
        assertFalse(res.preview().connectionRoleGrants().isEmpty());
        assertTrue(res.preview().customerCostEstimate().s3Usd() > 0);
        assertEquals(1.0, res.preview().customerCostEstimate().kmsUsd());
        assertFalse(res.preview().customerCostEstimate().notes().isEmpty());
        assertNull(res.preview().customerSnippets());
    }

    @Test
    void invalidPlansPersistNothing() {
        assertThrows(XamPulseException.class, () -> service.plan(account,
                new XpSetupPlanRequest(new XpSetupPlanRequest.Bucket("CREATE", null, "ap-south-1"), new XpSetupPlanRequest.Kms("CREATE", null), "ap-south-1",
                        List.of(inst("ap-south-1", 1)), new XpRetention(1, 1, 1, 1), null), null, "ip"));
        verify(configs, never()).save(any());
        verify(regions, never()).save(any());
    }

    @Test
    void templateHostingMustBeConfiguredBeforeAnythingIsStored() {
        XamPulseProperties p = new XamPulseProperties();
        p.getSetup().setXamopsAccountId("111122223333");
        SetupPlanValidator v = new SetupPlanValidator();
        RetentionPolicyService r = new RetentionPolicyService(v);
        XamPulseSetupService s = new XamPulseSetupService(configs, regions, agents, credentials, v, r, new BucketSnippetService(r),
                new XamPulseTemplateService(p), new ExternalIdService(), new TrustPanelService(p), new CustomerCostEstimator(), candidates, sources, p, sts,
                mock(AuditService.class));
        assertThrows(XamPulseException.class, () -> s.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip"));
        verify(configs, never()).save(any());
    }

    @Test
    void theBucketCannotChangeWhileSetUpButRegionsAndRetentionCan() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stored.setState("CONNECTED");
        XpSetupPlanRequest other = new XpSetupPlanRequest(new XpSetupPlanRequest.Bucket("EXISTING", "other-bucket", "ap-south-1"),
                new XpSetupPlanRequest.Kms("AWS_MANAGED", null), "ap-south-1", List.of(inst("ap-south-1", 1)), new XpRetention(14, 30, 90, 365), null);
        XamPulseException e = assertThrows(XamPulseException.class, () -> service.plan(account, other, null, "ip"));
        assertEquals("XP_STATE_CONFLICT", e.getCode());

        service.plan(account, new XpSetupPlanRequest(planCreate().bucket(), planCreate().kms(), "ap-south-1",
                List.of(inst("ap-south-1", 2), inst("eu-west-1", 1)), new XpRetention(21, 45, 120, 400), null), null, "ip");
        assertEquals("CONNECTED", stored.getState(), "re-planning a live account keeps its state");
        assertEquals(21, stored.getHotDays());
        assertTrue(regionRows.containsKey("eu-west-1"));
    }

    @Test
    void replanningAfterDisconnectAllowsAgentsToEnrolAgain() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stored.setState("DISCONNECTED");
        XpAgent revoked = new XpAgent();
        revoked.setState("REVOKED");
        revoked.setPendingCommand("UNINSTALL");
        XpAgent paused = new XpAgent();
        paused.setState("PAUSED");
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(revoked, paused));
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        assertEquals("PLANNED", stored.getState());
        assertEquals("PENDING", revoked.getState());
        assertNull(revoked.getPendingCommand());
        assertEquals("PAUSED", paused.getState(), "an admin's pause survives a reconnect");
    }

    // ------------------------------------------------------------------ region plans

    @Test
    void addingARegionAfterSetupGivesAStackLinkAndRemembersTheTargets() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        XpStackLink link = service.regionPlan(account, "us-west-2", new XpRegionPlanRequest("INSTANCES", ids(3), null, null, null), null, "ip");
        assertEquals("REGIONAL", link.kind());
        assertEquals("XamOpsXamPulseRegion-123456789012-us-west-2", link.stackName());
        assertEquals(3, params(link.quickCreateUrl()).get("param_InstanceIds").split(",").length);
        assertEquals("INSTANCES", regionRows.get("us-west-2").getTargetMode());
    }

    @Test
    void changingTheHomeRegionTargetsRegeneratesTheGlobalStackLink() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        XpStackLink link = service.regionPlan(account, "ap-south-1", new XpRegionPlanRequest("ALL_MANAGED", null, null, null, true,
                XpTargetState.revision(regionRows.get("ap-south-1"))), null, "ip");
        assertEquals("GLOBAL", link.kind());
        Map<String, String> p = params(link.quickCreateUrl());
        assertEquals("AllManaged", p.get("param_TargetMode"));
        assertEquals("CREATE", p.get("param_BucketMode"));
        assertEquals(stored.getArchiveExternalIdEnc(), p.get("param_PulseExternalId"));
    }

    /** Simulates the stack watcher having seen the stack complete. */
    private void stackIsLive(String region, String stackId) {
        regionRows.get(region).setState("OK");
        regionRows.get(region).setStackId(stackId);
        stored.setState("VERIFYING");
    }

    @Test
    void replanningALiveAccountGivesAnUpdateLinkListingOnlyTheChangedParameters() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stackIsLive("ap-south-1", "arn:aws:cloudformation:ap-south-1:123456789012:stack/XamOpsXamPulse-123456789012/abc");

        XpSetupPlanRequest.RegionSelection other = new XpSetupPlanRequest.RegionSelection("ap-south-1", "INSTANCES",
                List.of("i-0aaaaaaaaaaaaaaaa"), null, null, null);
        XpStackLink link = service.plan(account, planCreate(other), null, "ip").stacks().get(0);

        assertEquals("UPDATE", link.action());
        assertNull(link.quickCreateUrl(), "quick-create would fail for an existing stack");
        assertTrue(link.updateUrl().contains("#/stacks/update/template?stackId=arn%3Aaws%3Acloudformation"), link.updateUrl());
        assertEquals(Map.of("InstanceIds", "i-0aaaaaaaaaaaaaaaa"), link.parameters());
        assertEquals("[\"i-0aaaaaaaaaaaaaaaa\"]", regionRows.get("ap-south-1").getTargetInstanceIdsJson());
    }

    @Test
    void anUnchangedReplanListsNoParametersAndARetentionChangeListsTheLifecycleDays() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stackIsLive("ap-south-1", "sid");
        assertEquals(Map.of(), service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip").stacks().get(0).parameters());

        XpSetupPlanRequest longer = new XpSetupPlanRequest(new XpSetupPlanRequest.Bucket("CREATE", null, "ap-south-1"),
                new XpSetupPlanRequest.Kms("CREATE", null), "ap-south-1", List.of(inst("ap-south-1", 1)), new XpRetention(14, 30, 90, 730), null);
        assertEquals(Map.of("ExpireAfterDays", "730"), service.plan(account, longer, null, "ip").stacks().get(0).parameters());
    }

    @Test
    void shrinkingTheInstanceListClearsTheUnusedChunkAndSwitchingToTagsSetsTheTagParameters() {
        service.plan(account, planCreate(inst("ap-south-1", 60)), null, "ip");
        stackIsLive("ap-south-1", "sid");
        Map<String, String> p = service.plan(account, planCreate(inst("ap-south-1", 3)), null, "ip").stacks().get(0).parameters();
        assertEquals("", p.get("InstanceIds2"), "the second chunk must be cleared");
        assertEquals(3, p.get("InstanceIds").split(",").length);

        regionRows.get("ap-south-1").setState("OK"); // the shrink was approved before drafting another replacement
        XpStackLink tag = service.regionPlan(account, "ap-south-1", new XpRegionPlanRequest("TAG", null, "team", "obs", null,
                XpTargetState.revision(regionRows.get("ap-south-1"))), null, "ip");
        assertEquals("UPDATE", tag.action());
        assertEquals("Tag", tag.parameters().get("TargetMode"));
        assertEquals("team", tag.parameters().get("ObserveTagKey"));
        assertEquals("obs", tag.parameters().get("ObserveTagValue"));
        assertEquals("", tag.parameters().get("InstanceIds"));
    }

    @Test
    void aRegionWhoseStackIsNotLiveStillGetsAQuickCreateLink() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stackIsLive("ap-south-1", "sid");
        XpStackLink link = service.regionPlan(account, "us-west-2", new XpRegionPlanRequest("INSTANCES", ids(2), null, null, null), null, "ip");
        assertEquals("CREATE", link.action());
        assertNotNull(link.quickCreateUrl());
        assertNull(link.parameters());
    }

    @Test
    void regionPlansNeedASetUpAccountAndValidTargets() {
        assertThrows(XamPulseException.class, () -> service.regionPlan(account, "us-west-2", new XpRegionPlanRequest("INSTANCES", ids(1), null, null, null), null, "ip"));
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        assertThrows(XamPulseException.class, () -> service.regionPlan(account, "not a region", new XpRegionPlanRequest("INSTANCES", ids(1), null, null, null), null, "ip"));
        assertThrows(XamPulseException.class, () -> service.regionPlan(account, "us-west-2", new XpRegionPlanRequest("ALL_MANAGED", null, null, null, false), null, "ip"));
        assertThrows(XamPulseException.class, () -> service.regionPlan(account, "us-west-2", new XpRegionPlanRequest("INSTANCES", List.of("bad"), null, null, null), null, "ip"));
        stored.setState("DISCONNECTED");
        assertThrows(XamPulseException.class, () -> service.regionPlan(account, "us-west-2", new XpRegionPlanRequest("INSTANCES", ids(1), null, null, null), null, "ip"));
    }

    // ------------------------------------------------------------------ additive instance targets

    @Test
    void additiveExplicitTargetsUnionSixPlusOneAndRepeatWithFullParameters() {
        service.plan(account, planCreate(inst("ap-south-1", 6)), null, "ip");
        stackIsLive("ap-south-1", "stack-id");
        stored.setState("CONNECTED");
        when(candidates.candidates(account)).thenReturn(ids(8).stream()
                .map(id -> candidate(id, "ap-south-1", "running", true, Map.of()))
                .toList());
        clearInvocations(regions, agents, credentials, audit);

        String added = ids(7).get(6);
        XpAddInstancesResponse first = service.addInstances(account,
                new XpAddInstancesRequest(List.of(added, added)), null, "ip");

        assertEquals(6, first.retainedInScope());
        assertEquals(1, first.selectedNew());
        assertEquals(0, first.alreadyInScope());
        assertEquals(7, first.inScopeAfterSave());
        assertEquals("[\"" + String.join("\",\"", ids(7)) + "\"]",
                regionRows.get("ap-south-1").getTargetInstanceIdsJson());
        XpAddInstancesResponse.RegionAction firstAction = action(first, "ap-south-1");
        assertEquals(XpAddInstancesResponse.ActionKind.APPROVE_STACK, firstAction.kind());
        assertEquals(List.of(added), firstAction.instanceIds(), "the request is de-duplicated without changing order");
        assertEquals("UPDATE", firstAction.stackLink().action());
        assertEquals("InstanceIds", firstAction.stackLink().parameters().get("TargetMode"));
        assertEquals(String.join(",", ids(7)), firstAction.stackLink().parameters().get("InstanceIds"));

        String concurrentlyAdded = ids(8).get(7);
        XpAddInstancesResponse serialized = service.addInstances(account,
                new XpAddInstancesRequest(List.of(concurrentlyAdded)), null, "ip");
        assertEquals(7, serialized.retainedInScope());
        assertEquals(1, serialized.selectedNew());
        assertEquals(8, serialized.inScopeAfterSave());
        assertEquals("[\"" + String.join("\",\"", ids(8)) + "\"]",
                regionRows.get("ap-south-1").getTargetInstanceIdsJson(),
                "the next account-lock holder starts from the preceding union");

        XpAddInstancesResponse repeated = service.addInstances(account,
                new XpAddInstancesRequest(List.of(added)), null, "ip");
        assertEquals(8, repeated.retainedInScope());
        assertEquals(0, repeated.selectedNew());
        assertEquals(1, repeated.alreadyInScope());
        assertEquals(8, repeated.inScopeAfterSave());
        assertEquals(Map.of("TargetMode", "InstanceIds", "InstanceIds", String.join(",", ids(8))),
                action(repeated, "ap-south-1").stackLink().parameters(),
                "a retry before AWS approval still carries the complete desired target set");

        verify(regions, times(2)).save(regionRows.get("ap-south-1"));
        verify(agents, never()).save(any());
        verifyNoInteractions(credentials);
        verify(audit, times(3)).record(isNull(), eq(7L), eq("setup.instances-add"),
                argThat(detail -> detail.equals("count=1 regions=[ap-south-1]")
                        && !detail.contains(added) && !detail.contains(concurrentlyAdded)), eq("ip"));
    }

    @Test
    void additiveTagTargetsReturnExactManualActionWithoutChangingRuleTargetsOrTags() {
        XpSetupPlanRequest.RegionSelection tag = new XpSetupPlanRequest.RegionSelection(
                "ap-south-1", "TAG", null, "xamops:observe", "yes", null);
        service.plan(account, planCreate(tag), null, "ip");
        stackIsLive("ap-south-1", "stack-id");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        row.setTargetInstanceIdsJson("[\"i-0aaaaaaaaaaaaaaaa\"]");
        Map<String, String> newTags = Map.of("Name", "seventh", "owner", "payments");
        List<XpInstanceCandidate> seen = new ArrayList<>();
        for (String id : ids(6)) {
            seen.add(candidate(id, "ap-south-1", "running", true,
                    Map.of("Name", id, "xamops:observe", "yes")));
        }
        seen.add(candidate(ids(7).get(6), "ap-south-1", "running", true, newTags));
        when(candidates.candidates(account)).thenReturn(seen);
        clearInvocations(regions, agents, credentials, audit);

        XpAddInstancesResponse response = service.addInstances(account,
                new XpAddInstancesRequest(List.of(ids(7).get(6))), null, "ip");

        assertEquals(6, response.retainedInScope());
        assertEquals(1, response.selectedNew());
        assertEquals(7, response.inScopeAfterSave());
        XpAddInstancesResponse.RegionAction manual = action(response, "ap-south-1");
        assertEquals(XpAddInstancesResponse.ActionKind.APPLY_TAG, manual.kind());
        assertEquals("xamops:observe", manual.tagKey());
        assertEquals("yes", manual.tagValue());
        assertNull(manual.stackLink());
        assertEquals("TAG", row.getTargetMode());
        assertEquals("[\"i-0aaaaaaaaaaaaaaaa\"]", row.getTargetInstanceIdsJson());
        assertEquals("xamops:observe", row.getObserveTagKey());
        assertEquals("yes", row.getObserveTagValue());
        assertEquals(Map.of("Name", "seventh", "owner", "payments"), newTags,
                "the API never edits the instance's existing tags");

        row.setState("NONE");
        XpAddInstancesResponse retry = service.addInstances(account,
                new XpAddInstancesRequest(List.of(ids(7).get(6))), null, "ip");
        XpAddInstancesResponse.RegionAction both = action(retry, "ap-south-1");
        assertEquals(XpAddInstancesResponse.ActionKind.APPLY_TAG_AND_APPROVE_STACK, both.kind());
        assertEquals("CREATE", both.stackLink().action());
        Map<String, String> create = params(both.stackLink().quickCreateUrl());
        assertEquals("Tag", create.get("param_TargetMode"));
        assertEquals("xamops:observe", create.get("param_ObserveTagKey"));
        assertEquals("yes", create.get("param_ObserveTagValue"));

        row.setState("DEPLOYING");
        XamPulseException deploying = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                new XpAddInstancesRequest(List.of(ids(7).get(6))), null, "ip"));
        assertTrue(deploying.getMessage().contains("still deploying"));
        row.setState("FAILED");
        XamPulseException failed = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                new XpAddInstancesRequest(List.of(ids(7).get(6))), null, "ip"));
        assertTrue(failed.getMessage().contains("existing AWS stack"));

        verify(regions, never()).save(any());
        verify(agents, never()).save(any());
        verifyNoInteractions(credentials);
    }

    @Test
    void aTagRuleWithoutAKeyIsAClearConflictNotAnEmptyTagOrAServerError() {
        XpSetupPlanRequest.RegionSelection tag = new XpSetupPlanRequest.RegionSelection(
                "ap-south-1", "TAG", null, "xamops:observe", "yes", null);
        service.plan(account, planCreate(tag), null, "ip");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        row.setObserveTagKey(null);
        when(candidates.candidates(account)).thenReturn(List.of(
                candidate(ids(1).get(0), "ap-south-1", "running", true, Map.of())));
        clearInvocations(regions, agents, credentials, audit);

        for (String state : List.of("OK", "NONE")) {
            row.setState(state);
            XamPulseException conflict = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                    new XpAddInstancesRequest(List.of(ids(1).get(0))), null, "ip"));
            assertEquals("XP_STATE_CONFLICT", conflict.getCode(), state);
            assertTrue(conflict.getMessage().contains("has no tag key"), state);
        }
        verify(regions, never()).save(any());
        verify(audit, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void untaggedInstancesAreAddedByIdNextToTheTagRuleWithoutTouchingTheRuleOrConnectedInstances() {
        XpSetupPlanRequest.RegionSelection tag = new XpSetupPlanRequest.RegionSelection(
                "ap-south-1", "TAG", null, "xamops:observe", "true", null);
        service.plan(account, planCreate(tag), null, "ip");
        stackIsLive("ap-south-1", "stack-id");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        List<XpInstanceCandidate> seen = new ArrayList<>();
        for (String id : ids(6)) {
            seen.add(candidate(id, "ap-south-1", "running", true, Map.of("xamops:observe", "true")));
        }
        String redis = ids(7).get(6);
        String cache = ids(8).get(7);
        String tagged = ids(9).get(8);
        for (String id : List.of(redis, cache, tagged)) {
            seen.add(candidate(id, "ap-south-1", "running", true, Map.of("Name", id)));
        }
        when(candidates.candidates(account)).thenReturn(seen);
        clearInvocations(regions, agents, credentials, audit);

        XpAddInstancesResponse first = service.addInstances(account,
                new XpAddInstancesRequest(List.of(redis), List.of(redis)), null, "ip");

        assertEquals(6, first.retainedInScope(), "the six tagged instances stay in scope");
        assertEquals(1, first.selectedNew());
        assertEquals(7, first.inScopeAfterSave());
        XpAddInstancesResponse.RegionAction byId = action(first, "ap-south-1");
        assertEquals(XpAddInstancesResponse.ActionKind.APPROVE_STACK, byId.kind());
        assertEquals(List.of(redis), byId.instanceIds());
        assertNull(byId.tagKey(), "nothing to tag");
        assertEquals("UPDATE", byId.stackLink().action());
        assertEquals(Map.of("TargetMode", "Tag", "ObserveTagKey", "xamops:observe", "ObserveTagValue", "true", "InstanceIds", redis),
                byId.stackLink().parameters(), "the tag rule is restated unchanged; only the id list is new");
        assertEquals("https://templates.example.com/xampulse/xamops-xampulse.yml", byId.stackLink().templateUrl(),
                "an older stack template ignores ids next to a tag, so the link names the current one");
        assertEquals("TAG", row.getTargetMode());
        assertEquals("xamops:observe", row.getObserveTagKey());
        assertEquals("true", row.getObserveTagValue());
        assertEquals(List.of(redis), XpTargetState.targetIds(row));
        for (XpInstanceCandidate c : seen) {
            boolean expected = !List.of(cache, tagged).contains(c.instanceId());
            assertEquals(expected, InstanceCandidateService.inScope(row,
                    new InstanceCandidateService.Seen(c.instanceId(), c.name(), c.region(), c.state(), c.tags(), c.platform()), true),
                    c.instanceId() + ": tagged or added by id");
        }

        XpAddInstancesResponse mixed = service.addInstances(account,
                new XpAddInstancesRequest(List.of(tagged, cache), List.of(cache)), null, "ip");
        XpAddInstancesResponse.RegionAction tagAction = mixed.actions().stream()
                .filter(a -> a.kind() == XpAddInstancesResponse.ActionKind.APPLY_TAG).findFirst().orElseThrow();
        assertEquals(List.of(tagged), tagAction.instanceIds(), "only the instance chosen for the tag is asked to be tagged");
        assertEquals("xamops:observe", tagAction.tagKey());
        assertNull(tagAction.stackLink());
        XpAddInstancesResponse.RegionAction idAction = mixed.actions().stream()
                .filter(a -> a.kind() == XpAddInstancesResponse.ActionKind.APPROVE_STACK).findFirst().orElseThrow();
        assertEquals(List.of(cache), idAction.instanceIds());
        assertEquals(redis + "," + cache, idAction.stackLink().parameters().get("InstanceIds"), "new ids go last");
        assertEquals(List.of(redis, cache), XpTargetState.targetIds(row));

        XpAddInstancesResponse repeated = service.addInstances(account,
                new XpAddInstancesRequest(List.of(redis), List.of(redis)), null, "ip");
        assertEquals(1, repeated.alreadyInScope());
        assertEquals(redis + "," + cache, action(repeated, "ap-south-1").stackLink().parameters().get("InstanceIds"),
                "a retry before AWS approval still gets the complete link");

        XamPulseException stray = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                new XpAddInstancesRequest(List.of(tagged), List.of(cache)), null, "ip"));
        assertEquals("XP_INVALID_REQUEST", stray.getCode());

        verify(regions, times(2)).save(row);
        verify(agents, never()).save(any());
        verifyNoInteractions(credentials);
    }

    @Test
    void aTagRuleWithIdsIsAppliedOnlyWhenAwsRunsBothTheTagAndTheIds() {
        XpAccountRegion row = new XpAccountRegion();
        row.setTargetMode("TAG");
        row.setObserveTagKey("xamops:observe");
        row.setObserveTagValue("true");
        row.setTargetInstanceIdsJson("[\"" + ids(1).get(0) + "\"]");
        Map<String, String> tagOnly = Map.of("TargetMode", "Tag", "ObserveTagKey", "xamops:observe", "ObserveTagValue", "true");
        assertFalse(XpTargetState.deployedTargetMatches(row, tagOnly), "the ids are not in AWS yet");
        Map<String, String> both = new HashMap<>(tagOnly);
        both.put("InstanceIds", ids(1).get(0));
        assertTrue(XpTargetState.deployedTargetMatches(row, both));
        assertTrue(XpTargetState.sameTarget(row, "TAG", ids(1), "xamops:observe", "true"));
        assertFalse(XpTargetState.sameTarget(row, "TAG", List.of(), "xamops:observe", "true"), "dropping the ids changes the target");
    }

    @Test
    void manageKeepsOrClearsTheIdsNextToATagRule() {
        XpSetupPlanRequest.RegionSelection tag = new XpSetupPlanRequest.RegionSelection(
                "ap-south-1", "TAG", ids(2), "xamops:observe", "true", null);
        service.plan(account, planCreate(tag), null, "ip");
        XpAccountRegion row = regionRows.get("ap-south-1");
        assertEquals(ids(2), XpTargetState.targetIds(row), "a plan may start with ids next to the tag");
        stackIsLive("ap-south-1", "stack-id");
        stored.setState("CONNECTED");

        XpStackLink link = service.regionPlan(account, "ap-south-1", new XpRegionPlanRequest(
                "TAG", null, "xamops:observe", "true", null, XpTargetState.revision(row)), null, "ip");

        assertEquals("", link.parameters().get("InstanceIds"), "removing the ids clears them in AWS");
        assertEquals(List.of(), XpTargetState.targetIds(row));
        assertEquals("TAG", row.getTargetMode());
    }

    @Test
    void oneAddRequestBuildsIndependentExplicitTagAndNewRegionActions() {
        XpSetupPlanRequest.RegionSelection tag = new XpSetupPlanRequest.RegionSelection(
                "eu-west-1", "TAG", null, "team", "observe", null);
        service.plan(account, planCreate(inst("ap-south-1", 1), tag), null, "ip");
        regionRows.get("ap-south-1").setState("OK");
        regionRows.get("ap-south-1").setStackId("home-stack");
        regionRows.get("eu-west-1").setState("OK");
        regionRows.get("eu-west-1").setStackId("tag-stack");
        regionRows.get("eu-west-1").setTargetInstanceIdsJson("[\"i-0bbbbbbbbbbbbbbbb\"]");
        stored.setState("CONNECTED");
        when(candidates.candidates(account)).thenReturn(List.of(
                candidate(ids(1).get(0), "ap-south-1", "running", true, Map.of()),
                candidate(ids(2).get(1), "eu-west-1", "running", true, Map.of("team", "observe")),
                candidate(ids(3).get(2), "ap-south-1", "running", true, Map.of()),
                candidate(ids(4).get(3), "eu-west-1", "running", true, Map.of("owner", "ops")),
                candidate(ids(5).get(4), "us-west-2", "running", true, Map.of())));
        clearInvocations(regions, agents, credentials, audit);

        XpAddInstancesResponse response = service.addInstances(account,
                new XpAddInstancesRequest(List.of(ids(3).get(2), ids(4).get(3), ids(5).get(4))), null, "ip");

        assertEquals(2, response.retainedInScope());
        assertEquals(3, response.selectedNew());
        assertEquals(5, response.inScopeAfterSave());
        assertEquals(3, response.actions().size());
        assertEquals(XpAddInstancesResponse.ActionKind.APPROVE_STACK, action(response, "ap-south-1").kind());
        assertEquals("UPDATE", action(response, "ap-south-1").stackLink().action());
        assertEquals(XpAddInstancesResponse.ActionKind.APPLY_TAG, action(response, "eu-west-1").kind());
        assertEquals("team", action(response, "eu-west-1").tagKey());
        assertEquals("observe", action(response, "eu-west-1").tagValue());
        assertEquals(XpAddInstancesResponse.ActionKind.APPROVE_STACK, action(response, "us-west-2").kind());
        assertEquals("CREATE", action(response, "us-west-2").stackLink().action());
        assertEquals("[\"" + ids(1).get(0) + "\",\"" + ids(3).get(2) + "\"]",
                regionRows.get("ap-south-1").getTargetInstanceIdsJson());
        assertEquals("TAG", regionRows.get("eu-west-1").getTargetMode());
        assertEquals("[\"i-0bbbbbbbbbbbbbbbb\"]", regionRows.get("eu-west-1").getTargetInstanceIdsJson());
        assertEquals("INSTANCES", regionRows.get("us-west-2").getTargetMode());
        verify(regions, times(2)).save(any());
        verify(agents, never()).save(any());
        verifyNoInteractions(credentials);
    }

    @Test
    void allManagedTargetsRemainUnchangedAndNeedNoReselection() {
        XpSetupPlanRequest.RegionSelection all = new XpSetupPlanRequest.RegionSelection(
                "ap-south-1", "ALL_MANAGED", null, null, null, true);
        service.plan(account, planCreate(all), null, "ip");
        regionRows.get("ap-south-1").setState("OK");
        stored.setState("CONNECTED");
        when(candidates.candidates(account)).thenReturn(List.of(
                candidate(ids(1).get(0), "ap-south-1", "running", true, Map.of())));
        clearInvocations(regions, agents, credentials, audit);

        XpAddInstancesResponse response = service.addInstances(account,
                new XpAddInstancesRequest(ids(1)), null, "ip");

        assertEquals(1, response.retainedInScope());
        assertEquals(0, response.selectedNew());
        assertEquals(1, response.alreadyInScope());
        assertEquals(1, response.inScopeAfterSave());
        assertTrue(response.actions().isEmpty());
        assertEquals("ALL_MANAGED", regionRows.get("ap-south-1").getTargetMode());
        verify(regions, never()).save(any());
    }

    @Test
    void aPendingManageReplacementBlocksAddAndCannotCrossTheAddBoundary() {
        service.plan(account, planCreate(inst("ap-south-1", 6)), null, "ip");
        stackIsLive("ap-south-1", "stack-id");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        String revision = XpTargetState.revision(row);
        service.regionPlan(account, "ap-south-1", new XpRegionPlanRequest(
                "TAG", null, "XamPulse", "enabled", null, revision), null, "ip");
        assertTrue(XpTargetState.pending(row));
        assertEquals("TAG", row.getTargetMode());
        when(candidates.candidates(account)).thenReturn(IntStream.range(0, 7)
                .mapToObj(index -> candidate(ids(7).get(index), "ap-south-1", "running", true, Map.of()))
                .toList());
        clearInvocations(regions, audit);

        XamPulseException blocked = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                new XpAddInstancesRequest(List.of(ids(7).get(6))), null, "ip"));

        assertEquals("XP_STATE_CONFLICT", blocked.getCode());
        assertTrue(blocked.getMessage().contains("Manage target replacement is pending"));
        assertEquals("TAG", row.getTargetMode());
        assertNull(row.getTargetInstanceIdsJson());
        verify(regions, never()).save(any());
        verify(audit, never()).record(any(), any(), eq("setup.instances-add"), any(), any());
    }

    @Test
    void aManageDraftOpenedBeforeAddIsRejectedWithoutLosingTheUnion() {
        service.plan(account, planCreate(inst("ap-south-1", 6)), null, "ip");
        stackIsLive("ap-south-1", "stack-id");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        String staleRevision = XpTargetState.revision(row);
        when(candidates.candidates(account)).thenReturn(IntStream.range(0, 7)
                .mapToObj(index -> candidate(ids(7).get(index), "ap-south-1", "running", true, Map.of()))
                .toList());
        service.addInstances(account, new XpAddInstancesRequest(List.of(ids(7).get(6))), null, "ip");

        XamPulseException stale = assertThrows(XamPulseException.class, () -> service.regionPlan(account, "ap-south-1",
                new XpRegionPlanRequest("TAG", null, "XamPulse", "enabled", null, staleRevision), null, "ip"));

        assertEquals("XP_STATE_CONFLICT", stale.getCode());
        assertTrue(stale.getMessage().contains("changed after this Manage draft"));
        assertEquals("INSTANCES", row.getTargetMode());
        assertEquals(ids(7), XpTargetState.targetIds(row));
    }

    @Test
    void invalidUnknownStoppedAndSsmIneligibleSelectionsNeverPartiallyWrite() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stored.setState("CONNECTED");
        String originalTargets = regionRows.get("ap-south-1").getTargetInstanceIdsJson();
        XpInstanceCandidate existing = candidate(ids(1).get(0), "ap-south-1", "running", true, Map.of());
        XpInstanceCandidate validNew = candidate(ids(2).get(1), "ap-south-1", "running", true, Map.of());
        String invalidId = ids(3).get(2);
        List<List<XpInstanceCandidate>> inventories = List.of(
                List.of(existing, validNew),
                List.of(existing, validNew, candidate(invalidId, "ap-south-1", "stopped", true, Map.of())),
                List.of(existing, validNew, candidate(invalidId, "ap-south-1", "running", false, Map.of())),
                List.of(existing, validNew, candidate(invalidId, "ap-south-1", "running", null, Map.of())));

        for (List<XpInstanceCandidate> inventory : inventories) {
            when(candidates.candidates(account)).thenReturn(inventory);
            clearInvocations(regions, agents, credentials, audit);

            XamPulseException error = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                    new XpAddInstancesRequest(List.of(validNew.instanceId(), invalidId)), null, "ip"));

            assertEquals("XP_INVALID_REQUEST", error.getCode());
            assertEquals(originalTargets, regionRows.get("ap-south-1").getTargetInstanceIdsJson());
            verify(regions, never()).save(any());
            verify(audit, never()).record(any(), any(), any(), any(), any());
            verify(agents, never()).save(any());
            verifyNoInteractions(credentials);
        }
    }

    @Test
    void additiveRequestsRequireASetUpAccountAndAreCappedBeforeDiscovery() {
        XamPulseException missing = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                new XpAddInstancesRequest(ids(1)), null, "ip"));
        assertEquals("XP_NOT_SET_UP", missing.getCode());

        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stored.setState("CONNECTED");
        clearInvocations(candidates, regions, audit);
        XamPulseException tooMany = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                new XpAddInstancesRequest(ids(501)), null, "ip"));
        assertEquals("XP_INVALID_REQUEST", tooMany.getCode());
        verifyNoInteractions(candidates);
        verify(regions, never()).save(any());

        stored.setState("DISCONNECTED");
        XamPulseException disconnected = assertThrows(XamPulseException.class, () -> service.addInstances(account,
                new XpAddInstancesRequest(ids(1)), null, "ip"));
        assertEquals("XP_NOT_SET_UP", disconnected.getCode());
    }

    // ------------------------------------------------------------------ collection control

    private XpAgent liveAgent() {
        XpAgent a = new XpAgent();
        a.setId(5L);
        a.setCloudAccountId(7L);
        a.setInstanceId(ids(1).get(0));
        a.setState("ACTIVE");
        a.setConfigVersion(1);
        a.setCollectionLevel("T1");
        when(agents.findByCloudAccountIdAndInstanceId(7L, a.getInstanceId())).thenReturn(Optional.of(a));
        when(candidates.candidates(account)).thenReturn(List.of(new XpInstanceCandidate(a.getInstanceId(), "web", "ap-south-1", null, "running", Map.of(),
                true, true, "T1", new XpAgentInfo(null, null, "ACTIVE"))));
        return a;
    }

    @Test
    void pausingRevokesCredentialsAndQueuesAnUninstallThatDesiredStateWillKeep() {
        XpAgent a = liveAgent();
        var cred = new com.xammer.cloud.xampulse.domain.XpAgentCredential();
        cred.setAgentId(5L);
        when(credentials.findByAgentId(5L)).thenReturn(List.of(cred));
        service.updateCollection(account, a.getInstanceId(), new XpCollectionUpdate(false, "T1", null), null, "ip");
        assertEquals("PAUSED", a.getState());
        assertEquals("UNINSTALL", a.getPendingCommand());
        assertNotNull(cred.getRevokedAt());
        service.updateCollection(account, a.getInstanceId(), new XpCollectionUpdate(true, "T1", null), null, "ip");
        assertEquals("PENDING", a.getState(), "resumed: may enrol again at the next install run");
        assertNull(a.getPendingCommand());
    }

    @Test
    void changingTheLevelBumpsTheConfigVersionAndAsksTheAgentToReload() {
        XpAgent a = liveAgent();
        service.updateCollection(account, a.getInstanceId(), new XpCollectionUpdate(true, "T2", null), null, "ip");
        assertEquals("T2", a.getCollectionLevel());
        assertEquals(2, a.getConfigVersion());
        assertEquals("RELOAD_CONFIG", a.getPendingCommand());
    }

    @Test
    void collectionUpdatesRejectBadInput() {
        XpAgent a = liveAgent();
        assertThrows(XamPulseException.class, () -> service.updateCollection(account, a.getInstanceId(), new XpCollectionUpdate(true, "T9", null), null, "ip"));
        assertThrows(XamPulseException.class, () -> service.updateCollection(account, a.getInstanceId(), new XpCollectionUpdate(true, "T1", List.of("nginx")), null, "ip"));
        assertThrows(XamPulseException.class, () -> service.updateCollection(account, "not-an-instance", new XpCollectionUpdate(true, "T1", null), null, "ip"));
        assertThrows(XamPulseException.class, () -> service.updateCollection(account, "i-0aaaaaaaaaaaaaaaa", new XpCollectionUpdate(true, "T1", null), null, "ip"));
        a.setState("REVOKED");
        assertThrows(XamPulseException.class, () -> service.updateCollection(account, a.getInstanceId(), new XpCollectionUpdate(true, "T1", null), null, "ip"));
    }

    // ------------------------------------------------------------------ overview

    @Test
    void overviewSummarisesCoverageFromCandidates() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        Instant now = Instant.now();
        when(candidates.candidates(account)).thenReturn(List.of(
                new XpInstanceCandidate("i-1", "a", "ap-south-1", null, "running", Map.of(), true, true, "T1", new XpAgentInfo("1", now, "ACTIVE")),
                new XpInstanceCandidate("i-2", "b", "ap-south-1", null, "running", Map.of(), true, true, "T1", new XpAgentInfo("1", now.minusSeconds(3600), "STALE")),
                new XpInstanceCandidate("i-3", "c", "eu-west-1", null, "running", Map.of(), false, false, "T1", new XpAgentInfo(null, null, "NONE")),
                new XpInstanceCandidate("i-4", "d", "eu-west-1", null, "stopped", Map.of(), null, false, "T1", new XpAgentInfo(null, null, "NONE"))));
        XpSetupOverview o = service.overview(account);
        assertEquals(XpAccountState.PLANNED, o.state());
        assertEquals("ap-south-1", o.homeRegion());
        assertEquals("xamops-xampulse-123456789012-ap-south-1", o.bucket().name());
        assertEquals(4, o.instances().total());
        assertEquals(2, o.instances().ssmManaged());
        assertEquals(2, o.instances().inScope());
        assertEquals(2, o.instances().enrolled());
        assertEquals(1, o.instances().reporting());
        assertEquals(1, o.instances().notCovered());
        assertEquals(33, o.coveragePct());
        assertEquals(now, o.lastDataAt());
        assertEquals(2, o.regions().size());
        XpSetupRegion configured = o.regions().stream().filter(r -> r.region().equals("ap-south-1")).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, configured.configured());
        assertEquals(ids(1), configured.targetInstanceIds());
        assertNull(configured.tagKey());
        assertEquals(Boolean.FALSE, configured.pendingTargetChange());
        assertEquals(XpTargetState.revision(regionRows.get("ap-south-1")), configured.targetRevision());
        XpSetupRegion discoveredOnly = o.regions().stream().filter(r -> r.region().equals("eu-west-1")).findFirst().orElseThrow();
        assertEquals(Boolean.FALSE, discoveredOnly.configured());
        assertNull(discoveredOnly.targetInstanceIds());
        assertFalse(o.demo());
    }

    @Test
    void overviewReportsTheExactPersistedTagRule() {
        XpSetupPlanRequest.RegionSelection tag = new XpSetupPlanRequest.RegionSelection(
                "ap-south-1", "TAG", null, "xamops:observe", "production", null);
        service.plan(account, planCreate(tag), null, "ip");
        when(candidates.candidates(account)).thenReturn(List.of());

        XpSetupRegion region = service.overview(account).regions().get(0);

        assertEquals(Boolean.TRUE, region.configured());
        assertEquals("TAG", region.targetMode());
        assertEquals(List.of(), region.targetInstanceIds(), "no instances added by id next to the tag rule");
        assertEquals("xamops:observe", region.tagKey());
        assertEquals("production", region.tagValue());
    }

    @Test
    void overviewOfAnAccountThatWasNeverSetUp() {
        when(candidates.candidates(account)).thenReturn(List.of());
        XpSetupOverview o = service.overview(account);
        assertEquals(XpAccountState.NOT_SET_UP, o.state());
        assertNull(o.bucket());
        assertEquals(0, o.coveragePct());
    }

    // ------------------------------------------------------------------ stack watcher + checklist

    private XpAccountRegion row(String region, String kind, String state) {
        XpAccountRegion r = new XpAccountRegion();
        r.setCloudAccountId(7L);
        r.setRegion(region);
        r.setKind(kind);
        r.setStackName("GLOBAL".equals(kind) ? "XamOpsXamPulse-" + AWS : "XamOpsXamPulseRegion-" + AWS + "-" + region);
        r.setState(state);
        r.setTargetMode("INSTANCES");
        regionRows.put(region, r);
        return r;
    }

    @Test
    void watcherReadsOutputsRecordsRowStatesAndMovesTheAccountForward() {
        service.plan(account, planCreate(inst("ap-south-1", 1), inst("eu-west-1", 1)), null, "ip");
        StackReader reader = mock(StackReader.class);
        when(reader.describe(account, "ap-south-1", "XamOpsXamPulse-" + AWS)).thenReturn(Optional.of(new StackReader.Stack("CREATE_COMPLETE", null, "sid",
                Map.of("ArchiveRoleArn", "arn:aws:iam::123456789012:role/XamOpsXamPulseArchiveRole", "BucketRegion", "ap-south-1",
                        "KmsKeyArn", "arn:aws:kms:ap-south-1:123456789012:key/k", "TemplateVersion", "1.0.0", "AssociationIds", "abc"), List.of())));
        when(reader.describe(account, "eu-west-1", "XamOpsXamPulseRegion-" + AWS + "-eu-west-1")).thenReturn(Optional.of(new StackReader.Stack("ROLLBACK_COMPLETE",
                "boom", "sid2", Map.of(), List.of("Association CREATE_FAILED: no such instance"))));
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of());
        XamPulseStackWatcher watcher = new XamPulseStackWatcher(configs, regions, agents, mock(CloudAccountRepository.class), reader, mock(SchedulingEnvironmentConfig.class), t -> TelemetryProbe.Landed.unavailable());
        clearInvocations(configs);

        List<XpStackStatus> out = watcher.refresh(account, 7L);

        assertEquals(2, out.size());
        assertEquals("OK", regionRows.get("ap-south-1").getState());
        assertEquals("FAILED", regionRows.get("eu-west-1").getState());
        assertEquals("boom", regionRows.get("eu-west-1").getLastError());
        assertEquals("arn:aws:iam::123456789012:role/XamOpsXamPulseArchiveRole", stored.getArchiveRoleArn());
        assertEquals("arn:aws:kms:ap-south-1:123456789012:key/k", stored.getKmsKeyArn());
        assertEquals("sid", stored.getStackId());
        assertEquals("VERIFYING", stored.getState(), "global stack is healthy; waiting for the first heartbeat");
        assertEquals(List.of("Association CREATE_FAILED: no such instance"), out.stream().filter(s -> s.region().equals("eu-west-1")).findFirst().get().events());
        verify(configs).findByCloudAccountIdForUpdate(7L);
    }

    @Test
    void watcherKeepsManagePendingUntilAwsReportsTheExactReplacementTarget() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stackIsLive("ap-south-1", "sid");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        service.regionPlan(account, "ap-south-1", new XpRegionPlanRequest(
                "TAG", null, "XamPulse", "enabled", null, XpTargetState.revision(row)), null, "ip");
        assertTrue(XpTargetState.pending(row));

        StackReader reader = mock(StackReader.class);
        Map<String, String> outputs = Map.of("TemplateVersion", "1.0.0");
        when(reader.describe(account, "ap-south-1", "XamOpsXamPulse-" + AWS)).thenReturn(
                Optional.of(new StackReader.Stack("UPDATE_COMPLETE", null, "sid", outputs, List.of(),
                        Map.of("TargetMode", "InstanceIds", "InstanceIds", ids(1).get(0)))),
                Optional.of(new StackReader.Stack("UPDATE_COMPLETE", null, "sid", outputs, List.of(),
                        Map.of("TargetMode", "Tag", "ObserveTagKey", "XamPulse", "ObserveTagValue", "enabled"))));
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of());
        XamPulseStackWatcher watcher = new XamPulseStackWatcher(configs, regions, agents, mock(CloudAccountRepository.class),
                reader, mock(SchedulingEnvironmentConfig.class), t -> TelemetryProbe.Landed.unavailable());

        watcher.refresh(account, 7L);
        assertTrue(XpTargetState.pending(row), "an unapproved replacement must remain pending while AWS has the old target");
        assertEquals("OK", XpTargetState.stackState(row.getState()));
        watcher.refresh(account, 7L);
        assertFalse(XpTargetState.pending(row));
        assertEquals("OK", row.getState());
        assertEquals("TAG", row.getTargetMode());
    }

    /** A live home stack running "tag xamops:observe=true plus two by id", then a never-applied "pick these 3" replacement. */
    private XpAccountRegion pendingPickOverDeployedTagRule() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stackIsLive("ap-south-1", "sid");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        service.regionPlan(account, "ap-south-1", new XpRegionPlanRequest(
                "INSTANCES", ids(3), null, null, null, XpTargetState.revision(row)), null, "ip");
        assertTrue(XpTargetState.pending(row));
        return row;
    }

    private static Map<String, String> deployedTagRule() {
        return Map.of("TargetMode", "Tag", "ObserveTagKey", "xamops:observe", "ObserveTagValue", "true",
                "InstanceIds", ids(2).get(0) + "," + ids(2).get(1), "InstanceIds2", "");
    }

    private StackReader readerReturning(String status, Map<String, String> parameters) {
        StackReader reader = mock(StackReader.class);
        when(reader.describe(account, "ap-south-1", "XamOpsXamPulse-" + AWS)).thenReturn(
                Optional.of(new StackReader.Stack(status, null, "sid", Map.of("TemplateVersion", "1.0.0"), List.of(), parameters)));
        service.setStackReader(reader);
        return reader;
    }

    @Test
    void restoringPutsBackExactlyWhatTheStackRunsAndTheWatcherAgrees() {
        XpAccountRegion row = pendingPickOverDeployedTagRule();
        StackReader reader = readerReturning("UPDATE_COMPLETE", deployedTagRule());

        XpTargetRestoreResult out = service.restoreDeployedTarget(account, "ap-south-1",
                new XpTargetRestoreRequest(XpTargetState.revision(row)), null, "ip");

        assertFalse(XpTargetState.pending(row), "the replacement is discarded");
        assertEquals("OK", row.getState());
        assertEquals("TAG", row.getTargetMode());
        assertEquals("xamops:observe", row.getObserveTagKey());
        assertEquals("true", row.getObserveTagValue());
        assertEquals(ids(2), XpTargetState.targetIds(row));
        assertEquals("1.0.0", row.getTemplateVersion(), "the template version the stack reports, as the watcher records it");
        assertEquals(new XpTargetRestoreResult("ap-south-1", "TAG", ids(2), "xamops:observe", "true"), out);
        verify(audit).record(isNull(), eq(7L), eq("setup.region-restore"), eq("region=ap-south-1 mode=TAG"), eq("ip"));

        when(agents.findByCloudAccountId(7L)).thenReturn(List.of());
        new XamPulseStackWatcher(configs, regions, agents, mock(CloudAccountRepository.class), reader,
                mock(SchedulingEnvironmentConfig.class), t -> TelemetryProbe.Landed.unavailable()).refresh(account, 7L);
        assertFalse(XpTargetState.pending(row), "the watcher sees the stored target running in AWS");
        assertEquals("TAG", row.getTargetMode());
    }

    @Test
    void restoringReadsInstanceListsAndAllManagedStacksToo() {
        XpAccountRegion row = pendingPickOverDeployedTagRule();
        readerReturning("UPDATE_COMPLETE", Map.of("TargetMode", "InstanceIds", "InstanceIds", String.join(",", ids(50)),
                "InstanceIds2", ids(52).get(50) + "," + ids(52).get(51)));
        service.restoreDeployedTarget(account, "ap-south-1", new XpTargetRestoreRequest(XpTargetState.revision(row)), null, "ip");
        assertEquals("INSTANCES", row.getTargetMode());
        assertEquals(ids(52), XpTargetState.targetIds(row));
        assertNull(row.getObserveTagKey());
        assertFalse(XpTargetState.pending(row));
    }

    @Test
    void restoringRefusesAndChangesNothingWhenThereIsNothingSafeToRestore() {
        XpAccountRegion row = pendingPickOverDeployedTagRule();
        String pendingState = row.getState();
        String pendingIds = row.getTargetInstanceIdsJson();
        String revision = XpTargetState.revision(row);

        XamPulseException noReader = assertThrows(XamPulseException.class, () -> service.restoreDeployedTarget(
                account, "ap-south-1", new XpTargetRestoreRequest(revision), null, "ip"));
        assertEquals(409, noReader.getHttpStatus());

        readerReturning("UPDATE_COMPLETE", deployedTagRule());
        XamPulseException stale = assertThrows(XamPulseException.class, () -> service.restoreDeployedTarget(
                account, "ap-south-1", new XpTargetRestoreRequest("stale"), null, "ip"));
        assertTrue(stale.getMessage().contains("changed after this page was loaded"), stale.getMessage());
        assertThrows(XamPulseException.class, () -> service.restoreDeployedTarget(account, "ap-south-1", null, null, "ip"));

        for (String status : List.of("UPDATE_IN_PROGRESS", "UPDATE_ROLLBACK_FAILED")) {
            readerReturning(status, deployedTagRule());
            assertThrows(XamPulseException.class, () -> service.restoreDeployedTarget(
                    account, "ap-south-1", new XpTargetRestoreRequest(revision), null, "ip"), status);
        }
        for (Map<String, String> unreadable : List.of(Map.<String, String>of(), Map.of("TargetMode", "Somewhere"),
                Map.of("TargetMode", "Tag", "ObserveTagKey", ""), Map.of("TargetMode", "InstanceIds", "InstanceIds", ""))) {
            readerReturning("UPDATE_COMPLETE", unreadable);
            assertThrows(XamPulseException.class, () -> service.restoreDeployedTarget(
                    account, "ap-south-1", new XpTargetRestoreRequest(revision), null, "ip"), unreadable.toString());
        }
        StackReader gone = mock(StackReader.class);
        when(gone.describe(any(), any(), any())).thenReturn(Optional.empty());
        service.setStackReader(gone);
        assertThrows(XamPulseException.class, () -> service.restoreDeployedTarget(
                account, "ap-south-1", new XpTargetRestoreRequest(revision), null, "ip"));

        assertEquals(pendingState, row.getState(), "a refused restore leaves the replacement pending");
        assertEquals(pendingIds, row.getTargetInstanceIdsJson());
        verify(audit, never()).record(any(), any(), eq("setup.region-restore"), any(), any());
    }

    @Test
    void restoringWithoutAPendingReplacementIsRefused() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        stackIsLive("ap-south-1", "sid");
        stored.setState("CONNECTED");
        XpAccountRegion row = regionRows.get("ap-south-1");
        readerReturning("UPDATE_COMPLETE", deployedTagRule());
        XamPulseException e = assertThrows(XamPulseException.class, () -> service.restoreDeployedTarget(
                account, "ap-south-1", new XpTargetRestoreRequest(XpTargetState.revision(row)), null, "ip"));
        assertTrue(e.getMessage().contains("No replacement is pending"), e.getMessage());
        assertEquals("INSTANCES", row.getTargetMode());
    }

    @Test
    void theDeployedSelectionIsTheInverseOfThePlannedParameters() {
        List<XpSetupPlanRequest.RegionSelection> plans = List.of(
                new XpSetupPlanRequest.RegionSelection("ap-south-1", "TAG", ids(2), "xamops:observe", "true", null),
                new XpSetupPlanRequest.RegionSelection("ap-south-1", "TAG", List.of(), "team", "obs", null),
                new XpSetupPlanRequest.RegionSelection("ap-south-1", "INSTANCES", ids(120), null, null, null),
                new XpSetupPlanRequest.RegionSelection("ap-south-1", "ALL_MANAGED", List.of(), null, null, Boolean.TRUE));
        for (XpSetupPlanRequest.RegionSelection plan : plans) {
            List<List<String>> chunks = new ArrayList<>();
            for (int from = 0; from < plan.instanceIds().size(); from += 50) {
                chunks.add(plan.instanceIds().subList(from, Math.min(plan.instanceIds().size(), from + 50)));
            }
            Map<String, String> parameters = XamPulseSetupService.targetParams(plan, chunks);
            assertEquals(Optional.of(plan), XpTargetState.deployedSelection("ap-south-1", parameters), plan.targetMode());
        }
        assertEquals("true", XpTargetState.deployedSelection("ap-south-1",
                Map.of("TargetMode", "Tag", "ObserveTagKey", "k")).orElseThrow().tagValue(), "an empty tag value means true");
        assertEquals(ids(2), XpTargetState.deployedSelection("ap-south-1", Map.of("TargetMode", "InstanceIds",
                "InstanceIds", ids(2).get(0) + ", " + ids(2).get(1) + "," + ids(2).get(0))).orElseThrow().instanceIds());
    }

    @Test
    void watcherSurvivesAnAwsErrorInOneRegion() {
        service.plan(account, planCreate(inst("ap-south-1", 1), inst("eu-west-1", 1)), null, "ip");
        StackReader reader = mock(StackReader.class);
        when(reader.describe(any(), any(), any())).thenThrow(new XamPulseException("XP_AWS_UNAVAILABLE", 502, "no aws"));
        XamPulseStackWatcher watcher = new XamPulseStackWatcher(configs, regions, agents, mock(CloudAccountRepository.class), reader, mock(SchedulingEnvironmentConfig.class), t -> TelemetryProbe.Landed.unavailable());
        List<XpStackStatus> out = watcher.refresh(account, 7L);
        assertEquals(2, out.size());
        assertEquals("UNKNOWN", out.get(0).status());
        assertEquals("PLANNED", stored.getState());
    }

    @Test
    void watcherNeverAsksAwsAboutAnAzureAccountButStillReadsABrokenAwsOne() {
        StackReader reader = mock(StackReader.class);
        XamPulseStackWatcher watcher = new XamPulseStackWatcher(configs, regions, agents, mock(CloudAccountRepository.class), reader,
                mock(SchedulingEnvironmentConfig.class), t -> TelemetryProbe.Landed.unavailable());
        com.xammer.cloud.domain.CloudAccount azure = new com.xammer.cloud.domain.CloudAccount();
        azure.setId(8L);
        azure.setProvider("Azure");
        azure.setAzureSubscriptionId("11111111-2222-4333-8444-555555555555");
        clearInvocations(configs);
        assertEquals(List.of(), watcher.refresh(azure, 8L));
        verifyNoInteractions(reader); // its state follows its agents: AzureAccountStateTest

        clearInvocations(configs);
        com.xammer.cloud.domain.CloudAccount brokenAws = new com.xammer.cloud.domain.CloudAccount();
        brokenAws.setId(8L);
        brokenAws.setProvider("AWS"); // no AWS account id: a broken onboarding must keep failing where it shows
        watcher.refresh(brokenAws, 8L);
        verify(configs).findByCloudAccountIdForUpdate(8L);
    }

    @Test
    void checklistReportsPerRegionWithFixHints() {
        service.plan(account, planCreate(inst("ap-south-1", 2), inst("eu-west-1", 1)), null, "ip");
        regionRows.get("ap-south-1").setState("OK");
        regionRows.get("eu-west-1").setState("FAILED");
        regionRows.get("eu-west-1").setLastError("name clash");
        stored.setArchiveRoleArn("arn:aws:iam::123456789012:role/XamOpsXamPulseArchiveRole");
        stored.setState("VERIFYING");
        XpAgent a = new XpAgent();
        a.setInstanceId(ids(1).get(0));
        a.setRegion("ap-south-1");
        a.setState("ACTIVE");
        a.setLastSeenAt(Instant.now());
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(a));
        ArchiveAccessVerifier verifier = c -> new ArchiveAccessVerifier.Result(true, false, "AccessDenied");
        SetupChecklistService checklist = new SetupChecklistService(configs, regions, agents, mock(XamPulseStackWatcher.class), verifier, t -> TelemetryProbe.Landed.unavailable());

        List<XpChecklistCheck> checks = checklist.snapshot(account);
        Map<String, XpChecklistCheck> by = new HashMap<>();
        checks.forEach(c -> by.put(c.id(), c));

        assertEquals("OK", by.get("global-stack").state());
        assertEquals("OK", by.get("archive-role").state());
        assertEquals("FAIL", by.get("bucket-write").state());
        assertTrue(by.get("bucket-write").hint().contains("bucket policy"), "tells the user the snippet to apply");
        assertEquals("FAIL", by.get("stack:eu-west-1").state());
        assertTrue(by.get("stack:eu-west-1").hint().contains("name clash"));
        assertEquals("1 of 2 selected instances reporting in ap-south-1", by.get("instances:ap-south-1").label());
        assertEquals("WAIT", by.get("instances:ap-south-1").state());
        assertEquals("OK", by.get("agents:ap-south-1").state());
        assertEquals("WAIT", by.get("connected").state());
        assertFalse(SetupChecklistService.isTerminal(checks));
        stored.setState("CONNECTED");
        assertTrue(SetupChecklistService.isTerminal(checklist.snapshot(account)));
        stored.setState("DEGRADED");
        assertEquals("FAIL", checklist.snapshot(account).stream().filter(c -> c.id().equals("connected")).findFirst().get().state());
    }

    @Test
    void checklistShowsFirstMetricsAndFirstLogsWithWaitingHints() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        regionRows.get("ap-south-1").setState("OK");
        XpAgent a = new XpAgent();
        a.setInstanceId(ids(1).get(0));
        a.setRegion("ap-south-1");
        a.setState("ACTIVE");
        a.setLastSeenAt(Instant.now());
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(a));
        ArchiveAccessVerifier verifier = c -> new ArchiveAccessVerifier.Result(true, true, "ok");
        TelemetryProbe none = t -> new TelemetryProbe.Landed(java.util.Set.of(), java.util.Set.of(), true);
        Map<String, XpChecklistCheck> by = new HashMap<>();
        new SetupChecklistService(configs, regions, agents, mock(XamPulseStackWatcher.class), verifier, none).snapshot(account).forEach(c -> by.put(c.id(), c));
        assertEquals("WAIT", by.get("first-metrics:ap-south-1").state());
        assertTrue(by.get("first-metrics:ap-south-1").hint().startsWith("Waiting for data"));
        assertEquals("WAIT", by.get("first-logs:ap-south-1").state());
        assertTrue(by.get("first-logs:ap-south-1").hint().contains("file permissions"));
        TelemetryProbe both = t -> new TelemetryProbe.Landed(java.util.Set.of("ap-south-1"), java.util.Set.of(ids(1).get(0)), true);
        by.clear();
        new SetupChecklistService(configs, regions, agents, mock(XamPulseStackWatcher.class), verifier, both).snapshot(account).forEach(c -> by.put(c.id(), c));
        assertEquals("OK", by.get("first-metrics:ap-south-1").state());
        assertEquals("OK", by.get("first-logs:ap-south-1").state());
    }

    @Test
    void checklistFailsTheRoleLineWhenTheRoleCannotBeAssumed() {
        service.plan(account, planCreate(inst("ap-south-1", 1)), null, "ip");
        regionRows.get("ap-south-1").setState("OK");
        stored.setArchiveRoleArn("arn:aws:iam::123456789012:role/XamOpsXamPulseArchiveRole");
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of());
        ArchiveAccessVerifier verifier = c -> new ArchiveAccessVerifier.Result(false, false, "Role assumption failed");
        List<XpChecklistCheck> checks = new SetupChecklistService(configs, regions, agents, mock(XamPulseStackWatcher.class), verifier, t -> TelemetryProbe.Landed.unavailable()).snapshot(account);
        assertEquals("FAIL", checks.stream().filter(c -> c.id().equals("archive-role")).findFirst().get().state());
        XpChecklistCheck write = checks.stream().filter(c -> c.id().equals("bucket-write")).findFirst().get();
        assertEquals("WAIT", write.state());
        // The hint names the role ARN and says the ExternalId may differ, never the ExternalId itself.
        String all = checks.toString();
        assertFalse(all.contains(stored.getArchiveExternalIdEnc()));
    }

    @Test
    void checklistBeforeSetupAsksForSetup() {
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.empty());
        List<XpChecklistCheck> checks = new SetupChecklistService(configs, regions, agents, mock(XamPulseStackWatcher.class), c -> null, t -> TelemetryProbe.Landed.unavailable()).snapshot(account);
        assertEquals(1, checks.size());
        assertEquals("WAIT", checks.get(0).state());
    }
}
