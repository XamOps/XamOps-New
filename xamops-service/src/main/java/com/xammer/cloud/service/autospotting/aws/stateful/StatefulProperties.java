package com.xammer.cloud.service.autospotting.aws.stateful;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * The settings of stateful data preservation (design.md section 7.2, with the values the product owner
 * approved in {@code po-decisions.md}, PD-01 to PD-48). Prefix {@code autospotting.stateful.}. The values are
 * defaults, not hidden decisions: each one is the recorded answer to the open question named next to it, and
 * every one can be overridden by configuration. {@code enabled} defaults to false, so a build with this class
 * changes nothing until the flag is turned on (AC-SF-01); {@link #validate()} runs at startup and refuses a
 * context whose values are out of range (AC-SF-24).
 */
@Component
public class StatefulProperties {

    /** What a code does to a conversion (design.md 7.2). */
    public enum Severity { BLOCKER, ACKNOWLEDGED_WARNING, INFO }
    public enum NoSlotOutcome { ABANDON, CONTINUE_FLAGGED }
    public enum HookDefault { ABANDON, CONTINUE }
    public enum EngagedHook { HANDLE_NORMALLY, COMPLETE_WITH_DEFAULT, HOLD_TO_TIMEOUT }
    public enum EngagedBackground { RUN, RECORD_ONLY }
    public enum FallbackHooks { KEEP, REMOVE }
    /** What a failed or skipped handoff does to the group (PD-12). {@code FALLBACK_ENTER} of the design is not offered in v1. */
    public enum FailedHandoffAction { RUNNER_DEFAULT, PAUSE_GROUP }

    private final boolean enabled;
    private final Severity suspectedSeverity;
    private final Severity unpreparedSeverity;
    private final Severity noPreservableVolumeSeverity;
    private final Severity noSsmSeverity;
    private final Severity multiattachSeverity;
    private final Severity healthContractSeverity;
    private final Severity slotCountSeverity;
    private final Severity volumeAzSeverity;
    private final Severity hookScriptSeverity;
    private final Severity instanceStoreSeverity;
    private final NoSlotOutcome slotlessLaunch;
    private final NoSlotOutcome plannedLaunchNoSlot;
    private final HookDefault launchHookDefault;
    private final EngagedHook engagedHookBehavior;
    private final EngagedBackground engagedBackgroundBehavior;
    private final int launchHookTimeoutSeconds;
    private final int termHookTimeoutSeconds;
    private final int recipientSsmWaitSeconds;
    private final int fenceMinRemainingSeconds;
    private final int safetyMarginSeconds;
    private final int probeSeconds;
    private final int fenceSeconds;
    private final int detachSeconds;
    private final int attachSeconds;
    private final int mountSeconds;
    private final FallbackHooks hooksDuringFallback;
    private final FailedHandoffAction failedHandoffGroupAction;
    private final int plannedStepRetries;
    private final int maxPlannedHandoffAttempts;
    private final Duration reconcileInterval;
    private final Duration strandedAfter;
    private final Duration eventLookback;
    private final int maxSlotsPerGroup;
    private final int maxVolumesPerSlot;
    private final long maxVolumeSizeGib;
    private final int handoffThreads;
    private final Duration ssmPollInterval;
    private final Duration leaseRowRetention;
    private final Duration waitNoHandoffTimeout;
    private final String documentNamePrefix;

    public StatefulProperties(
            @Value("${autospotting.stateful.enabled:false}") boolean enabled,
            @Value("${autospotting.stateful.suspected-severity:BLOCKER}") Severity suspectedSeverity,
            @Value("${autospotting.stateful.unprepared-severity:BLOCKER}") Severity unpreparedSeverity,
            @Value("${autospotting.stateful.no-preservable-volume-severity:BLOCKER}") Severity noPreservableVolumeSeverity,
            @Value("${autospotting.stateful.no-ssm-severity:BLOCKER}") Severity noSsmSeverity,
            @Value("${autospotting.stateful.multiattach-severity:BLOCKER}") Severity multiattachSeverity,
            @Value("${autospotting.stateful.health-contract-severity:ACKNOWLEDGED_WARNING}") Severity healthContractSeverity,
            @Value("${autospotting.stateful.slot-count-severity:BLOCKER}") Severity slotCountSeverity,
            @Value("${autospotting.stateful.volume-az-severity:INFO}") Severity volumeAzSeverity,
            @Value("${autospotting.stateful.hook-script-severity:BLOCKER}") Severity hookScriptSeverity,
            @Value("${autospotting.stateful.instance-store-severity:BLOCKER}") Severity instanceStoreSeverity,
            @Value("${autospotting.stateful.slotless-launch:ABANDON}") NoSlotOutcome slotlessLaunch,
            @Value("${autospotting.stateful.planned-launch-no-slot:ABANDON}") NoSlotOutcome plannedLaunchNoSlot,
            @Value("${autospotting.stateful.launch-hook-default:ABANDON}") HookDefault launchHookDefault,
            @Value("${autospotting.stateful.engaged-hook-behavior:HANDLE_NORMALLY}") EngagedHook engagedHookBehavior,
            @Value("${autospotting.stateful.engaged-background-behavior:RUN}") EngagedBackground engagedBackgroundBehavior,
            @Value("${autospotting.stateful.launch-hook-timeout:600}") int launchHookTimeoutSeconds,
            @Value("${autospotting.stateful.term-hook-timeout:300}") int termHookTimeoutSeconds,
            @Value("${autospotting.stateful.recipient-ssm-wait:300}") int recipientSsmWaitSeconds,
            @Value("${autospotting.stateful.fence-min-remaining:60}") int fenceMinRemainingSeconds,
            @Value("${autospotting.stateful.safety-margin:30}") int safetyMarginSeconds,
            @Value("${autospotting.stateful.step-timeout.probe:10}") int probeSeconds,
            @Value("${autospotting.stateful.step-timeout.fence:30}") int fenceSeconds,
            @Value("${autospotting.stateful.step-timeout.detach:60}") int detachSeconds,
            @Value("${autospotting.stateful.step-timeout.attach:60}") int attachSeconds,
            @Value("${autospotting.stateful.step-timeout.mount:30}") int mountSeconds,
            @Value("${autospotting.stateful.hooks-during-fallback:KEEP}") FallbackHooks hooksDuringFallback,
            @Value("${autospotting.stateful.failed-handoff-group-action:PAUSE_GROUP}") FailedHandoffAction failedHandoffGroupAction,
            @Value("${autospotting.stateful.planned-step-retries:2}") int plannedStepRetries,
            @Value("${autospotting.stateful.max-planned-handoff-attempts:2}") int maxPlannedHandoffAttempts,
            @Value("${autospotting.stateful.reconcile-interval:5m}") Duration reconcileInterval,
            @Value("${autospotting.stateful.stranded-after:30m}") Duration strandedAfter,
            @Value("${autospotting.stateful.event-lookback:10m}") Duration eventLookback,
            @Value("${autospotting.stateful.max-slots-per-group:20}") int maxSlotsPerGroup,
            @Value("${autospotting.stateful.max-volumes-per-slot:1}") int maxVolumesPerSlot,
            @Value("${autospotting.stateful.max-volume-size-gib:65536}") long maxVolumeSizeGib,
            @Value("${autospotting.stateful.handoff-threads:8}") int handoffThreads,
            @Value("${autospotting.stateful.ssm-poll-interval:2s}") Duration ssmPollInterval,
            @Value("${autospotting.stateful.lease-row-retention:24h}") Duration leaseRowRetention,
            @Value("${autospotting.stateful.wait-no-handoff-timeout:15m}") Duration waitNoHandoffTimeout,
            @Value("${autospotting.stateful.document-name-prefix:XamOps-StatefulHandoff}") String documentNamePrefix) {
        this.enabled = enabled;
        this.suspectedSeverity = suspectedSeverity;
        this.unpreparedSeverity = unpreparedSeverity;
        this.noPreservableVolumeSeverity = noPreservableVolumeSeverity;
        this.noSsmSeverity = noSsmSeverity;
        this.multiattachSeverity = multiattachSeverity;
        this.healthContractSeverity = healthContractSeverity;
        this.slotCountSeverity = slotCountSeverity;
        this.volumeAzSeverity = volumeAzSeverity;
        this.hookScriptSeverity = hookScriptSeverity;
        this.instanceStoreSeverity = instanceStoreSeverity;
        this.slotlessLaunch = slotlessLaunch;
        this.plannedLaunchNoSlot = plannedLaunchNoSlot;
        this.launchHookDefault = launchHookDefault;
        this.engagedHookBehavior = engagedHookBehavior;
        this.engagedBackgroundBehavior = engagedBackgroundBehavior;
        this.launchHookTimeoutSeconds = launchHookTimeoutSeconds;
        this.termHookTimeoutSeconds = termHookTimeoutSeconds;
        this.recipientSsmWaitSeconds = recipientSsmWaitSeconds;
        this.fenceMinRemainingSeconds = fenceMinRemainingSeconds;
        this.safetyMarginSeconds = safetyMarginSeconds;
        this.probeSeconds = probeSeconds;
        this.fenceSeconds = fenceSeconds;
        this.detachSeconds = detachSeconds;
        this.attachSeconds = attachSeconds;
        this.mountSeconds = mountSeconds;
        this.hooksDuringFallback = hooksDuringFallback;
        this.failedHandoffGroupAction = failedHandoffGroupAction;
        this.plannedStepRetries = plannedStepRetries;
        this.maxPlannedHandoffAttempts = maxPlannedHandoffAttempts;
        this.reconcileInterval = reconcileInterval;
        this.strandedAfter = strandedAfter;
        this.eventLookback = eventLookback;
        this.maxSlotsPerGroup = maxSlotsPerGroup;
        this.maxVolumesPerSlot = maxVolumesPerSlot;
        this.maxVolumeSizeGib = maxVolumeSizeGib;
        this.handoffThreads = handoffThreads;
        this.ssmPollInterval = ssmPollInterval;
        this.leaseRowRetention = leaseRowRetention;
        this.waitNoHandoffTimeout = waitNoHandoffTimeout;
        this.documentNamePrefix = documentNamePrefix;
    }

    /** The values of po-decisions.md with the feature switched on, for tests and local runs. */
    public static StatefulProperties approvedDefaults() {
        return new StatefulProperties(true, Severity.BLOCKER, Severity.BLOCKER, Severity.BLOCKER, Severity.BLOCKER,
                Severity.BLOCKER, Severity.ACKNOWLEDGED_WARNING, Severity.BLOCKER, Severity.INFO, Severity.BLOCKER,
                Severity.BLOCKER, NoSlotOutcome.ABANDON, NoSlotOutcome.ABANDON, HookDefault.ABANDON,
                EngagedHook.HANDLE_NORMALLY, EngagedBackground.RUN, 600, 300, 300, 60, 30, 10, 30, 60, 60, 30,
                FallbackHooks.KEEP, FailedHandoffAction.PAUSE_GROUP, 2, 2, Duration.ofMinutes(5),
                Duration.ofMinutes(30), Duration.ofMinutes(10), 20, 1, 65536L, 8, Duration.ofSeconds(2),
                Duration.ofHours(24), Duration.ofMinutes(15), "XamOps-StatefulHandoff");
    }

    /** A copy of the approved defaults with the feature flag set, for tests that need it off. */
    public static StatefulProperties approvedDefaults(boolean enabled) {
        StatefulProperties d = approvedDefaults();
        return new StatefulProperties(enabled, d.suspectedSeverity, d.unpreparedSeverity, d.noPreservableVolumeSeverity,
                d.noSsmSeverity, d.multiattachSeverity, d.healthContractSeverity, d.slotCountSeverity,
                d.volumeAzSeverity, d.hookScriptSeverity, d.instanceStoreSeverity, d.slotlessLaunch,
                d.plannedLaunchNoSlot, d.launchHookDefault, d.engagedHookBehavior, d.engagedBackgroundBehavior,
                d.launchHookTimeoutSeconds, d.termHookTimeoutSeconds, d.recipientSsmWaitSeconds,
                d.fenceMinRemainingSeconds, d.safetyMarginSeconds, d.probeSeconds, d.fenceSeconds, d.detachSeconds,
                d.attachSeconds, d.mountSeconds, d.hooksDuringFallback, d.failedHandoffGroupAction,
                d.plannedStepRetries, d.maxPlannedHandoffAttempts, d.reconcileInterval, d.strandedAfter,
                d.eventLookback, d.maxSlotsPerGroup, d.maxVolumesPerSlot, d.maxVolumeSizeGib, d.handoffThreads,
                d.ssmPollInterval, d.leaseRowRetention, d.waitNoHandoffTimeout, d.documentNamePrefix);
    }

    // The first release goes to selected accounts only (PD-19). Field-injected so the long constructor stays as is.
    @Value("${autospotting.stateful.allowed-accounts:}")
    private String allowedAccounts = "";
    @Value("${autospotting.stateful.allowlist-enforced:true}")
    private boolean allowlistEnforced = true;
    // PD-03: the write pause of a planned move is at most 60 s; beyond it the move is aborted and the old instance kept.
    @Value("${autospotting.stateful.max-write-pause:60}")
    private int maxWritePauseSeconds = 60;

    // F-1: the longest wait for the donor's connections to drain after it leaves its target groups, before the fence of
    // a planned move. The target group's own deregistration delay caps it too; 0 deregisters without waiting.
    @Value("${autospotting.stateful.step-timeout.drain:120}")
    private int drainSeconds = 120;
    /** The longest connection-draining wait before the fence of a planned move (F-1). */
    public int drainSeconds() {
        return drainSeconds;
    }
    /** The longest write pause a planned move may cause, from the fence to the end of the mount (PD-03). */
    public int maxWritePauseSeconds() {
        return maxWritePauseSeconds;
    }

    /**
     * Whether {@code cloudAccountId} may use the feature (PD-19). With the allowlist enforced (the default) an account
     * must be listed in {@code autospotting.stateful.allowed-accounts}; an empty list then allows nobody. Existing
     * opt-ins are never gated by this: a handoff already installed keeps being served (data first).
     */
    public boolean accountAllowed(Long cloudAccountId) {
        if (!enabled || cloudAccountId == null) {
            return false;
        }
        if (!allowlistEnforced) {
            return true;
        }
        for (String part : allowedAccounts.split(",")) {
            if (!part.isBlank() && part.trim().equals(Long.toString(cloudAccountId))) {
                return true;
            }
        }
        return false;
    }

    /** Test seam for the allowlist. */
    public StatefulProperties withAllowlist(String accounts, boolean enforced) {
        this.allowedAccounts = accounts == null ? "" : accounts;
        this.allowlistEnforced = enforced;
        return this;
    }

    /** A copy with the two engaged-state behaviors set (PD-30, PD-31); for tests and for documentation of the switch table. */
    public StatefulProperties withEngaged(EngagedHook hook, EngagedBackground background) {
        StatefulProperties c = new StatefulProperties(enabled, suspectedSeverity, unpreparedSeverity, noPreservableVolumeSeverity,
                noSsmSeverity, multiattachSeverity, healthContractSeverity, slotCountSeverity, volumeAzSeverity, hookScriptSeverity,
                instanceStoreSeverity, slotlessLaunch, plannedLaunchNoSlot, launchHookDefault, hook, background,
                launchHookTimeoutSeconds, termHookTimeoutSeconds, recipientSsmWaitSeconds, fenceMinRemainingSeconds,
                safetyMarginSeconds, probeSeconds, fenceSeconds, detachSeconds, attachSeconds, mountSeconds, hooksDuringFallback,
                failedHandoffGroupAction, plannedStepRetries, maxPlannedHandoffAttempts, reconcileInterval, strandedAfter,
                eventLookback, maxSlotsPerGroup, maxVolumesPerSlot, maxVolumeSizeGib, handoffThreads, ssmPollInterval,
                leaseRowRetention, waitNoHandoffTimeout, documentNamePrefix);
        c.allowedAccounts = allowedAccounts;
        c.allowlistEnforced = allowlistEnforced;
        c.maxWritePauseSeconds = maxWritePauseSeconds;
        c.drainSeconds = drainSeconds;
        return c;
    }

    /** Startup validation (AC-SF-24): a bad value fails the context and names the property. */
    @PostConstruct
    public void validate() {
        StatefulPropertiesValidator.validate(this);
    }

    public boolean enabled() { return enabled; }
    public Severity suspectedSeverity() { return suspectedSeverity; }
    public Severity unpreparedSeverity() { return unpreparedSeverity; }
    public Severity noPreservableVolumeSeverity() { return noPreservableVolumeSeverity; }
    public Severity noSsmSeverity() { return noSsmSeverity; }
    public Severity multiattachSeverity() { return multiattachSeverity; }
    public Severity healthContractSeverity() { return healthContractSeverity; }
    public Severity slotCountSeverity() { return slotCountSeverity; }
    public Severity volumeAzSeverity() { return volumeAzSeverity; }
    public Severity hookScriptSeverity() { return hookScriptSeverity; }
    public Severity instanceStoreSeverity() { return instanceStoreSeverity; }
    public NoSlotOutcome slotlessLaunch() { return slotlessLaunch; }
    public NoSlotOutcome plannedLaunchNoSlot() { return plannedLaunchNoSlot; }
    public HookDefault launchHookDefault() { return launchHookDefault; }
    public EngagedHook engagedHookBehavior() { return engagedHookBehavior; }
    public EngagedBackground engagedBackgroundBehavior() { return engagedBackgroundBehavior; }
    public int launchHookTimeoutSeconds() { return launchHookTimeoutSeconds; }
    public Duration launchHookTimeout() { return Duration.ofSeconds(launchHookTimeoutSeconds); }
    public int termHookTimeoutSeconds() { return termHookTimeoutSeconds; }
    public int recipientSsmWaitSeconds() { return recipientSsmWaitSeconds; }
    public int fenceMinRemainingSeconds() { return fenceMinRemainingSeconds; }
    public int safetyMarginSeconds() { return safetyMarginSeconds; }
    public int probeSeconds() { return probeSeconds; }
    public int fenceSeconds() { return fenceSeconds; }
    public int detachSeconds() { return detachSeconds; }
    public int attachSeconds() { return attachSeconds; }
    public int mountSeconds() { return mountSeconds; }
    public FallbackHooks hooksDuringFallback() { return hooksDuringFallback; }
    public FailedHandoffAction failedHandoffGroupAction() { return failedHandoffGroupAction; }
    public int plannedStepRetries() { return plannedStepRetries; }
    public int maxPlannedHandoffAttempts() { return maxPlannedHandoffAttempts; }
    public Duration reconcileInterval() { return reconcileInterval; }
    public Duration strandedAfter() { return strandedAfter; }
    public Duration eventLookback() { return eventLookback; }
    public int maxSlotsPerGroup() { return maxSlotsPerGroup; }
    public int maxVolumesPerSlot() { return maxVolumesPerSlot; }
    public long maxVolumeSizeGib() { return maxVolumeSizeGib; }
    public int handoffThreads() { return handoffThreads; }
    public Duration ssmPollInterval() { return ssmPollInterval; }
    public Duration leaseRowRetention() { return leaseRowRetention; }
    public Duration waitNoHandoffTimeout() { return waitNoHandoffTimeout; }
    public String documentNamePrefix() { return documentNamePrefix; }
}
