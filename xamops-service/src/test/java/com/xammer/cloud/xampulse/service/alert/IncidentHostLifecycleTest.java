package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.dto.ResourceDto;
import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.dto.XpAlertRule;
import com.xammer.cloud.xampulse.dto.XpAlertScope;
import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.insight.ForecastService;
import com.xammer.cloud.xampulse.service.insight.XamPulseAnomalyDetector;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IncidentHostLifecycleTest {

    private static final String GONE = "i-0aaaaaaaaaaaaaaaa";
    private static final String LIVE = "i-0bbbbbbbbbbbbbbbb";
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private XpIncidentRepository repo;
    private IncidentService service;
    private InventoryProjectionService inventory;
    private XpAgentRepository agents;
    private final List<XpAgent> agentRows = new ArrayList<>();
    private IncidentHostLifecycleJob job;

    @BeforeEach
    void setUp() {
        repo = mock(XpIncidentRepository.class);
        service = new IncidentService(repo, mock(XpIncidentEventRepository.class), mock(XamPulseAccessGuard.class),
                new ObjectMapper().findAndRegisterModules());
        inventory = mock(InventoryProjectionService.class);
        agents = mock(XpAgentRepository.class);
        // An in-memory agent table: markGone behaves like the real update (first time kept).
        when(agents.findByCloudAccountId(7L)).thenAnswer(i -> agentRows);
        when(agents.markGone(eq(7L), anyCollection(), any())).thenAnswer(i -> {
            Collection<String> ids = i.getArgument(1);
            int n = 0;
            for (XpAgent a : agentRows) {
                if (ids.contains(a.getInstanceId()) && a.getGoneAt() == null) {
                    a.setGoneAt(i.getArgument(2));
                    n++;
                }
            }
            return n;
        });
        job = new IncidentHostLifecycleJob(mock(XpAccountConfigRepository.class), service, inventory,
                mock(SchedulingEnvironmentConfig.class), agents);
        when(inventory.isFresh(7L)).thenReturn(true);
        when(inventory.isPartial(7L)).thenReturn(false);
    }

    private XpIncident incident(long id, String state, String hostsJson) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(7L);
        i.setState(state);
        i.setOpenedAt(now.minusSeconds(86_400));
        i.setSummaryJson("{\"ruleIds\":[1],\"instanceIds\":" + hostsJson + ",\"text\":\"t\"}");
        return i;
    }

    private ResourceDto ec2(String id, String state) {
        ResourceDto r = mock(ResourceDto.class);
        when(r.getType()).thenReturn("EC2 Instance");
        when(r.getId()).thenReturn(id);
        when(r.getState()).thenReturn(state);
        return r;
    }

    private XpAgent agent(String instanceId, Instant lastSeenAt) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(7L);
        a.setInstanceId(instanceId);
        a.setState("ACTIVE");
        a.setLastSeenAt(lastSeenAt);
        agentRows.add(a);
        return a;
    }

    @Test
    void resolvesIncidentWhenAllHostsAreGone() {
        XpIncident gone = incident(1, "OPEN", "[\"" + GONE + "\"]");
        XpIncident mixed = incident(2, "OPEN", "[\"" + GONE + "\",\"" + LIVE + "\"]");
        XpIncident noHost = incident(3, "OPEN", "[]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(gone, mixed, noHost));
        assertEquals(1, service.autoResolveGoneHosts(7L, Set.of(GONE), now));
        assertEquals("RESOLVED", gone.getState());
        assertEquals(now, gone.getResolvedAt());
        assertEquals("OPEN", mixed.getState());
        assertEquals("OPEN", noHost.getState());
    }

    @Test
    void terminatedHostIsResolvedStoppedHostIsNot() {
        XpIncident terminated = incident(1, "OPEN", "[\"" + GONE + "\"]");
        XpIncident stopped = incident(2, "OPEN", "[\"" + LIVE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(terminated, stopped));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"), ec2(LIVE, "stopped"));
        when(inventory.flatList(7L)).thenReturn(rows);
        assertEquals(1, job.runForAccount(7L, now));
        assertEquals("RESOLVED", terminated.getState());
        assertEquals("OPEN", stopped.getState());
    }

    @Test
    void missingHostNeedsSeveralChecksInARow() {
        XpIncident missing = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(missing));
        List<ResourceDto> rows = List.of(ec2(LIVE, "running"));
        when(inventory.flatList(7L)).thenReturn(rows);
        for (int n = 1; n < IncidentHostLifecycleJob.MISSES_REQUIRED; n++) {
            assertEquals(0, job.runForAccount(7L, now));
        }
        assertEquals("OPEN", missing.getState());
        verify(agents, never()).markGone(anyLong(), anyCollection(), any());
        assertEquals(1, job.runForAccount(7L, now));
        assertEquals("RESOLVED", missing.getState());
    }

    @Test
    void staleOrPartialOrEmptyInventoryChangesNothing() {
        XpIncident open = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"));
        when(inventory.flatList(7L)).thenReturn(rows);
        when(inventory.isFresh(7L)).thenReturn(false);
        assertEquals(0, job.runForAccount(7L, now));
        when(inventory.isFresh(7L)).thenReturn(true);
        when(inventory.isPartial(7L)).thenReturn(true);
        assertEquals(0, job.runForAccount(7L, now));
        when(inventory.isPartial(7L)).thenReturn(false);
        when(inventory.flatList(7L)).thenReturn(List.of());
        assertEquals(0, job.runForAccount(7L, now));
        assertEquals("OPEN", open.getState());
        verify(agents, never()).markGone(anyLong(), anyCollection(), any());
    }

    // ---- the closed-and-reopened loop ----

    @Test
    void goneHostIsMarkedBeforeItsIncidentIsResolved() {
        XpAgent gone = agent(GONE, now.minusSeconds(2 * 86_400));
        XpIncident open = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"));
        when(inventory.flatList(7L)).thenReturn(rows);

        assertEquals(1, job.runForAccount(7L, now));

        assertEquals(now, gone.getGoneAt());
        InOrder order = inOrder(agents, repo);
        order.verify(agents).markGone(7L, Set.of(GONE), now);
        order.verify(repo).save(open);
    }

    @Test
    void afterTheCleanupTheEveryMinuteCheckNoLongerCoversTheDeletedServer() {
        agent(GONE, now.minusSeconds(2 * 86_400));
        agent(LIVE, now.minusSeconds(30));
        XpIncident open = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"), ec2(LIVE, "running"));
        when(inventory.flatList(7L)).thenReturn(rows);
        ConditionEvaluator checks = new ConditionEvaluator(mock(RuleCompiler.class), mock(ClickHouseExecutor.class), agents,
                mock(ForecastService.class), mock(XamPulseAnomalyDetector.class));
        XpAlertRule hostDown = rule(null);
        assertEquals(List.of(GONE, LIVE), checks.universe(7L, hostDown), "before: both servers are watched");

        job.runForAccount(7L, now);

        // The "Host down" check builds its list from the universe: the deleted server raises nothing, so the resolved
        // incident is not reopened and no new email goes out.
        assertEquals(List.of(LIVE), checks.universe(7L, hostDown));
        assertEquals(List.of(), ConditionEvaluator.heartbeat(List.of(), checks.universe(7L, rule(List.of(GONE))), null, now));
    }

    @Test
    void aServerThatStillChecksInIsNeverClosedAsGone() {
        agent(GONE, now.minusSeconds(60)); // the agent checked in a minute ago
        XpIncident open = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(LIVE, "running")); // the inventory does not list it
        when(inventory.flatList(7L)).thenReturn(rows);

        for (int n = 0; n < IncidentHostLifecycleJob.MISSES_REQUIRED + 2; n++) {
            assertEquals(0, job.runForAccount(7L, now));
        }

        assertEquals("OPEN", open.getState());
        verify(agents, never()).markGone(anyLong(), anyCollection(), any());
    }

    @Test
    void aServerLastSeenLongerAgoIsStillClosed() {
        agent(GONE, now.minus(IncidentHostLifecycleJob.RECENTLY_SEEN).minusSeconds(1));
        XpIncident open = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"));
        when(inventory.flatList(7L)).thenReturn(rows);

        assertEquals(1, job.runForAccount(7L, now));
    }

    @Test
    void ifMarkingFailsNothingIsResolved_soTheIncidentStaysOpenWithoutNewEmails() {
        agent(GONE, null);
        XpIncident open = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"));
        when(inventory.flatList(7L)).thenReturn(rows);
        doThrow(new IllegalStateException("db down")).when(agents).markGone(eq(7L), anyCollection(), any());

        assertThrows(IllegalStateException.class, () -> job.runForAccount(7L, now));

        assertEquals("OPEN", open.getState());
        verify(repo, never()).save(any());
    }

    @Test
    void aHostInAnIncidentWithARunningHostIsStillMarked_soItStopsAlertingOnItsOwn() {
        XpAgent gone = agent(GONE, null);
        XpIncident mixed = incident(1, "OPEN", "[\"" + GONE + "\",\"" + LIVE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(mixed));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"), ec2(LIVE, "running"));
        when(inventory.flatList(7L)).thenReturn(rows);

        assertEquals(0, job.runForAccount(7L, now));

        assertEquals("OPEN", mixed.getState(), "the running host keeps the incident open");
        assertEquals(now, gone.getGoneAt());
    }

    @Test
    void theMissCountStartsAgainAfterAHostIsClosed() {
        XpIncident first = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(first));
        List<ResourceDto> rows = List.of(ec2(LIVE, "running"));
        when(inventory.flatList(7L)).thenReturn(rows);
        for (int n = 0; n < IncidentHostLifecycleJob.MISSES_REQUIRED; n++) {
            job.runForAccount(7L, now);
        }
        assertEquals("RESOLVED", first.getState());

        XpIncident second = incident(2, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(second));

        assertEquals(0, job.runForAccount(7L, now), "one miss after the reset is not enough");
        assertEquals("OPEN", second.getState());
    }

    @Test
    void agentWithoutAMarkIsUnchanged() {
        XpAgent live = agent(LIVE, null);
        XpIncident open = incident(1, "OPEN", "[\"" + LIVE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(LIVE, "stopped"));
        when(inventory.flatList(7L)).thenReturn(rows);

        job.runForAccount(7L, now);

        assertNull(live.getGoneAt(), "a stopped server can start again: it stays watched");
    }

    private static XpAlertRule rule(List<String> instanceIds) {
        return new XpAlertRule(1L, 0L, "Host down or unreachable", true, "CRITICAL",
                new XpAlertScope(List.of(7L), instanceIds, null),
                new XpCondition("HEARTBEAT_MISSING", null, null, null, null, "5m", null, null, "0m", "ALERT", null),
                null, null);
    }

    // ------------------------------------------------------------------ Azure VMs

    private static final String AZ_GONE = "az-0a1b2c3d-0000-4000-8000-000000000000";
    private static final String AZ_LIVE = "az-0a1b2c3d-0000-4000-8000-00000000abcd";

    private static com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.AzureVm azVm(String hostId, String power) {
        return new com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.AzureVm(hostId.substring(3), "web-1", "rg", "centralindia",
                "Standard_B2s", "Linux", "/x", java.util.Map.of(), power);
    }

    private static com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.VmList read(Instant at, boolean complete,
            com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.AzureVm... vms) {
        return new com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.VmList(List.of(vms), at, complete, null);
    }

    /** Account 7 as an Azure connection whose VM list answers {@code lists}, one per run (the last one repeats). */
    private com.xammer.cloud.xampulse.service.azure.AzureVmDirectory azure(com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.VmList first,
            com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.VmList... rest) {
        com.xammer.cloud.domain.CloudAccount a = new com.xammer.cloud.domain.CloudAccount();
        a.setId(7L);
        a.setProvider("Azure");
        a.setAzureSubscriptionId("11111111-2222-4333-8444-555555555555");
        com.xammer.cloud.repository.CloudAccountRepository accounts = mock(com.xammer.cloud.repository.CloudAccountRepository.class);
        when(accounts.findById(7L)).thenReturn(java.util.Optional.of(a));
        com.xammer.cloud.xampulse.service.azure.AzureVmDirectory vms = mock(com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.class);
        when(vms.list(any())).thenReturn(first, rest);
        job.setAzure(vms, accounts);
        return vms;
    }

    @Test
    void aDeletedAzureVmIsClosedAfterThreeReadsWithoutItAndAStoppedOneNever() {
        XpIncident deleted = incident(1, "OPEN", "[\"" + AZ_GONE + "\"]");
        XpIncident stopped = incident(2, "OPEN", "[\"" + AZ_LIVE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(deleted, stopped));
        agent(AZ_GONE, now.minusSeconds(7200));
        var live = azVm(AZ_LIVE, "deallocated");
        azure(read(now.minusSeconds(900), true, live), read(now.minusSeconds(600), true, live), read(now.minusSeconds(300), true, live));
        assertEquals(0, job.runForAccount(7L, now));
        assertEquals(0, job.runForAccount(7L, now));
        assertEquals(1, job.runForAccount(7L, now));
        assertEquals("RESOLVED", deleted.getState());
        assertEquals("OPEN", stopped.getState(), "a deallocated VM is still listed: it can start again");
        assertEquals(now, agentRows.get(0).getGoneAt(), "marked gone, so Host down stops");
        verify(inventory, never()).flatList(anyLong());
    }

    @Test
    void theSameReadOfTheListCountsAsOneMissHoweverOftenItIsAsked() {
        XpIncident open = incident(1, "OPEN", "[\"" + AZ_GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        azure(read(now.minusSeconds(60), true));
        for (int i = 0; i < 6; i++) {
            assertEquals(0, job.runForAccount(7L, now));
        }
        assertEquals("OPEN", open.getState(), "one read, kept while Azure cannot be read again, is one miss");
    }

    @Test
    void aVmListedAgainStartsTheCountOver() {
        XpIncident open = incident(1, "OPEN", "[\"" + AZ_GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        azure(read(now.minusSeconds(900), true), read(now.minusSeconds(800), true), read(now.minusSeconds(700), true, azVm(AZ_GONE, "running")),
                read(now.minusSeconds(600), true), read(now.minusSeconds(500), true));
        for (int i = 0; i < 5; i++) {
            assertEquals(0, job.runForAccount(7L, now));
        }
        assertEquals("OPEN", open.getState());
    }

    @Test
    void anAzureListThatIsMissingOrIncompleteClosesNothing() {
        XpIncident open = incident(1, "OPEN", "[\"" + AZ_GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        azure(read(null, false), read(now.minusSeconds(400), false), read(now.minusSeconds(300), false), read(now.minusSeconds(200), false));
        for (int i = 0; i < 5; i++) {
            assertEquals(0, job.runForAccount(7L, now));
        }
        assertEquals("OPEN", open.getState());
    }

    @Test
    void anAzureVmWhoseAgentCheckedInRecentlyIsNeverAskedAbout() {
        XpIncident open = incident(1, "OPEN", "[\"" + AZ_GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        agent(AZ_GONE, now.minusSeconds(60));
        var vms = azure(read(now.minusSeconds(60), true));
        for (int i = 0; i < 4; i++) {
            job.runForAccount(7L, now);
        }
        assertEquals("OPEN", open.getState());
        verify(vms, never()).list(any());
    }
}
