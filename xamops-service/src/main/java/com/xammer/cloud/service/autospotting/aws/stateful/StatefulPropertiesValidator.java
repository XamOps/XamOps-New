package com.xammer.cloud.service.autospotting.aws.stateful;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Startup validation of {@link StatefulProperties} (design.md 7.2, AC-SF-24). Runs only when the feature is on:
 * a flag-off build must start with any configuration. The message names the property.
 */
public final class StatefulPropertiesValidator {

    /** The AWS bounds of a lifecycle hook heartbeat timeout, in seconds. */
    public static final int HOOK_TIMEOUT_MIN = 30;
    public static final int HOOK_TIMEOUT_MAX = 7200;

    private StatefulPropertiesValidator() {
    }

    /** @throws IllegalStateException naming every property that is out of range */
    public static void validate(StatefulProperties p) {
        if (!p.enabled()) {
            return;
        }
        List<String> bad = new ArrayList<>();
        notNull(bad, "suspected-severity", p.suspectedSeverity());
        notNull(bad, "unprepared-severity", p.unpreparedSeverity());
        notNull(bad, "no-preservable-volume-severity", p.noPreservableVolumeSeverity());
        notNull(bad, "no-ssm-severity", p.noSsmSeverity());
        notNull(bad, "multiattach-severity", p.multiattachSeverity());
        notNull(bad, "health-contract-severity", p.healthContractSeverity());
        notNull(bad, "slot-count-severity", p.slotCountSeverity());
        notNull(bad, "volume-az-severity", p.volumeAzSeverity());
        notNull(bad, "hook-script-severity", p.hookScriptSeverity());
        notNull(bad, "instance-store-severity", p.instanceStoreSeverity());
        notNull(bad, "slotless-launch", p.slotlessLaunch());
        notNull(bad, "planned-launch-no-slot", p.plannedLaunchNoSlot());
        notNull(bad, "launch-hook-default", p.launchHookDefault());
        notNull(bad, "engaged-hook-behavior", p.engagedHookBehavior());
        notNull(bad, "engaged-background-behavior", p.engagedBackgroundBehavior());
        notNull(bad, "hooks-during-fallback", p.hooksDuringFallback());
        if (p.hooksDuringFallback() == StatefulProperties.FallbackHooks.REMOVE) {
            // PD-40 keeps the hooks during FALLBACK, and FALLBACK needs handoffs. REMOVE is not built in v1.
            bad.add("hooks-during-fallback=REMOVE is not supported (PD-40 keeps the hooks during fallback)");
        }
        notNull(bad, "failed-handoff-group-action", p.failedHandoffGroupAction());
        range(bad, "launch-hook-timeout", p.launchHookTimeoutSeconds(), HOOK_TIMEOUT_MIN, HOOK_TIMEOUT_MAX);
        range(bad, "term-hook-timeout", p.termHookTimeoutSeconds(), HOOK_TIMEOUT_MIN, HOOK_TIMEOUT_MAX);
        range(bad, "recipient-ssm-wait", p.recipientSsmWaitSeconds(), 0, Math.max(0, p.launchHookTimeoutSeconds()));
        range(bad, "fence-min-remaining", p.fenceMinRemainingSeconds(), 0, 120);
        range(bad, "safety-margin", p.safetyMarginSeconds(), 0, 120);
        if (p.fenceMinRemainingSeconds() <= p.safetyMarginSeconds()) {
            bad.add("fence-min-remaining must be greater than safety-margin");
        }
        range(bad, "step-timeout.probe", p.probeSeconds(), 1, 3600);
        range(bad, "step-timeout.fence", p.fenceSeconds(), 1, 3600);
        range(bad, "step-timeout.detach", p.detachSeconds(), 1, 3600);
        range(bad, "step-timeout.attach", p.attachSeconds(), 1, 3600);
        range(bad, "step-timeout.mount", p.mountSeconds(), 1, 3600);
        range(bad, "max-write-pause", p.maxWritePauseSeconds(), 10, 3600);
        range(bad, "step-timeout.drain", p.drainSeconds(), 0, 3600);
        range(bad, "planned-step-retries", p.plannedStepRetries(), 0, 10);
        range(bad, "max-planned-handoff-attempts", p.maxPlannedHandoffAttempts(), 1, 100);
        range(bad, "max-slots-per-group", p.maxSlotsPerGroup(), 1, 1000);
        range(bad, "max-volumes-per-slot", p.maxVolumesPerSlot(), 1, 20);
        range(bad, "max-volume-size-gib", p.maxVolumeSizeGib(), 1, 65536);
        range(bad, "handoff-threads", p.handoffThreads(), 1, 256);
        if (p.reconcileInterval() == null || p.reconcileInterval().toSeconds() < 10) {
            bad.add("reconcile-interval must be at least 10s");
        }
        if (p.strandedAfter() == null || p.strandedAfter().isNegative()) {
            bad.add("stranded-after must not be negative");
        }
        if (p.eventLookback() == null || p.eventLookback().isNegative()) {
            bad.add("event-lookback must not be negative");
        }
        if (p.ssmPollInterval() == null || p.ssmPollInterval().toMillis() < 100) {
            bad.add("ssm-poll-interval must be at least 100ms");
        }
        if (p.waitNoHandoffTimeout() == null || p.waitNoHandoffTimeout().toSeconds() < 30) {
            bad.add("wait-no-handoff-timeout must be at least 30s");
        }
        if (p.documentNamePrefix() == null || !p.documentNamePrefix().matches("[A-Za-z0-9_.-]{3,64}")) {
            bad.add("document-name-prefix must match [A-Za-z0-9_.-]{3,64}");
        }
        if (!bad.isEmpty()) {
            throw new IllegalStateException("Invalid autospotting.stateful configuration: " + String.join("; ", bad));
        }
    }

    private static void notNull(List<String> bad, String name, Object v) {
        if (Objects.isNull(v)) {
            bad.add(name + " has no value");
        }
    }

    private static void range(List<String> bad, String name, long v, long min, long max) {
        if (v < min || v > max) {
            bad.add(name + "=" + v + " is outside " + min + ".." + max);
        }
    }
}
