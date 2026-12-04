package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.dto.XpMetricFilter;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** What APM alert rules judge: error rate and p95 per service, error rate per outside service. */
class ApmAlertSignalsTest {

    private static Map<String, Object> row(String g0, long n, long e, Double p95) {
        Map<String, Object> r = new HashMap<>();
        r.put("g0", g0);
        r.put("n", n);
        r.put("e", e);
        r.put("p95", p95);
        return r;
    }

    private static XpCondition cond(String type, double value, XpMetricFilter target) {
        return new XpCondition(type, null, target == null ? null : List.of(target), null, null, "5m", ">", value, "0m", "OK", null);
    }

    @Test
    void aServiceIsJudgedOnItsErrorPercentageOnceItHadEnoughRequests() {
        List<ConditionEvaluator.Observation> obs = ApmAlertSignals.services(List.of(
                row("api-gateway", 200, 14, 69.0),   // 7%: breaches 5%
                row("billops-service", 120, 2, 472.0), // 1.7%
                row("quiet", 3, 3, 10.0)),             // 3 of 3 failed, but 3 requests say nothing
                cond("APM_ERROR_RATE", 5.0, null));
        assertEquals(2, obs.size(), "the quiet service is not judged");
        ConditionEvaluator.Observation gw = obs.get(0);
        assertEquals("service:api-gateway", gw.group(), "never mistaken for an instance id");
        assertEquals(7.0, gw.value(), 1e-9);
        assertTrue(gw.breaching());
        assertEquals("14 of 200 requests failed", gw.detail());
        assertFalse(obs.get(1).breaching());
    }

    @Test
    void responseTimeIsTheP95InMilliseconds() {
        List<ConditionEvaluator.Observation> obs = ApmAlertSignals.services(List.of(row("billops-service", 40, 0, 472.0), row("thin", 2, 0, 9000.0)),
                cond("APM_LATENCY", 400.0, null));
        assertEquals(1, obs.size());
        assertEquals(472.0, obs.get(0).value());
        assertTrue(obs.get(0).breaching());
    }

    @Test
    void outsideServicesAreFoldedUnderTheNameTheHostsLookedThemUpAs() {
        Map<String, String> dns = Map.of("142.250.1.1", "chat.googleapis.com", "142.250.1.2", "chat.googleapis.com", "10.1.5.5", "internal-api.corp");
        assertEquals("chat.googleapis.com", ApmAlertSignals.outsideName("142.250.1.1", dns));
        assertEquals("AWS sts", ApmAlertSignals.outsideName("sts.ap-south-1.amazonaws.com", dns));
        assertEquals("AWS ec2", ApmAlertSignals.outsideName("52.95.1.1", Map.of("52.95.1.1", "ec2.ap-south-1.amazonaws.com")),
                "an address looked up as an AWS endpoint is that AWS service, as on the map");
        assertEquals("api.upwind.io", ApmAlertSignals.outsideName("api.upwind.io", dns));
        assertEquals("34.66.208.65", ApmAlertSignals.outsideName("34.66.208.65", dns), "a public address nobody named is still outside");
        assertEquals("internal-api.corp", ApmAlertSignals.outsideName("10.1.5.5", dns), "a named private address is an outside service");
        assertNull(ApmAlertSignals.outsideName("10.1.11.163", dns), "an unnamed private address is one of the account's own services");
        assertNull(ApmAlertSignals.outsideName("127.0.0.1", dns));
        assertNull(ApmAlertSignals.outsideName("", dns));

        Map<String, long[]> folded = ApmAlertSignals.foldOutside(List.of(
                row("142.250.1.1", 10, 5, null), row("142.250.1.2", 20, 10, null), row("10.1.11.163", 50, 50, null), row("34.66.208.65", 30, 30, null)), dns);
        assertArrayEquals(new long[] {30, 15}, folded.get("chat.googleapis.com"));
        assertFalse(folded.containsKey("10.1.11.163"));

        List<ConditionEvaluator.Observation> all = ApmAlertSignals.outside(folded, cond("APM_OUTSIDE_ERRORS", 20.0, null));
        assertEquals(List.of("outside:chat.googleapis.com", "outside:34.66.208.65"), all.stream().map(ConditionEvaluator.Observation::group).toList());
        assertEquals(50.0, all.get(0).value(), 1e-9);
        List<ConditionEvaluator.Observation> one = ApmAlertSignals.outside(folded, cond("APM_OUTSIDE_ERRORS", 20.0, new XpMetricFilter("peer", "=", "chat.googleapis.com")));
        assertEquals(1, one.size());
    }

