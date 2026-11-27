package com.xammer.cloud.xampulse.service.insight;

import com.xammer.cloud.xampulse.dto.XpExplain.Contributor;
import com.xammer.cloud.xampulse.dto.XpInvestigation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/** Explain this spike, on the shape of UAT's real spike (25 Nov 2026, 05:48 UTC: CPU 100%, usually 80%). */
class ExplainServiceTest {

    private static final Instant PEAK = Instant.parse("2026-11-25T05:48:00Z");
    private static final Instant SPIKE_FROM = PEAK.minus(ExplainService.SPIKE_BEFORE);
    private static final Instant SPIKE_TO = PEAK.plus(ExplainService.SPIKE_AFTER);
    private static final Instant NORMAL_FROM = SPIKE_FROM.minus(ExplainService.NORMAL);

    private static long min(int offset) {
        return PEAK.getEpochSecond() + 60L * offset;
    }

    /** A process at {@code usual} every covered minute of the hour before and {@code during} at the peak. */
    private static ExplainService.Series steady(String name, String where, double usual, double during, NavigableSet<Long> covered) {
        TreeMap<Long, Double> m = new TreeMap<>();
        covered.forEach(t -> m.put(t, usual));
        m.put(min(0), during);
        return new ExplainService.Series(name, where, m, 1);
    }

    /** The hour before had data in only some minutes: the collection gaps of a laptop backend. */
    private static NavigableSet<Long> gappy() {
        NavigableSet<Long> s = new TreeSet<>();
        for (int i = -62; i <= -3; i++) {
            if (i % 3 != 0) {
                s.add(min(i));
            }
        }
        return s;
    }

    @Test
    void theProcessThatGrewMostIsFirstAndOnesThatShrankAreNotListed() {
        NavigableSet<Long> covered = gappy();
        List<Contributor> r = ExplainService.rank("PROCESS", List.of(
                steady("java", "xamops-service", 8.7, 41.3, covered),
                steady("dockerd", null, 43.8, 39.6, covered),
                steady("upwind-agent", "upwind-agent.service", 23.3, 11.2, covered),
                steady("postgres", null, 7.0, 7.5, covered)), covered, true, SPIKE_FROM, SPIKE_TO, NORMAL_FROM, "% of host", 1.0);
        assertEquals(1, r.size(), "only java grew by a point or more: " + r);
        Contributor java = r.get(0);
        assertEquals("java", java.name());
        assertEquals("xamops-service", java.where());
        assertEquals(8.7, java.usual());
        assertEquals(41.3, java.during());
        assertEquals(32.6, java.change());
    }

    @Test
    void aProcessUnderTheT1FilterBeforeCountsAsZeroAndAGapIsNotNormal() {
        NavigableSet<Long> covered = gappy();
        TreeMap<Long, Double> appeared = new TreeMap<>(); // absent from every covered minute (under the filter), then 20%
        appeared.put(min(1), 20.0);
        List<Contributor> r = ExplainService.rank("PROCESS", List.of(new ExplainService.Series("gzip", null, appeared, 1)), covered, true,
                SPIKE_FROM, SPIKE_TO, NORMAL_FROM, "% of host", 1.0);
        assertEquals(0.0, r.get(0).usual(), "absent while measuring = under the T1 filter = about 0");
        // A container is never read as 0 in a minute nobody measured.
        TreeMap<Long, Double> c = new TreeMap<>();
        c.put(min(-31), 20.0); // a covered minute (every third minute of the hour is a gap)
        c.put(min(0), 82.0);
        List<Contributor> k = ExplainService.rank("CONTAINER", List.of(new ExplainService.Series("xamops-service", null, c, 0)), covered, false,
                SPIKE_FROM, SPIKE_TO, NORMAL_FROM, "% of one CPU", 5.0);
        assertEquals(20.0, k.get(0).usual(), "only the measured minute counts");
        assertEquals(62.0, k.get(0).change());
    }

    @Test
    void theVerdictNamesTheBiggestChangeInPlainWords() {
        Contributor java = new Contributor("PROCESS", "java", "xamops-service", 8.7, 41.3, 32.6, "% of host", 1, null);
        Contributor box = new Contributor("CONTAINER", "xamops-service", null, 20.0, 82.0, 62.0, "% of one CPU", 0, null);
        assertEquals("CPU reached 100% (usually 79.5%). The biggest change: java in xamops-service went from 8.7% to 41.3% of the host (+32.6 points).",
                ExplainService.verdict(ExplainService.Signal.CPU, 100.0, 79.5, List.of(java), List.of(box), List.of()));
        Contributor hostJava = new Contributor("PROCESS", "java", null, 8.7, 41.3, 32.6, "% of host", 3, null);
        assertTrue(ExplainService.verdict(ExplainService.Signal.CPU, 100.0, 79.5, List.of(hostJava), List.of(box), List.of())
                .endsWith("; the container that grew most was xamops-service (20 to 82 % of one CPU)."), "without the link, the container says which java");
        XpInvestigation.Hypothesis steal = new XpInvestigation.Hypothesis("noisy_neighbor", "The hypervisor took CPU time (steal)", "SUPPORTED", "HIGH", 60,
                List.of(), "cpu", null);
        assertEquals("CPU reached 97% (usually 40%). No process or container used more than usual; what the data does show: the hypervisor took cpu time (steal).",
                ExplainService.verdict(ExplainService.Signal.CPU, 97.0, 40.0, List.of(), List.of(), List.of(steal)));
        assertTrue(ExplainService.verdict(ExplainService.Signal.MEMORY, 91.0, null, List.of(), List.of(), List.of()).startsWith("Memory reached 91%. No process"));
        // A host whose apps send traces: the request that grew most is named after what used more.
        Contributor orders = new Contributor("OPERATION", "POST /api/orders", "orders-api", 40.0, 160.0, 120.0, "calls/min", 0, null);
        assertEquals("CPU reached 100% (usually 79.5%). The biggest change: java in xamops-service went from 8.7% to 41.3% of the host (+32.6 points)."
                        + " Requests: POST /api/orders in orders-api went from 40 to 160 calls a minute.",
                ExplainService.verdict(ExplainService.Signal.CPU, 100.0, 79.5, List.of(java), List.of(), List.of(orders), List.of()));
        assertEquals("CPU reached 97% (usually 40%). Requests: POST /api/orders in orders-api went from 40 to 160 calls a minute.",
                ExplainService.verdict(ExplainService.Signal.CPU, 97.0, 40.0, List.of(), List.of(), List.of(orders), List.of()));
    }

    @Test
    void peakAndMedianHelpers() {
        TreeMap<Long, Double> s = new TreeMap<>();
        s.put(60L, 50.0);
        s.put(120L, 100.0);
        s.put(180L, 100.0);
        assertEquals(180L, ExplainService.argMax(s), "the latest of equal peaks");
        assertEquals(120L, ExplainService.nearest(s, 130L));
        assertEquals(3.0, ExplainService.median(List.of(5.0, 1.0, 3.0)));
        assertEquals(2.5, ExplainService.median(List.of(4.0, 1.0, 2.0, 3.0)));
    }
}
