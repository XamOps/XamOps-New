package com.xammer.cloud.util;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Whether a proposed EC2 size can carry the workload that was measured on the current one.
 *
 * <p>The XamOps sizing matrix picks a target from peak CPU alone. That let it propose moves the
 * measurements do not support:
 * <ul>
 *   <li><b>Memory cuts with no memory data.</b> {@code r5.xlarge -> m5.xlarge} halves memory on a
 *       memory-optimised instance, and {@code t3.2xlarge -> t3.medium} goes from 32 GiB to 4 GiB.
 *       EC2 publishes no memory metric, so unless the CloudWatch agent reports one, nothing
 *       shows the workload fits.</li>
 *   <li><b>Burstable targets above their credit baseline.</b> A burstable instance earns CPU
 *       credits at a fixed baseline. If its sustained (average) CPU is above that, it runs out
 *       of credits and is throttled in standard mode or billed for surplus credits in unlimited
 *       mode. A low peak does not rule that out once the vCPU count shrinks.</li>
 *   <li><b>CPU peaks that would not fit.</b> Halving the vCPUs doubles the peak percentage.</li>
 * </ul>
 */
public final class Ec2RightsizingSafety {

    /** Highest peak CPU a target may reach after the move, in percent. */
    public static final double MAX_PROJECTED_PEAK_CPU = 80.0;

    /** Highest share of the target's memory the measured peak may occupy, in percent. */
    public static final double MAX_PROJECTED_MEMORY = 80.0;

    private Ec2RightsizingSafety() {
    }

    /** vCPU count and memory of an instance type. */
    public record InstanceSpec(int vcpus, long memoryMiB) {
        double memoryGiB() {
            return memoryMiB / 1024.0;
        }
    }

    /**
     * What was measured on the current instance. {@code averageCpuPercent} is the busiest day's
     * average CPU. Averages and memory may be unknown (null).
     */
    public record Measurements(double peakCpuPercent, Double averageCpuPercent, Double peakMemoryUsedPercent) {
    }

    /**
     * Why a measured fact rules the target out, or why the facts needed to check it are missing.
     *
     * @param missingEvidence true when the target may well fit but a needed metric is absent, so
     *                        installing the agent could clear it; false when the measurements
     *                        show it does not fit
     */
    public record Concern(String reason, boolean missingEvidence) {
    }

    /**
     * Baseline CPU utilization per vCPU for burstable types, as published by AWS. CloudWatch
     * reports CPU per instance on the same scale, so a t3.large at its baseline shows 30%.
     */
    private static final Map<String, Double> BURST_BASELINE_BY_SIZE = Map.of(
            "nano", 5.0, "micro", 10.0, "small", 20.0, "medium", 20.0,
            "large", 30.0, "xlarge", 40.0, "2xlarge", 40.0);

    /** T2 differs from the later families at its two largest sizes. */
    private static final Map<String, Double> T2_BASELINE_BY_SIZE = Map.of(
            "nano", 5.0, "micro", 10.0, "small", 20.0, "medium", 20.0,
            "large", 30.0, "xlarge", 22.5, "2xlarge", 17.0);

    /** The CPU credit baseline of a burstable type, or empty for a type that does not burst. */
    public static OptionalDouble burstBaselinePercent(String instanceType) {
        if (instanceType == null) {
            return OptionalDouble.empty();
        }
        String[] parts = instanceType.trim().toLowerCase(Locale.ROOT).split("\\.", 2);
        if (parts.length != 2) {
            return OptionalDouble.empty();
        }
        String family = parts[0];
        String size = parts[1];
        Double baseline;
        if (family.equals("t2")) {
            baseline = T2_BASELINE_BY_SIZE.get(size);
        } else if (family.equals("t3") || family.equals("t3a") || family.equals("t4g")
                || family.equals("t8i") || family.equals("t9g")) {
            baseline = BURST_BASELINE_BY_SIZE.get(size);
        } else {
            baseline = null;
        }
        return baseline == null ? OptionalDouble.empty() : OptionalDouble.of(baseline);
    }

