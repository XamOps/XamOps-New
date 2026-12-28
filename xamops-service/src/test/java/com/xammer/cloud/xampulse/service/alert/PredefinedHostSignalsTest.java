package com.xammer.cloud.xampulse.service.alert;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The predefined alerts read from counters, ratios and EC2 notices, judged on rows shaped as the store returns them. */
class PredefinedHostSignalsTest {

    private static Map<String, Object> latest(String instance, String metric, String labels, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("instance_id", instance);
        r.put("metric", metric);
        r.put("labels_key", labels);
        r.put("v", v);
        return r;
    }

    @Test
    void networkAllowancePacketsOverAnyAllowanceInFiveMinutesAreNamed() {
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.network(Map.of(
                "i-a", Map.of("pps", 0.5, "bw_in", 0.0),
                "i-b", Map.of("pps", 0.0, "conntrack", 0.0)), 300);
        assertEquals(1, hits.size(), "no packet over any allowance, no alert");
        assertEquals("i-a", hits.get(0).instanceId());
        assertTrue(hits.get(0).text().contains("packets per second (150 packets)"), hits.get(0).text());
    }

    @Test
    void pressureCountsWhenTasksStallLongEnough() {
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.pressure(Map.of("i-a", 0.12, "i-b", 0.05), Map.of("i-a", 0.20), Map.of("i-c", 0.60));
        assertEquals(List.of("i-a", "i-c"), hits.stream().map(PredefinedHostSignals.Hit::instanceId).toList());
        assertEquals("Tasks stalled over the last 10 minutes: memory (all tasks) 12% of the time.", hits.get(0).text(), "I/O at 20% is under 30%");
        assertTrue(hits.get(1).text().contains("CPU (some tasks) 60%"));
    }

    @Test
    void loadIsJudgedAgainstTheCoresCountedFromThePerCoreSeries() {
        List<Map<String, Object>> cores = List.of(
                latest("i-a", "xp.cpu.core.utilization", "cpu=cpu0,state=idle", 0.2), latest("i-a", "xp.cpu.core.utilization", "cpu=cpu1,state=idle", 0.1),
                latest("i-a", "xp.cpu.core.utilization", "cpu=cpu2,state=idle", 0.1), latest("i-a", "xp.cpu.core.utilization", "cpu=cpu3,state=idle", 0.1),
                latest("i-b", "xp.cpu.core.utilization", "cpu=cpu0,state=idle", 0.5), latest("i-b", "xp.cpu.core.utilization", "cpu=cpu1,state=idle", 0.5));
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.loadPerCore(Map.of("i-a", 6.4, "i-b", 2.0, "i-nocores", 99.0), cores, 1.5);
        assertEquals(List.of("i-a"), hits.stream().map(PredefinedHostSignals.Hit::instanceId).toList(), "2.0 on 2 cores is 1.0 per core; no core count, no judgement");
        assertEquals("Load averaged 6.4 over 10 minutes on 4 CPU cores: 1.6 per core (alert above 1.5).", hits.get(0).text());
    }

    @Test
    void connectionTrackingAndFileHandlesAgainstTheirLimits() {
        List<Map<String, Object>> rows = List.of(
                latest("i-a", "system.network.conntrack.count", "", 95_000), latest("i-a", "system.network.conntrack.max", "", 100_000),
                latest("i-b", "system.network.conntrack.count", "", 50_000), latest("i-b", "system.network.conntrack.max", "", 100_000),
                latest("i-a", "xp.fs.file_handles", "state=allocated", 9_500), latest("i-a", "xp.fs.file_handles", "state=max", 10_000),
                latest("i-c", "xp.fs.file_handles", "state=allocated", 9_999)); // no limit reported: not judged
        List<PredefinedHostSignals.Hit> ct = PredefinedHostSignals.conntrack(rows, 90);
        assertEquals(1, ct.size());
        assertEquals("95,000 of 100,000 tracked connections (95% full). New connections fail when the table is full: raise nf_conntrack_max.", ct.get(0).text());
        List<PredefinedHostSignals.Hit> files = PredefinedHostSignals.fileHandles(rows, 90);
        assertEquals(List.of("i-a"), files.stream().map(PredefinedHostSignals.Hit::instanceId).toList());
        assertTrue(PredefinedHostSignals.fileHandles(rows, 99).isEmpty(), "95% is under a 99% limit");
    }

    @Test
    void ec2NoticesAreNamedAndQuietOnesIgnored() {
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.ec2Events(List.of(
                latest("i-a", "xp.ec2.spot.interruption", "action=terminate,time=2026-12-08T10:02:00Z", 1),
                latest("i-a", "xp.ec2.rebalance_recommendation", "", 0),
                latest("i-b", "xp.ec2.maintenance.scheduled", "", 2)));
        assertEquals(2, hits.size());
        assertEquals("EC2 notice: Spot interruption notice (terminate at 2026-12-08T10:02:00Z).", hits.get(0).text());
        assertEquals("EC2 notice: 2 scheduled maintenance events.", hits.get(1).text());
    }

