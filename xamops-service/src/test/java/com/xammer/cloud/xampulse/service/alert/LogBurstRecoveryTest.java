package com.xammer.cloud.xampulse.service.alert;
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
/**
 * A new error that keeps coming is not "back to normal" once it is no longer new, and every burst says when it was
 * first seen.
 */
class LogBurstRecoveryTest {
    private static final Instant NOW = Instant.parse("2026-02-01T10:48:00Z");
    private static final String RES = "i-1|logs:checkout-api";
    private static final String OOM = "OutOfMemoryError: Java heap space";
    private static Map<String, Object> lines(long errors) {
        Map<String, Object> m = new HashMap<>();
        m.put("instance_id", "i-1");
        m.put("service", "checkout-api");
        m.put("errors", errors);
        return m;
    }
    private static Map<String, Object> pattern(long c) {
        Map<String, Object> m = new HashMap<>();
        m.put("instance_id", "i-1");
        m.put("service", "checkout-api");
        m.put("tpl", "123");
        m.put("c", c);
        m.put("first_ms", NOW.minusSeconds(420).toEpochMilli());
        m.put("template", OOM);
        return m;
    }
    @Test
    void aFlaggedErrorStillComingIsNeitherHitNorBackToNormal() {
        Map<String, Set<String>> flagged = Map.of(RES, Set.of("123"));
        AppSignals.Reading still = LogBurstSignals.judge(List.of(lines(432)), List.of(lines(20)), List.of(pattern(6)), Set.of("123"), flagged, NOW);
        assertTrue(still.hits().isEmpty(), "no longer new");
        assertTrue(still.healthy().isEmpty(), "but still coming");
        AppSignals.Reading gone = LogBurstSignals.judge(List.of(lines(432)), List.of(lines(20)), List.of(), Set.of("123"), flagged, NOW);
        assertEquals(Set.of(AppSignals.healthKey(PredefinedAlertCatalog.LOG_ERROR_BURST, RES)), gone.healthy().keySet());
        AppSignals.Reading other = LogBurstSignals.judge(List.of(lines(432)), List.of(lines(20)), List.of(pattern(6)), Set.of("123"), Map.of(), NOW);
        assertEquals(1, other.healthy().size(), "a known error never flagged as new does not hold recovery back");
    }
    // ---- reading an account ----
    private ClickHouseExecutor executor;
    private long currentLines;
    private List<Map<String, Object>> patterns;
    private boolean known;
    @BeforeEach
    void setUp() {
        executor = mock(ClickHouseExecutor.class);
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            if (!q.tenantIds().equals(List.of(7L))) {
                return List.of();
            }
            String sql = q.sql();
            if (sql.contains("FROM xp_log_volume_1m")) {
                boolean baseline = q.params().stream().anyMatch(p -> p instanceof Long l && l > 1_000_000_000L && l < NOW.minusSeconds(3600).getEpochSecond());
                return List.of(lines(baseline ? 432 : currentLines));
            }
            if (sql.contains("first_ms")) {
                return patterns;
            }
            if (sql.contains("FROM xp_logs")) {
                return known ? List.of(Map.of("tpl", "123", "c", 9L)) : List.of();
            }
            return List.of();
        });
    }
    private LogBurstSignals signals() {
        return new LogBurstSignals(executor, Clock.fixed(NOW, ZoneOffset.UTC));
    }
    @Test
    void aNewErrorThatKeepsComingRecoversOnlyOnceItStops() {
        LogBurstSignals signals = signals();
        currentLines = 20;
        patterns = List.of(pattern(6));
        known = false;
        AppSignals.Reading first = signals.read(7L, NOW, key -> true);
        assertEquals(1, first.hits().size());
        assertTrue(first.hits().get(0).text().startsWith("New error from checkout-api"), first.hits().get(0).text());
        // 11 minutes later its first lines fall into the previous 24 hours: no longer new, but still 6 lines in 10 minutes
        known = true;
        AppSignals.Reading later = signals.read(7L, NOW.plusSeconds(660), key -> true);
        assertTrue(later.hits().isEmpty());
        assertTrue(later.healthy().isEmpty(), "not back to normal while it keeps coming");
        assertEquals(Set.of(PredefinedAlertCatalog.LOG_ERROR_BURST), later.judged());
        // it stops
        patterns = List.of();
        AppSignals.Reading stopped = signals.read(7L, NOW.plusSeconds(720), key -> true);
        assertEquals("Error lines from checkout-api are back to normal (20 in the last 10 minutes).",
                stopped.healthy().get(AppSignals.healthKey(PredefinedAlertCatalog.LOG_ERROR_BURST, RES)));
        // once back to normal the message is forgotten: logged again later (known by then) it holds nothing back
        patterns = List.of(pattern(6));
        assertEquals(1, signals.read(7L, NOW.plusSeconds(780), key -> true).healthy().size());
    }
    @Test
    void anErrorJumpSaysWhenItWasFirstSeenUntilItIsBackToNormal() {
        LogBurstSignals signals = signals();
        currentLines = 238;
        patterns = List.of();
        List<String> texts = new ArrayList<>();
        for (int m = 0; m < 3; m++) {
            AppSignals.Reading r = signals.read(7L, NOW.plusSeconds(60L * m), key -> true);
            texts.add(r.hits().get(0).text());
        }
        for (String text : texts) {
            assertTrue(text.startsWith("238 error lines from checkout-api in the last 10 minutes"), text);
            assertTrue(text.endsWith(" First seen at 10:48 UTC."), text);
        }
        currentLines = 4;
        assertTrue(signals.read(7L, NOW.plusSeconds(180), key -> true).hits().isEmpty());
        currentLines = 238;
        String again = signals.read(7L, NOW.plusSeconds(240), key -> true).hits().get(0).text();
        assertTrue(again.endsWith(" First seen at 10:52 UTC."), again);
        assertTrue(signals.read(8L, NOW.plusSeconds(240), key -> true).hits().isEmpty(), "another account sees none of it");
    }
}
