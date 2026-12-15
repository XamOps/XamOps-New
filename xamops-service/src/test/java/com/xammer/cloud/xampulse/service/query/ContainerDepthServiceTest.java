package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpContainerInside;
import com.xammer.cloud.xampulse.dto.XpHostJvms;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Inside a container: its processes, where its memory goes, its disk and its requests, from rows as the store returns them. */
class ContainerDepthServiceTest {

    private static final String SHOP = "a".repeat(64), SHOP_OLD = "b".repeat(64), OTHER = "c".repeat(64);
    private static final Map<String, String> NAMES = Map.of(SHOP, "shop", SHOP_OLD, "shop", OTHER, "billing");
    private static final double GIB = 1024.0 * 1024 * 1024;

    private static Map<String, Object> proc(String metric, String pid, String name, String cgroup, double v, long lastT) {
        Map<String, Object> r = new HashMap<>();
        r.put("metric", metric);
        r.put("pid", pid);
        r.put("name", name);
        r.put("user", "app");
        r.put("cgroup", cgroup);
        r.put("v", v);
        r.put("last_t", lastT);
        return r;
    }

    private static String docker(String id) {
        return "0::/system.slice/docker-" + id + ".scope";
    }

    @Test
    void onlyTheNewestScrapesProcessesOfThisContainerAreListed() {
        List<Map<String, Object>> rows = List.of(
                proc("process.cpu.utilization", "101", "java", docker(SHOP), 0.25, 1000),
                proc("process.memory.utilization", "101", "java", docker(SHOP), 30.0, 1000),
                proc("process.memory.utilization", "102", "sh", docker(SHOP), 1.5, 995),         // under the CPU threshold
                proc("process.cpu.utilization", "103", "gunicorn", docker(SHOP_OLD), 0.10, 400), // ended ten minutes ago
                proc("process.cpu.utilization", "201", "node", docker(OTHER), 0.50, 1000),       // another container
                proc("process.cpu.utilization", "301", "sshd", "0::/system.slice/ssh.service", 0.01, 1000));

        XpContainerInside.Processes p = ContainerDepthService.processesOf("i-1", "shop", rows, NAMES, 8 * GIB, 4);

        assertTrue(p.reported());
        assertEquals(Instant.ofEpochSecond(1000), p.at());
        assertEquals(List.of(101L, 102L), p.processes().stream().map(XpContainerInside.Process::pid).toList());
        XpContainerInside.Process java = p.processes().get(0);
        assertEquals(25.0, java.cpuPct(), 1e-9, "a fraction of the whole host's CPU, as percent");
        assertEquals(30.0, java.memPct(), 1e-9, "already a percentage of the host's RAM: not multiplied again");
        assertEquals(0.30 * 8 * GIB, java.memBytes(), 1, "resident memory from its share of the host's RAM");
        XpContainerInside.Process sh = p.processes().get(1);
        assertNull(sh.cpuPct(), "under the agent's reporting threshold: unknown, never shown as 0%");
        assertEquals("app", sh.user());
        assertEquals(4, p.hostCpus());
    }

    @Test
    void theHostsVcpuCountIsItsNewestReportedValue() {
        assertEquals(8, ContainerDepthService.cpusOf(List.of(latest("system.cpu.logical.count", "", 4, 100), latest("system.cpu.logical.count", "", 8, 900))),
                "resized: the newest count");
        assertNull(ContainerDepthService.cpusOf(List.of()), "not reported: unknown, so CPU stays a share of the host");
        assertNull(ContainerDepthService.cpusOf(List.of(latest("system.cpu.logical.count", "", 0, 900))), "never 0 vCPUs");
    }

    @Test
    void aHostWithoutProcessDataIsNotMeasuredRatherThanEmpty() {
        XpContainerInside.Processes p = ContainerDepthService.processesOf("i-1", "shop", List.of(), NAMES, null, null);
        assertFalse(p.reported());
        assertNull(p.at());
        assertEquals(List.of(), p.processes());
        XpContainerInside.Processes noName = ContainerDepthService.processesOf("i-1", "shop",
                List.of(proc("process.cpu.utilization", "9", "java", docker("d".repeat(64)), 0.2, 50)), NAMES, null, null);
        assertTrue(noName.reported());
        assertEquals(List.of(), noName.processes(), "a container the metrics never named is not guessed to be this one");
    }

    private static Map<String, Object> latest(String metric, String labels, double v, long ts) {
        Map<String, Object> r = new HashMap<>();
        r.put("instance_id", "i-1");
        r.put("metric", metric);
        r.put("labels_key", labels);
        r.put("v", v);
        r.put("last_ts", ts);
        return r;
    }

    private static Map<String, Object> pt(long t, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("t", t);
        r.put("v", v);
        return r;
    }

