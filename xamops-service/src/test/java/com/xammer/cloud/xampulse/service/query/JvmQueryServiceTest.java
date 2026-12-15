package com.xammer.cloud.xampulse.service.query;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The host page's Java card, folded from the latest rows as the store returns them. */
class JvmQueryServiceTest {

    private static Map<String, Object> row(String metric, String labels, double v, long ts) {
        Map<String, Object> r = new HashMap<>();
        r.put("instance_id", "i-1");
        r.put("metric", metric);
        r.put("labels_key", labels);
        r.put("v", v);
        r.put("last_ts", ts);
        return r;
    }

    @Test
    void generationsAddUpAndTheNewestInfoNamesTheRunningProcess() {
        String svc = "container.name=xamops-service,jvm=xamops-service";
        Map<String, JvmQueryService.Acc> jvms = new TreeMap<>();
        JvmQueryService.latest(List.of(
                row("xp.jvm.heap.used", svc + ",generation=young", 100, 1000),
                row("xp.jvm.heap.used", svc + ",generation=old", 300, 1000),
                row("xp.jvm.heap.max", svc, 1000, 1000),
                row("xp.jvm.heap.utilization", svc, 0.4, 1000),
                row("xp.jvm.threads", svc + ",state=live", 80, 1000),
                row("xp.jvm.threads", svc + ",state=daemon", 60, 1000),
                row("xp.jvm.info", svc + ",main=app.jar,pid=111,version=25.0.1,vm=OpenJDK 64-Bit Server VM", 1, 900), // before a restart
                row("xp.jvm.info", svc + ",main=app.jar,pid=222,version=25.0.1,vm=OpenJDK 64-Bit Server VM", 1, 1000),
                row("xp.jvm.heap.used", "jvm=worker.jar,generation=young", 50, 960),
                row("xp.jvm.uptime", "generation=young", 5, 1000)), jvms); // no jvm label: not a JVM's row

        assertEquals(List.of("worker.jar", "xamops-service"), List.copyOf(jvms.keySet()));
        var svcJvm = jvms.get("xamops-service").toJvm("xamops-service");
        assertEquals(400.0, svcJvm.heapUsedBytes());
        assertEquals(1000.0, svcJvm.heapMaxBytes());
        assertEquals(40.0, svcJvm.heapUsedPct());
        assertEquals(80.0, svcJvm.threadsLive());
        assertEquals(60.0, svcJvm.threadsDaemon());
        assertEquals("222", svcJvm.pid());
        assertEquals("xamops-service", svcJvm.container());
        assertEquals("OpenJDK 64-Bit Server VM", svcJvm.vm());
        assertEquals(1000L, svcJvm.lastSeen().getEpochSecond());

        var worker = jvms.get("worker.jar").toJvm("worker.jar");
        assertNull(worker.container());
        assertNull(worker.heapMaxBytes(), "not published, never 0");
        assertEquals(960L, worker.lastSeen().getEpochSecond());
    }

    @Test
    void aRangeInThePastReadsTheJvmsAsTheyWereThen() {
        java.time.Instant to = java.time.Instant.ofEpochSecond(1_800_000_000L);
        QueryScope range = new QueryScope(List.of(7L), to.minusSeconds(3600), to, List.of(), List.of("i-1"), List.of(), List.of());
        List<ScopedSql> seen = new java.util.ArrayList<>();
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        when(executor.query(any(ScopedSql.class))).thenAnswer(inv -> {
            seen.add(inv.getArgument(0));
            return List.of();
        });
        new JvmQueryService(mock(QueryScopeFactory.class), executor).jvmsInScope(range, "i-1");

        ScopedSql latest = seen.stream().filter(q -> q.sql().startsWith("SELECT instance_id, metric, labels_key, argMaxMerge(last_state) AS v")).findFirst().orElseThrow();
        assertTrue(latest.sql().contains("ts <= toDateTime(?, 'UTC')"), latest.sql());
        assertTrue(latest.params().contains(to.getEpochSecond()), latest.params().toString());
    }
}
