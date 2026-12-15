package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpHostDisk;
import com.xammer.cloud.xampulse.dto.XpHostMemory;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The host page's memory and disk cards, folded from rows as the store returns them. */
class HostUsageQueryServiceTest {

    private static final Instant TO = Instant.ofEpochSecond(3600);
    private static final QueryScope RANGE = new QueryScope(List.of(7L), Instant.ofEpochSecond(0), TO, List.of(), List.of("i-1"), List.of(), List.of());

    private static Map<String, Object> row(String metric, String labels, double v, long ts) {
        Map<String, Object> r = new HashMap<>();
        r.put("instance_id", "i-1");
        r.put("metric", metric);
        r.put("labels_key", labels);
        r.put("v", v);
        r.put("last_ts", ts);
        return r;
    }

    private static Map<String, Object> first(String labels, double v, long firstTs) {
        Map<String, Object> r = row("xp.disk.dir.usage", labels, v, 0);
        r.put("first_ts", firstTs);
        return r;
    }

    private static Map<String, Object> point(long t, String owner, String type, String state, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("t", t);
        r.put("g0", owner);
        r.put("g1", type);
        r.put("g2", state);
        r.put("v", v);
        return r;
    }

    /** latest: the latestMetrics rows; fs: system.filesystem.usage; series: metricSeries; firsts: firstInWindow. */
    private static HostUsageQueryService service(List<Map<String, Object>> latest, List<Map<String, Object>> fs,
                                                 List<Map<String, Object>> series, List<Map<String, Object>> firsts) {
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        when(executor.query(any(ScopedSql.class))).thenAnswer(inv -> {
            ScopedSql q = inv.getArgument(0);
            assertTrue(q.sql().contains(ScopedSql.TENANT_MARKER), "tenant scoped");
            if (q.sql().contains("argMin(v, t)")) {
                return firsts;
            }
            if (q.sql().contains("toStartOfInterval")) {
                return series;
            }
            if (q.params().contains("system.filesystem.usage")) {
                return fs;
            }
            return latest;
        });
        return new HostUsageQueryService(mock(QueryScopeFactory.class), executor);
    }

    @Test
    void memoryIsTheNewestScrapeKindsAddUpAndAStoppedContainerIsGone() {
        String billops = "owner=billops,owner.type=container,state=";
        List<Map<String, Object>> latest = List.of(
                row("xp.memory.usage", "kind=apps", 600, 3540), row("xp.memory.usage", "kind=file_cache", 250, 3540),
                row("xp.memory.usage", "kind=free", 150, 3540), row("xp.memory.usage", "kind=kernel", 0, 3540),
                row("xp.memory.swap", "state=used", 30, 3540), row("xp.memory.swap", "state=free", 20, 3540),
                row("xp.memory.owner.usage", billops + "resident", 400, 3540),
                row("xp.memory.owner.usage", billops + "swap", 25, 3540),
                row("xp.memory.owner.usage", "owner=other,owner.type=other,state=resident", 500, 3540),
                row("xp.memory.owner.usage", "owner=nginx,owner.type=process,state=resident", 90, 3540),
                row("xp.memory.owner.usage", "owner=old-job,owner.type=container,state=resident", 300, 3300)); // stopped
        List<Map<String, Object>> series = List.of(
                point(3480, "billops", "container", "resident", 380), point(3540, "billops", "container", "resident", 400),
                point(3540, "billops", "container", "swap", 25), point(3540, "old-job", "container", "resident", 1));

        XpHostMemory m = service(latest, List.of(), series, List.of()).memoryInScope(RANGE, "i-1");

        assertEquals(List.of("apps", "file_cache", "kernel", "free"), m.kinds().stream().map(XpHostMemory.Kind::kind).toList(), "in the agent's order");
        assertEquals(1000.0, m.totalBytes());
        assertEquals(30.0, m.swapUsedBytes());
        assertEquals(50.0, m.swapTotalBytes());
        assertEquals(3540L, m.at().getEpochSecond());
        assertEquals(List.of("billops", "nginx", "other"), m.owners().stream().map(XpHostMemory.Owner::name).toList(),
                "biggest first, the rest last, a container that stopped is not in memory now");
        assertEquals(25.0, m.owners().get(0).swapBytes());
        XpHostMemory.OwnerSeries h = m.history().get(0);
        assertEquals("billops", h.name());
        assertEquals(2, h.points().size());
        assertEquals(380.0, h.points().get(0).residentBytes());
        assertNull(h.points().get(0).swapBytes(), "not reported is null, never 0");
        assertTrue(m.history().stream().noneMatch(s -> s.name().equals("old-job")));
    }

