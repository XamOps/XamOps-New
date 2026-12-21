package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Disconnected, paused, revoked, out of scope and unknown all answer SKIP; only a covered instance answers INSTALL. */
class DesiredStateServiceTest {

    private static final String AWS = "123456789012";
    private static final String INST = "i-0123456789abcdef0";
    private final CloudAccountRepository accounts = mock(CloudAccountRepository.class);
    private final XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
    private final XpAccountRegionRepository regions = mock(XpAccountRegionRepository.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final InstanceCandidateService candidates = mock(InstanceCandidateService.class);
    private DesiredStateService service;

    @BeforeEach
    void setUp() {
        service = new DesiredStateService(accounts, configs, regions, agents, candidates);
        CloudAccount a = new CloudAccount();
        a.setId(7L);
        a.setAwsAccountId(AWS);
        when(accounts.findByAwsAccountId(AWS)).thenReturn(List.of(a));
        when(agents.findByCloudAccountIdAndInstanceId(anyLong(), any())).thenReturn(Optional.empty());
        config("CONNECTED");
        region("INSTANCES", "[\"" + INST + "\"]");
    }

    private void config(String state) {
        XpAccountConfig c = new XpAccountConfig();
        c.setCloudAccountId(7L);
        c.setState(state);
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(c));
    }

    private void region(String mode, String idsJson) {
        XpAccountRegion r = new XpAccountRegion();
        r.setCloudAccountId(7L);
        r.setRegion("ap-south-1");
        r.setTargetMode(mode);
        r.setTargetInstanceIdsJson(idsJson);
        r.setObserveTagKey("xamops:observe");
        r.setObserveTagValue("true");
        when(regions.findByCloudAccountId(7L)).thenReturn(List.of(r));
    }

