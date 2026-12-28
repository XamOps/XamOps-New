package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.event.XpIncidentOpenedEvent;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/** Crypto mining through the predefined pipeline: its own incident at once, default on, switch-off, recovery, accounts apart. */
class CryptoMiningEvaluatorTest {
    private final Instant start = Instant.parse("2026-02-01T10:00:00Z");
    private static final String TEXT = "Possible crypto mining on i-1: process xmrig (no service; new on this host) has used 3.9 CPU cores"
            + " (97% of the server) since 09:45 UTC. Rule matched: known miner name with sustained CPU.";
    private static final String CONTEXT = " Server CPU was 97% busy over the last 15 minutes against 12% at the same time yesterday.";
    private static final String HEALTHY = "No crypto mining signs on i-1 any more: no miner process, no mining pool connection and no sustained"
            + " unexplained CPU.";
    private XpAccountConfigRepository configs;
    private ConditionEvaluator conditions;
    private ChangeIntelligenceService changes;
    private XpPredefinedAlertStateRepository states;
    private IncidentService incidents;
    private ChannelService channels;
    private NotificationRouter router;
    private PredefinedAlertCatalog catalog;
    private CryptoMiningSignals crypto;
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
        crypto = mock(CryptoMiningSignals.class);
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
        when(incidents.openOrJoinOwnPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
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
        when(crypto.context(anyLong(), anyString(), any())).thenReturn(CONTEXT);
        reading7 = mining(start);
        when(crypto.read(anyLong(), any(), any())).thenAnswer(invocation ->
                (Long) invocation.getArgument(0) == 7L ? reading7 : new AppSignals.Reading(List.of(), Map.of(), Set.of(PredefinedAlertCatalog.CRYPTO_MINING)));
    }
    private static AppSignals.Reading mining(Instant firstSeen) {
        return new AppSignals.Reading(List.of(new AppSignals.Hit(PredefinedAlertCatalog.CRYPTO_MINING, "i-1|mining", "i-1", TEXT, firstSeen, true)),
                Map.of(), Set.of(PredefinedAlertCatalog.CRYPTO_MINING));
    }
    private static AppSignals.Reading clean() {
        return new AppSignals.Reading(List.of(), Map.of(AppSignals.healthKey(PredefinedAlertCatalog.CRYPTO_MINING, "i-1|mining"), HEALTHY),
                Set.of(PredefinedAlertCatalog.CRYPTO_MINING));
    }
    private PredefinedAlertEvaluator evaluator(IncidentService incidents, XpPredefinedAlertSetting... rows) {
        PredefinedAlertEvaluator e = new PredefinedAlertEvaluator(configs, catalog, conditions, changes, states,
                new PredefinedAlertStateMachine(), incidents, channels, router);
        e.setCryptoMiningSignals(crypto);
        XpPredefinedAlertSettingRepository repo = mock(XpPredefinedAlertSettingRepository.class);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(rows));
        e.setSettings(new PredefinedAlertSettingsService(repo, catalog, mock(XamPulseAccessGuard.class)));
        return e;
    }
    @Test
    void aHitOpensItsOwnCriticalIncidentAtOnceWithEvidenceAndNextStepsAndOnlyOnce() {
        PredefinedAlertEvaluator evaluator = evaluator(incidents);
        evaluator.evaluateAll(start);
        verify(incidents, times(1)).openOrJoinOwnPredefined(eq(7L), eq("CRITICAL"), eq("Possible crypto mining on i-1"), eq("crypto_mining"),
                eq("i-1|mining"), eq("i-1"), eq(TEXT + CONTEXT + CryptoMiningCatalog.NEXT_STEPS), eq(start));
        verify(incidents, never()).openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        verify(crypto).context(7L, "i-1", start);
        assertEquals(42L, stateStore.get(key(7L, "crypto_mining", "i-1|mining")).getActiveIncidentId());
        // the same hit (same first-seen time) a minute later adds nothing
        evaluator.evaluateAll(start.plusSeconds(60));
        verify(incidents, times(1)).openOrJoinOwnPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        verify(crypto, times(1)).context(anyLong(), anyString(), any());
    }
    @Test
    void itIsOnByDefaultAndASettingsRowSwitchesItOff() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.function.Function<String, Boolean>> on = ArgumentCaptor.forClass(java.util.function.Function.class);
        evaluator(incidents).evaluateAll(start);
        verify(crypto, atLeastOnce()).read(eq(7L), any(), on.capture());
        assertTrue(on.getValue().apply("crypto_mining"), "on without a settings row");
        stateStore.clear();
        reset(incidents);
        XpPredefinedAlertSetting off = new XpPredefinedAlertSetting();
        off.setCloudAccountId(7L);
        off.setConditionKey(PredefinedAlertCatalog.CRYPTO_MINING);
        off.setEnabled(false);
        off.setEmail(true);
        IncidentAutoResolver resolver = mock(IncidentAutoResolver.class);
        PredefinedAlertEvaluator switchedOff = evaluator(incidents, off);
        switchedOff.setIncidentAutoResolver(resolver);
        switchedOff.evaluateAll(start.plusSeconds(60));
        assertTrue(stateStore.isEmpty(), "switched off: not even counted");
        verifyNoInteractions(incidents);
        ArgumentCaptor<IncidentAutoResolver.PredefinedHealth> health = ArgumentCaptor.forClass(IncidentAutoResolver.PredefinedHealth.class);
        verify(resolver).recordPredefinedHealth(eq(7L), health.capture(), any());
        assertTrue(health.getValue().switchedOff.contains(PredefinedAlertCatalog.CRYPTO_MINING));
    }
    @Test
    void aCleanHostRecordsOneRecoveryAndClearsTheIncident() {
        PredefinedAlertEvaluator evaluator = evaluator(incidents);
        evaluator.evaluateAll(start);
        reading7 = clean();
        evaluator.evaluateAll(start.plusSeconds(60));
        evaluator.evaluateAll(start.plusSeconds(120));
        verify(incidents, times(1)).recordPredefinedRecovery(7L, 42L, HEALTHY);
        XpPredefinedAlertState state = stateStore.get(key(7L, "crypto_mining", "i-1|mining"));
        assertNull(state.getActiveIncidentId());
        assertNull(state.getOccurrence1At());
    }
    @Test
    void anotherAccountNeverGetsTheseHitsOrRecoveries() {
        PredefinedAlertEvaluator evaluator = evaluator(incidents);
        evaluator.evaluateAll(start);
        reading7 = clean();
        evaluator.evaluateAll(start.plusSeconds(60));
        verify(crypto, atLeastOnce()).read(eq(8L), any(), any());
        verify(incidents, never()).openOrJoinOwnPredefined(eq(8L), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        verify(incidents, never()).recordPredefinedRecovery(eq(8L), anyLong(), anyString());
        verify(crypto, never()).context(eq(8L), anyString(), any());
        assertTrue(stateStore.keySet().stream().noneMatch(k -> k.startsWith("8|")));
    }
    @Test
    void firesRecoversAutoResolvesAndAReturningMinerOpensANewIncident() {
        InMemoryIncidents mem = new InMemoryIncidents();
        IncidentAutoResolver resolver = new IncidentAutoResolver(configs, mem.repo,
                mock(com.xammer.cloud.xampulse.repository.XpAlertRuleRepository.class),
                mock(com.xammer.cloud.xampulse.repository.XpAlertStateRepository.class), states, mem.service, catalog, true, "15m");
        PredefinedAlertEvaluator evaluator = evaluator(mem.service);
        evaluator.setIncidentAutoResolver(resolver);
        evaluator.evaluateAll(start);
        resolver.resolveAll(start);
        assertEquals(1, mem.stored.size());
        XpIncident first = mem.stored.get(0);
        assertEquals("OPEN", first.getState());
        assertEquals("Possible crypto mining on i-1", first.getTitle());
        assertEquals("CRITICAL", first.getSeverity());
        reading7 = clean();
        for (int m = 1; m <= 15; m++) {
            evaluator.evaluateAll(start.plus(Duration.ofMinutes(m)));
            resolver.resolveAll(start.plus(Duration.ofMinutes(m)));
        }
        assertEquals("OPEN", first.getState(), "clean for 14 minutes only");
        assertTrue(mem.eventsOf(first.getId()).stream().anyMatch(e -> "RECOVERED".equals(e.getKind()) && HEALTHY.equals(e.getPayloadJson())));
        evaluator.evaluateAll(start.plus(Duration.ofMinutes(16)));
        resolver.resolveAll(start.plus(Duration.ofMinutes(16)));
        assertEquals("RESOLVED", first.getState());
        // the miner comes back: a new first-seen time, no open crypto incident, so a second incident opens
        reading7 = mining(start.plus(Duration.ofMinutes(20)));
        evaluator.evaluateAll(start.plus(Duration.ofMinutes(20)));
        assertEquals(2, mem.stored.size());
        XpIncident second = mem.stored.get(1);
        assertNotEquals(first.getId(), second.getId());
        assertEquals("OPEN", second.getState());
        assertEquals("RESOLVED", first.getState());
        verify(mem.publisher, times(2)).publishEvent(any(XpIncidentOpenedEvent.class));
    }
    private static String key(Long accountId, String condition, String resource) {
        return accountId + "|" + condition + "|" + resource;
    }
}