    private static final String SHOP_LABELS = "container.id=" + SHOP + ",container.image.name=shop:2,container.name=shop";
    private static final String OLD_LABELS = "container.id=" + SHOP_OLD + ",container.image.name=shop:1,container.name=shop";

    private static XpHostJvms.Jvm jvm(String container, Double heapMax) {
        return new XpHostJvms.Jvm("shop", container, "1", "21", "OpenJDK", "app.jar", 1.0 * GIB, 1.5 * GIB, heapMax, 30.0, 20.0,
                0.2 * GIB, 40.0, 30.0, 3600.0, 1.0, Instant.ofEpochSecond(1000), List.of());
    }

    @Test
    void memoryIsSplitWithoutAddingOverlappingCounts() {
        List<Map<String, Object>> rows = List.of(
                latest("container.memory.usage.total", OLD_LABELS, 9 * GIB, 400),  // the previous deploy, older
                latest("container.memory.usage.total", SHOP_LABELS, 3 * GIB, 1000),
                latest("container.memory.usage.limit", SHOP_LABELS, 4 * GIB, 1000),
                latest("container.memory.file", SHOP_LABELS, 1.25 * GIB, 1000),
                latest("container.memory.total_cache", SHOP_LABELS, 7 * GIB, 1000),     // v1 name: v2 is preferred
                latest("container.memory.usage.total", "container.id=" + OTHER + ",container.name=billing", 5 * GIB, 1000),
                latest("xp.memory.owner.usage", "owner=shop,owner.type=container,state=resident", 2.5 * GIB, 990),
                latest("xp.memory.owner.usage", "owner=shop,owner.type=container,state=swap", 0, 990),
                latest("xp.memory.owner.usage", "owner=shop,owner.type=process,state=resident", 9 * GIB, 990)); // a host program named shop
        Map<String, List<Map<String, Object>>> series = Map.of("used", List.of(pt(60, 2 * GIB), pt(120, 3 * GIB)), "app", List.of(), "file_cache", List.of(pt(60, GIB)));

        XpContainerInside.Memory m = ContainerDepthService.memoryOf("i-1", "shop", rows, 16 * GIB, List.of(jvm("shop", 3.8 * GIB)), 60, series);

        assertEquals(3 * GIB, m.usedBytes(), 1, "the newest deploy's value, not the old container's");
        assertEquals(4 * GIB, m.limitBytes(), 1);
        assertFalse(m.noLimit());
        assertEquals(2.5 * GIB, m.appBytes(), 1, "its own processes only, not a host program of the same name");
        assertEquals(0.5 * GIB, m.otherBytes(), 1, "used minus its processes' own memory");
        assertEquals(1.25 * GIB, m.fileCacheBytes(), 1, "cgroup v2 file cache, shown beside used and never added to it");
        assertEquals(0.0, m.swapBytes());
        assertEquals(Instant.ofEpochSecond(1000), m.at());
        assertEquals(1, m.jvms().size());
        assertEquals(1, m.findings().size(), "Java's heap may reach 95% of the limit");
        assertEquals("jvm_heap_vs_limit", m.findings().get(0).code());
        assertEquals("WARNING", m.findings().get(0).severity());
        assertEquals(List.of(), ContainerDepthService.findings("shop", 4 * GIB, null, List.of(new XpContainerInside.Jvm("shop", GIB, GIB, 3.0 * GIB, null))),
                "a heap that may reach 75% of the limit leaves room: no finding");
        assertEquals(java.util.Set.of("used", "file_cache"), m.series().keySet(), "a series with no points is left out");
        assertEquals(120_000.0, m.series().get("used").get(1)[0]);
    }

    @Test
    void ownMemoryAboveUsedIsNotSubtractedAndNoLimitIsSaid() {
        List<Map<String, Object>> rows = List.of(
                latest("container.memory.usage.total", SHOP_LABELS, 1 * GIB, 1000),
                latest("container.memory.usage.limit", SHOP_LABELS, 15.9 * GIB, 1000), // the host's memory: no limit set
                latest("xp.memory.owner.usage", "owner=shop,owner.type=container,state=resident", 1.4 * GIB, 1000));
        XpContainerInside.Memory m = ContainerDepthService.memoryOf("i-1", "shop", rows, 16 * GIB, List.of(jvm("shop", 15.0 * GIB)), 60, Map.of());
        assertTrue(m.noLimit());
        assertNull(m.limitBytes(), "the host's memory is not a limit");
        assertNull(m.otherBytes(), "forked workers count shared pages once per process: never a negative or made-up rest");
        assertNull(m.fileCacheBytes(), "not reported: null, not 0");
        assertEquals(List.of(), m.findings(), "no limit, so Java's heap is not judged against one");
    }

