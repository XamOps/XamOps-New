package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PredefinedAlertEvaluatorTest {

    private final Instant start = Instant.parse("2026-02-01T10:00:00Z");
    private XpAccountConfigRepository configs;
    private ConditionEvaluator conditions;
    private ChangeIntelligenceService changes;
    private XpPredefinedAlertStateRepository states;
    private IncidentService incidents;
    private ChannelService channels;
    private NotificationRouter router;
    private PredefinedAlertCatalog catalog;
    private final Map<String, XpPredefinedAlertState> stateStore = new HashMap<>();
    private final AtomicLong stateIds = new AtomicLong();
    private final AtomicBoolean claimed = new AtomicBoolean();
    private XpIncident incident;
    private double cpuIdle;

    @BeforeEach
    void setUp() {
        configs = mock(XpAccountConfigRepository.class);
        conditions = mock(ConditionEvaluator.class);
        changes = mock(ChangeIntelligenceService.class);
        states = mock(XpPredefinedAlertStateRepository.class);
        incidents = mock(IncidentService.class);
        channels = mock(ChannelService.class);
        router = mock(NotificationRouter.class);
        catalog = new PredefinedAlertCatalog(new HealthScoreService());
        cpuIdle = 0.08; // 92% busy: above the predefined threshold, below the immediate 95% cutoff.

        XpAccountConfig connected = new XpAccountConfig();
        connected.setCloudAccountId(7L);
        connected.setState("CONNECTED");
        XpAccountConfig ignored = new XpAccountConfig();
        ignored.setCloudAccountId(8L);
        ignored.setState("DISCONNECTED");
        when(configs.findAll()).thenReturn(List.of(connected, ignored));
        when(changes.predefinedContainerFacts(anyLong(), any(), any())).thenReturn(List.of());
        when(conditions.observe(anyLong(), any(), any())).thenAnswer(invocation -> {
            com.xammer.cloud.xampulse.dto.XpAlertRule rule = invocation.getArgument(1);
            if ("High CPU usage".equals(rule.name())) {
                return List.of(new ConditionEvaluator.Observation("i-1", cpuIdle, true, null));
            }
            return List.of();
        });
        when(states.findByCloudAccountIdAndConditionKeyAndResourceKey(anyLong(), anyString(), anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(stateStore.get(key(invocation.getArgument(0),
                        invocation.getArgument(1), invocation.getArgument(2)))));
        when(states.save(any(XpPredefinedAlertState.class))).thenAnswer(invocation -> {
            XpPredefinedAlertState state = invocation.getArgument(0);
            if (state.getId() == null) {
                state.setId(stateIds.incrementAndGet());
            }
            stateStore.put(key(state.getCloudAccountId(), state.getConditionKey(), state.getResourceKey()), state);
            return state;
        });

        incident = new XpIncident();
        incident.setId(42L);
        incident.setCloudAccountId(7L);
        incident.setOrigin("PREDEFINED");
        incident.setTitle("High CPU usage");
        incident.setSeverity("HIGH");
        incident.setState("OPEN");
        when(incidents.openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    incident.setTitle(invocation.getArgument(2));
                    incident.setSeverity(invocation.getArgument(1));
                    return incident;
                });
        when(incidents.claimPredefinedEmail(eq(7L), eq(42L), any())).thenAnswer(invocation ->
                "OPEN".equals(incident.getState()) && claimed.compareAndSet(false, true));
        // No primary user with an address unless a test gives one, so the account's alert email (channel 5) is used.
        when(router.primaryAddresses(7L)).thenReturn(List.of());
        when(channels.firstEmailChannelId(7L)).thenReturn(Optional.of(5L));
        when(router.routePredefined(eq(7L), eq(5L), any())).thenReturn(
                new NotificationRouter.Result(NotificationRouter.Status.SENT, 1, 0));
    }

    @Test
    void thirdOccurrenceDispatchesOneConfiguredEmailAcrossRepeatsAndFreshEvaluators() {
        PredefinedAlertEvaluator evaluator = evaluator();
        evaluator.evaluateAll(start);
        evaluator.evaluateAll(start.plusSeconds(5 * 60));
        verifyNoInteractions(router);
        evaluator.evaluateAll(start.plusSeconds(10 * 60));
        evaluator.evaluateAll(start.plusSeconds(11 * 60));
        evaluator().evaluateAll(start.plusSeconds(12 * 60));

        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());
        verify(channels, atLeastOnce()).firstEmailChannelId(7L);
        verify(channels, never()).create(any(), any());
        verify(incidents, never()).openOrJoinPredefined(eq(8L), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any());
        XpPredefinedAlertState persisted = stateStore.get(key(7L, PredefinedAlertCatalog.CPU_USAGE, "i-1"));
        assertNotNull(persisted);
        assertEquals(42L, persisted.getActiveIncidentId());
        assertNotNull(persisted.getOccurrence3At());
    }

    @Test
    void acknowledgementSuppressesAndUnacknowledgeWaitsForTheNextQualifyingTrigger() {
        PredefinedAlertEvaluator evaluator = evaluator();
        evaluator.evaluateAll(start);
        evaluator.evaluateAll(start.plusSeconds(5 * 60));
        evaluator.evaluateAll(start.plusSeconds(10 * 60));
        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());

        incident.setState("ACKED");
        claimed.set(false); // even with an empty marker, the atomic claim rejects ACKED.
        evaluator.evaluateAll(start.plusSeconds(11 * 60));
        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());

        incident.setState("OPEN"); // IncidentService.unack performs only this transition and clears the marker.
        claimed.set(false);
        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());
        evaluator.evaluateAll(start.plusSeconds(12 * 60));
        verify(router, times(2)).routePredefined(eq(7L), eq(5L), any());
        evaluator.evaluateAll(start.plusSeconds(13 * 60));
        verify(router, times(2)).routePredefined(eq(7L), eq(5L), any());
    }

    @Test
    void existingCriticalCpuConventionQualifiesImmediately() {
        cpuIdle = 0.04; // 96% busy
        evaluator().evaluateAll(start);

        verify(router).routePredefined(eq(7L), eq(5L), argThat(n -> "CRITICAL".equals(n.severity())));
        assertEquals("CRITICAL", incident.getSeverity());
    }

    @Test
    void containerDownIsImmediateAndNonInfrastructureFactsAreIgnored() {
        when(changes.predefinedContainerFacts(anyLong(), any(), any())).thenReturn(List.of(
                new ChangeIntelligenceService.ContainerFact(start, "i-1", "ERROR", "Application error", "stack trace", "api", 1),
                new ChangeIntelligenceService.ContainerFact(start, "i-1", "CONTAINER_STOP", "Container worker stopped",
                        "No metrics for five minutes", "worker", 1)));

        evaluator().evaluateAll(start);

        verify(router, times(1)).routePredefined(eq(7L), eq(5L), argThat(n ->
                "CRITICAL".equals(n.severity()) && n.title().contains("Container down")));
        verify(incidents, never()).openOrJoinPredefined(anyLong(), anyString(), contains("error"), anyString(),
                anyString(), anyString(), anyString(), any());
    }

    @Test
    void existingAlertSchedulerInvokesTheOptionalPredefinedPipeline() {
        PredefinedAlertEvaluator predefined = mock(PredefinedAlertEvaluator.class);
        com.xammer.cloud.xampulse.repository.XpAlertRuleRepository rules = mock(com.xammer.cloud.xampulse.repository.XpAlertRuleRepository.class);
        when(rules.findAllEnabledForScheduler()).thenReturn(List.of());
        AlertEvaluator scheduler = new AlertEvaluator(rules,
                mock(com.xammer.cloud.xampulse.repository.XpAlertStateRepository.class), mock(ConditionEvaluator.class),
                mock(IncidentService.class), mock(IncidentCorrelator.class), mock(SilenceService.class),
                mock(NotificationRouter.class), mock(com.xammer.cloud.config.SchedulingEnvironmentConfig.class),
                new com.fasterxml.jackson.databind.ObjectMapper());
        scheduler.setPredefinedAlertEvaluator(predefined);

        scheduler.evaluateAll(start);

        verify(predefined).evaluateAll(start);
        scheduler.shutdown();
    }

    /** An evaluator reading the account's own predefined-alert settings (rows as the Rules tab saves them). */
    private PredefinedAlertEvaluator evaluator(com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting... rows) {
        com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository repo = mock(com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository.class);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(rows));
        PredefinedAlertEvaluator e = evaluator();
        e.setSettings(new PredefinedAlertSettingsService(repo, catalog, mock(com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard.class)));
        return e;
    }

    private static com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting setting(String key, boolean enabled, Double threshold, boolean email) {
        com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting s = new com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting();
        s.setCloudAccountId(7L);
        s.setConditionKey(key);
        s.setEnabled(enabled);
        s.setThreshold(threshold);
        s.setEmail(email);
        return s;
    }

    @Test
    void anAccountsThresholdIsTheOneEvaluated() {
        evaluator(setting(PredefinedAlertCatalog.CPU_USAGE, true, 80.0, true)).evaluateAll(start);
        org.mockito.ArgumentCaptor<com.xammer.cloud.xampulse.dto.XpAlertRule> rule = org.mockito.ArgumentCaptor.forClass(com.xammer.cloud.xampulse.dto.XpAlertRule.class);
        verify(conditions, atLeastOnce()).observe(eq(7L), rule.capture(), any());
        com.xammer.cloud.xampulse.dto.XpAlertRule cpu = rule.getAllValues().stream().filter(r -> "High CPU usage".equals(r.name())).findFirst().orElseThrow();
        assertEquals(0.2, cpu.condition().value(), 1e-9, "busy above 80% is idle below 0.20");
        com.xammer.cloud.xampulse.dto.XpAlertRule memory = rule.getAllValues().stream().filter(r -> "High memory usage".equals(r.name())).findFirst().orElseThrow();
        assertEquals(0.9, memory.condition().value(), 1e-9, "an alert the account did not change keeps its default");
    }

    @Test
    void aSwitchedOffPredefinedAlertIsNotEvaluatedAndEmailOffOpensTheIncidentWithoutMail() {
        PredefinedAlertEvaluator off = evaluator(setting(PredefinedAlertCatalog.CPU_USAGE, false, null, true));
        off.evaluateAll(start);
        off.evaluateAll(start.plusSeconds(5 * 60));
        off.evaluateAll(start.plusSeconds(10 * 60));
        verify(conditions, never()).observe(eq(7L), argThat(r -> r != null && "High CPU usage".equals(r.name())), any());
        verify(incidents, never()).openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());

        PredefinedAlertEvaluator quiet = evaluator(setting(PredefinedAlertCatalog.CPU_USAGE, true, null, false));
        quiet.evaluateAll(start);
        quiet.evaluateAll(start.plusSeconds(5 * 60));
        quiet.evaluateAll(start.plusSeconds(10 * 60));
        verify(incidents, atLeastOnce()).openOrJoinPredefined(eq(7L), anyString(), anyString(), eq(PredefinedAlertCatalog.CPU_USAGE), anyString(), anyString(), anyString(), any());
        verifyNoInteractions(router);
    }

    @Test
    void hostSignalHitsOpenIncidentsAndFollowTheAccountsSwitches() {
        PredefinedHostSignals signals = mock(PredefinedHostSignals.class);
        when(signals.read(eq(7L), any(), any(), any(), any())).thenAnswer(inv -> {
            java.util.function.Function<String, Boolean> on = inv.getArgument(2);
            return Boolean.TRUE.equals(on.apply(PredefinedAlertCatalog.EC2_EVENT))
                    ? List.of(new PredefinedHostSignals.Hit(PredefinedAlertCatalog.EC2_EVENT, "i-9", "EC2 notice: Spot interruption notice."))
                    : List.of();
        });
        PredefinedAlertEvaluator e = evaluator();
        e.setHostSignals(signals);
        e.evaluateAll(start);
        verify(incidents).openOrJoinPredefined(eq(7L), eq("HIGH"), eq("Spot interruption or scheduled maintenance"), eq(PredefinedAlertCatalog.EC2_EVENT),
                eq("i-9"), eq("i-9"), eq("EC2 notice: Spot interruption notice."), any());
        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any()); // a Spot notice opens at once, with its email

        clearInvocations(incidents);
        PredefinedAlertEvaluator off = evaluator(setting(PredefinedAlertCatalog.EC2_EVENT, false, null, true));
        off.setHostSignals(signals);
        off.evaluateAll(start.plusSeconds(60));
        verify(incidents, never()).openOrJoinPredefined(anyLong(), anyString(), anyString(), eq(PredefinedAlertCatalog.EC2_EVENT), anyString(), anyString(), anyString(), any());
    }

    @Test
    void incidentTextAndNotificationNameTheHost() {
        cpuIdle = 0.04; // 96% busy: opens at once
        HostNames names = mock(HostNames.class);
        when(names.nameOf(7L, "i-1")).thenReturn("web-prod-1");
        PredefinedAlertEvaluator e = evaluator();
        e.setHostNames(names);

        e.evaluateAll(start);

        verify(incidents).openOrJoinPredefined(eq(7L), anyString(), anyString(), eq(PredefinedAlertCatalog.CPU_USAGE),
                eq("i-1"), eq("i-1"), contains("on web-prod-1 (i-1)"), any());
        verify(router).routePredefined(eq(7L), eq(5L), argThat(n -> "web-prod-1".equals(n.hostName())
                && "i-1".equals(n.instanceId()) && n.body().contains("on web-prod-1 (i-1)")));
    }

    @Test
    void hostSignalTextWithoutTheId_isKeptAndTheNotificationStillCarriesTheName() {
        PredefinedHostSignals signals = mock(PredefinedHostSignals.class);
        when(signals.read(eq(7L), any(), any(), any(), any())).thenReturn(List.of(
                new PredefinedHostSignals.Hit(PredefinedAlertCatalog.EC2_EVENT, "i-9", "EC2 notice: Spot interruption notice.")));
        HostNames names = mock(HostNames.class);
        when(names.nameOf(7L, "i-9")).thenReturn("batch-7");
        PredefinedAlertEvaluator e = evaluator();
        e.setHostSignals(signals);
        e.setHostNames(names);

        e.evaluateAll(start);

        verify(incidents).openOrJoinPredefined(eq(7L), anyString(), anyString(), eq(PredefinedAlertCatalog.EC2_EVENT),
                eq("i-9"), eq("i-9"), eq("EC2 notice: Spot interruption notice."), any());
        verify(router).routePredefined(eq(7L), eq(5L), argThat(n -> "batch-7".equals(n.hostName())));
    }

    /** An evaluator whose CPU alert has its own recipients, {"userIds":[1],"emails":["ops@company.com"]}. */
    private PredefinedAlertEvaluator evaluatorWithChosenRecipients() {
        com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting own = setting(PredefinedAlertCatalog.CPU_USAGE, true, null, true);
        own.setEmailRecipientsEnc("{\"userIds\":[1],\"emails\":[\"ops@company.com\"]}");
        com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository repo = mock(com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository.class);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(own));
        PredefinedAlertSettingsService settings = new PredefinedAlertSettingsService(repo, catalog, mock(com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard.class));
        settings.setRecipients(new AlertRecipientService(mock(com.xammer.cloud.repository.UserRepository.class),
                mock(com.xammer.cloud.repository.UserCloudAccountAccessRepository.class), mock(com.xammer.cloud.repository.CloudAccountRepository.class),
                mock(com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard.class), new com.fasterxml.jackson.databind.ObjectMapper()));
        PredefinedAlertEvaluator e = evaluator();
        e.setSettings(settings);
        return e;
    }

    private static final com.xammer.cloud.xampulse.dto.XpEmailRecipients CHOSEN =
            new com.xammer.cloud.xampulse.dto.XpEmailRecipients(List.of(1L), List.of("ops@company.com"));

    @Test
    void recipientsChosenForAnAlertGetItsEmailInsteadOfTheAccountAlertEmail() {
        cpuIdle = 0.04; // 96% busy: opens at once
        when(router.recipientAddresses(7L, CHOSEN)).thenReturn(List.of("akshay@gmail.com", "ops@company.com"));

        evaluatorWithChosenRecipients().evaluateAll(start);

        verify(router, times(1)).routePredefinedTo(eq(List.of("akshay@gmail.com", "ops@company.com")), argThat(n -> "CRITICAL".equals(n.severity())));
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
        verify(incidents, times(1)).claimPredefinedEmail(eq(7L), eq(42L), any());
    }

    @Test
    void withoutChosenRecipientsThePrimaryUserGetsTheEmailInsteadOfTheAccountAlertEmail() {
        cpuIdle = 0.04; // 96% busy: opens at once
        when(router.primaryAddresses(7L)).thenReturn(List.of("boss@company.com"));

        evaluator().evaluateAll(start);

        verify(router, times(1)).routePredefinedTo(eq(List.of("boss@company.com")), argThat(n -> "CRITICAL".equals(n.severity())));
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
        verify(incidents, times(1)).claimPredefinedEmail(eq(7L), eq(42L), any());
    }

    @Test
    void aChosenListWhoseMembersAllLostTheAccountSendsNothing_notThePrimaryUsersDefault() {
        cpuIdle = 0.04; // 96% busy: opens at once
        when(router.recipientAddresses(7L, CHOSEN)).thenReturn(List.of());
        when(router.primaryAddresses(7L)).thenReturn(List.of("boss@company.com"));

        evaluatorWithChosenRecipients().evaluateAll(start);

        verify(router, never()).routePredefinedTo(any(), any());
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
        verify(incidents, never()).claimPredefinedEmail(anyLong(), anyLong(), any());
    }

    private PredefinedAlertEvaluator evaluator() {
        return new PredefinedAlertEvaluator(configs, catalog, conditions, changes, states,
                new PredefinedAlertStateMachine(), incidents, channels, router);
    }

    private static String key(Long accountId, String condition, String resource) {
        return accountId + "|" + condition + "|" + resource;
    }
}
