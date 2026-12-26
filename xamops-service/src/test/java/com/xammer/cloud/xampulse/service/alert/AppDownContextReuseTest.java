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
/** A sustained 3-in-15 application alert reads its host and log context once per incident, not every minute. */
class AppDownContextReuseTest {
    private final Instant start = Instant.parse("2026-02-01T10:00:00Z");
    private static final String TEXT = "238 error lines from checkout-api in the last 10 minutes.";
    private static final String CONTEXT = " The server is still up and reporting (CPU 12% busy).";
    private static final String RES = "i-1|logs:checkout-api";
    private XpPredefinedAlertStateRepository states;
    private IncidentService incidents;
    private AppAlertContext context;
    private LogBurstSignals logs;
    private PredefinedAlertEvaluator evaluator;
    private final Map<String, XpPredefinedAlertState> stateStore = new HashMap<>();
    private AppSignals.Reading next;
    private static String key(Long accountId, String condition, String resource) {
        return accountId + "|" + condition + "|" + resource;
    }
    private static AppSignals.Reading burst(Instant now) {
        return new AppSignals.Reading(List.of(new AppSignals.Hit(PredefinedAlertCatalog.LOG_ERROR_BURST, RES, "i-1", TEXT, now, false)),
                Map.of(), Set.of(PredefinedAlertCatalog.LOG_ERROR_BURST));
    }
    @BeforeEach
    void setUp() {
        XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
        ConditionEvaluator conditions = mock(ConditionEvaluator.class);
        ChangeIntelligenceService changes = mock(ChangeIntelligenceService.class);
        states = mock(XpPredefinedAlertStateRepository.class);
        incidents = mock(IncidentService.class);
        ChannelService channels = mock(ChannelService.class);
        NotificationRouter router = mock(NotificationRouter.class);
        context = mock(AppAlertContext.class);
        logs = mock(LogBurstSignals.class);
        PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(new HealthScoreService());
        XpAccountConfig seven = new XpAccountConfig();
        seven.setCloudAccountId(7L);
        seven.setState("CONNECTED");
        when(configs.findAll()).thenReturn(List.of(seven));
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
                    incident.setId(42L);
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
        when(logs.read(anyLong(), any(), any())).thenAnswer(invocation -> next != null ? next : burst(invocation.getArgument(1)));
        evaluator = new PredefinedAlertEvaluator(configs, catalog, conditions, changes, states, new PredefinedAlertStateMachine(),
                incidents, channels, router);
        evaluator.setLogBurstSignals(logs);
        evaluator.setAppAlertContext(context);
        XpPredefinedAlertSetting on = new XpPredefinedAlertSetting();
        on.setCloudAccountId(7L);
        on.setConditionKey(PredefinedAlertCatalog.LOG_ERROR_BURST);
        on.setEnabled(true);
        XpPredefinedAlertSettingRepository repo = mock(XpPredefinedAlertSettingRepository.class);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(on));
        evaluator.setSettings(new PredefinedAlertSettingsService(repo, catalog, mock(XamPulseAccessGuard.class)));
    }
    @Test
    void theContextIsReadOncePerIncidentAndAddedEveryMinuteItFires() {
        for (int m = 0; m < 6; m++) {
            evaluator.evaluateAll(start.plusSeconds(60L * m));
        }
        verify(incidents, times(4)).openOrJoinPredefined(eq(7L), eq("HIGH"), eq("Error burst in logs"), eq("log_error_burst"), eq(RES), eq("i-1"),
                eq(TEXT + CONTEXT), any());
        verify(context, times(1)).hostAndLog(anyLong(), anyString(), any(), any(), anyBoolean());
        // back to normal, then a new burst: its incident reads the context again
        next = new AppSignals.Reading(List.of(), Map.of(AppSignals.healthKey(PredefinedAlertCatalog.LOG_ERROR_BURST, RES), "Back to normal."),
                Set.of(PredefinedAlertCatalog.LOG_ERROR_BURST));
        evaluator.evaluateAll(start.plusSeconds(360));
        verify(incidents).recordPredefinedRecovery(7L, 42L, "Back to normal.");
        assertNull(stateStore.get(key(7L, "log_error_burst", RES)).getActiveIncidentId());
        next = null;
        for (int m = 7; m < 10; m++) {
            evaluator.evaluateAll(start.plusSeconds(60L * m));
        }
        verify(context, times(2)).hostAndLog(anyLong(), anyString(), any(), any(), anyBoolean());
        verify(incidents, times(5)).openOrJoinPredefined(eq(7L), anyString(), anyString(), eq("log_error_burst"), eq(RES), anyString(),
                eq(TEXT + CONTEXT), any());
    }
}