    @Test
    void javaHeapAtOrAboveTheLimitIsCriticalAndSwapIsSaid() {
        List<XpContainerInside.Jvm> javas = List.of(new XpContainerInside.Jvm("shop", GIB, 2.0 * GIB, 4.4 * GIB, 0.2 * GIB));
        var f = ContainerDepthService.findings("shop", 4 * GIB, 512.0 * 1024 * 1024, javas);
        assertEquals(List.of("jvm_heap_vs_limit", "container_swapping"), f.stream().map(x -> x.code()).toList());
        assertEquals("CRITICAL", f.get(0).severity());
        assertTrue(f.get(0).title().contains("110%"), f.get(0).title());
        assertEquals(java.util.Set.of("heap_max_bytes", "limit_bytes", "of_limit_pct"), f.get(0).evidence().keySet(),
                "bytes and a percent: the evidence row formats keys by their suffix");
        assertEquals(110.0, f.get(0).evidence().get("of_limit_pct").doubleValue(), 1e-9);
        assertEquals(4 * GIB, f.get(0).evidence().get("limit_bytes").doubleValue(), 1);
        assertEquals(java.util.Set.of("swap_bytes"), f.get(1).evidence().keySet());
        assertEquals(List.of(), ContainerDepthService.findings("shop", 4 * GIB, 1024.0, List.of()), "a little swap is not a finding");
    }

    // ------------------------------------------------------------------ disk

    private static Map<String, Object> item(String item, String kind, double v, long ts) {
        return latest(ContainerDepthService.DOCKER_ITEM, "in_use=true,item=" + item + ",kind=" + kind, v, ts);
    }

    private static Map<String, Object> first(String item, String kind, double v, long firstTs) {
        Map<String, Object> r = latest(ContainerDepthService.DOCKER_ITEM, "in_use=true,item=" + item + ",kind=" + kind, v, 0);
        r.put("first_ts", firstTs);
        return r;
    }

    private static Map<String, Object> point(long t, String g0, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("t", t);
        r.put("g0", g0);
        r.put("v", v);
        return r;
    }

    private static final String TOTALS = ContainerDepthService.DOCKER_USAGE;

    @Test
    void itsDiskIsTheNewestScanWithGrowthSinceTheFirstScanInTheRange() {
        List<Map<String, Object>> rows = List.of(
                latest(TOTALS, "kind=logs,state=total", 9 * GIB, 3000),
                item("shop", "logs", 6 * GIB, 3000), item("shop", "container", 0.5 * GIB, 3000),
                item("shop", "logs", 4 * GIB, 2100), // an older scan in the 45 minutes
                item("billing", "logs", 1 * GIB, 3000));
        List<Map<String, Object>> firsts = List.of(first("shop", "logs", 2 * GIB, 60), first("shop", "container", 0.5 * GIB, 60),
                first("billing", "logs", 1 * GIB, 60));
        List<Map<String, Object>> series = List.of(point(0, "logs", 2 * GIB), point(1800, "logs", 4 * GIB), point(2700, "logs", 6 * GIB),
                point(2700, "container", 0.5 * GIB));

        XpContainerInside.Disk d = ContainerDepthService.diskOf("i-1", "shop", rows, firsts, series, 900);

        assertTrue(d.scanned());
        assertEquals(3000L, d.at().getEpochSecond());
        assertEquals(6 * GIB, d.logBytes());
        assertEquals(0.5 * GIB, d.writableBytes());
        assertEquals(2 * GIB, d.logBytesAtStart(), "what it was at the range's first scan");
        assertNull(d.underBytes());
        assertEquals(List.of("writable", "logs"), List.copyOf(d.series().keySet()));
        assertEquals(3, d.series().get("logs").size());
        assertEquals(1_800_000.0, d.series().get("logs").get(1)[0], "epoch ms");
    }

    @Test
    void aContainerNotAmongTheBiggestIsUnderTheSmallestListedNeverZero() {
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        rows.add(latest(TOTALS, "kind=images,state=total", 90 * GIB, 3000));
        for (int i = 0; i < ContainerDepthService.DOCKER_ITEMS; i++) {
            rows.add(item("big" + i, "image", (100 - i) * 1e6, 3000));
        }
        rows.add(item("shop", "logs", 999 * GIB, 2000)); // an earlier scan, when it was listed: not now

        XpContainerInside.Disk d = ContainerDepthService.diskOf("i-1", "shop", rows, List.of(), List.of(), 60);

        assertTrue(d.scanned());
        assertNull(d.writableBytes());
        assertNull(d.logBytes());
        assertEquals(76e6, d.underBytes(), "smaller than the smallest of the 25 listed");
    }

