package com.xammer.cloud.service.autospotting.aws.stateful;

import java.time.Duration;
import java.time.Instant;

/**
 * Deadline arithmetic for a Spot interruption notice (design.md 4.3, PD-15): {@code deadline = event time +
 * 120 s}. The fence is attempted only when {@code fence-min-remaining} or more is left, and the steps that
 * run must fit in {@code deadline - now - safety-margin}. A step that does not fit is not started.
 */
public record InterruptionBudget(boolean attemptFence, boolean runDetach, Duration fenceBudget,
                                 Duration detachBudget, String skipReason) {

    public static final Duration NOTICE = Duration.ofSeconds(120);

    public static InterruptionBudget plan(Instant eventTime, Instant now, StatefulProperties p) {
        Instant deadline = eventTime.plus(NOTICE);
        long remaining = Duration.between(now, deadline).toSeconds();
        if (remaining < p.fenceMinRemainingSeconds()) {
            return new InterruptionBudget(false, false, Duration.ZERO, Duration.ZERO, "FENCE_SKIPPED_NO_TIME");
        }
        long usable = remaining - p.safetyMarginSeconds();
        if (usable < 1) {
            return new InterruptionBudget(false, false, Duration.ZERO, Duration.ZERO, "FENCE_SKIPPED_NO_TIME");
        }
        long fence = Math.min(p.fenceSeconds(), usable);
        long left = usable - fence;
        long detach = Math.min(p.detachSeconds(), left);
        // A detach that does not fit is not started; the volume survives termination either way.
        boolean runDetach = detach >= 1;
        return new InterruptionBudget(true, runDetach, Duration.ofSeconds(fence),
                Duration.ofSeconds(runDetach ? detach : 0), runDetach ? null : "DETACH_SKIPPED_NO_TIME");
    }
}
