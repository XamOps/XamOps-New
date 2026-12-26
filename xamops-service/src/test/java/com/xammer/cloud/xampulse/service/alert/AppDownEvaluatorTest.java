package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/** The application alerts through the predefined pipeline: incidents at once, recovery, defaults, accounts kept apart. */
class AppDownEvaluatorTest {
    private final Instant start = Instant.parse("2026-02-01T10:00:00Z");
    private static final String PORT_TEXT = "Port 8080 (java) stopped listening on all addresses at 09:56 UTC: closed for 5 minutes"
            + " (alert after 5 minutes; it was listening in 99% of the last 24 hours).";
    private static final String CONTEXT = " The server is still up and reporting (CPU 12% busy). Last error log line: \"OutOfMemoryError\".";
    private XpAccountConfigRepository configs;
    private ConditionEvaluator conditions;
    private ChangeIntelligenceService changes;
    private XpPredefinedAlertStateRepository states;
    private IncidentService incidents;
    private ChannelService channels;
    private NotificationRouter router;
    private PredefinedAlertCatalog catalog;
    private HostAppSignals hostApp;
    private AppAlertContext context;
    private final Map<String, XpPredefinedAlertState> stateStore = new HashMap<>();
    private AppSignals.Reading reading7;
    @BeforeEach
    void setUp() {
        configs = mock(XpAccountConfigRepository.class);
        conditions = mock(ConditionEvaluator.class);
        changes = mock(ChangeIntelligenceService.class);
        states = mock(XpPredefinedAlertStateRepository.class);
        incidents = mock(IncidentService.class);
        channels = mock(ChannelService.class);
        router = mock(NotificationRouter.class);
        hostApp = mock(HostAppSignals.class);
        context = mock(AppAlertContext.class);
        catalog = new PredefinedAlertCatalog(new HealthScoreService());
        XpAccountConfig seven = new XpAccountConfig();
        seven.setCloudAccountId(7L);
        seven.setState("CONNECTED");
        XpAccountConfig eight = new XpAccountConfig();
        eight.setCloudAccountId(8L);
        eight.setState("CONNECTED");
        when(configs.findAll()).thenReturn(List.of(seven, eight));
        when(changes.predefinedContainerFacts(anyLong(), any(), any())).thenReturn(List.of());
        when(conditions.observe(anyLong(), any(), any())).thenReturn(List.of());
        when(states.findByCloudAccountIdAndConditionKeyAndResourceKey(anyLong(), anyString(), anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(stateStore.get(key(invocation.getArgument(0),
                        invocation.getArgument(1), invocation.getArgument(2)))));
        when(states.findByCloudAccountId(anyLong())).thenAnswer(invocation -> stateStore.values().stream()
                .filter(s -> s.getCloudAccountId().equals(invocation.getArgument(0))).toList());
        when(states.save(any(XpPredefinedAlertState.class))).thenAnswer(invocation -> {
            XpPredefinedAlertState state = invocation.getArgument(0);
            if (state.getId() == null) {
                state.setId((long) stateStore.size() + 1);
            }
            stateStore.put(key(state.getCloudAccountId(), state.getConditionKey(), state.getResourceKey()), state);
            return state;
        });
        when(incidents.openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    XpIncident incident = new XpIncident();
                    incident.setId((Long) invocation.getArgument(0) == 7L ? 42L : 43L);
                    incident.setCloudAccountId(invocation.getArgument(0));
                    incident.setOrigin("PREDEFINED");
                    incident.setTitle(invocation.getArgument(2));
                    incident.setSeverity(invocation.getArgument(1));
                    incident.setState("OPEN");
                    return incident;
                });
        when(router.primaryAddresses(anyLong())).thenReturn(List.of());
        when(channels.firstEmailChannelId(anyLong())).thenReturn(Optional.empty());
        when(context.hostAndLog(anyLong(), anyString(), any(), any(), anyBoolean())).thenReturn(CONTEXT);
        reading7 = portDown(start.minusSeconds(240));
        when(hostApp.read(anyLong(), any(), any())).thenAnswer(invocation ->
                (Long) invocation.getArgument(0) == 7L ? reading7 : new AppSignals.Reading(List.of(), Map.of(), Set.of(PredefinedAlertCatalog.PORT_STOPPED)));
    }
    private static AppSignals.Reading portDown(Instant at) {
        return new AppSignals.Reading(List.of(new AppSignals.Hit(PredefinedAlertCatalog.PORT_STOPPED, "i-1|port:8080/all", "i-1", PORT_TEXT, at, true)),
                Map.of(), Set.of(PredefinedAlertCatalog.PORT_STOPPED));
    }
    private static AppSignals.Reading portBack(Set<String> judged) {
        return new AppSignals.Reading(List.of(), Map.of(AppSignals.healthKey(PredefinedAlertCatalog.PORT_STOPPED, "i-1|port:8080/all"),
                "Port 8080 is listening again."), judged);
    }
    private PredefinedAlertEvaluator evaluator(boolean withContext, XpPredefinedAlertSetting... rows) {
        PredefinedAlertEvaluator e = new PredefinedAlertEvaluator(configs, catalog, conditions, changes, states,
                new PredefinedAlertStateMachine(), incidents, channels, router);
        e.setHostAppSignals(hostApp);
        if (withContext) {
            e.setAppAlertContext(context);
        }
        XpPredefinedAlertSettingRepository repo = mock(XpPredefinedAlertSettingRepository.class);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(rows));
        e.setSettings(new PredefinedAlertSettingsService(repo, catalog, mock(XamPulseAccessGuard.class)));
        return e;
    }
    @Test
    void aStoppedPortOpensACriticalIncidentAtOnceWithItsContextAndOnlyOnce() {
        PredefinedAlertEvaluator evaluator = evaluator(true);
        evaluator.evaluateAll(start);
        verify(incidents, times(1)).openOrJoinPredefined(eq(7L), eq("CRITICAL"), eq("Port stopped listening"), eq("port_stopped"),
                eq("i-1|port:8080/all"), eq("i-1"), eq(PORT_TEXT + CONTEXT), eq(start));
        verify(context).hostAndLog(7L, "i-1", start.minusSeconds(240), start, true);
        assertEquals(42L, stateStore.get(key(7L, "port_stopped", "i-1|port:8080/all")).getActiveIncidentId());
        // the same stop read again a minute later (same start time) adds nothing
        evaluator.evaluateAll(start.plusSeconds(60));
        verify(incidents, times(1)).openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        verify(context, times(1)).hostAndLog(anyLong(), anyString(), any(), any(), anyBoolean());
    }
    @Test
    void aHealthyPortRecordsOneRecoveryAndClearsTheIncident() {
        PredefinedAlertEvaluator evaluator = evaluator(false);
        evaluator.evaluateAll(start);
        reading7 = portBack(Set.of(PredefinedAlertCatalog.PORT_STOPPED));
        evaluator.evaluateAll(start.plusSeconds(60));
        evaluator.evaluateAll(start.plusSeconds(120));
        verify(incidents, times(1)).recordPredefinedRecovery(7L, 42L, "Port 8080 is listening again.");
        XpPredefinedAlertState state = stateStore.get(key(7L, "port_stopped", "i-1|port:8080/all"));
        assertNull(state.getActiveIncidentId());
        assertNull(state.getOccurrence1At());
        // stopping again later opens (joins) an incident again
        reading7 = portDown(start.plusSeconds(180));
        evaluator.evaluateAll(start.plusSeconds(400));
        verify(incidents, times(2)).openOrJoinPredefined(eq(7L), anyString(), anyString(), eq("port_stopped"), anyString(), anyString(), anyString(), any());
    }
    @Test
    void aFailedReadIsNeverTreatedAsHealthy() {
        PredefinedAlertEvaluator evaluator = evaluator(false);
        evaluator.evaluateAll(start);
        reading7 = portBack(Set.of());
        evaluator.evaluateAll(start.plusSeconds(60));
        verify(incidents, never()).recordPredefinedRecovery(anyLong(), anyLong(), anyString());
        assertEquals(42L, stateStore.get(key(7L, "port_stopped", "i-1|port:8080/all")).getActiveIncidentId());
    }
    @Test
    void anAlertThatIsOffByDefaultRunsOnlyOnceSwitchedOn() {
        reading7 = new AppSignals.Reading(List.of(new AppSignals.Hit(PredefinedAlertCatalog.APM_ERROR_SPIKE, "service:checkout", "i-1",
                "checkout: 18% of 420 requests failed", start, false)), Map.of(), Set.of(PredefinedAlertCatalog.APM_ERROR_SPIKE));
        evaluator(false).evaluateAll(start);
        assertNull(stateStore.get(key(7L, "apm_error_spike", "service:checkout")), "off without a settings row");
        XpPredefinedAlertSetting on = new XpPredefinedAlertSetting();
        on.setCloudAccountId(7L);
        on.setConditionKey(PredefinedAlertCatalog.APM_ERROR_SPIKE);
        on.setEnabled(true);
        evaluator(false, on).evaluateAll(start);
        XpPredefinedAlertState state = stateStore.get(key(7L, "apm_error_spike", "service:checkout"));
        assertNotNull(state, "switched on: the hit is counted");
        assertNotNull(state.getOccurrence1At());
        verify(incidents, never()).openOrJoinPredefined(anyLong(), anyString(), anyString(), eq("apm_error_spike"), anyString(), anyString(), anyString(), any());
    }
    @Test
    void anotherAccountNeverGetsTheseHitsOrRecoveries() {
        PredefinedAlertEvaluator evaluator = evaluator(true);
        evaluator.evaluateAll(start);
        reading7 = portBack(Set.of(PredefinedAlertCatalog.PORT_STOPPED));
        evaluator.evaluateAll(start.plusSeconds(60));
        verify(hostApp, atLeastOnce()).read(eq(8L), any(), any());
        verify(incidents, never()).openOrJoinPredefined(eq(8L), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        verify(incidents, never()).recordPredefinedRecovery(eq(8L), anyLong(), anyString());
        verify(context, never()).hostAndLog(eq(8L), anyString(), any(), any(), anyBoolean());
        assertTrue(stateStore.keySet().stream().noneMatch(k -> k.startsWith("8|")));
    }
    @Test
    void aStoppedContainerGainsItsTimeAndContextWithTheContextBeanOnly() {
        when(hostApp.read(anyLong(), any(), any())).thenReturn(new AppSignals.Reading(List.of(), Map.of(), Set.of()));
        when(changes.predefinedContainerFacts(eq(7L), any(), any())).thenReturn(List.of(new ChangeIntelligenceService.ContainerFact(
                start, "i-1", "CONTAINER_STOP", "Container worker stopped", "No metrics from container abc since then.", "worker", 1)));
        evaluator(true).evaluateAll(start);
        verify(incidents).openOrJoinPredefined(eq(7L), eq("CRITICAL"), eq("Container down"), eq("container_down"), eq("i-1|worker"), eq("i-1"),
                eq("Container worker stopped. No metrics from container abc since then. Stopped at 10:00 UTC." + CONTEXT), eq(start));
        stateStore.clear();
        reset(incidents);
        when(incidents.openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    XpIncident incident = new XpIncident();
                    incident.setId(44L);
                    return incident;
                });
        evaluator(false).evaluateAll(start);
        verify(incidents).openOrJoinPredefined(eq(7L), eq("CRITICAL"), eq("Container down"), eq("container_down"), eq("i-1|worker"), eq("i-1"),
                eq("Container worker stopped. No metrics from container abc since then."), eq(start));
    }
    @Test
    void aRestartingContainerGetsItsLastRestartTime() {
        when(changes.predefinedContainerFacts(eq(7L), any(), any())).thenReturn(List.of(new ChangeIntelligenceService.ContainerFact(
                start, "i-1", "RESTART", "Container worker restarted", "Restarted 3 times.", "worker", 3)));
        evaluator(true).evaluateAll(start);
        verify(incidents).openOrJoinPredefined(eq(7L), eq("HIGH"), eq("Container repeatedly restarting"), eq("container_restarting"),
                eq("i-1|worker"), eq("i-1"), eq("Container worker restarted. Restarted 3 times. Last restart at 10:00 UTC." + CONTEXT), eq(start));
    }
    private static XpPredefinedAlertSetting enabled(String key) {
        XpPredefinedAlertSetting on = new XpPredefinedAlertSetting();
        on.setCloudAccountId(7L);
        on.setConditionKey(key);
        on.setEnabled(true);
        return on;
    }
    @Test
    void aServiceErrorJumpIsOffByDefaultAndOpensAfterThreeSightingsInFifteenMinutes() {
        reading7 = new AppSignals.Reading(List.of(), Map.of(), Set.of());
        ApmBaselineSignals apm = mock(ApmBaselineSignals.class);
        String text = "checkout-api: 18% of 420 requests failed in the last 10 minutes (normal 0.4% over the last 24 hours; alert at 5.4%:"
                + " 3 times normal, at least 5 points above it and at least 5%).";
        when(apm.read(anyLong(), any(), any())).thenAnswer(invocation -> (Long) invocation.getArgument(0) != 7L
                ? new AppSignals.Reading(List.of(), Map.of(), Set.of())
                : new AppSignals.Reading(List.of(new AppSignals.Hit(PredefinedAlertCatalog.APM_ERROR_SPIKE, "service:checkout-api", "i-1", text,
                        invocation.getArgument(1), false)), Map.of(), Set.of(PredefinedAlertCatalog.APM_ERROR_SPIKE)));
        PredefinedAlertEvaluator off = evaluator(true);
        off.setApmBaselineSignals(apm);
        for (int m = 0; m < 4; m++) {
            off.evaluateAll(start.plusSeconds(60L * m));
        }
        assertTrue(stateStore.isEmpty(), "off without a settings row: not even counted");
        verify(incidents, never()).openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        PredefinedAlertEvaluator on = evaluator(true, enabled(PredefinedAlertCatalog.APM_ERROR_SPIKE));
        on.setApmBaselineSignals(apm);
        on.evaluateAll(start);
        on.evaluateAll(start.plusSeconds(60));
        verify(incidents, never()).openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        on.evaluateAll(start.plusSeconds(120));
        verify(incidents, times(1)).openOrJoinPredefined(eq(7L), eq("HIGH"), eq("Service error rate jump"), eq("apm_error_spike"),
                eq("service:checkout-api"), eq("i-1"), eq(text + CONTEXT), eq(start.plusSeconds(120)));
        verify(context).hostAndLog(7L, "i-1", start.plusSeconds(120), start.plusSeconds(120), true);
    }
    @Test
    void anErrorBurstOpensAfterThreeSightingsWithoutTheLogLineAndRecovers() {
        reading7 = new AppSignals.Reading(List.of(), Map.of(), Set.of());
        LogBurstSignals logs = mock(LogBurstSignals.class);
        String text = "238 error lines from checkout-api in the last 10 minutes (usually about 3 per 10 minutes over the last 24 hours;"
                + " alert at 50: at least 50 and 5 times usual).";
        AppSignals.Reading[] next = {null};
        when(logs.read(anyLong(), any(), any())).thenAnswer(invocation -> next[0] != null && (Long) invocation.getArgument(0) == 7L ? next[0]
                : new AppSignals.Reading(List.of(new AppSignals.Hit(PredefinedAlertCatalog.LOG_ERROR_BURST, "i-1|logs:checkout-api", "i-1", text,
                        invocation.getArgument(1), false)), Map.of(), Set.of(PredefinedAlertCatalog.LOG_ERROR_BURST)));
        PredefinedAlertEvaluator on = evaluator(true, enabled(PredefinedAlertCatalog.LOG_ERROR_BURST));
        on.setLogBurstSignals(logs);
        for (int m = 0; m < 3; m++) {
            on.evaluateAll(start.plusSeconds(60L * m));
        }
        verify(incidents, times(1)).openOrJoinPredefined(eq(7L), eq("HIGH"), eq("Error burst in logs"), eq("log_error_burst"),
                eq("i-1|logs:checkout-api"), eq("i-1"), eq(text + CONTEXT), eq(start.plusSeconds(120)));
        verify(context).hostAndLog(7L, "i-1", start.plusSeconds(120), start.plusSeconds(120), false);
        verify(incidents, never()).openOrJoinPredefined(eq(8L), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        next[0] = new AppSignals.Reading(List.of(), Map.of(AppSignals.healthKey(PredefinedAlertCatalog.LOG_ERROR_BURST, "i-1|logs:checkout-api"),
                "Error lines from checkout-api are back to normal (4 in the last 10 minutes)."), Set.of(PredefinedAlertCatalog.LOG_ERROR_BURST));
        on.evaluateAll(start.plusSeconds(180));
        verify(incidents).recordPredefinedRecovery(7L, 42L, "Error lines from checkout-api are back to normal (4 in the last 10 minutes).");
        assertNull(stateStore.get(key(7L, "log_error_burst", "i-1|logs:checkout-api")).getActiveIncidentId());
    }
    private static String key(Long accountId, String condition, String resource) {
        return accountId + "|" + condition + "|" + resource;
    }
}