    @Test
    void anAzureVmsScheduledEventsAreWordedForAzure() {
        String vm = "az-0a1b2c3d-0000-4000-8000-00000000abcd";
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.ec2Events(List.of(
                latest(vm, "xp.ec2.spot.interruption", "action=evict,time=2026-12-17T10:02:00Z", 1),
                latest(vm, "xp.ec2.maintenance.scheduled", "", 1)));
        assertEquals(1, hits.size());
        assertEquals("Azure notice: Spot eviction notice (evicted at 2026-12-17T10:02:00Z); 1 scheduled maintenance event.",
                hits.get(0).text(), "never \"EC2\" for an Azure VM");
    }

    private static Map<String, Object> group(String instance, String jvm, Object... kv) {
        Map<String, Object> r = new HashMap<>();
        r.put("g0", instance);
        r.put("g1", jvm);
        for (int i = 0; i < kv.length; i += 2) {
            r.put((String) kv[i], kv[i + 1]);
        }
        return r;
    }

    @Test
    void javaHeapThatStaysFullEvenAfterCollectionIsNamedPerJvm() {
        List<Map<String, Object>> floors = List.of(
                group("i-a", "xamops-service", "v", 0.95, "minutes", 5L),
                group("i-a", "billops", "v", 0.40, "minutes", 5L),          // collects back to 40%: healthy
                group("i-b", "media-ops", "v", 0.97, "minutes", 2L),        // only 2 minutes seen: not judged yet
                group("i-c", "app.jar", "v", 0.92, "minutes", 4L));
        List<Map<String, Object>> max = List.of(latest("i-a", "xp.jvm.heap.max", "container.name=xamops-service,jvm=xamops-service", 2.0 * (1L << 30)));
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.jvmHeap(floors, max, 90);
        assertEquals(List.of("i-a", "i-c"), hits.stream().map(PredefinedHostSignals.Hit::instanceId).toList());
        assertEquals(PredefinedAlertCatalog.JVM_HEAP, hits.get(0).key());
        assertTrue(hits.get(0).text().startsWith("Java heap nearly full for 5 minutes, even right after garbage collection: "
                + "xamops-service never below 95% of its 2.0 GB maximum. "), hits.get(0).text());
        assertTrue(hits.get(1).text().contains("app.jar never below 92% of its maximum"), "no maximum reported, no size invented");
        assertTrue(PredefinedHostSignals.jvmHeap(floors, max, 96).isEmpty(), "95% is under a 96% limit");
    }

    @Test
    void javaStuckCollectingGarbageIsTheShareOfTimeAcrossCollectors() {
        List<Map<String, Object>> rows = List.of(
                group("i-a", "xamops-service", "inc", 90.0, "secs", 300.0),  // 30%
                group("i-a", "billops", "inc", 3.0, "secs", 300.0),          // 1%
                group("i-b", "media-ops", "inc", 170.0, "secs", 120.0),      // 2 minutes covered: not judged
                group("i-c", "worker", "inc", 400.0, "secs", 240.0));        // capped at 100%
        List<PredefinedHostSignals.Hit> hits = PredefinedHostSignals.jvmGc(rows, 20);
        assertEquals(List.of("i-a", "i-c"), hits.stream().map(PredefinedHostSignals.Hit::instanceId).toList());
        assertEquals(PredefinedAlertCatalog.JVM_GC, hits.get(0).key());
        assertTrue(hits.get(0).text().startsWith("Java spent the last 5 minutes collecting garbage: xamops-service 30% of the time (90 s in 300 s)."),
                hits.get(0).text());
        assertTrue(hits.get(1).text().contains("worker 100% of the time"), hits.get(1).text());
    }

    @Test
    void heapSizesReadAsTheJvmCountsThem() {
        assertEquals("1.0 GB", PredefinedHostSignals.bytes(1L << 30));
        assertEquals("512 MB", PredefinedHostSignals.bytes(512L << 20));
    }
    @Test
    void readReportsOnlyTheKeysWhoseOwnCheckCompleted() {
        PredefinedHostSignals signals = new PredefinedHostSignals(org.mockito.Mockito.mock(com.xammer.cloud.xampulse.service.query.ClickHouseExecutor.class)) {
            @Override
            List<Hit> jvmHeap(Long accountId, java.time.Instant now, double pctLimit) {
                throw new IllegalStateException("query timed out");
            }
            @Override
            List<Hit> pressure(Long accountId, java.time.Instant now) {
                return List.of(new Hit(PredefinedAlertCatalog.RESOURCE_PRESSURE, "i-1", "Memory stalled."));
            }
        };
        java.util.Set<String> read = new java.util.HashSet<>();
        java.util.Set<String> on = java.util.Set.of(PredefinedAlertCatalog.JVM_HEAP, PredefinedAlertCatalog.RESOURCE_PRESSURE);
        List<PredefinedHostSignals.Hit> hits = signals.read(7L, java.time.Instant.parse("2026-02-01T10:00:00Z"), on::contains, key -> 90.0, read);
        assertEquals(1, hits.size());
        assertEquals(java.util.Set.of(PredefinedAlertCatalog.RESOURCE_PRESSURE), read, "the failed heap check and switched-off keys are not read");
    }
}
