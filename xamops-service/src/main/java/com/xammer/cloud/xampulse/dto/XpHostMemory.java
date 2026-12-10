package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;

/**
 * Where one host's memory goes, as the agent reads it from /proc/meminfo and each process's status (agent 1.8.0 and
 * later; before that kinds and owners are empty). kinds add up to the RAM (totalBytes): apps, shared, file_cache,
 * kernel_cache, kernel, other and free; file_cache and kernel_cache are handed back on demand. owners are containers (all
 * their processes) and host programs (all processes of that name), the biggest first, with their own memory in RAM and in
 * swap; "other" adds up the rest. history is the biggest owners' memory over the range. Swap values are null when the
 * host has no swap.
 */
public record XpHostMemory(String instanceId, Instant from, Instant to, int stepSec, Instant at, Double totalBytes,
                           List<Kind> kinds, Double swapUsedBytes, Double swapTotalBytes, List<Owner> owners,
                           List<OwnerSeries> history) {

    public record Kind(String kind, double bytes) {}

    /** type: container, process or other. */
    public record Owner(String name, String type, double residentBytes, double swapBytes) {}

    public record OwnerSeries(String name, String type, List<Point> points) {}

    public record Point(long t, Double residentBytes, Double swapBytes) {}
}
