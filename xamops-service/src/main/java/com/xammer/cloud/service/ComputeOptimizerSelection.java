package com.xammer.cloud.service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * How a Compute Optimizer recommendation is reduced to one option and two cost figures.
 *
 * <p><b>Which option.</b> Compute Optimizer ranks its options; rank 1 is the one it considers the
 * best balance of savings and performance risk. The option with the largest saving was chosen
 * before, which is usually the smallest size on offer and so the one with the highest risk of
 * throttling the workload. The lowest rank is taken now, with the larger saving breaking a tie.
 *
 * <p><b>Which saving.</b> When the account has the "after discounts" savings estimation mode
 * on, each option also carries a saving that accounts for the Reserved Instances and Savings
 * Plans already covering it. That figure is what the customer would actually stop paying, so it
 * is preferred over the on-demand one whenever it is present.
 *
 * <p><b>Which costs.</b> Compute Optimizer reports a saving and the percentage of the current
 * cost that saving represents, so the current cost is {@code saving / percentage} and the
 * recommended cost is the difference. Those are AWS's own figures for the resource's real
 * platform, license and pricing model. Pricing the resource separately from the Price List gave
 * Linux on-demand rates for Windows and RHEL instances, omitted provisioned IOPS and throughput
 * for EBS, and for Lambda the cost was invented outright as {@code saving x 1.5}.
 */
final class ComputeOptimizerSelection {

    private ComputeOptimizerSelection() {
    }

    /** One option's saving, already resolved to the discounted figure where AWS supplied it. */
    record Saving(double monthly, Double percentage, boolean afterDiscounts) {

        /** Monthly cost before the change, or empty when AWS gave no usable percentage. */
        Optional<Double> currentMonthlyCost() {
            if (percentage == null || !(percentage > 0) || percentage > 100 || !(monthly > 0)) {
                return Optional.empty();
            }
            return Optional.of(monthly / (percentage / 100.0));
        }

        /** Monthly cost after the change, or empty when the current cost is unknown. */
        Optional<Double> recommendedMonthlyCost() {
            return currentMonthlyCost().map(current -> Math.max(0.0, current - monthly));
        }
    }

    /**
     * The option Compute Optimizer prefers: lowest rank, then the larger saving.
     *
     * @param rank    an option's rank, may return null (sorted last)
     * @param monthly an option's monthly saving, may return null (treated as zero)
     */
    static <T> Optional<T> preferredOption(List<T> options, Function<T, Integer> rank,
                                           Function<T, Double> monthly) {
        if (options == null || options.isEmpty()) {
            return Optional.empty();
        }
        Comparator<T> byRank = Comparator.comparing(rank, Comparator.nullsLast(Comparator.naturalOrder()));
        Comparator<T> bySavingDesc = Comparator.comparing(
                (T option) -> {
                    Double value = monthly.apply(option);
                    return value == null ? 0.0 : value;
                }).reversed();
        return options.stream().min(byRank.thenComparing(bySavingDesc));
    }

    /**
     * Resolves an option's saving, preferring the after-discounts figure.
     *
     * @param discountedMonthly   after-discounts monthly saving, or null when not supplied
     * @param discountedPercent   after-discounts percentage, or null
     * @param onDemandMonthly     on-demand monthly saving, or null
     * @param onDemandPercent     on-demand percentage, or null
     */
    static Saving saving(Double discountedMonthly, Double discountedPercent,
                         Double onDemandMonthly, Double onDemandPercent) {
        // Both halves are needed: without the percentage the costs fall back to on-demand list
        // prices, and pairing those with a discounted saving would mix two bases.
        if (discountedMonthly != null && discountedPercent != null) {
            return new Saving(discountedMonthly, discountedPercent, true);
        }
        return new Saving(onDemandMonthly == null ? 0.0 : onDemandMonthly, onDemandPercent, false);
    }
}
