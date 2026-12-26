package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
/** The service-request and log alerts say when the breach was first seen. */
class AppSignalsFirstSeenTest {
    private static final Instant NOW = Instant.parse("2026-02-01T10:48:00Z");
    private static final String RES = "service:checkout-api";
    private static AppSignals.Reading hit(String text) {
        return new AppSignals.Reading(List.of(new AppSignals.Hit(PredefinedAlertCatalog.APM_ERROR_SPIKE, RES, "i-1", text, NOW, false)),
                Map.of(), Set.of(PredefinedAlertCatalog.APM_ERROR_SPIKE));
    }
    private static AppSignals.Reading healthy() {
        return new AppSignals.Reading(List.of(), Map.of(AppSignals.healthKey(PredefinedAlertCatalog.APM_ERROR_SPIKE, RES), "back"),
                Set.of(PredefinedAlertCatalog.APM_ERROR_SPIKE));
    }
    @Test
    void theFirstMinuteIsKeptUntilHealthyOrFifteenMinutesWithoutAHit() {
        Map<String, AppSignals.Seen> seen = new HashMap<>();
        AppSignals.Reading r = AppSignals.firstSeen(seen, hit("x."), NOW);
        assertEquals("x. First seen at 10:48 UTC.", r.hits().get(0).text());
        assertEquals(NOW, r.hits().get(0).sourceAt());
        assertFalse(r.hits().get(0).immediate());
        assertEquals("x. First seen at 10:48 UTC.", AppSignals.firstSeen(seen, hit("x."), NOW.plusSeconds(300)).hits().get(0).text());
        AppSignals.firstSeen(seen, new AppSignals.Reading(List.of(), Map.of(), Set.of()), NOW.plusSeconds(600));
        assertEquals("x. First seen at 10:48 UTC.", AppSignals.firstSeen(seen, hit("x."), NOW.plusSeconds(1200)).hits().get(0).text(),
                "a minute or two without a hit does not start it over");
        AppSignals.firstSeen(seen, healthy(), NOW.plusSeconds(1260));
        assertEquals("x. First seen at 11:10 UTC.", AppSignals.firstSeen(seen, hit("x."), NOW.plusSeconds(1320)).hits().get(0).text());
        AppSignals.firstSeen(seen, new AppSignals.Reading(List.of(), Map.of(), Set.of()), NOW.plusSeconds(1320 + 901));
        assertTrue(seen.isEmpty(), "15 minutes without a hit");
    }
    private static XpAgent agent() {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(7L);
        a.setInstanceId("i-1");
        a.setState("ACTIVE");
        return a;
    }
    @Test
    void aServiceThatStoppedReceivingRequestsSaysWhenItWasFirstSeen() {
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        XpAgentRepository agents = mock(XpAgentRepository.class);
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent()));
        Map<String, Object> base = new HashMap<>();
        base.put("service", "checkout-api");
        base.put("n", 50_400L);
        base.put("e", 202L);
        base.put("p95", 180.0);
        base.put("minutes", 1411L);
        base.put("top_instance", "i-1");
        base.put("instances", "i-1");
        long[] now = {NOW.getEpochSecond()};
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            if (!q.tenantIds().equals(List.of(7L))) {
                return List.of();
            }
            if (q.sql().contains("FROM xp_metrics_1m")) {
                return List.of(Map.of("g0", "i-1", "v", now[0] - 60));
            }
            return q.params().contains(NOW.minusSeconds(86_400 + 900).getEpochSecond()) ? List.of(base) : List.of();
        });
        ApmBaselineSignals signals = new ApmBaselineSignals(executor, agents, Clock.fixed(NOW, ZoneOffset.UTC));
        String first = signals.read(7L, NOW, key -> true).hits().get(0).text();
        now[0] += 120;
        String later = signals.read(7L, NOW.plusSeconds(120), key -> true).hits().get(0).text();
        assertTrue(first.startsWith("checkout-api received no requests in the last 10 minutes"), first);
        assertTrue(first.endsWith(" First seen at 10:48 UTC."), first);
        assertTrue(later.endsWith(" First seen at 10:48 UTC."), later);
        assertTrue(signals.read(8L, NOW.plusSeconds(120), key -> true).hits().isEmpty());
    }
}
