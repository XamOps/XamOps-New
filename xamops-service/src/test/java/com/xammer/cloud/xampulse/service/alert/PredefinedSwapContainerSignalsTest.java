package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Swap and container-limit alerts, judged on rows shaped as the store returns them. */
class PredefinedSwapContainerSignalsTest {

    private final PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(new HealthScoreService());

    private static Map<String, Object> latest(String instance, String metric, String labels, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("instance_id", instance);
        r.put("metric", metric);
        r.put("labels_key", labels);
        r.put("v", v);
        return r;
    }

    private static Map<String, Object> floor(String instance, String container, double v, long minutes) {
        Map<String, Object> r = new HashMap<>();
        r.put("g0", instance);
        r.put("g1", container);
        r.put("v", v);
        r.put("minutes", minutes);
        return r;
    }

    private static Map<String, Object> inc(String instance, String container, double inc) {
        Map<String, Object> r = new HashMap<>();
        r.put("g0", instance);
        r.put("g1", container);
        r.put("inc", inc);
        r.put("secs", 600.0);
        return r;
    }

    @Test
    void swapUsageIsAThresholdOnUsedSwapThatAnAccountCanMove() {
        PredefinedAlertCatalog.Definition d = catalog.definition(PredefinedAlertCatalog.SWAP_USAGE);
        assertEquals("system.paging.utilization", d.condition().metric());
        assertEquals("used", d.condition().filters().get(0).v());
        assertEquals("max", d.condition().agg());
        assertEquals(0.20, d.condition().value());
        assertEquals(0.30, catalog.condition(d, 30.0).value(), "the account's 30% is 0.30 of swap");
        assertEquals(0.20, catalog.condition(d, 99.0).value(), "out of range: the default");
        assertEquals("High swap usage on i-1: Swap 50% used (threshold 20%)",
                catalog.describe(d, new ConditionEvaluator.Observation("i-1", 0.5, true, null)));
        assertFalse(PredefinedAlertCatalog.defaultEnabled(PredefinedAlertCatalog.SWAP_USAGE), "new alerts start off");
    }

    @Test
    void swapInFiresAtTheRateInMegabytesPerSecond() {
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.swapIn(Map.of(
                "i-a", 3.0 * PredefinedHostSignals.MB, "i-b", 0.5 * PredefinedHostSignals.MB), 1.0);
        assertEquals(List.of("i-a"), hits.stream().map(PredefinedHostSignals.Hit::instanceId).toList());
        assertTrue(hits.get(0).text().startsWith("Memory read back from swap at 3.0 MB/s"), hits.get(0).text());
        assertEquals(PredefinedAlertCatalog.SWAP_IN, hits.get(0).key());
    }

    @Test
    void containerMemoryCountsOnlyARealLimitAndAFloorAboveIt() {
        double gb = 1024.0 * 1024 * 1024;
        List<Map<String, Object>> latestRows = List.of(
                latest("i-a", "system.memory.usage", "state=used", 4 * gb),
                latest("i-a", "system.memory.utilization", "state=used", 0.5), // 8 GB host
                latest("i-a", "container.memory.usage.limit", "container.name=api", 2 * gb),
                latest("i-a", "container.memory.usage.limit", "container.name=worker", 2 * gb),
                latest("i-a", "container.memory.usage.limit", "container.name=nolimit", 8 * gb),
                latest("i-b", "container.memory.usage.limit", "container.name=api", 1 * gb));
        List<Map<String, Object>> floors = List.of(
                floor("i-a", "api", 1.9 * gb, 5),
                floor("i-a", "worker", 1.0 * gb, 5),
                floor("i-a", "nolimit", 7.9 * gb, 5),
                floor("i-b", "api", 0.99 * gb, 5));
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.containerMemory(floors, latestRows, 90);
        assertEquals(1, hits.size(), "worker is below 90%, nolimit reports the host's memory, i-b's host total is unknown");
        assertEquals("i-a", hits.get(0).instanceId());
        assertTrue(hits.get(0).text().contains("api never below 95% of its 2.0 GB limit"), hits.get(0).text());
        assertFalse(hits.get(0).text().contains("nolimit"));
    }

    @Test
    void containerMemoryWaitsForEnoughMinutes() {
        double gb = 1024.0 * 1024 * 1024;
        List<Map<String, Object>> latestRows = List.of(
                latest("i-a", "system.memory.usage", "state=used", 4 * gb),
                latest("i-a", "system.memory.utilization", "state=used", 0.5),
                latest("i-a", "container.memory.usage.limit", "container.name=api", 2 * gb));
        assertTrue(PredefinedHostSignals.containerMemory(List.of(floor("i-a", "api", 1.9 * gb, 2)), latestRows, 90).isEmpty(),
                "a container that just started is not judged");
    }

    @Test
    void containerCpuCountsThrottledShareOfEnoughPeriods() {
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.containerCpu(
                List.of(inc("i-a", "api", 6000), inc("i-a", "web", 6000), inc("i-b", "tiny", 50)),
                List.of(inc("i-a", "api", 2400), inc("i-a", "web", 300), inc("i-b", "tiny", 50)), 25);
        assertEquals(1, hits.size(), "web is under 25%, tiny has too few periods to judge");
        assertTrue(hits.get(0).text().contains("api in 40% of its periods"), hits.get(0).text());
        assertEquals(PredefinedAlertCatalog.CONTAINER_CPU_LIMIT, hits.get(0).key());
    }
}