    /**
     * The first reason the target cannot be trusted with the measured workload, or empty when it
     * fits on CPU, credit baseline and memory.
     */
    public static Optional<Concern> concern(String targetType, InstanceSpec current, InstanceSpec target,
                                            Measurements measured) {
        return concern(null, targetType, current, target, measured);
    }

    /**
     * As {@link #concern(String, InstanceSpec, InstanceSpec, Measurements)}, also knowing the
     * current type. A move between burstable types that earn at least as many credits per hour
     * (e.g. {@code t3.medium -> t3a.medium}) is not held to the target's baseline: the workload
     * meets the same credit budget today, so the move changes nothing about throttling or
     * surplus charges.
     */
    public static Optional<Concern> concern(String currentType, String targetType, InstanceSpec current,
                                            InstanceSpec target, Measurements measured) {
        if (current == null || target == null || current.vcpus() <= 0 || target.vcpus() <= 0) {
            return Optional.of(new Concern(
                    "vCPU and memory details for this size are unavailable, so headroom cannot be checked",
                    true));
        }
        double cpuRatio = (double) current.vcpus() / target.vcpus();

        double projectedPeak = measured.peakCpuPercent() * cpuRatio;
        if (projectedPeak > MAX_PROJECTED_PEAK_CPU) {
            return Optional.of(new Concern(String.format(Locale.ROOT,
                    "Peak CPU would reach about %.0f%% on %s (%d vCPU), above the %.0f%% ceiling",
                    projectedPeak, targetType, target.vcpus(), MAX_PROJECTED_PEAK_CPU), false));
        }

        OptionalDouble baseline = burstBaselinePercent(targetType);
        OptionalDouble currentBaseline = burstBaselinePercent(currentType);
        boolean noFewerCredits = baseline.isPresent() && currentBaseline.isPresent()
                && baseline.getAsDouble() * target.vcpus() >= currentBaseline.getAsDouble() * current.vcpus();
        if (baseline.isPresent() && !noFewerCredits) {
            if (measured.averageCpuPercent() == null) {
                return Optional.of(new Concern(String.format(Locale.ROOT,
                        "Average CPU is unavailable, so %s's %.0f%% credit baseline cannot be checked",
                        targetType, baseline.getAsDouble()), true));
            }
            double projectedAverage = measured.averageCpuPercent() * cpuRatio;
            if (projectedAverage > baseline.getAsDouble()) {
                return Optional.of(new Concern(String.format(Locale.ROOT,
                        "On its busiest day CPU would average about %.0f%% on %s, above its %.0f%% credit "
                                + "baseline — it would run out of CPU credits (throttled in standard mode, extra "
                                + "charges in unlimited mode)",
                        projectedAverage, targetType, baseline.getAsDouble()), false));
            }
        }

        if (target.memoryMiB() < current.memoryMiB()) {
            if (measured.peakMemoryUsedPercent() == null) {
                return Optional.of(new Concern(String.format(Locale.ROOT,
                        "Cuts memory from %s GiB to %s GiB and this instance reports no memory metrics. "
                                + "Install the CloudWatch agent so memory headroom can be checked",
                        gib(current), gib(target)), true));
            }
            double projectedMemory = measured.peakMemoryUsedPercent()
                    * ((double) current.memoryMiB() / target.memoryMiB());
            if (projectedMemory > MAX_PROJECTED_MEMORY) {
                return Optional.of(new Concern(String.format(Locale.ROOT,
                        "Peak memory would use about %.0f%% of %s's %s GiB, above the %.0f%% ceiling",
                        projectedMemory, targetType, gib(target), MAX_PROJECTED_MEMORY), false));
            }
        }
        return Optional.empty();
    }

    private static String gib(InstanceSpec spec) {
        double value = spec.memoryGiB();
        return value == Math.rint(value)
                ? String.valueOf((long) value)
                : String.format(Locale.ROOT, "%.1f", value);
    }
}
