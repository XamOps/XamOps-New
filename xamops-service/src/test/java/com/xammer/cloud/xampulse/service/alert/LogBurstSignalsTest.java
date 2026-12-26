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
/** Error bursts and new error messages in a service's logs, judged from rows built here. */
class LogBurstSignalsTest {
    private static final Instant NOW = Instant.parse("2026-02-01T10:48:00Z");
    private static final String RES = "i-1|logs:checkout-api";
    private static final String OOM = "OutOfMemoryError: Java heap space";
    private static Map<String, Object> lines(String instance, String service, long errors) {
        Map<String, Object> m = new HashMap<>();
        m.put("instance_id", instance);
        m.put("service", service);
        m.put("errors", errors);
        return m;
    }
    private static Map<String, Object> pattern(String instance, String service, String tpl, long c, String template) {
        Map<String, Object> m = new HashMap<>();
        m.put("instance_id", instance);
        m.put("service", service);
        m.put("tpl", tpl);
        m.put("c", c);
        m.put("first_ms", NOW.minusSeconds(420).toEpochMilli());
        m.put("template", template);
        return m;
    }
    /** About 3 error lines per 10 minutes over the last 24 hours. */
    private static final Map<String, Object> USUAL = lines("i-1", "checkout-api", 432);
    private static AppSignals.Reading judge(long now, List<Map<String, Object>> patterns, Set<String> known) {
        return LogBurstSignals.judge(List.of(USUAL), List.of(lines("i-1", "checkout-api", now)), patterns, known, NOW);
    }
    @Test
    void anErrorJumpFiresWithItsNumbersUsualLevelAndThreshold() {
        AppSignals.Reading r = judge(238, List.of(), Set.of());
        assertEquals(1, r.hits().size());
        AppSignals.Hit hit = r.hits().get(0);
        assertEquals(PredefinedAlertCatalog.LOG_ERROR_BURST, hit.key());
        assertEquals(RES, hit.resourceKey());
        assertEquals("i-1", hit.instanceId());
        assertEquals(NOW, hit.sourceAt());
        assertFalse(hit.immediate(), "3 sightings in 15 minutes");
        assertEquals("238 error lines from checkout-api in the last 10 minutes (usually about 3 per 10 minutes over the last 24 hours;"
                + " alert at 50: at least 50 and 5 times usual).", hit.text());
        assertTrue(r.healthy().isEmpty());
    }
    @Test
    void aJumpWithANewErrorNamesItOnce() {
        AppSignals.Reading r = judge(238, List.of(pattern("i-1", "checkout-api", "123", 57, OOM), pattern("i-1", "checkout-api", "456", 9, "Timeout #")), Set.of());
        assertEquals(1, r.hits().size(), "one hit per host and service");
        assertEquals("238 error lines from checkout-api in the last 10 minutes (usually about 3 per 10 minutes over the last 24 hours;"
                + " alert at 50: at least 50 and 5 times usual). New error: \"" + OOM + "\" (57 lines, first at 10:41 UTC; none in the previous"
                + " 24 hours). 1 more new error.", r.hits().get(0).text());
    }
    @Test
    void aNewErrorMessageFiresBelowTheJump() {
        AppSignals.Reading r = judge(20, List.of(pattern("i-1", "checkout-api", "123", 6, OOM)), Set.of());
        assertEquals(1, r.hits().size());
        assertEquals("New error from checkout-api: \"" + OOM + "\" (6 lines in the last 10 minutes, first at 10:41 UTC; none in the previous"
                + " 24 hours; alert at 5 lines of a new error).", r.hits().get(0).text());
    }
    @Test
    void aKnownErrorMessageOrTooFewLinesOfANewOneDoNotFire() {
        assertTrue(judge(20, List.of(pattern("i-1", "checkout-api", "123", 57, OOM)), Set.of("123")).hits().isEmpty(), "seen in the previous 24 hours");
        assertTrue(judge(20, List.of(pattern("i-1", "checkout-api", "123", 4, OOM)), Set.of()).hits().isEmpty(), "4 lines");
    }
    @Test
    void fortyNineLinesDoNotFire() {
        assertTrue(judge(49, List.of(), Set.of()).hits().isEmpty());
        assertEquals(1, judge(50, List.of(), Set.of()).hits().size());
    }
    @Test
    void aHostThatUsuallyLogsManyErrorsNeedsFiveTimesItsUsual() {
        Map<String, Object> noisy = lines("i-1", "checkout-api", 14_400); // 100 per 10 minutes: alert at 500
        AppSignals.Reading r = LogBurstSignals.judge(List.of(noisy), List.of(lines("i-1", "checkout-api", 400)), List.of(), Set.of(), NOW);
        assertTrue(r.hits().isEmpty());
        AppSignals.Reading jump = LogBurstSignals.judge(List.of(noisy), List.of(lines("i-1", "checkout-api", 500)), List.of(), Set.of(), NOW);
        assertTrue(jump.hits().get(0).text().contains("(usually about 100 per 10 minutes over the last 24 hours; alert at 500:"), jump.hits().get(0).text());
    }
    @Test
    void aQuietServiceIsHealthyForRecoveryAndAServicelessHostHasItsOwnResource() {
        AppSignals.Reading r = LogBurstSignals.judge(List.of(USUAL, lines("i-2", "", 0)), List.of(lines("i-1", "checkout-api", 4)), List.of(), Set.of(), NOW);
        assertTrue(r.hits().isEmpty());
        assertEquals(Map.of(
                AppSignals.healthKey(PredefinedAlertCatalog.LOG_ERROR_BURST, RES), "Error lines from checkout-api are back to normal (4 in the last 10 minutes).",
                AppSignals.healthKey(PredefinedAlertCatalog.LOG_ERROR_BURST, "i-2|logs:-"), "Error lines from the host's logs are back to normal (0 in the last 10 minutes)."),
                r.healthy());
        assertEquals(Set.of(PredefinedAlertCatalog.LOG_ERROR_BURST), r.judged());
    }
    // ---- reading an account ----
    private final List<ScopedSql> executed = new ArrayList<>();
    private ClickHouseExecutor executor;
    private Set<String> knownTemplates = Set.of();
    @BeforeEach
    void setUp() {
        executor = mock(ClickHouseExecutor.class);
        // Rows exist only for account 7: checkout-api on i-1 logged a new OutOfMemoryError 57 times in the last 10 minutes.
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            executed.add(q);
            if (!q.tenantIds().equals(List.of(7L))) {
                return List.of();
            }
            String sql = q.sql();
            if (sql.contains("FROM xp_log_volume_1m")) {
                return List.of(baselineRead(q) ? USUAL : lines("i-1", "checkout-api", 57));
            }
            if (sql.contains("AS first_ms")) {
                return List.of(pattern("i-1", "checkout-api", "123", 57, OOM));
            }
            return knownTemplates.contains("123") ? List.of(Map.of("tpl", "123", "c", 3L)) : List.of();
        });
    }
    private static boolean baselineRead(ScopedSql q) {
        return q.params().contains(NOW.minusSeconds(86_400 + 600).getEpochSecond()) || q.params().contains(NOW.minusSeconds(86_400 + 600).toEpochMilli());
    }
    private LogBurstSignals signals() {
        return new LogBurstSignals(executor, Clock.fixed(NOW, ZoneOffset.UTC));
    }
    @Test
    void anAccountReadingChecksTheNewErrorAgainstThePrevious24Hours() {
        AppSignals.Reading r = signals().read(7L, NOW, key -> true);
        assertEquals(1, r.hits().size());
        assertTrue(r.hits().get(0).text().contains("New error: \"" + OOM + "\""), r.hits().get(0).text());
        ScopedSql previous = executed.stream().filter(q -> q.sql().contains("tpl_hash IN")).findFirst().orElseThrow();
        assertTrue(previous.params().containsAll(List.of(NOW.minusSeconds(86_400 + 600).toEpochMilli(), NOW.minusSeconds(600).toEpochMilli(), "123")),
                String.valueOf(previous.params()));
        assertEquals(4, executed.size(), "baseline, current lines, current patterns, previous counts");
        executed.clear();
        knownTemplates = Set.of("123");
        AppSignals.Reading known = signals().read(7L, NOW, key -> true);
        assertEquals(1, known.hits().size(), "57 lines is still a jump");
        assertFalse(known.hits().get(0).text().contains("New error"), "but the message was logged in the previous 24 hours: " + known.hits().get(0).text());
    }
    @Test
    void nothingIsReadWhileItIsOff() {
        AppSignals.Reading r = signals().read(7L, NOW, key -> false);
        assertTrue(r.judged().isEmpty());
        assertTrue(executed.isEmpty());
    }
    @Test
    void anotherAccountNeverSeesTheseRowsOrThisBaseline() {
        LogBurstSignals signals = signals();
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
        assertTrue(executed.stream().anyMatch(LogBurstSignalsTest::baselineRead), "account 8 reads its own baseline");
        executed.clear();
        assertEquals(1, signals.read(7L, NOW, key -> true).hits().size());
        assertTrue(executed.stream().noneMatch(q -> q.sql().contains("FROM xp_log_volume_1m") && baselineRead(q)), "account 7's cached baseline");
    }
}
