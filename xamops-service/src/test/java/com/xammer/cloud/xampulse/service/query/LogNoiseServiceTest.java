package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpLogNoise;
import com.xammer.cloud.xampulse.dto.XpLogNoise.Finding;
import com.xammer.cloud.xampulse.dto.XpSeverity;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/** Loops and noise, on the shapes seen in UAT's real logs (Nov 2026). */
class LogNoiseServiceTest {

    private static final long ACC = 129L;
    private static final Instant TO = Instant.parse("2026-11-25T12:00:00Z");
    private static final Instant FROM = TO.minusSeconds(86_400);

    private static LogNoiseService.Group g(String tpl, String template, long lines, long tens, long firstS, long lastS, int sev, long hosts) {
        return new LogNoiseService.Group(tpl, template, lines, lines * 200, tens, firstS, lastS, sev, "", "xamops-service", "i-uat", hosts, "s-" + tpl, ACC);
    }

    /** Logs arrived in 47 of the day's 145 ten-minute windows: the ingest path was down the rest of the time. */
    private static Map<Long, NavigableSet<Long>> coverage() {
        NavigableSet<Long> w = new TreeSet<>();
        long start = FROM.getEpochSecond() / 600 * 600;
        for (int i = 0; i < 47; i++) {
            w.add(start + 600L * (i * 3));
        }
        return Map.of(ACC, w);
    }

    private static Finding find(XpLogNoise n, String tpl) {
        return n.findings().stream().filter(f -> f.tpl().equals(tpl)).findFirst().orElse(null);
    }

    @Test
    void aWarningRepeatingInEveryWindowLogsArrivedInIsALoopDespiteGapsInCollection() {
        long first = FROM.getEpochSecond() + 30;
        long last = TO.getEpochSecond() - 60;
        XpLogNoise n = LogNoiseService.classify(List.of(
                g("kafka-warn", "... WARN o.apache.kafka.clients.NetworkClient - [Consumer] Connection to node -1 could not be established", 11_448, 47, first, last, 4, 1),
                g("health", "GET /healthz 200", 900, 47, first, last, 3, 1)),
                250_000, 50_000_000, FROM, TO, coverage());
        Finding k = find(n, "kafka-warn");
        assertEquals(List.of("LOOP"), k.kinds(), "present in all 47 windows that had logs: the 98 without any are a gap, not a pause");
        assertEquals(2L, k.everySec(), "47 windows of 10 minutes over 11,448 lines: about every 2 s");
        assertTrue(k.stillGoing());
        assertNull(find(n, "health"), "steady ordinary traffic under 1% of lines is not listed for repeating");
    }

    @Test
    void aFailureLoggedAtInfoIsFoundAndHelpTextIsNot() {
        long first = FROM.getEpochSecond();
        long last = TO.getEpochSecond() - 30;
        XpLogNoise n = LogNoiseService.classify(List.of(
                g("beyla", "time=#T#:#:#.#Z level=INFO msg=\"failed to upload metrics: Post \\\"http://localhost:#/v#/metrics\\\": connect: connection refused\"", 8_245, 47, first, last, 3, 1),
                g("crash", "otelcol-contrib.service: Main process exited, code=exited, status=#/FAILURE", 1_238, 47, first, last, 3, 1),
                g("upwind", "{\"level\":\"error\",\"msg\":\"upload\"}", 900, 1, first, first + 3600, 3, 1), // one burst in an hour: not steady
                g("help1", "\tCRI-O client timeout. Default is no timeout.", 208, 47, first, last, 3, 1),
                g("help2", "\tfile to touch if agent can't start", 208, 47, first, last, 3, 1),
                g("loud", "java.lang.IllegalStateException: boom", 5, 1, first, first, 5, 1)),
                250_000, 50_000_000, FROM, TO, coverage());
        assertEquals(List.of("LOOP", "HIDDEN_FAILURE"), find(n, "beyla").kinds(), "failing every few seconds, all day, at INFO");
        assertEquals(List.of("LOOP", "HIDDEN_FAILURE"), find(n, "crash").kinds(), "a crash loop every ~70 s counts as steady");
        assertEquals(List.of("HIDDEN_FAILURE"), find(n, "upwind").kinds(), "\"level\":\"error\" in a line stored as INFO");
        assertNull(find(n, "help1"), "descriptive help text is not a failure");
        assertNull(find(n, "help2"));
        assertNull(find(n, "loud"), "an ERROR line is not hidden");
    }

    @Test
    void heavyPatternsAreAtLeastFivePercentOfLinesAndTheNoisyShareCountsLoopsAndHeavyOnly() {
        long first = FROM.getEpochSecond();
        long last = TO.getEpochSecond() - 30;
        XpLogNoise n = LogNoiseService.classify(List.of(
                g("kafka-info", "... INFO org.apache.kafka.clients.Metadata - [Consumer] Cluster ID: #", 16_445, 47, first, last, 3, 1),
                g("sql", "Hibernate: select au#_#.id from app_user", 3_654, 17, first + 7200, last - 7200, 3, 1),
                g("beyla", "level=INFO msg=\"failed to upload metrics\"", 2_000, 2, first, first + 300, 3, 1)),
                250_000, 50_000_000, FROM, TO, coverage());
        assertEquals(List.of("LOOP", "HEAVY"), find(n, "kafka-info").kinds(), "6.6% of lines, steady: a loop and heavy");
        assertNull(find(n, "sql"), "bursty, under 5%: not listed");
        assertEquals(List.of("HIDDEN_FAILURE"), find(n, "beyla").kinds(), "five minutes is too short to call a loop");
        assertEquals(6.6, n.noisyPct(), "loops and heavy patterns only; a hidden failure is a different problem");
        assertEquals("kafka-info", n.findings().get(0).tpl(), "loops still going come first");
        assertEquals(XpSeverity.INFO, n.findings().get(0).severity());
        assertEquals(16_445L, n.findings().get(0).linesPerDay(), "the range is one day");
    }
}