    @Test
    void aHostWithAnOlderAgentHasNoSplitNotZeros() {
        XpHostMemory m = service(List.of(), List.of(), List.of(), List.of()).memoryInScope(RANGE, "i-1");
        assertTrue(m.kinds().isEmpty());
        assertNull(m.totalBytes());
        assertNull(m.swapUsedBytes());
        assertTrue(m.owners().isEmpty());
        assertNull(m.at());
    }

    @Test
    void diskIsTheNewestScanWithGrowthSinceTheFirstAndWhatWasNotMeasured() {
        String root = "mountpoint=/,path=";
        List<Map<String, Object>> latest = List.of(
                row("xp.disk.dir.usage", root + "/,type=dir", 80e9, 3000),
                row("xp.disk.dir.usage", root + "/var,type=dir", 50e9, 3000),
                row("xp.disk.dir.usage", root + "/var/lib/docker,type=docker", 40e9, 3000),
                row("xp.disk.dir.usage", root + "/old,type=dir", 10e9, 2100), // deleted after an earlier scan
                row("xp.disk.dir.usage", "mountpoint=/data,path=/data,type=dir", 5e9, 2900),
                row("xp.disk.scan.duration", "complete=true,mountpoint=/", 12, 3000),
                row("xp.disk.scan.duration", "complete=false,mountpoint=/", 300, 2100),
                row("xp.docker.disk.usage", "kind=images,state=total", 30e9, 3000),
                row("xp.docker.disk.usage", "kind=images,state=reclaimable", 12e9, 3000),
                row("xp.docker.disk.usage", "kind=logs,state=total", 6e9, 3000),
                row("xp.docker.disk.usage", "kind=logs,state=reclaimable", 0, 3000),
                row("xp.docker.item.usage", "in_use=true,item=billops,kind=logs", 5e9, 3000),
                row("xp.docker.item.usage", "in_use=false,item=app:1,kind=image", 12e9, 3000),
                row("xp.docker.item.usage", "in_use=false,item=pruned:0,kind=image", 9e9, 2100),
                row("xp.docker.repository.usage", "in_use=true,repository=billops", 2e9, 3000),
                row("xp.docker.repository.images", "in_use=true,repository=billops", 1, 3000),
                row("xp.docker.repository.usage", "in_use=true,repository=app", 1e9, 3000),
                row("xp.docker.repository.images", "in_use=true,repository=app", 1, 3000),
                row("xp.docker.repository.usage", "in_use=false,repository=app", 12e9, 3000),
                row("xp.docker.repository.images", "in_use=false,repository=app", 15, 3000),
                row("xp.docker.repository.usage", "in_use=false,repository=other", 20e9, 3000),
                row("xp.docker.repository.images", "in_use=false,repository=other", 30, 3000),
                row("xp.docker.repository.usage", "in_use=false,repository=pruned", 9e9, 2100)); // an earlier report
        List<Map<String, Object>> fs = List.of(
                row("system.filesystem.usage", "device=/dev/nvme0n1p1,mode=rw,mountpoint=/,state=used,type=xfs", 83e9, 3540),
                row("system.filesystem.usage", "device=/dev/nvme0n1p1,mode=rw,mountpoint=/,state=free,type=xfs", 17e9, 3540));
        List<Map<String, Object>> firsts = List.of(
                first(root + "/,type=dir", 70e9, 120), first(root + "/var,type=dir", 45e9, 120),
                first(root + "/var/lib/docker,type=docker", 39e9, 3000)); // first seen in the newest scan: no growth to show

        XpHostDisk d = service(latest, fs, List.of(), firsts).diskInScope(RANGE, "i-1");

        assertEquals(List.of("/", "/data"), d.filesystems().stream().map(XpHostDisk.Filesystem::mountpoint).toList(), "/ first");
        XpHostDisk.Filesystem r = d.filesystems().get(0);
        assertEquals(80e9, r.measuredBytes());
        assertEquals(70e9, r.measuredBytesAtStart());
        assertEquals(83e9, r.usedBytes());
        assertEquals(3e9, r.notMeasuredBytes(), 1, "df's used beyond what the scan could see");
        assertEquals(Boolean.TRUE, r.complete(), "the newest scan's own flag");
        assertEquals(12.0, r.scanSeconds());
        assertEquals(List.of("/var", "/var/lib/docker"), r.entries().stream().map(XpHostDisk.Entry::path).toList());
        assertEquals(45e9, r.entries().get(0).bytesAtStart());
        assertNull(r.entries().get(1).bytesAtStart());
        assertEquals("docker", r.entries().get(1).type());
        XpHostDisk.Filesystem data = d.filesystems().get(1);
        assertNull(data.notMeasuredBytes(), "df does not report it: unknown, not 0");
        assertNull(data.complete());

        assertEquals(List.of("images", "logs"), d.docker().kinds().stream().map(XpHostDisk.Kind::kind).toList());
        assertEquals(12e9, d.docker().kinds().get(0).reclaimableBytes());
        assertEquals(List.of("app:1", "billops"), d.docker().items().stream().map(XpHostDisk.Item::name).toList());
        assertEquals(3000L, d.docker().measuredAt().getEpochSecond());
        assertEquals(List.of("app", "billops", "other"), d.docker().repositories().stream().map(XpHostDisk.Repository::name).toList(),
                "the most to delete first, the rest last, nothing from an earlier report");
        XpHostDisk.Repository app = d.docker().repositories().get(0);
        assertEquals(1, app.inUseImages());
        assertEquals(15, app.unusedImages());
        assertEquals(1e9, app.inUseBytes());
        assertEquals(12e9, app.unusedBytes());
        assertEquals(0, d.docker().repositories().get(1).unusedImages(), "no unused point: none unused");
    }

