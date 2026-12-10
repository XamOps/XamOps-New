package com.xammer.cloud.xampulse.service.query;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
}
