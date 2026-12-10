package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;

/**
 * The Java processes (JVMs) of one host, from their own HotSpot performance counters read by the agent: each one's heap,
 * garbage collection and threads at the end of the range, and its heap and collection time over the range. Values a
 * JVM does not publish are null, never 0. A JVM that stopped during the range is listed with when it was last seen.
 */
public record XpHostJvms(String instanceId, Instant from, Instant to, int stepSec, List<Jvm> jvms) {

    /**
     * One JVM. name: its container's name, else its jar or main class. gcSharePct: the share of the last 5 minutes it
     * spent collecting garbage (all collectors). heapFloorPct: the lowest heap use in that time, as a share of the
     * maximum: high even right after a collection means memory is not coming back.
     */
    public record Jvm(String name, String container, String pid, String version, String vm, String main,
                      Double heapUsedBytes, Double heapCommittedBytes, Double heapMaxBytes, Double heapUsedPct,
                      Double heapFloorPct, Double metaspaceBytes, Double threadsLive, Double threadsDaemon,
                      Double uptimeSec, Double gcSharePct, Instant lastSeen, List<Point> series) {}

    /** The JVM's heap in use and its maximum (bytes), and the share of time spent collecting garbage (%), per step. */
    public record Point(long t, Double heapUsedBytes, Double heapMaxBytes, Double gcSharePct) {}
}
