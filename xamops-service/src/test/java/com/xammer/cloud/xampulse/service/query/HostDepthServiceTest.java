package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpHostDiskPerf;
import com.xammer.cloud.xampulse.dto.XpHostNetHealth;
import com.xammer.cloud.xampulse.service.query.HostDepthService.DiskInputs;
import com.xammer.cloud.xampulse.service.query.HostDepthService.Inc;
import com.xammer.cloud.xampulse.service.query.HostDepthService.NetInputs;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Disk latency and saturation, and network health, from rows as the store returns them. */
class HostDepthServiceTest {

    private static final Instant FROM = Instant.ofEpochSecond(0), TO = Instant.ofEpochSecond(3600);

    /** A rate row: t (epoch s), g0, optional g1, v (per second). */
    private static Map<String, Object> rate(long t, String g0, String g1, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("t", t);
        r.put("g0", g0);
        if (g1 != null) {
            r.put("g1", g1);
        }
        r.put("v", v);
        return r;
    }

    private static Map<String, Object> gauge(long t, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("t", t);
        r.put("v", v);
        return r;
    }

    private static double[] point(List<double[]> s, long tSec) {
        return s.stream().filter(p -> p[0] == tSec * 1000.0).findFirst().orElse(null);
    }

    @Test
    void aDiskAnswersInTimeSpentOverOperationsDoneAndAnIdleStepHasNoLatency() {
        // nvme0n1 in two steps: 200 reads/s taking 0.2 s per second (1 ms each), then idle; writes 50/s taking 0.5 s/s (10 ms).
        List<Map<String, Object>> ops = List.of(rate(60, "nvme0n1", "read", 200), rate(120, "nvme0n1", "read", 0),
                rate(60, "nvme0n1", "write", 50), rate(120, "nvme0n1", "write", 50));
        List<Map<String, Object>> opTime = List.of(rate(60, "nvme0n1", "read", 0.2), rate(120, "nvme0n1", "read", 0),
                rate(60, "nvme0n1", "write", 0.5), rate(120, "nvme0n1", "write", 1.0));
        List<Map<String, Object>> io = List.of(rate(60, "nvme0n1", null, 0.4), rate(120, "nvme0n1", null, 1.02));
        List<Map<String, Object>> weighted = List.of(rate(60, "nvme0n1", null, 0.7), rate(120, "nvme0n1", null, 3.5));
        DiskInputs in = new DiskInputs(ops, opTime, io, weighted,
                Map.of("nvme0n1", new Inc(12_000, 120)), Map.of("nvme0n1", new Inc(6_000, 120)),
                Map.of("nvme0n1", new Inc(12, 120)), Map.of("nvme0n1", new Inc(90, 120)),
                Map.of("nvme0n1", new Inc(85, 120)), Map.of("nvme0n1", new Inc(252, 120)));

        List<XpHostDiskPerf.Disk> disks = HostDepthService.disks(in);

        assertEquals(1, disks.size());
        XpHostDiskPerf.Disk d = disks.get(0);
        assertEquals("nvme0n1", d.device());
        assertEquals(1.0, d.readMs(), 1e-9, "range: 12 s reading over 12,000 reads = 1 ms per read");
        assertEquals(15.0, d.writeMs(), 1e-9, "90 s writing over 6,000 writes");
        assertEquals(100.0, d.readIops(), 1e-9);
        assertEquals(50.0, d.writeIops(), 1e-9);
        assertEquals(70.833, d.busyPct(), 1e-3);
        assertEquals(2.1, d.queue(), 1e-9, "average I/Os in flight: weighted I/O seconds per second");
        assertEquals(1.0, point(d.series().get("read_ms"), 60)[1], 1e-9);
        assertNull(point(d.series().get("read_ms"), 120), "no reads in that step: no read time to show, never 0 ms");
        assertEquals(20.0, point(d.series().get("write_ms"), 120)[1], 1e-9);
        assertEquals(20.0, d.peakWriteMs(), 1e-9);
        assertEquals(120_000L, d.peakWriteAt());
        assertEquals(100.0, point(d.series().get("busy_pct"), 120)[1], 1e-9, "a step a little over 100% busy (timing) is capped");
        assertEquals(3.5, d.peakQueue(), 1e-9);
    }

