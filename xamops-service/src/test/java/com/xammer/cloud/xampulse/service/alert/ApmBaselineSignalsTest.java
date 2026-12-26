package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
/** A service's error rate, response time and traffic against its own last 24 hours, judged from rows built here. */
class ApmBaselineSignalsTest {
    private static final Instant NOW = Instant.parse("2026-02-01T10:48:00Z");
    private static final String RES = "service:checkout-api";
    private static Map<String, Object> row(String service, long n, long e, Double p95, long minutes, String top, String instances) {
        Map<String, Object> m = new HashMap<>();
        m.put("service", service);
        m.put("n", n);
        m.put("e", e);
        m.put("p95", p95);
        m.put("minutes", minutes);
        m.put("top_instance", top);
        m.put("instances", instances);
        return m;
    }
    /** 35 requests a minute, 0.4% failed, p95 180 ms, requests in 1411 of 1440 minutes, on i-1. */
    private static final Map<String, Object> BASE = row("checkout-api", 50_400, 202, 180.0, 1411, "i-1", "i-1");
    private static AppSignals.Reading judge(Map<String, Object> current, Set<String> fresh) {
        return ApmBaselineSignals.judge(List.of(BASE), current == null ? List.of() : List.of(current), fresh, NOW);
    }
    private static List<AppSignals.Hit> hits(AppSignals.Reading r, String key) {
        return r.hits().stream().filter(h -> h.key().equals(key)).toList();
    }
    // ---- error rate ----
    @Test
    void anErrorRateJumpFiresWithItsNumbersNormalLevelAndThreshold() {
        AppSignals.Reading r = judge(row("checkout-api", 420, 76, 190.0, 10, "i-2", "i-1,i-2"), Set.of("i-1"));
        List<AppSignals.Hit> h = hits(r, PredefinedAlertCatalog.APM_ERROR_SPIKE);
        assertEquals(1, h.size());
        AppSignals.Hit hit = h.get(0);
        assertEquals(RES, hit.resourceKey());
        assertEquals("i-2", hit.instanceId(), "the service's busiest host now");
        assertEquals(NOW, hit.sourceAt());
        assertFalse(hit.immediate(), "3 sightings in 15 minutes");
        assertEquals("checkout-api: 18% of 420 requests failed in the last 10 minutes (normal 0.4% over the last 24 hours; alert at 5.4%:"
                + " 3 times normal, at least 5 points above it and at least 5%).", hit.text());
        assertFalse(r.healthy().containsKey(AppSignals.healthKey(PredefinedAlertCatalog.APM_ERROR_SPIKE, RES)));
    }
    @Test
    void anErrorRateBelowNormalPlusFivePointsDoesNotFire() {
        Map<String, Object> base = row("checkout-api", 50_400, 1008, 180.0, 1411, "i-1", "i-1"); // 2% normal: alert at 7%
        AppSignals.Reading r = ApmBaselineSignals.judge(List.of(base), List.of(row("checkout-api", 400, 26, 190.0, 10, "i-1", "i-1")), Set.of("i-1"), NOW);
        assertTrue(r.hits().isEmpty(), "6.5% is 3 times normal but not 5 points above it");
        assertEquals("checkout-api: error rate is back to 6.5% (normal 2%).", r.healthy().get(AppSignals.healthKey(PredefinedAlertCatalog.APM_ERROR_SPIKE, RES)));
    }
    @Test
    void tooFewRequestsNowOrAThinBaselineAreNotJudged() {
        AppSignals.Reading few = judge(row("checkout-api", 19, 19, 5000.0, 10, "i-1", "i-1"), Set.of("i-1"));
        assertTrue(few.hits().isEmpty(), "19 requests: too few to judge");
        assertFalse(few.healthy().containsKey(AppSignals.healthKey(PredefinedAlertCatalog.APM_ERROR_SPIKE, RES)));
        assertFalse(few.healthy().containsKey(AppSignals.healthKey(PredefinedAlertCatalog.APM_LATENCY_SPIKE, RES)));
        assertTrue(few.healthy().containsKey(AppSignals.healthKey(PredefinedAlertCatalog.APM_TRAFFIC_STOPPED, RES)), "it does get requests");
        Map<String, Object> thin = row("checkout-api", 499, 1, 180.0, 300, "i-1", "i-1");
        AppSignals.Reading r = ApmBaselineSignals.judge(List.of(thin), List.of(row("checkout-api", 420, 200, 5000.0, 10, "i-1", "i-1")), Set.of("i-1"), NOW);
        assertTrue(r.hits().isEmpty(), "499 requests in 24 hours: no normal level");
        AppSignals.Reading neverSeen = ApmBaselineSignals.judge(List.of(), List.of(row("checkout-api", 420, 200, 5000.0, 10, "i-1", "i-1")), Set.of("i-1"), NOW);
        assertTrue(neverSeen.hits().isEmpty(), "a new service has no baseline");
    }
    // ---- latency ----
    @Test
    void aLatencyJumpFiresInMilliseconds() {
        AppSignals.Reading r = judge(row("checkout-api", 420, 2, 1240.0, 10, "i-1", "i-1"), Set.of("i-1"));
        List<AppSignals.Hit> h = hits(r, PredefinedAlertCatalog.APM_LATENCY_SPIKE);
        assertEquals(1, h.size());
        assertEquals(RES, h.get(0).resourceKey());
        assertEquals("checkout-api: p95 response time 1240 ms over 420 requests in the last 10 minutes (normal 180 ms over the last 24 hours;"
                + " alert at 360 ms: 2 times normal and at least 100 ms above it).", h.get(0).text());
        assertTrue(hits(r, PredefinedAlertCatalog.APM_ERROR_SPIKE).isEmpty());
    }
    @Test
    void aFastServiceNeedsOneHundredMillisecondsMore() {
        Map<String, Object> base = row("checkout-api", 50_400, 0, 20.0, 1411, "i-1", "i-1"); // 20 ms: alert at 120 ms, not 40
        AppSignals.Reading r = ApmBaselineSignals.judge(List.of(base), List.of(row("checkout-api", 420, 0, 90.0, 10, "i-1", "i-1")), Set.of("i-1"), NOW);
        assertTrue(r.hits().isEmpty());
        assertEquals("checkout-api: p95 response time is back to 90 ms (normal 20 ms).",
                r.healthy().get(AppSignals.healthKey(PredefinedAlertCatalog.APM_LATENCY_SPIKE, RES)));
    }
    // ---- traffic ----
    @Test
    void aServiceWithSteadyTrafficThatGetsNoneFiresWhileItsHostIsUp() {
        AppSignals.Reading r = judge(null, Set.of("i-1"));
        List<AppSignals.Hit> h = hits(r, PredefinedAlertCatalog.APM_TRAFFIC_STOPPED);
        assertEquals(1, h.size());
        assertEquals(RES, h.get(0).resourceKey());
        assertEquals("i-1", h.get(0).instanceId());
        assertFalse(h.get(0).immediate());
        assertEquals("checkout-api received no requests in the last 10 minutes (alert after 10 minutes with none); it normally gets"
                + " 35 requests a minute (requests in 98% of minutes over the last 24 hours).", h.get(0).text());
        assertTrue(r.healthy().isEmpty());
    }
    @Test
    void noTrafficStopWhenAHostItRanOnIsStaleOrGone() {
        Map<String, Object> base = row("checkout-api", 50_400, 202, 180.0, 1411, "i-1", "i-1,i-2");
        assertTrue(ApmBaselineSignals.judge(List.of(base), List.of(), Set.of("i-1"), NOW).hits().isEmpty(), "i-2 is not reporting");
        assertTrue(ApmBaselineSignals.judge(List.of(BASE), List.of(), Set.of(), NOW).hits().isEmpty(), "i-1 is not reporting");
        assertEquals(1, ApmBaselineSignals.judge(List.of(base), List.of(), Set.of("i-1", "i-2"), NOW).hits().size());
    }
    @Test
    void noTrafficStopForAServiceWithoutSteadyTraffic() {
        Map<String, Object> bursty = row("checkout-api", 50_400, 0, 180.0, 1200, "i-1", "i-1"); // requests in 83% of minutes
        Map<String, Object> quiet = row("checkout-api", 1300, 0, 180.0, 1300, "i-1", "i-1"); // 0.9 a minute
        assertTrue(ApmBaselineSignals.judge(List.of(bursty), List.of(), Set.of("i-1"), NOW).hits().isEmpty());
        assertTrue(ApmBaselineSignals.judge(List.of(quiet), List.of(), Set.of("i-1"), NOW).hits().isEmpty());
    }
    @Test
    void healthyNumbersFireNothingAndRecordRecoveryForAllThree() {
        AppSignals.Reading r = judge(row("checkout-api", 420, 2, 190.0, 10, "i-1", "i-1"), Set.of("i-1"));
        assertTrue(r.hits().isEmpty());
        assertEquals(Map.of(
                AppSignals.healthKey(PredefinedAlertCatalog.APM_ERROR_SPIKE, RES), "checkout-api: error rate is back to 0.5% (normal 0.4%).",
                AppSignals.healthKey(PredefinedAlertCatalog.APM_LATENCY_SPIKE, RES), "checkout-api: p95 response time is back to 190 ms (normal 180 ms).",
                AppSignals.healthKey(PredefinedAlertCatalog.APM_TRAFFIC_STOPPED, RES), "checkout-api is receiving requests again (42 requests a minute)."),
                r.healthy());
        assertEquals(Set.of(PredefinedAlertCatalog.APM_ERROR_SPIKE, PredefinedAlertCatalog.APM_LATENCY_SPIKE, PredefinedAlertCatalog.APM_TRAFFIC_STOPPED), r.judged());
    }
    @Test
    void aServiceWithoutAHostIsSkipped() {
        AppSignals.Reading r = ApmBaselineSignals.judge(List.of(row("checkout-api", 50_400, 202, 180.0, 1411, "", "")),
                List.of(row("checkout-api", 420, 76, 1240.0, 10, "", "")), Set.of("i-1"), NOW);
        assertTrue(r.hits().isEmpty(), "a hit without an instance would open a new incident every minute");
    }
    // ---- reading an account ----
    private final List<ScopedSql> executed = new ArrayList<>();
    private ClickHouseExecutor executor;
    private XpAgentRepository agents;
    @BeforeEach
    void setUp() {
        executor = mock(ClickHouseExecutor.class);
        agents = mock(XpAgentRepository.class);
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent(7L, "i-1", "ACTIVE", null)));
        when(agents.findByCloudAccountId(8L)).thenReturn(List.of(agent(8L, "i-1", "ACTIVE", null)));
        // Rows exist only for account 7: checkout-api got no requests in the last 10 minutes, i-1 reported a minute ago.
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            executed.add(q);
            if (!q.tenantIds().equals(List.of(7L))) {
                return List.of();
            }
            if (q.sql().contains("FROM xp_metrics_1m")) {
                return List.of(Map.of("g0", "i-1", "v", NOW.getEpochSecond() - 60));
            }
            return baselineRead(q) ? List.of(BASE) : List.of();
        });
    }
    private static boolean baselineRead(ScopedSql q) {
        return q.params().contains(NOW.minusSeconds(86_400 + 900).getEpochSecond());
    }
    private static XpAgent agent(Long account, String instance, String state, Instant goneAt) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(account);
        a.setInstanceId(instance);
        a.setState(state);
        a.setGoneAt(goneAt);
        return a;
    }
    private ApmBaselineSignals signals() {
        return new ApmBaselineSignals(executor, agents, Clock.fixed(NOW, ZoneOffset.UTC));
    }
    @Test
    void anAccountReadingUsesTheRightWindowsAndOnlyWhatIsOn() {
        AppSignals.Reading r = signals().read(7L, NOW, key -> true);
        assertEquals(List.of(PredefinedAlertCatalog.APM_TRAFFIC_STOPPED), r.hits().stream().map(AppSignals.Hit::key).toList());
        assertEquals(3, executed.size(), "baseline, current, host freshness");
        assertTrue(executed.stream().anyMatch(q -> q.params().containsAll(List.of(NOW.minusSeconds(600).getEpochSecond(), NOW.getEpochSecond()))
                && q.sql().contains("xp_span_stats_1m")), "current: the last 10 minutes");
        assertTrue(executed.stream().anyMatch(q -> q.params().contains(NOW.minusSeconds(900).getEpochSecond()) && baselineRead(q)),
                "baseline: the 24 hours ending 15 minutes ago");
        assertTrue(executed.stream().filter(q -> q.sql().contains("FROM xp_metrics_1m")).allMatch(q -> q.params().contains("i-1")));
        executed.clear();
        AppSignals.Reading errorsOnly = signals().read(7L, NOW, PredefinedAlertCatalog.APM_ERROR_SPIKE::equals);
        assertEquals(Set.of(PredefinedAlertCatalog.APM_ERROR_SPIKE), errorsOnly.judged());
        assertTrue(errorsOnly.hits().isEmpty());
        assertTrue(executed.stream().noneMatch(q -> q.sql().contains("FROM xp_metrics_1m")), "no freshness read without the traffic alert");
        executed.clear();
        AppSignals.Reading none = signals().read(7L, NOW, key -> false);
        assertTrue(none.judged().isEmpty());
        assertTrue(executed.isEmpty());
    }
    @Test
    void aGoneOrInactiveAgentStopsTheTrafficAlert() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent(7L, "i-1", "ACTIVE", NOW.minusSeconds(60))));
        assertTrue(signals().read(7L, NOW, key -> true).hits().isEmpty(), "gone");
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent(7L, "i-1", "STALE", null)));
        assertTrue(signals().read(7L, NOW, key -> true).hits().isEmpty(), "not active");
    }
    @Test
    void aHostWhoseDataIsOlderThanThreeMinutesStopsTheTrafficAlert() {
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            if (q.sql().contains("FROM xp_metrics_1m")) {
                return List.of(Map.of("g0", "i-1", "v", NOW.getEpochSecond() - 181));
            }
            return baselineRead(q) ? List.of(BASE) : List.of();
        });
        assertTrue(signals().read(7L, NOW, key -> true).hits().isEmpty());
    }
    @Test
    void aFailedReadThrowsSoNothingIsTreatedAsHealthy() {
        when(executor.query(any(ScopedSql.class))).thenThrow(new IllegalStateException("clickhouse down"));
        assertThrows(IllegalStateException.class, () -> signals().read(7L, NOW, key -> true));
    }
    @Test
    void anotherAccountNeverSeesTheseRowsOrThisBaseline() {
        ApmBaselineSignals signals = signals();
        assertEquals(1, signals.read(7L, NOW, key -> true).hits().size());
        executed.clear();
        AppSignals.Reading other = signals.read(8L, NOW, key -> true);
        assertTrue(other.hits().isEmpty());
        assertTrue(other.healthy().isEmpty());
        assertFalse(executed.isEmpty());
        for (ScopedSql q : executed) {
            assertEquals(List.of(8L), q.tenantIds(), q.sql());
            assertEquals(8L, q.params().get(0));
        }
        assertTrue(executed.stream().anyMatch(ApmBaselineSignalsTest::baselineRead), "account 8 reads its own baseline");
        executed.clear();
        assertEquals(1, signals.read(7L, NOW.plusSeconds(60), key -> true).hits().size());
        assertTrue(executed.stream().noneMatch(q -> q.params().contains(NOW.plusSeconds(60).minusSeconds(86_400 + 900).getEpochSecond())),
                "account 7's cached baseline is still used for 7");
    }
}
