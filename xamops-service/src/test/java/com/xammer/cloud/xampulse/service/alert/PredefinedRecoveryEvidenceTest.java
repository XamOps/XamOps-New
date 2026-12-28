package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/** The predefined evaluator records what it saw healthy, and a breach clears an earlier recovery. */
class PredefinedRecoveryEvidenceTest {
    private final Instant start = Instant.parse("2026-02-01T10:00:00Z");
    private XpAccountConfigRepository configs;
    private ConditionEvaluator conditions;
    private ChangeIntelligenceService changes;
    private XpPredefinedAlertStateRepository states;
    private ChannelService channels;
    private NotificationRouter router;
    private final PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(new HealthScoreService());
    private final List<XpPredefinedAlertState> rows = new ArrayList<>();
    private final AtomicLong rowIds = new AtomicLong();
    private Double cpuIdle;
    private boolean cpuBreaching;

    @BeforeEach
    void setUp() {
        configs = mock(XpAccountConfigRepository.class);
        conditions = mock(ConditionEvaluator.class);
        changes = mock(ChangeIntelligenceService.class);
        states = mock(XpPredefinedAlertStateRepository.class);
        channels = mock(ChannelService.class);
        router = mock(NotificationRouter.class);
        XpAccountConfig connected = new XpAccountConfig();
        connected.setCloudAccountId(7L);
        connected.setState("CONNECTED");
        XpAccountConfig ignored = new XpAccountConfig();
        ignored.setCloudAccountId(8L);
        ignored.setState("DISCONNECTED");
        when(configs.findAll()).thenReturn(List.of(connected, ignored));
        when(changes.predefinedContainerFacts(anyLong(), any(), any())).thenReturn(List.of());
        cpuIdle = 0.5;
        cpuBreaching = false;
        when(conditions.observe(anyLong(), any(), any())).thenAnswer(inv -> {
            com.xammer.cloud.xampulse.dto.XpAlertRule rule = inv.getArgument(1);
            if ("High CPU usage".equals(rule.name())) {
                return List.of(new ConditionEvaluator.Observation("i-1", cpuIdle, cpuBreaching, null));
            }
            if ("Host down or unreachable".equals(rule.name())) {
                return List.of(new ConditionEvaluator.Observation("i-1", 30.0, false, null));
            }
            return List.of();
        });
        when(states.findByCloudAccountIdAndConditionKeyAndResourceKey(anyLong(), anyString(), anyString())).thenAnswer(inv ->
                rows.stream().filter(r -> r.getCloudAccountId().equals(inv.getArgument(0)) && r.getConditionKey().equals(inv.getArgument(1))
                        && r.getResourceKey().equals(inv.getArgument(2))).findFirst());
        when(states.findByCloudAccountId(anyLong())).thenAnswer(inv -> rows.stream()
                .filter(r -> r.getCloudAccountId().equals(inv.getArgument(0))).toList());
        when(states.save(any(XpPredefinedAlertState.class))).thenAnswer(inv -> {
            XpPredefinedAlertState s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(rowIds.incrementAndGet());
            }
            if (!rows.contains(s)) {
                rows.add(s);
            }
            return s;
        });
        when(channels.firstEmailChannelId(anyLong())).thenReturn(Optional.of(5L));
        when(router.primaryAddresses(anyLong())).thenReturn(List.of());
    }

    private PredefinedAlertEvaluator evaluator(IncidentService incidents, IncidentAutoResolver resolver) {
        PredefinedAlertEvaluator e = new PredefinedAlertEvaluator(configs, catalog, conditions, changes, states,
                new PredefinedAlertStateMachine(), incidents, channels, router);
        e.setIncidentAutoResolver(resolver);
        return e;
    }

    private IncidentAutoResolver.PredefinedHealth captured(IncidentAutoResolver resolver) {
        ArgumentCaptor<IncidentAutoResolver.PredefinedHealth> health = ArgumentCaptor.forClass(IncidentAutoResolver.PredefinedHealth.class);
        verify(resolver).recordPredefinedHealth(eq(7L), health.capture(), eq(start));
        verify(resolver, never()).recordPredefinedHealth(eq(8L), any(), any());
        return health.getValue();
    }

    @Test
    void healthyReadingsAndLiveHostsAreRecordedEvenWithoutHostSignals() {
        IncidentAutoResolver resolver = mock(IncidentAutoResolver.class);
        evaluator(mock(IncidentService.class), resolver).evaluateAll(start);
        IncidentAutoResolver.PredefinedHealth h = captured(resolver);
        assertTrue(h.healthy.contains(AppSignals.healthKey(PredefinedAlertCatalog.CPU_USAGE, "i-1")));
        assertTrue(h.healthy.contains(AppSignals.healthKey(PredefinedAlertCatalog.HOST_UNREACHABLE, "i-1")));
        assertEquals(java.util.Set.of("i-1"), h.liveHosts);
        assertTrue(h.containerScanRead);
        assertTrue(h.hostSignalsRead.isEmpty(), "no host-signals bean: quiet host keys get no evidence");
    }

    @Test
    void containerStopsAndSwitchedOffKeysAreRecorded() {
        when(changes.predefinedContainerFacts(anyLong(), any(), any())).thenReturn(List.of(
                new ChangeIntelligenceService.ContainerFact(start, "i-1", "CONTAINER_STOP", "Container worker stopped",
                        "No metrics for five minutes", "worker", 1)));
        com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository repo = mock(com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository.class);
        com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting off = new com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting();
        off.setCloudAccountId(7L);
        off.setConditionKey(PredefinedAlertCatalog.MEMORY_USAGE);
        off.setEnabled(false);
        off.setEmail(true);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(off));
        IncidentAutoResolver resolver = mock(IncidentAutoResolver.class);
        IncidentService incidents = mock(IncidentService.class);
        XpIncident incident = new XpIncident();
        incident.setId(42L);
        incident.setTitle("Container down");
        incident.setSeverity("CRITICAL");
        when(incidents.openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(incident);
        PredefinedAlertEvaluator e = evaluator(incidents, resolver);
        e.setSettings(new PredefinedAlertSettingsService(repo, catalog, mock(com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard.class)));
        e.evaluateAll(start);
        IncidentAutoResolver.PredefinedHealth h = captured(resolver);
        assertTrue(h.containerScanRead);
        assertEquals(java.util.Set.of("i-1|worker"), h.stoppedContainers);
        assertTrue(h.signalled.contains(AppSignals.healthKey(PredefinedAlertCatalog.CONTAINER_DOWN, "i-1|worker")));
        assertTrue(h.switchedOff.contains(PredefinedAlertCatalog.MEMORY_USAGE));
        assertFalse(h.switchedOff.contains(PredefinedAlertCatalog.CPU_USAGE));
    }

    @Test
    void aBreachClearsAnEarlierRecoveryEvenWhenTheSignalIsNotCounted() {
        XpPredefinedAlertState cpu = new XpPredefinedAlertState();
        cpu.setId(1L);
        cpu.setCloudAccountId(7L);
        cpu.setConditionKey(PredefinedAlertCatalog.CPU_USAGE);
        cpu.setResourceKey("i-1");
        cpu.setInstanceId("i-1");
        cpu.setLastSignalAt(start); // the same minute again: the state machine does not count it
        cpu.setOccurrence1At(start);
        cpu.setRecoveredAt(start.minus(Duration.ofMinutes(10)));
        rows.add(cpu);
        cpuIdle = 0.08;
        cpuBreaching = true;
        evaluator(mock(IncidentService.class), mock(IncidentAutoResolver.class)).evaluateAll(start);
        assertNull(cpu.getRecoveredAt(), "firing again restarts the hold");
        verify(states, atLeastOnce()).save(cpu);
    }

    @Test
    void theSchedulerResolvesARecoveredPredefinedIncidentAfterTheHoldWithoutSendingAnything() {
        InMemoryIncidents mem = new InMemoryIncidents();
        IncidentAutoResolver resolver = spy(new IncidentAutoResolver(configs, mem.repo,
                mock(com.xammer.cloud.xampulse.repository.XpAlertRuleRepository.class),
                mock(com.xammer.cloud.xampulse.repository.XpAlertStateRepository.class), states, mem.service, catalog, true,
                "15m"));
        PredefinedAlertEvaluator predefined = spy(evaluator(mem.service, resolver));
        com.xammer.cloud.xampulse.repository.XpAlertRuleRepository ruleRepo = mock(com.xammer.cloud.xampulse.repository.XpAlertRuleRepository.class);
        when(ruleRepo.findAllEnabledForScheduler()).thenReturn(List.of());
        AlertEvaluator scheduler = new AlertEvaluator(ruleRepo,
                mock(com.xammer.cloud.xampulse.repository.XpAlertStateRepository.class), conditions,
                mem.service, new IncidentCorrelator(), mock(SilenceService.class), router,
                mock(com.xammer.cloud.config.SchedulingEnvironmentConfig.class), new com.fasterxml.jackson.databind.ObjectMapper());
        scheduler.setPredefinedAlertEvaluator(predefined);
        scheduler.setIncidentAutoResolver(resolver);
        // Ten minutes of a busy CPU: three occurrences open the incident (email switched to a channel that is absent).
        when(channels.firstEmailChannelId(anyLong())).thenReturn(Optional.empty());
        cpuIdle = 0.08;
        cpuBreaching = true;
        for (int m = 0; m <= 10; m += 5) {
            scheduler.evaluateAll(start.plus(Duration.ofMinutes(m)));
        }
        XpIncident incident = mem.stored.get(0);
        assertEquals("OPEN", incident.getState());
        // It clears at minute 11 and stays clear: resolved once 15 minutes have passed, not before.
        cpuIdle = 0.5;
        cpuBreaching = false;
        for (int m = 11; m <= 25; m++) {
            scheduler.evaluateAll(start.plus(Duration.ofMinutes(m)));
        }
        assertEquals("OPEN", incident.getState(), "14 minutes clear");
        scheduler.evaluateAll(start.plus(Duration.ofMinutes(26)));
        assertEquals("RESOLVED", incident.getState());
        assertEquals("Auto-resolved: all alerts recovered and stayed clear for 15 min",
                mem.eventsOf(incident.getId()).get(mem.eventsOf(incident.getId()).size() - 1).getPayloadJson());
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
        verify(router, never()).routePredefinedTo(any(), any());
        verify(router, never()).route(anyLong(), anyLong(), anyString(), any(), any(), any(), any(), anyBoolean(), any());
        InOrder order = inOrder(predefined, resolver);
        order.verify(predefined).evaluateAll(start.plus(Duration.ofMinutes(26)));
        order.verify(resolver).resolveAll(start.plus(Duration.ofMinutes(26)));
        // the publisher saw only the opening, never the resolution
        verify(mem.publisher, times(1)).publishEvent(any(Object.class));
        scheduler.shutdown();
    }
}