    @Test
    void withFewerThan25ItemsAnUnlistedWritableLayerWrote0Bytes() {
        List<Map<String, Object>> rows = List.of(latest(TOTALS, "kind=logs,state=total", GIB, 3000), item("shop", "logs", 20e6, 3000));
        XpContainerInside.Disk d = ContainerDepthService.diskOf("i-1", "shop", rows, List.of(first("shop", "logs", 20e6, 3000)), List.of(), 60);
        assertEquals(0.0, d.writableBytes(), "the agent leaves out items of 0 bytes; its log folder says it was in the scan");
        assertEquals(20e6, d.logBytes());
        assertNull(d.logBytesAtStart(), "the only scan in the range is the newest: no growth to show");
        assertNull(d.underBytes());
    }

    @Test
    void aHostWithoutADockerScanIsNotScannedRatherThanEmpty() {
        XpContainerInside.Disk d = ContainerDepthService.diskOf("i-1", "shop", List.of(), List.of(), List.of(), 60);
        assertFalse(d.scanned());
        assertNull(d.at());
        assertNull(d.writableBytes());
        assertNull(d.logBytes());
        assertTrue(d.series().isEmpty());
    }

    // ------------------------------------------------------------------ requests

    private static Map<String, Object> svc(String service, long calls, long errors, double p50, double p95, double p99) {
        Map<String, Object> r = new HashMap<>();
        r.put("service", service);
        r.put("n_calls", calls);
        r.put("n_errors", errors);
        r.put("t_ms", calls * 10.0);
        r.put("p50", p50);
        r.put("p95", p95);
        r.put("p99", p99);
        return r;
    }

    private static Map<String, Object> step(long t, long calls, long errors, double p95) {
        Map<String, Object> r = new HashMap<>();
        r.put("t", t);
        r.put("n_calls", calls);
        r.put("n_errors", errors);
        r.put("p95", p95);
        return r;
    }

    private static Map<String, Object> op(String service, String name, long calls, long errors, double tMs, double p95) {
        Map<String, Object> r = new HashMap<>();
        r.put("service", service);
        r.put("name", name);
        r.put("n_calls", calls);
        r.put("n_errors", errors);
        r.put("t_ms", tMs);
        r.put("p95", p95);
        return r;
    }

    private static List<Map<String, Object>> host(long tagged, long untagged) {
        Map<String, Object> r = new HashMap<>();
        r.put("tagged", tagged);
        r.put("untagged", untagged);
        return List.of(r);
    }

    @Test
    void itsRequestsAreCountedPerStepWithErrorShareAndLatency() {
        XpContainerInside.Requests q = ContainerDepthService.requestsOf("i-1", "shop", host(1300, 0),
                List.of(step(1200, 600, 6, 80), step(0, 300, 0, 40)),
                List.of(svc("", 1200, 6, 12, 60, 150), svc("shop-api", 1000, 6, 12, 70, 160), svc("shop-worker", 200, 0, 9, 20, 30)),
                List.of(op("shop-api", "GET /cart", 900, 6, 18_000, 70), op("shop-worker", "process order", 200, 0, 2_000, 20)), 600);

        assertTrue(q.traced());
        assertEquals(1200, q.requests());
        assertEquals(6, q.errors());
        assertEquals(60.0, q.p95Ms());
        assertEquals(List.of("shop-api", "shop-worker"), q.services().stream().map(XpContainerInside.Service::name).toList(),
                "the all-services row is the total, not a service");
        assertEquals("GET /cart", q.operations().get(0).name());
        assertEquals(List.of(0.5, 1.0), q.series().get("rate").stream().map(p -> p[1]).toList(), "requests per second, oldest first");
        assertEquals(1.0, q.series().get("error_pct").get(1)[1], 1e-9);
        assertEquals(1_200_000.0, q.series().get("p95_ms").get(1)[0]);
    }

    @Test
    void aHostWhoseTracerNamesNoContainerIsToldApartFromAQuietContainer() {
        XpContainerInside.Requests untagged = ContainerDepthService.requestsOf("i-1", "shop", host(0, 5000), List.of(), List.of(), List.of(), 60);
        assertFalse(untagged.traced());
        assertEquals(5000, untagged.hostUntagged());
        assertNull(untagged.p95Ms(), "no requests: no latency, never 0");
        assertTrue(untagged.series().isEmpty());

        // The tracer names containers, and this one served none: the totals row of an empty result is all zeros.
        XpContainerInside.Requests quiet = ContainerDepthService.requestsOf("i-1", "shop", host(900, 0), List.of(),
                List.of(svc("", 0, 0, Double.NaN, Double.NaN, Double.NaN)), List.of(), 60);
        assertFalse(quiet.traced());
        assertEquals(900, quiet.hostTagged());
        assertNull(quiet.p50Ms());
    }
}