    private void agent(String state) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(7L);
        a.setInstanceId(INST);
        a.setRegion("ap-south-1");
        a.setState(state);
        when(agents.findByCloudAccountIdAndInstanceId(7L, INST)).thenReturn(Optional.of(a));
    }

    @Test
    void aSelectedInstanceOfAConnectedAccountGetsInstall() {
        assertEquals("INSTALL", service.answer(AWS, INST));
    }

    @Test
    void everyActiveStateGetsInstallButDisconnectedAndNotSetUpGetSkip() {
        for (String s : new String[] {"PLANNED", "DEPLOYING", "VERIFYING", "CONNECTED", "DEGRADED"}) {
            config(s);
            assertEquals("INSTALL", service.answer(AWS, INST), s);
        }
        for (String s : new String[] {"DISCONNECTED", "NOT_SET_UP", "garbage"}) {
            config(s);
            assertEquals("SKIP", service.answer(AWS, INST), s);
        }
    }

    @Test
    void pausedAndRevokedAgentsGetSkip() {
        agent("PAUSED");
        assertEquals("SKIP", service.answer(AWS, INST));
        agent("REVOKED");
        assertEquals("SKIP", service.answer(AWS, INST));
        agent("ACTIVE");
        assertEquals("INSTALL", service.answer(AWS, INST));
    }

    @Test
    void deSelectedAndUnknownInstancesGetSkip() {
        assertEquals("SKIP", service.answer(AWS, "i-0fffffffffffffff0"));
        assertEquals("SKIP", service.answer("999999999999", INST));
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.empty());
        assertEquals("SKIP", service.answer(AWS, INST));
    }

    // ------------------------------------------------------------------ application tracing (feature=ebpf)

    @Test
    void aCoveredServerRunsTheTracerByDefault() {
        assertEquals("ON", service.tracing(AWS, INST));
    }

    @Test
    void turningTracingOffForTheAccountAnswersOffEvenForCoveredServers() {
        XpAccountConfig c = new XpAccountConfig();
        c.setCloudAccountId(7L);
        c.setState("CONNECTED");
        c.setSettingsJson("{\"kmsMode\":\"CreateKey\",\"appTracing\":\"off\"}");
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(c));
        assertEquals("INSTALL", service.answer(AWS, INST));
        assertEquals("OFF", service.tracing(AWS, INST));
        c.setSettingsJson("{\"appTracing\":\"on\"}");
        assertEquals("ON", service.tracing(AWS, INST));
    }

    @Test
    void connectedTracesAreOffUntilTheAccountTurnsThemOnAndOnlyWhereTheTracerRuns() {
        assertEquals("OFF", service.propagation(AWS, INST), "off by default: it changes outgoing traffic");
        XpAccountConfig c = new XpAccountConfig();
        c.setCloudAccountId(7L);
        c.setState("CONNECTED");
        c.setSettingsJson("{\"traceHeaders\":\"on\"}");
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(c));
        assertEquals("ON", service.propagation(AWS, INST));
        assertEquals("OFF", service.propagation(AWS, "i-0fffffffffffffff0"), "not a covered server");
        c.setSettingsJson("{\"traceHeaders\":\"on\",\"appTracing\":\"off\"}");
        assertEquals("OFF", service.propagation(AWS, INST), "no tracer, no header");
    }

    @Test
    void whatTheInstallerSkipsNeverRunsTheTracer() {
        assertEquals("OFF", service.tracing(AWS, "i-0fffffffffffffff0"));
        assertEquals("OFF", service.tracing("999999999999", INST));
        agent("PAUSED");
        assertEquals("OFF", service.tracing(AWS, INST));
        agent("ACTIVE");
        config("DISCONNECTED");
        assertEquals("OFF", service.tracing(AWS, INST));
        for (String[] bad : new String[][] {{null, INST}, {AWS, null}, {"abc", INST}, {AWS, "vol-1"}}) {
            assertEquals("OFF", service.tracing(bad[0], bad[1]));
        }
    }

    @Test
    void aMetricsOnlyServerHasNoTraceReceiverSoTheTracerStaysOff() {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(7L);
        a.setInstanceId(INST);
        a.setState("ACTIVE");
        a.setCollectionLevel("T0");
        when(agents.findByCloudAccountIdAndInstanceId(7L, INST)).thenReturn(Optional.of(a));
        assertEquals("INSTALL", service.answer(AWS, INST));
        assertEquals("OFF", service.tracing(AWS, INST));
        a.setCollectionLevel("T2");
        assertEquals("ON", service.tracing(AWS, INST));
    }

    @Test
    void malformedInputGetsSkipWithoutTouchingTheDatabase() {
        for (String[] bad : new String[][] {{null, INST}, {AWS, null}, {"abc", INST}, {AWS, "vol-1"}, {AWS + "0", INST}, {"", ""}}) {
            assertEquals("SKIP", service.answer(bad[0], bad[1]));
        }
    }

    @Test
    void tagTargetingNeedsTheInstanceToBeKnownToInventoryAndTagged() {
        region("TAG", null);
        when(candidates.inventoryLookup(7L, INST)).thenReturn(Optional.empty());
        assertEquals("SKIP", service.answer(AWS, INST));

        var tagged = new InstanceCandidateService.Seen(INST, "web", "ap-south-1", "running", Map.of("xamops:observe", "true"), null);
        when(candidates.inventoryLookup(7L, INST)).thenReturn(Optional.of(new InstanceCandidateService.Lookup(tagged, true)));
        assertEquals("INSTALL", service.answer(AWS, INST));

        var untagged = new InstanceCandidateService.Seen(INST, "web", "ap-south-1", "running", Map.of(), null);
        when(candidates.inventoryLookup(7L, INST)).thenReturn(Optional.of(new InstanceCandidateService.Lookup(untagged, true)));
        assertEquals("SKIP", service.answer(AWS, INST));
    }

    /** Resource Explorer can lag a new instance or a tag just added: AWS is then asked about that one instance. */
    @Test
    void aTaggedInstanceTheInventoryHasNotCaughtUpWithIsCheckedWithAwsDirectly() {
        region("TAG", null);
        var tagged = new InstanceCandidateService.Seen(INST, "web", "ap-south-1", "running", Map.of("xamops:observe", "true"), "LINUX");
        var untagged = new InstanceCandidateService.Seen(INST, "web", "ap-south-1", "running", Map.of(), "LINUX");

        when(candidates.inventoryLookup(7L, INST)).thenReturn(Optional.empty()); // a new Auto Scaling instance
        when(candidates.liveLookup(any(), eq(INST), eq("ap-south-1"), eq(false))).thenReturn(Optional.of(new InstanceCandidateService.Lookup(tagged, false)));
        assertEquals("INSTALL", service.answer(AWS, INST));

        when(candidates.inventoryLookup(7L, INST)).thenReturn(Optional.of(new InstanceCandidateService.Lookup(untagged, true))); // tag not indexed yet
        assertEquals("INSTALL", service.answer(AWS, INST));

        when(candidates.liveLookup(any(), eq(INST), eq("ap-south-1"), eq(false))).thenReturn(Optional.of(new InstanceCandidateService.Lookup(untagged, false)));
        assertEquals("SKIP", service.answer(AWS, INST), "AWS says it is not tagged either");
    }

    @Test
    void anInstanceTheInventoryPlacesInAnotherRegionIsNotLookedUpHere() {
        region("TAG", null);
        var elsewhere = new InstanceCandidateService.Seen(INST, "web", "us-east-1", "running", Map.of("xamops:observe", "true"), null);
        when(candidates.inventoryLookup(7L, INST)).thenReturn(Optional.of(new InstanceCandidateService.Lookup(elsewhere, true)));
        assertEquals("SKIP", service.answer(AWS, INST));
        verify(candidates, never()).liveLookup(any(), any(), any(), anyBoolean());
    }

    @Test
    void pickedInstancesNeverCallAws() {
        assertEquals("SKIP", service.answer(AWS, "i-0aaaaaaaaaaaaaaaa"));
        verify(candidates, never()).liveLookup(any(), any(), any(), anyBoolean());
    }

    @Test
    void allManagedNeedsTheInstanceToBeSsmManaged() {
        region("ALL_MANAGED", null);
        var seen = new InstanceCandidateService.Seen(INST, "web", "ap-south-1", "running", Map.of(), null);
        when(candidates.inventoryLookup(eq(7L), eq(INST))).thenReturn(Optional.of(new InstanceCandidateService.Lookup(seen, false)));
        assertEquals("SKIP", service.answer(AWS, INST));
        when(candidates.inventoryLookup(eq(7L), eq(INST))).thenReturn(Optional.of(new InstanceCandidateService.Lookup(seen, true)));
        assertEquals("INSTALL", service.answer(AWS, INST));
    }

    @Test
    void whenTheSameAwsAccountIsConnectedTwiceAnyCoveringConnectionWins() {
        CloudAccount other = new CloudAccount();
        other.setId(8L);
        other.setAwsAccountId(AWS);
        CloudAccount mine = new CloudAccount();
        mine.setId(7L);
        when(accounts.findByAwsAccountId(AWS)).thenReturn(List.of(other, mine));
        when(configs.findByCloudAccountId(8L)).thenReturn(Optional.empty());
        assertEquals("INSTALL", service.answer(AWS, INST));
    }

    // ------------------------------------------------------------------ Azure VMs

    private static final String SUB = "11111111-2222-4333-8444-555555555555";
    private static final String VM = "az-0a1b2c3d-0000-4000-8000-00000000abcd";

    /** An Azure connection (id 8) of SUB with VM in its plan, Azure on and an Azure release named. */
    private ReleaseRolloutService azureOn(String release) {
        CloudAccount az = new CloudAccount();
        az.setId(8L);
        az.setProvider("Azure");
        az.setAzureSubscriptionId(SUB.toUpperCase());
        when(accounts.findAllByAzureSubscriptionIdIgnoreCase(SUB)).thenReturn(List.of(az));
        XpAccountConfig c = new XpAccountConfig();
        c.setCloudAccountId(8L);
        c.setState("PLANNED");
        when(configs.findByCloudAccountId(8L)).thenReturn(Optional.of(c));
        XpAccountRegion r = new XpAccountRegion();
        r.setCloudAccountId(8L);
        r.setRegion("centralindia");
        r.setKind("AZURE");
        r.setTargetMode("INSTANCES");
        r.setTargetInstanceIdsJson("[\"" + VM + "\"]");
        when(regions.findByCloudAccountId(8L)).thenReturn(List.of(r));
        ReleaseRolloutService releases = mock(ReleaseRolloutService.class);
        when(releases.azureVersion()).thenReturn(release);
        service.setReleases(releases);
        service.setAzureEnabled(true);
        return releases;
    }

    @Test
    void anAzureVmInThePlanInstallsAndOneOutsideItIsSkipped() {
        azureOn("1.9.0");
        assertEquals("INSTALL", service.answer(SUB, VM));
        assertEquals("SKIP", service.answer(SUB, "az-0a1b2c3d-0000-4000-8000-00000000ffff"), "not in the plan");
        assertEquals("SKIP", service.answer("22222222-2222-4333-8444-555555555555", VM), "another subscription");
        assertEquals("SKIP", service.answer(AWS, VM), "an AWS account id never names an Azure VM");
        assertEquals("SKIP", service.answer(SUB, INST), "a subscription never names an EC2 instance");
        verify(candidates, never()).liveLookup(any(), any(), any(), anyBoolean());
        verify(candidates, never()).inventoryLookup(any(), any());
    }

    @Test
    void whileAzureIsOffOrHasNoReleaseAnAzureVmIsToldNothingSoNothingIsRemoved() {
        azureOn(null);
        assertEquals("UNKNOWN", service.answer(SUB, VM), "no agent release can enrol on Azure yet: install nothing, remove nothing");
        azureOn("1.9.0");
        service.setAzureEnabled(false);
        assertEquals("UNKNOWN", service.answer(SUB, VM), "switching Azure off never uninstalls running agents");
        assertEquals("OFF", service.tracing(SUB, VM));
        assertEquals("INSTALL", service.answer(AWS, INST), "EC2 is untouched");
    }

    @Test
    void aPausedAzureVmIsSkippedAndTracingFollowsTheAccountSwitch() {
        azureOn("1.9.0");
        assertEquals("ON", service.tracing(SUB, VM), "tracing is on by default");
        XpAgent paused = new XpAgent();
        paused.setState("PAUSED");
        when(agents.findByCloudAccountIdAndInstanceId(8L, VM)).thenReturn(Optional.of(paused));
        assertEquals("SKIP", service.answer(SUB, VM));
        assertEquals("OFF", service.tracing(SUB, VM));
    }

    @Test
    void aDisconnectedAzureConnectionSkipsItsVms() {
        azureOn("1.9.0");
        XpAccountConfig c = new XpAccountConfig();
        c.setCloudAccountId(8L);
        c.setState("DISCONNECTED");
        when(configs.findByCloudAccountId(8L)).thenReturn(Optional.of(c));
        assertEquals("SKIP", service.answer(SUB, VM), "the 30-minute re-check then removes the agent");
    }
}
