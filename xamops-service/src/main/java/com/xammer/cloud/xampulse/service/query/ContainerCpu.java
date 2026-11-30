package com.xammer.cloud.xampulse.service.query;

/**
 * Container CPU, from Docker's cumulative counter {@code container.cpu.usage.total} (nanoseconds of CPU time). Docker's
 * own {@code container.cpu.utilization} gauge is not used: on real hosts it stays on one value whatever the container
 * does (UAT, Nov 2026: 0.099 every minute while the container used between 0 and 0.17 cores, 0.5168 at all 473 points
 * for another). Units are percent of one CPU, as {@code docker stats} shows them: 100 is one full core.
 */
public final class ContainerCpu {

    public static final String COUNTER = "container.cpu.usage.total";
    /** Nanoseconds of CPU per second, divided by this, is percent of one CPU. */
    public static final double NS_PER_SECOND_TO_PCT = 1e7;

    private ContainerCpu() {}

    /** Percent of one CPU between two readings of the counter; null when it went down (a restart) or no time passed. */
    public static Double pctOfOneCpu(double firstNs, double lastNs, double spanMs) {
        if (spanMs <= 0 || lastNs < firstNs) {
            return null;
        }
        return (lastNs - firstNs) / (spanMs / 1000.0) / NS_PER_SECOND_TO_PCT;
    }

    /** A rate of the counter (nanoseconds per second) as percent of one CPU. */
    public static double fromRate(double nsPerSecond) {
        return nsPerSecond / NS_PER_SECOND_TO_PCT;
    }
}
