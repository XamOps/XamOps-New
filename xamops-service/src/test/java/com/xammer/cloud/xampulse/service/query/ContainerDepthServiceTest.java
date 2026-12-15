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

/** Inside a container: its processes, and where its memory goes, from rows as the store returns them. */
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
}
