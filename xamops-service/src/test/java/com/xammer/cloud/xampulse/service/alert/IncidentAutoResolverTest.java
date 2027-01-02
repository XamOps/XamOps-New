package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAlertRule;
import com.xammer.cloud.xampulse.domain.XpAlertState;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAlertRuleRepository;
import com.xammer.cloud.xampulse.repository.XpAlertStateRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
class IncidentAutoResolverTest {
    private static final String TEXT = "Auto-resolved: all alerts recovered and stayed clear for 15 min";
    private final Instant now = Instant.parse("2026-02-01T10:00:30Z");
    private InMemoryIncidents mem;
    private XpAlertRuleRepository rules;
    private XpAlertStateRepository alertStates;
    private XpPredefinedAlertStateRepository predefinedStates;
    private XpAccountConfigRepository configs;
    private final Map<Long, Long> ruleOwner = new HashMap<>();
    private final List<XpAlertState> alertRows = new ArrayList<>();
    private final List<XpPredefinedAlertState> predefinedRows = new ArrayList<>();
    private final AtomicLong rowIds = new AtomicLong();
    private final AtomicLong incidentIds = new AtomicLong(100);

    @BeforeEach
    void setUp() {
        mem = new InMemoryIncidents();
        rules = mock(XpAlertRuleRepository.class);
        alertStates = mock(XpAlertStateRepository.class);
        predefinedStates = mock(XpPredefinedAlertStateRepository.class);
        configs = mock(XpAccountConfigRepository.class);
        when(rules.findByIdAndCloudAccountId(anyLong(), anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            Long account = inv.getArgument(1);
            if (!account.equals(ruleOwner.get(id))) {
                return Optional.empty();
            }
            XpAlertRule r = new XpAlertRule();
            r.setId(id);
            r.setCloudAccountId(account);
            return Optional.of(r);
        });
        when(alertStates.findByRuleId(anyLong())).thenAnswer(inv -> alertRows.stream()
                .filter(r -> r.getRuleId().equals(inv.getArgument(0))).toList());
        when(predefinedStates.findByCloudAccountId(anyLong())).thenAnswer(inv -> predefinedRows.stream()
                .filter(r -> r.getCloudAccountId().equals(inv.getArgument(0))).toList());
        when(predefinedStates.save(any(XpPredefinedAlertState.class))).thenAnswer(inv -> inv.getArgument(0));
        XpAccountConfig seven = new XpAccountConfig();
        seven.setCloudAccountId(7L);
        XpAccountConfig eight = new XpAccountConfig();
        eight.setCloudAccountId(8L);
        when(configs.findAll()).thenReturn(List.of(seven, eight));
    }

    private IncidentAutoResolver resolver(boolean enabled, String hold) {
        return new IncidentAutoResolver(configs, mem.repo, rules, alertStates, predefinedStates, mem.service,
                new PredefinedAlertCatalog(new HealthScoreService()), enabled, hold);
    }

    private IncidentAutoResolver resolver() {
        return resolver(true, "15m");
    }