    @Test
    void aDiskWithoutWritesOrWithoutLatencyCountersSaysSoInsteadOfZero() {
        DiskInputs in = new DiskInputs(List.of(rate(60, "xvda", "read", 5)), List.of(), List.of(), List.of(),
                Map.of("xvda", new Inc(300, 60)), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
        XpHostDiskPerf.Disk d = HostDepthService.disks(in).get(0);
        assertEquals(5.0, d.readIops(), 1e-9);
        assertNull(d.readMs(), "no time counter: unknown, not 0 ms");
        assertNull(d.writeIops());
        assertNull(d.writeMs());
        assertNull(d.busyPct());
        assertFalse(d.series().containsKey("read_ms"));
        assertEquals(List.of(), HostDepthService.disks(new DiskInputs(List.of(), List.of(), List.of(), List.of(),
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of())), "a host that reports no disk counters has no disks");
    }

    @Test
    void diskQueriesAreTenantScopedAndReadOnlyWholeDisks() {
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        List<ScopedSql> seen = new ArrayList<>();
        when(executor.query(any(ScopedSql.class))).thenAnswer(inv -> {
            seen.add(inv.getArgument(0));
            return List.of();
        });
        QueryScopeFactory scopes = mock(QueryScopeFactory.class);
        when(scopes.build(any(), any(), any(), any())).thenReturn(new QueryScope(List.of(7L), FROM, TO, List.of(), List.of(), List.of(), List.of()));
        XpHostDiskPerf p = new HostDepthService(scopes, executor).diskPerf(null, 7L, "i-1", FROM, TO);
        assertEquals(List.of(), p.disks());
        assertEquals(10, seen.size());
        for (ScopedSql q : seen) {
            assertTrue(q.sql().contains(ScopedSql.TENANT_MARKER), "tenant scoped");
            assertTrue(q.params().contains("i-1"), "this host only");
            assertTrue(q.params().stream().anyMatch(x -> String.valueOf(x).contains(HostQueryService.WHOLE_DISK)), "whole disks only: " + q.params());
        }
    }

    private static NetInputs net(Map<String, Inc> segments, Map<String, Inc> listen, List<Map<String, Object>> segmentRates,
                                 Map<String, Inc> errors, Map<String, Inc> dropped, List<Map<String, Object>> count, List<Map<String, Object>> max,
                                 Double countNow, Double maxNow) {
        return new NetInputs(60, segments, listen, errors, dropped, segmentRates, List.of(), List.of(), List.of(), count, max, countNow, maxNow);
    }

    @Test
    void retransmissionsAreJudgedLikeThrottleRadarAndQuietStepsAreNotDrawn() {
        List<Map<String, Object>> rates = List.of(rate(60, "out", null, 1000), rate(60, "retrans", null, 30),
                rate(120, "out", null, 5), rate(120, "retrans", null, 2)); // 300 segments in that step: too few to judge
        XpHostNetHealth h = HostDepthService.netHealth("i-1", FROM, TO, net(
                Map.of("out", new Inc(100_000, 3600), "retrans", new Inc(3_000, 3600)),
                Map.of("drop", new Inc(12, 3600), "overflow", new Inc(10, 3600)), rates,
                Map.of(), Map.of(), List.of(), List.of(), null, null));
        assertEquals(3.0, h.tcp().retransPct(), 1e-9);
        assertTrue(h.tcp().enoughTraffic());
        assertEquals("WARNING", h.tcp().retransLevel(), "2% to 5%, as Throttle Radar judges it");
        assertEquals(12.0, h.tcp().listenDrops());
        assertEquals(10.0, h.tcp().listenOverflows(), "overflows are part of drops: both shown, never added");
        assertEquals("WARNING", h.tcp().listenLevel());
        List<double[]> pct = h.series().get("retrans_pct");
        assertEquals(1, pct.size(), "a step with fewer than 1,000 segments is left out, not drawn as 40%");
        assertEquals(3.0, pct.get(0)[1], 1e-9);
        assertNull(h.nic(), "no interface counters reported");
        assertNull(h.conntrack());
    }

    @Test
    void tooLittleTrafficIsNotJudgedAndAHostWithoutTcpCountersHasNoTcpPart() {
        XpHostNetHealth low = HostDepthService.netHealth("i-1", FROM, TO, net(
                Map.of("out", new Inc(900, 3600), "retrans", new Inc(90, 3600)), Map.of("overflow", new Inc(0, 3600)), List.of(),
                Map.of(), Map.of(), List.of(), List.of(), null, null));
        assertFalse(low.tcp().enoughTraffic());
        assertNull(low.tcp().retransPct());
        assertNull(low.tcp().retransLevel());
        assertEquals(900.0, low.tcp().segmentsOut(), "the counts are still shown");
        assertEquals("OK", low.tcp().listenLevel());
        assertNull(low.tcp().listenDrops(), "drops not reported by this agent: null, not 0");

        XpHostNetHealth none = HostDepthService.netHealth("i-1", FROM, TO, net(Map.of(), Map.of(), List.of(), Map.of(), Map.of(),
                List.of(), List.of(), null, null));
        assertNull(none.tcp());
        assertTrue(none.series().isEmpty());
    }

    @Test
    void interfaceErrorsAndTheConnectionTableAreReportedAsMeasured() {
        XpHostNetHealth h = HostDepthService.netHealth("i-1", FROM, TO, net(Map.of(), Map.of(), List.of(),
                Map.of("receive", new Inc(0, 3600), "transmit", new Inc(0, 3600)), Map.of("receive", new Inc(42, 3600)),
                List.of(gauge(60, 50_000), gauge(120, 250_000)), List.of(gauge(60, 262_144)), 240_000.0, 262_144.0));
        assertEquals(0.0, h.nic().errorsIn());
        assertEquals(0.0, h.nic().errorsOut());
        assertEquals(42.0, h.nic().droppedIn());
        assertNull(h.nic().droppedOut(), "not reported");
        assertEquals("WARNING", h.conntrack().level(), "240,000 of 262,144 now: over 80% full");
        assertEquals(95.367, h.conntrack().peakPct(), 1e-3, "the fullest step, against the table size in force then");
        assertEquals(2, h.series().get("conntrack_pct").size());
    }
}
