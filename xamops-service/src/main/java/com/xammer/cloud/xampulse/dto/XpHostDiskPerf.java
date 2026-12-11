package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * How fast each whole disk of one host answered and how hard it was pushed, from the hostmetrics disk scraper's
 * cumulative counters (system.disk.operations, operation_time, io_time, weighted_io_time; per device and direction).
 * Partitions are left out: their operations are already counted on the disk underneath. A value the host does not report
 * is null, never 0. Range values are worked out from the same buckets the charts draw, so the two always agree.
 */
public record XpHostDiskPerf(String instanceId, Instant from, Instant to, int stepSec, List<Disk> disks) {

    /**
     * One whole disk over the range.
     *
     * @param readMs     average time one read took, in milliseconds: time spent reading over reads done (null: no reads)
     * @param writeMs    the same for writes
     * @param readIops   reads per second, averaged over the range
     * @param writeIops  writes per second, averaged over the range
     * @param busyPct    share of the range with at least one I/O in flight (iostat %util). On NVMe and EBS, which serve many
     *                   requests at once, 100% does not mean the disk is full: latency and queue say that
     * @param queue      average number of I/Os in flight (iostat aqu-sz), from the weighted I/O time
     * @param peakReadMs the slowest step's average read time, and when that step began (epoch ms); likewise for writes
     * @param series     per step: read_ms, write_ms, read_iops, write_iops, busy_pct, queue ([epoch ms, value])
     */
    public record Disk(String device, Double readMs, Double writeMs, Double readIops, Double writeIops, Double busyPct, Double queue,
                       Double peakReadMs, Long peakReadAt, Double peakWriteMs, Long peakWriteAt, Double peakQueue,
                       Map<String, List<double[]>> series) {}
}