    private XpIncident incident(Long account, String origin, String state, List<Long> ruleIds, List<String> hosts,
                                List<String> conditionKeys, List<String> resourceKeys, Instant openedAt) {
        IncidentService.Summary s = new IncidentService.Summary();
        s.ruleIds.addAll(ruleIds);
        s.instanceIds.addAll(hosts);
        s.conditionKeys.addAll(conditionKeys);
        s.resourceKeys.addAll(resourceKeys);
        XpIncident i = new XpIncident();
        i.setId(incidentIds.incrementAndGet());
        i.setCloudAccountId(account);
        i.setOrigin(origin);
        i.setState(state);
        i.setTitle("t");
        i.setSeverity("HIGH");
        i.setOpenedAt(openedAt);
        try {
            i.setSummaryJson(mem.mapper.writeValueAsString(s));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        mem.stored.add(i);
        return i;
    }

    private XpIncident ruleIncident(String state, List<Long> ruleIds, List<String> hosts) {
        return incident(7L, "RULE", state, ruleIds, hosts, List.of(), List.of(), now.minus(Duration.ofHours(3)));
    }

    private XpIncident predefinedIncident(Long account, List<String> keys, List<String> resources, String host) {
        return incident(account, "PREDEFINED", "OPEN", List.of(), List.of(host), keys, resources, now.minus(Duration.ofHours(3)));
    }

    private XpAlertState alert(Long ruleId, String group, String state, Duration ago) {
        XpAlertState s = new XpAlertState();
        s.setRuleId(ruleId);
        s.setGroupKey(group);
        s.setState(state);
        s.setSince(now.minus(ago));
        alertRows.add(s);
        return s;
    }

    private XpPredefinedAlertState row(Long account, String key, String resource, String host, Instant lastSignal, Instant recoveredAt) {
        XpPredefinedAlertState r = new XpPredefinedAlertState();
        r.setId(rowIds.incrementAndGet());
        r.setCloudAccountId(account);
        r.setConditionKey(key);
        r.setResourceKey(resource);
        r.setInstanceId(host);
        r.setLastSignalAt(lastSignal);
        r.setRecoveredAt(recoveredAt);
        predefinedRows.add(r);
        return r;
    }

    private long resolves(XpIncident i) {
        return mem.eventsOf(i.getId()).stream().filter(e -> "RESOLVE".equals(e.getKind())).count();
    }

    @Test
    void aRuleIncidentResolvesOnceItsAlertStayedClearForTheHold() {
        ruleOwner.put(10L, 7L);
        XpIncident i = ruleIncident("OPEN", List.of(10L), List.of("i-1"));
        alert(10L, "i-1", "OK", Duration.ofMinutes(16));
        assertEquals(1, resolver().resolveAll(now));
        assertEquals("RESOLVED", i.getState());
        assertEquals(now, i.getResolvedAt());
        assertEquals(TEXT, mem.eventsOf(i.getId()).get(0).getPayloadJson());
        assertEquals("RESOLVE", mem.eventsOf(i.getId()).get(0).getKind());
    }

    @Test
    void clearForLessThanTheHoldStaysOpen() {
        ruleOwner.put(10L, 7L);
        XpIncident i = ruleIncident("OPEN", List.of(10L), List.of("i-1"));
        alert(10L, "i-1", "RESOLVED", Duration.ofMinutes(14));
        assertEquals(0, resolver().resolveAll(now));
        assertEquals("OPEN", i.getState());
        assertTrue(mem.eventsOf(i.getId()).isEmpty());
    }

    @Test
    void aReFireWithinTheHoldRestartsIt() {
        ruleOwner.put(10L, 7L);
        XpIncident i = ruleIncident("OPEN", List.of(10L), List.of("i-1"));
        XpAlertState s = alert(10L, "i-1", "OK", Duration.ofMinutes(10));
        IncidentAutoResolver r = resolver();
        // fires again 10 min into the hold, then recovers at now
        s.setState("FIRING");
        s.setSince(now.minus(Duration.ofMinutes(1)));
        assertEquals(0, r.resolveAll(now));
        s.setState("RESOLVED");
        s.setSince(now);
        assertEquals(0, r.resolveAll(now.plus(Duration.ofMinutes(10))), "only 10 min since the new recovery");
        assertEquals("OPEN", i.getState());
        assertEquals(1, r.resolveAll(now.plus(Duration.ofMinutes(15))));
        assertEquals("RESOLVED", i.getState());
    }

    @Test
    void aMultiConditionIncidentResolvesOnlyWhenEveryConditionIsClear() {
        ruleOwner.put(10L, 7L);
        ruleOwner.put(20L, 7L);
        XpIncident rule = ruleIncident("OPEN", List.of(10L, 20L), List.of("i-1", "i-2"));
        alert(10L, "i-1", "OK", Duration.ofMinutes(30));
        XpAlertState other = alert(10L, "i-2|/", "FIRING", Duration.ofMinutes(30));
        alert(20L, "i-1", "OK", Duration.ofMinutes(30));
        alert(10L, "i-9", "FIRING", Duration.ofMinutes(30)); // another host, not in this incident
        IncidentAutoResolver r = resolver();
        assertEquals(0, r.resolveAll(now), "one host of rule 10 still firing");
        other.setState("OK");
        other.setSince(now.minus(Duration.ofMinutes(15)));
        assertEquals(1, r.resolveAll(now));
        assertEquals("RESOLVED", rule.getState());

        XpIncident predefined = predefinedIncident(7L, List.of(PredefinedAlertCatalog.CPU_USAGE, PredefinedAlertCatalog.DISK_PRESSURE),
                List.of("i-3", "i-3|/"), "i-3");
        row(7L, PredefinedAlertCatalog.CPU_USAGE, "i-3", "i-3", now.minus(Duration.ofHours(1)), now.minus(Duration.ofMinutes(40)));
        XpPredefinedAlertState disk = row(7L, PredefinedAlertCatalog.DISK_PRESSURE, "i-3|/", "i-3", now.minus(Duration.ofMinutes(1)), null);
        assertEquals(0, r.resolveAll(now), "disk has not recovered");
        disk.setRecoveredAt(now.minus(Duration.ofMinutes(5)));
        assertEquals(0, r.resolveAll(now), "disk clear only 5 min");
        disk.setRecoveredAt(now.minus(Duration.ofMinutes(15)));
        assertEquals(1, r.resolveAll(now));
        assertEquals("RESOLVED", predefined.getState());
        assertEquals(TEXT, mem.eventsOf(predefined.getId()).get(0).getPayloadJson());
    }

    @Test
    void acknowledgedAndSnoozedIncidentsAutoResolveAndSaySo() {
        ruleOwner.put(10L, 7L);
        alert(10L, "i-1", "OK", Duration.ofMinutes(20));
        XpIncident acked = ruleIncident("ACKED", List.of(10L), List.of("i-1"));
        acked.setAckBy("alice");
        XpIncident ackedNoName = ruleIncident("ACKED", List.of(10L), List.of("i-1"));
        XpIncident snoozed = ruleIncident("SNOOZED", List.of(10L), List.of("i-1"));
        snoozed.setSnoozedUntil(now.plus(Duration.ofHours(2)));
        assertEquals(3, resolver().resolveAll(now));
        assertEquals("RESOLVED", acked.getState());
        assertEquals(TEXT + " (it had been acknowledged by alice)", mem.eventsOf(acked.getId()).get(0).getPayloadJson());
        assertEquals(TEXT + " (it had been acknowledged)", mem.eventsOf(ackedNoName.getId()).get(0).getPayloadJson());
        assertEquals("RESOLVED", snoozed.getState());
        assertEquals(TEXT + " (it had been snoozed)", mem.eventsOf(snoozed.getId()).get(0).getPayloadJson());
    }

    @Test
    void aManuallyResolvedIncidentIsLeftAsItIs() {
        ruleOwner.put(10L, 7L);
        alert(10L, "i-1", "OK", Duration.ofMinutes(20));
        XpIncident resolved = ruleIncident("RESOLVED", List.of(10L), List.of("i-1"));
        Instant by = now.minus(Duration.ofHours(1));
        resolved.setResolvedAt(by);
        assertEquals(0, resolver().resolveAll(now));
        assertEquals(by, resolved.getResolvedAt());
        assertTrue(mem.eventsOf(resolved.getId()).isEmpty());
    }

    @Test
    void incidentsWithoutRecoverableConditionsStayOpen() {
        XpIncident deletedRule = ruleIncident("OPEN", List.of(99L), List.of("i-1"));
        alert(99L, "i-1", "OK", Duration.ofHours(2)); // rows of a rule the account no longer has
        ruleOwner.put(10L, 7L);
        XpIncident noRows = ruleIncident("OPEN", List.of(10L), List.of("i-5"));
        XpIncident noRules = ruleIncident("OPEN", List.of(), List.of("i-1"));
        XpIncident errorRow = ruleIncident("OPEN", List.of(11L), List.of("i-6"));
        ruleOwner.put(11L, 7L);
        alert(11L, "i-6", "ERROR", Duration.ofHours(2));
        XpIncident pending = ruleIncident("OPEN", List.of(12L), List.of("i-7"));
        ruleOwner.put(12L, 7L);
        alert(12L, "i-7", "PENDING", Duration.ofHours(2));
        XpIncident predefinedNoRows = predefinedIncident(7L, List.of(PredefinedAlertCatalog.CPU_USAGE), List.of("i-8"), "i-8");
        XpIncident predefinedNoKeys = predefinedIncident(7L, List.of(), List.of(), "i-8");
        XpIncident other = incident(7L, "MANUAL", "OPEN", List.of(), List.of("i-1"), List.of(), List.of(), now.minus(Duration.ofDays(1)));
        assertEquals(0, resolver().resolveAll(now));
        for (XpIncident i : List.of(deletedRule, noRows, noRules, errorRow, pending, predefinedNoRows, predefinedNoKeys, other)) {
            assertEquals("OPEN", i.getState());
        }
    }

    @Test
    void oneAccountsRecoveriesNeverResolveAnotherAccountsIncident() {
        ruleOwner.put(10L, 8L); // rule 10 belongs to account 8
        alert(10L, "i-1", "OK", Duration.ofHours(1));
        XpIncident sevenRule = ruleIncident("OPEN", List.of(10L), List.of("i-1"));
        XpIncident sevenPredefined = predefinedIncident(7L, List.of(PredefinedAlertCatalog.CPU_USAGE), List.of("i-1"), "i-1");
        row(7L, PredefinedAlertCatalog.CPU_USAGE, "i-1", "i-1", now.minus(Duration.ofMinutes(1)), null);
        row(8L, PredefinedAlertCatalog.CPU_USAGE, "i-1", "i-1", now.minus(Duration.ofHours(1)), now.minus(Duration.ofMinutes(40)));
        IncidentAutoResolver r = resolver();
        assertEquals(0, r.resolveAll(now));
        assertEquals("OPEN", sevenRule.getState());
        assertEquals("OPEN", sevenPredefined.getState());

        IncidentAutoResolver.PredefinedHealth h = new IncidentAutoResolver.PredefinedHealth();
        h.healthy.add(AppSignals.healthKey(PredefinedAlertCatalog.CPU_USAGE, "i-1"));
        // a store that returned another account's row must still not touch it
        when(predefinedStates.findByCloudAccountId(9L)).thenReturn(List.copyOf(predefinedRows));
        r.recordPredefinedHealth(9L, h, now);
        r.recordPredefinedHealth(8L, h, now);
        verify(predefinedStates, never()).save(any());
        assertNull(predefinedRows.get(0).getRecoveredAt(), "account 7's row is untouched");
    }

    @Test
    void longOpenIncidentsResolveInOneSweepWithoutStartingInvestigationsOrSending() {
        ruleOwner.put(10L, 7L);
        alert(10L, "i-1", "OK", Duration.ofDays(20));
        List<XpIncident> old = new ArrayList<>();
        for (int n = 0; n < 20; n++) {
            old.add(incident(7L, "RULE", n % 3 == 0 ? "ACKED" : "OPEN", List.of(10L), List.of("i-1"), List.of(), List.of(),
                    now.minus(Duration.ofDays(30))));
        }
        assertEquals(20, resolver().resolveAll(now));
        old.forEach(i -> assertEquals("RESOLVED", i.getState()));
        verifyNoInteractions(mem.publisher);
    }

    @Test
    void healthEvidenceFollowsEachKindsRule() {
        Instant earlier = now.minus(Duration.ofMinutes(3));
        XpPredefinedAlertState cpu = row(7L, PredefinedAlertCatalog.CPU_USAGE, "i-1", "i-1", earlier, null);
        XpPredefinedAlertState memory = row(7L, PredefinedAlertCatalog.MEMORY_USAGE, "i-1", "i-1", earlier, null);
        XpPredefinedAlertState port = row(7L, PredefinedAlertCatalog.PORT_STOPPED, "i-1|443", "i-1", earlier, null);
        XpPredefinedAlertState load = row(7L, PredefinedAlertCatalog.LOAD_PER_CORE, "i-1", "i-1", earlier, null);
        XpPredefinedAlertState loadDeadHost = row(7L, PredefinedAlertCatalog.LOAD_PER_CORE, "i-2", "i-2", earlier, null);
        XpPredefinedAlertState loadHitNow = row(7L, PredefinedAlertCatalog.FILE_HANDLES, "i-1", "i-1", now, null);
        XpPredefinedAlertState containerBack = row(7L, PredefinedAlertCatalog.CONTAINER_DOWN, "i-1|api", "i-1", earlier, null);
        XpPredefinedAlertState containerStill = row(7L, PredefinedAlertCatalog.CONTAINER_DOWN, "i-1|worker", "i-1", earlier, null);
        XpPredefinedAlertState containerAged = row(7L, PredefinedAlertCatalog.CONTAINER_DOWN, "i-1|old", "i-1",
                now.minus(Duration.ofMinutes(11)), null);
        Instant before = now.minus(Duration.ofMinutes(30));
        XpPredefinedAlertState already = row(7L, PredefinedAlertCatalog.DISK_PRESSURE, "i-1|/", "i-1", earlier, before);
        XpPredefinedAlertState heartbeat = row(7L, PredefinedAlertCatalog.HOST_UNREACHABLE, "i-1", "i-1", earlier, null);
        IncidentAutoResolver.PredefinedHealth h = new IncidentAutoResolver.PredefinedHealth();
        h.healthy.add(AppSignals.healthKey(PredefinedAlertCatalog.CPU_USAGE, "i-1"));
        h.healthy.add(AppSignals.healthKey(PredefinedAlertCatalog.PORT_STOPPED, "i-1|443"));
        h.healthy.add(AppSignals.healthKey(PredefinedAlertCatalog.HOST_UNREACHABLE, "i-1"));
        h.healthy.add(AppSignals.healthKey(PredefinedAlertCatalog.DISK_PRESSURE, "i-1|/"));
        h.liveHosts.add("i-1");
        h.hostSignalsRead.add(PredefinedAlertCatalog.LOAD_PER_CORE);
        h.hostSignalsRead.add(PredefinedAlertCatalog.FILE_HANDLES);
        h.containerScanRead = true;
        h.stoppedContainers.add("i-1|worker");
        resolver().recordPredefinedHealth(7L, h, now);
        assertEquals(now, cpu.getRecoveredAt(), "healthy reading");
        assertNull(memory.getRecoveredAt(), "no healthy reading: no evidence");
        assertEquals(now, port.getRecoveredAt(), "detector judged it healthy");
        assertEquals(now, load.getRecoveredAt(), "quiet key, not hit, host live");
        assertNull(loadDeadHost.getRecoveredAt(), "quiet key on a host without a heartbeat");
        assertNull(loadHitNow.getRecoveredAt(), "hit this minute");
        assertEquals(now, containerBack.getRecoveredAt(), "the stop is no longer reported");
        assertNull(containerStill.getRecoveredAt(), "still stopped");
        assertNull(containerAged.getRecoveredAt(), "aged out of the scan: no evidence");
        assertEquals(before, already.getRecoveredAt(), "an earlier recovery is kept");
        assertEquals(now, heartbeat.getRecoveredAt(), "host down recovers when data returns");
    }

    @Test
    void quietKeysNeedTheReadThatWouldHaveReportedThem() {
        Instant earlier = now.minus(Duration.ofMinutes(3));
        XpPredefinedAlertState load = row(7L, PredefinedAlertCatalog.LOAD_PER_CORE, "i-1", "i-1", earlier, null);
        XpPredefinedAlertState restarting = row(7L, PredefinedAlertCatalog.CONTAINER_RESTARTING, "i-1|api", "i-1", earlier, null);
        XpPredefinedAlertState container = row(7L, PredefinedAlertCatalog.CONTAINER_DOWN, "i-1|api", "i-1", earlier, null);
        XpPredefinedAlertState signalled = row(7L, PredefinedAlertCatalog.CONNTRACK_FULL, "i-1", "i-1", earlier, null);
        XpPredefinedAlertState switchedOff = row(7L, PredefinedAlertCatalog.MEMORY_USAGE, "i-1", "i-1", earlier, null);
        IncidentAutoResolver.PredefinedHealth h = new IncidentAutoResolver.PredefinedHealth();
        h.liveHosts.add("i-1");
        h.signalled.add(AppSignals.healthKey(PredefinedAlertCatalog.CONNTRACK_FULL, "i-1"));
        h.switchedOff.add(PredefinedAlertCatalog.MEMORY_USAGE);
        resolver().recordPredefinedHealth(7L, h, now);
        assertNull(load.getRecoveredAt(), "host signals were not read");
        assertNull(restarting.getRecoveredAt(), "container scan was not read");
        assertNull(container.getRecoveredAt(), "container scan was not read");
        assertNull(signalled.getRecoveredAt(), "breached this minute, even if not accepted");
        assertEquals(now, switchedOff.getRecoveredAt(), "switched off and not hit on a live host");
    }

    @Test
    void aCloudWatchAlarmStillInAlarmIsNeverMarkedRecoveredByHostHealth() {
        Instant earlier = now.minus(Duration.ofMinutes(3));
        XpPredefinedAlertState alarm = row(7L, PredefinedAlertCatalog.CLOUDWATCH_ALARM,
                "arn:aws:cloudwatch:ap-south-1:123456789012:alarm:Prod-Swap-WARNING-20", "i-1", earlier, null);
        IncidentAutoResolver.PredefinedHealth h = new IncidentAutoResolver.PredefinedHealth();
        h.liveHosts.add("i-1");
        h.hostSignalsRead.add(PredefinedAlertCatalog.CLOUDWATCH_ALARM);
        h.containerScanRead = true;
        resolver().recordPredefinedHealth(7L, h, now);
        assertNull(alarm.getRecoveredAt(), "only the alarm's own OK recovers it");
        h.switchedOff.add(PredefinedAlertCatalog.CLOUDWATCH_ALARM);
        resolver().recordPredefinedHealth(7L, h, now);
        assertNull(alarm.getRecoveredAt(), "switching the alert off does not recover an alarm still in ALARM");
    }
    @Test
    void aQuietKeyWhoseOwnCheckFailedGetsNoEvidence() {
        Instant earlier = now.minus(Duration.ofMinutes(3));
        XpPredefinedAlertState heap = row(7L, PredefinedAlertCatalog.JVM_HEAP, "i-1|jvm", "i-1", earlier, null);
        XpPredefinedAlertState load = row(7L, PredefinedAlertCatalog.LOAD_PER_CORE, "i-1", "i-1", earlier, null);
        IncidentAutoResolver.PredefinedHealth h = new IncidentAutoResolver.PredefinedHealth();
        h.liveHosts.add("i-1");
        h.hostSignalsRead.add(PredefinedAlertCatalog.LOAD_PER_CORE); // the heap check failed, the load check completed
        resolver().recordPredefinedHealth(7L, h, now);
        assertNull(heap.getRecoveredAt(), "its own check failed: not proof of health");
        assertEquals(now, load.getRecoveredAt(), "its own check completed without a hit");
    }
    @Test
    void switchedOffResolvesNothingAndMarksNothing() {
        ruleOwner.put(10L, 7L);
        XpIncident i = ruleIncident("OPEN", List.of(10L), List.of("i-1"));
        alert(10L, "i-1", "OK", Duration.ofHours(1));
        XpPredefinedAlertState cpu = row(7L, PredefinedAlertCatalog.CPU_USAGE, "i-1", "i-1", now.minus(Duration.ofMinutes(3)), null);
        IncidentAutoResolver.PredefinedHealth h = new IncidentAutoResolver.PredefinedHealth();
        h.healthy.add(AppSignals.healthKey(PredefinedAlertCatalog.CPU_USAGE, "i-1"));
        IncidentAutoResolver off = resolver(false, "15m");
        off.recordPredefinedHealth(7L, h, now);
        assertEquals(0, off.resolveAll(now));
        assertEquals("OPEN", i.getState());
        assertNull(cpu.getRecoveredAt());
        verifyNoInteractions(predefinedStates);
    }

    @Test
    void theHoldIsAProperty() {
        ruleOwner.put(10L, 7L);
        XpIncident i = ruleIncident("OPEN", List.of(10L), List.of("i-1"));
        alert(10L, "i-1", "OK", Duration.ofMinutes(16));
        IncidentAutoResolver r = resolver(true, "20m");
        assertEquals(0, r.resolveAll(now));
        assertEquals(1, r.resolveAll(now.plus(Duration.ofMinutes(4))));
        assertEquals("Auto-resolved: all alerts recovered and stayed clear for 20 min", mem.eventsOf(i.getId()).get(0).getPayloadJson());
        assertEquals(1, resolves(i));
    }

    // ---- SECURITY incidents: clear when every linked finding is resolved or suppressed ----

    private final List<com.xammer.cloud.domain.CloudSecurityFinding> findingRows = new ArrayList<>();

    /** Deliberately unscoped by account, so the resolver's own account filter is what is tested. */
    private IncidentAutoResolver securityResolver() {
        com.xammer.cloud.repository.CloudSecurityFindingRepository findings = mock(com.xammer.cloud.repository.CloudSecurityFindingRepository.class);
        when(findings.findByCloudAccountIdAndIdIn(anyLong(), anyCollection())).thenAnswer(inv -> {
            java.util.Collection<Long> ids = inv.getArgument(1);
            return findingRows.stream().filter(r -> ids.contains(r.getId())).toList();
        });
        IncidentAutoResolver r = resolver();
        r.setFindings(findings);
        return r;
    }

    private XpIncident securityIncident(Long account, String state, Long... findingIds) {
        IncidentService.Summary s = new IncidentService.Summary();
        s.findingIds.addAll(List.of(findingIds));
        s.instanceIds.add("i-1");
        XpIncident i = new XpIncident();
        i.setId(incidentIds.incrementAndGet());
        i.setCloudAccountId(account);
        i.setOrigin("SECURITY");
        i.setState(state);
        i.setTitle("Security: t");
        i.setSeverity("HIGH");
        i.setOpenedAt(now.minus(Duration.ofHours(3)));
        try {
            i.setSummaryJson(mem.mapper.writeValueAsString(s));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        mem.stored.add(i);
        return i;
    }

    private void findingRow(Long id, Long account, String source, String status) {
        com.xammer.cloud.domain.CloudSecurityFinding f = new com.xammer.cloud.domain.CloudSecurityFinding();
        f.setId(id);
        f.setCloudAccountId(account);
        f.setSource(source);
        f.setStatus(status);
        findingRows.add(f);
    }

    @Test
    void aSecurityIncidentResolvesWhenEveryLinkedFindingIsResolvedOrSuppressed() {
        XpIncident i = securityIncident(7L, "OPEN", 1L, 2L, 3L);
        findingRow(1L, 7L, com.xammer.cloud.domain.CloudSecurityFinding.SOURCE_GUARDDUTY, "RESOLVED");
        findingRow(2L, 7L, com.xammer.cloud.domain.CloudSecurityFinding.SOURCE_SECURITY_HUB, "SUPPRESSED");
        // 3 was purged (only RESOLVED rows are): it counts as resolved
        XpIncident acked = securityIncident(7L, "ACKED", 1L);
        assertEquals(2, securityResolver().resolveAll(now));
        assertEquals("RESOLVED", i.getState());
        assertEquals(IncidentAutoResolver.SECURITY_TEXT, mem.eventsOf(i.getId()).get(0).getPayloadJson());
        assertTrue(mem.eventsOf(acked.getId()).get(0).getPayloadJson().startsWith(IncidentAutoResolver.SECURITY_TEXT + " (it had been acknowledged"));
        verifyNoInteractions(mem.publisher);
    }

    @Test
    void aSecurityIncidentWithAnActiveFindingStaysOpen() {
        XpIncident i = securityIncident(7L, "OPEN", 1L, 2L);
        findingRow(1L, 7L, com.xammer.cloud.domain.CloudSecurityFinding.SOURCE_GUARDDUTY, "RESOLVED");
        findingRow(2L, 7L, com.xammer.cloud.domain.CloudSecurityFinding.SOURCE_GUARDDUTY, "ACTIVE");
        assertEquals(0, securityResolver().resolveAll(now));
        assertEquals("OPEN", i.getState());
    }

    @Test
    void aDetectorOnlySecurityIncidentStaysOpen() {
        XpIncident i = securityIncident(7L, "OPEN", 1L);
        findingRow(1L, 7L, com.xammer.cloud.domain.CloudSecurityFinding.SOURCE_XAMOPS_DETECTOR, "ACTIVE");
        assertEquals(0, securityResolver().resolveAll(now));
        assertEquals("OPEN", i.getState());
    }

    @Test
    void aSecurityIncidentWithNoStoredFindingOrNoLinksStaysOpen() {
        XpIncident noRows = securityIncident(7L, "OPEN", 9L);
        XpIncident noLinks = securityIncident(7L, "OPEN");
        assertEquals(0, securityResolver().resolveAll(now));
        assertEquals("OPEN", noRows.getState());
        assertEquals("OPEN", noLinks.getState());
    }

    @Test
    void anotherAccountsFindingRowsAreIgnored() {
        XpIncident i = securityIncident(7L, "OPEN", 1L);
        findingRow(1L, 8L, com.xammer.cloud.domain.CloudSecurityFinding.SOURCE_GUARDDUTY, "RESOLVED");
        assertEquals(0, securityResolver().resolveAll(now));
        assertEquals("OPEN", i.getState());
    }

    @Test
    void withoutTheFindingsRepositorySecurityIncidentsStayOpen() {
        XpIncident i = securityIncident(7L, "OPEN", 1L);
        findingRow(1L, 7L, com.xammer.cloud.domain.CloudSecurityFinding.SOURCE_GUARDDUTY, "RESOLVED");
        assertEquals(0, resolver().resolveAll(now));
        assertEquals("OPEN", i.getState());
    }
}