    @Test
    void noScanYetIsNoFilesystemsAndNoDocker() {
        XpHostDisk d = service(List.of(), List.of(), List.of(), List.of()).diskInScope(RANGE, "i-1");
        assertTrue(d.filesystems().isEmpty());
        assertNull(d.docker());
    }

    @Test
    void aRangeInThePastReadsWhatWasTrueThenNotWhatCameAfter() {
        List<ScopedSql> seen = new java.util.ArrayList<>();
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        when(executor.query(any(ScopedSql.class))).thenAnswer(inv -> {
            seen.add(inv.getArgument(0));
            return List.of();
        });
        HostUsageQueryService svc = new HostUsageQueryService(mock(QueryScopeFactory.class), executor);
        svc.memoryInScope(RANGE, "i-1");
        svc.diskInScope(RANGE, "i-1");

        List<ScopedSql> latest = seen.stream().filter(q -> q.sql().startsWith("SELECT instance_id, metric, labels_key, argMaxMerge(last_state) AS v")).toList();
        assertEquals(3, latest.size(), "memory, filesystems and the disk scan");
        for (ScopedSql q : latest) {
            assertTrue(q.sql().contains("ts <= toDateTime(?, 'UTC')"), q.sql());
            assertTrue(q.params().contains(TO.getEpochSecond()), "bounded at the range's end: " + q.params());
        }
    }
}