    /**
     * The account's own address DNS did not name: what owns it when it does not answer for itself (a stopped server),
     * so "outside service failing" can watch it, under the same name the APM map gives it.
     */
    @Test
    void aStoppedServerOfTheAccountIsWatchedByItsName() {
        com.xammer.cloud.xampulse.service.query.ClickHouseExecutor executor = org.mockito.Mockito.mock(com.xammer.cloud.xampulse.service.query.ClickHouseExecutor.class);
        org.mockito.Mockito.when(executor.query(org.mockito.ArgumentMatchers.any())).thenReturn(List.of()); // no DNS answers
        com.xammer.cloud.xampulse.service.query.PrivateAddressNames owners = org.mockito.Mockito.mock(com.xammer.cloud.xampulse.service.query.PrivateAddressNames.class);
        org.mockito.Mockito.when(owners.outsideNames(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(Map.of("10.1.11.163", "XamOps-Prod-OpenObserve"));
        com.xammer.cloud.xampulse.service.query.QueryScope scope = com.xammer.cloud.xampulse.service.query.QueryScope.of(List.of(7L),
                java.time.Instant.parse("2026-12-03T09:00:00Z"), java.time.Instant.parse("2026-12-03T10:00:00Z"));
        com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder builder = new com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder();

        assertTrue(ApmAlertSignals.dnsNames(executor, builder, scope, List.of("10.1.11.163")).isEmpty(), "without owners it stays unnamed");
        Map<String, String> names = ApmAlertSignals.dnsNames(executor, builder, scope, List.of("10.1.11.163", "10.1.10.124", "34.66.208.65"), owners);
        assertEquals(Map.of("10.1.11.163", "XamOps-Prod-OpenObserve"), names);
        Map<String, long[]> folded = ApmAlertSignals.foldOutside(List.of(row("10.1.11.163", 26, 26, null), row("10.1.10.124", 900, 0, null)), names);
        assertEquals(java.util.Set.of("XamOps-Prod-OpenObserve"), folded.keySet(), "a reporting server's address stays its own services' business");
        List<ConditionEvaluator.Observation> obs = ApmAlertSignals.outside(folded,
                cond("APM_OUTSIDE_ERRORS", 20.0, new XpMetricFilter("peer", "=", "XamOps-Prod-OpenObserve")));
        assertEquals("outside:XamOps-Prod-OpenObserve", obs.get(0).group());
        assertEquals(100.0, obs.get(0).value(), 1e-9);
        assertTrue(obs.get(0).breaching());
    }

    @Test
    void theBacktestJudgesEveryMinuteTheSameWay() {
        Map<String, Object> m1 = row("142.250.1.1", 25, 0, null);
        m1.put("t", 60L);
        Map<String, Object> m2 = row("142.250.1.2", 25, 20, null);
        m2.put("t", 120L);
        var values = ApmAlertSignals.backtest(List.of(m1, m2), cond("APM_OUTSIDE_ERRORS", 20.0, null), Map.of("142.250.1.1", "chat.googleapis.com", "142.250.1.2", "chat.googleapis.com"));
        assertEquals(0.0, values.get("outside:chat.googleapis.com").get(60L));
        assertEquals(80.0, values.get("outside:chat.googleapis.com").get(120L));

        Map<String, Object> s = row("api-gateway", 100, 10, 50.0);
        s.put("t", 60L);
        assertEquals(10.0, ApmAlertSignals.backtest(List.of(s), cond("APM_ERROR_RATE", 5.0, null), Map.of()).get("service:api-gateway").get(60L));
    }

    @Test
    void privateAddressesAreRecognised() {
        for (String p : List.of("10.0.0.1", "172.16.0.1", "172.31.255.1", "192.168.1.1", "100.64.0.1", "169.254.1.1", "fd00::1", "fe80::1")) {
            assertTrue(ApmAlertSignals.isPrivate(p), p);
        }
        for (String p : List.of("8.8.8.8", "172.32.0.1", "34.66.208.65", "2001:db8::1")) {
            assertFalse(ApmAlertSignals.isPrivate(p), p);
        }
    }
}
