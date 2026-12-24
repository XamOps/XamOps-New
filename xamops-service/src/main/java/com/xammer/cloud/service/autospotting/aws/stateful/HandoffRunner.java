package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.core.GroupLookup;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.StepRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lease.LeaseLostException;
import com.xammer.cloud.service.autospotting.core.lease.LeaseService;
import com.xammer.cloud.service.autospotting.notify.AutoSpottingNotificationService;
import com.xammer.cloud.service.autospotting.notify.NotificationEvent;
import com.xammer.cloud.service.autospotting.spi.Step;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Runs one handoff to a terminal state (design.md 4.3, 9.1, 9.3). Step 0 (the decision) runs under the group's
 * {@code sfg:} job lease, which serializes slot reservation; every later step runs under the slot's
 * {@code sfh:} lease, or under {@code sfg:} when the decision reserved no slot. Each lease name is bootstrapped
 * before it is acquired and released with a zero hold, so the next handoff on the same slot is not delayed.
 *
 * <p>A failed step runs {@link HandoffPrograms#compensation} by the step reached; the handoff then ends FAILED
 * with the first failure's code. Data first: no path here deletes, forces a detach, or keeps going on a donor
 * that was fenced and cannot be unfenced (it alerts instead).
 */
@Component
public class HandoffRunner {

    private static final Logger log = LoggerFactory.getLogger(HandoffRunner.class);
    private static final Duration LEASE_TTL = Duration.ofSeconds(90);
    private static final Duration LEASE_HEARTBEAT = Duration.ofSeconds(25);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(70);
    private static final int HOOK_COMPLETE_RETRIES = 3;
    /** Persisted seq of the first compensation step; forward programs are far shorter. */
    static final int COMPENSATION_SEQ_BASE = 100;

    private final StatefulStore store;
    private final HandoffStepExecutor executor;
    private final LeaseService leases;
    private final FencedTx fenced;
    private final StatefulProperties props;
    private final AwsStepServices services;
    private final GroupLookup groups;
    private final StatefulAudit audit;
    private final AutoSpottingNotificationService notifications;
    private final Clock clock;
    private volatile SsmCommands.Sleeper sleeper = d -> {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    };

    public HandoffRunner(StatefulStore store, HandoffStepExecutor executor, LeaseService leases, FencedTx fenced,
                         StatefulProperties props, AwsStepServices services, GroupLookup groups,
                         StatefulAudit audit, AutoSpottingNotificationService notifications) {
        this.store = store;
        this.executor = executor;
        this.leases = leases;
        this.fenced = fenced;
        this.props = props;
        this.services = services;
        this.groups = groups;
        this.audit = audit;
        this.notifications = notifications;
        this.clock = Clock.systemUTC();
    }

    /** Test seam: a sleeper that does not sleep. */
    void useSleeper(SsmCommands.Sleeper s) {
        this.sleeper = s;
    }

    /** Run or resume a handoff. Never throws: an unexpected error is logged and the reconciler resumes it. */
    public void run(UUID handoffId) {
        run(handoffId, true);
    }

    /**
     * Resume a handoff a crashed holder left open (recovery and the reconciler): never waits for a lease, so a
     * handoff that another node or thread is running is left alone.
     */
    public void resume(UUID handoffId) {
        run(handoffId, false);
    }

    private void run(UUID handoffId, boolean wait) {
        try {
            runInternal(handoffId, wait);
        } catch (LeaseLostException e) {
            log.warn("handoff {} lost its lease; the next holder resumes it", handoffId);
        } catch (RuntimeException e) {
            log.error("handoff {} stopped on an unexpected error: {}", handoffId, e.toString());
        }
    }

    private void runInternal(UUID handoffId, boolean wait) {
        Optional<HandoffRow> found = store.handoff(handoffId);
        if (found.isEmpty() || !found.get().status().active()) {
            return;
        }
        HandoffRow row = found.get();
        SpotGroup group = groups.byId(row.groupId()).orElse(null);
        CloudAccount account = services.account(row.cloudAccountId()).orElse(null);
        if (group == null || account == null) {
            return;
        }
        String[] parts = group.getGroupKey().split("/", 2);
        AwsStatefulClient aws = services.stateful(account, parts[0], parts[1]);
        String documentName = store.documentName(row.groupId());
        if (documentName == null) {
            documentName = props.documentNamePrefix();
        }
        HandoffEnv env = new HandoffEnv(aws, store, props, clock, sleeper, fenced, handoffId, row.groupId(), parts[1],
                parts[0], documentName, audit);

        if (row.decision() == null) {
            Result r = withLease(env, "sfg:" + row.groupId(), wait, handle -> runDecision(env, handle));
            if (r == null) {
                return;
            }
            if (r.failed()) {
                finish(env, group, r, null);
                return;
            }
            env.reload();
        }
        HandoffRow decided = env.row();
        String leaseName = decided.slotId() != null ? "sfh:" + decided.slotId() : "sfg:" + decided.groupId();
        Result r = withLease(env, leaseName, wait, handle -> runProgram(env, handle));
        if (r == null) {
            return;
        }
        finish(env, group, r, null);
    }

    /** The result of a phase: ok, or the first failure's code and message. */
    record Result(boolean failed, String code, String message, boolean skipped) {
        static Result ok() {
            return new Result(false, null, null, false);
        }

        static Result fail(String code, String message) {
            return new Result(true, code, message, false);
        }
    }

    private Result withLease(HandoffEnv env, String name, boolean wait, java.util.function.Function<LeaseHandle, Result> work) {
        Instant deadline = env.row().deadlineAt();
        while (true) {
            Optional<LeaseHandle> handle = leases.acquireJob(name, LEASE_TTL, LEASE_HEARTBEAT);
            if (handle.isPresent()) {
                try {
                    return work.apply(handle.get());
                } finally {
                    leases.releaseJob(handle.get(), Duration.ZERO, null);
                }
            }
            if (!wait) {
                return null;
            }
            if (!clock.instant().isBefore(deadline)) {
                return Result.fail(HandoffCodes.SLOT_BUSY_TIMEOUT, "The slot stayed busy until the hook deadline.");
            }
            env.heartbeat();
            sleeper.sleep(props.ssmPollInterval());
        }
    }

    private Result runDecision(HandoffEnv env, LeaseHandle handle) {
        Step step = HandoffPrograms.decision(env);
        StepOutcome o = loop(env, handle, step, 0);
        if (o instanceof StepOutcome.Failed f) {
            return Result.fail(f.code(), f.redactedMessage());
        }
        return Result.ok();
    }

    private Result runProgram(HandoffEnv env, LeaseHandle handle) {
        env.reload();
        List<Step> program = HandoffPrograms.forward(env);
        boolean planned = env.row().trigger() == Trigger.LAUNCH_HOOK;
        fenced.run(handle, () -> audit.handoff("HANDOFF_STARTED", env.row(), env.groupName, null,
                "{\"decision\":\"" + env.row().decision() + "\"}"));
        for (int i = 0; i < program.size(); i++) {
            Step step = program.get(i);
            int seq = i + 1;
            if (HandoffSteps.FENCE.equals(step.name()) && planned) {
                // PD-03: the pause clock starts with the fence of a planned move (an interruption is bounded by its notice).
                env.pauseDeadline(clock.instant().plusSeconds(props.maxWritePauseSeconds()));
            }
            StepOutcome o = loop(env, handle, step, seq);
            if (o instanceof StepOutcome.Failed f) {
                if (HandoffSteps.COMPLETE_HOOK.equals(step.name()) && retryHook(env, handle, step, seq)) {
                    continue;
                }
                env.pauseDeadline(null);
                return compensate(env, handle, f, COMPENSATION_SEQ_BASE);
            }
            if (HandoffSteps.FENCE.equals(step.name()) && skippedOutput(env, seq)) {
                env.pauseDeadline(null); // nothing was fenced: no write pause
            }
            if (HandoffSteps.MOUNT_RESUME.equals(step.name())) {
                env.pauseDeadline(null); // the recipient serves: the pause is over
            }
            env.reload();
            if (step.name().equals(HandoffSteps.FENCE) && skippedOutput(env, seq) && env.row().trigger() == Trigger.INTERRUPTION) {
                return new Result(true, HandoffCodes.FENCE_SKIPPED, "The fence was skipped; the volume survives termination.", true);
            }
        }
        String code = skippedFenceDecision(env);
        if (code != null) {
            return new Result(true, code, "The fence was skipped; the volume survives termination.", true);
        }
        if ("ABANDON".equals(env.row().decision())) {
            // The launch was abandoned by the table (no slot, or the attempts of the planned operation are used up).
            return "0".equals(env.row().decisionRow())
                    ? Result.fail(HandoffCodes.ATTEMPTS_EXHAUSTED, "The planned operation used all its handoff attempts.")
                    : Result.fail(HandoffCodes.ABANDONED_NO_SLOT, "No data volume was free for the new instance, so it was abandoned.");
        }
        return Result.ok();
    }

    private boolean retryHook(HandoffEnv env, LeaseHandle handle, Step step, int seq) {
        for (int i = 0; i < HOOK_COMPLETE_RETRIES; i++) {
            sleeper.sleep(props.ssmPollInterval());
            try {
                StepOutcome o = step.execute(new com.xammer.cloud.service.autospotting.spi.StepContext(env.handoffId, seq,
                        handle, null, CALL_TIMEOUT));
                if (o instanceof StepOutcome.Done) {
                    return true;
                }
            } catch (RuntimeException e) {
                // try again
            }
        }
        return false;
    }

    private boolean skippedOutput(HandoffEnv env, int seq) {
        return store.step(env.handoffId, seq).map(s -> "SKIPPED".equals(s.status())).orElse(false);
    }

    /** A planned PENDING_RELEASE caused by a fence that could not run in time is reported, not hidden. */
    private String skippedFenceDecision(HandoffEnv env) {
        HandoffRow row = env.row();
        if ("PENDING_RELEASE".equals(row.decision()) && ("7".equals(row.decisionRow()) || row.trigger() == Trigger.INTERRUPTION)) {
            return HandoffCodes.FENCE_SKIPPED;
        }
        return null;
    }

    /** Run one step to Done or Failed, re-polling InProgress until the hook deadline. */
    private StepOutcome loop(HandoffEnv env, LeaseHandle handle, Step step, int seq) {
        while (true) {
            env.reload();
            if (!clock.instant().isBefore(env.row().deadlineAt()) && env.row().trigger() == Trigger.LAUNCH_HOOK) {
                return new StepOutcome.Failed(com.xammer.cloud.service.autospotting.spi.ErrorKind.TRANSIENT,
                        HandoffCodes.TIMEOUT, "The lifecycle hook deadline passed.");
            }
            StepOutcome o = executor.run(handle, env, step, seq, CALL_TIMEOUT);
            if (o instanceof StepOutcome.InProgress p) {
                env.heartbeat();
                sleeper.sleep(p.pollAfter().isZero() ? props.ssmPollInterval() : p.pollAfter());
                continue;
            }
            return o;
        }
    }

    private Result compensate(HandoffEnv env, LeaseHandle handle, StepOutcome.Failed failure, int nextSeq) {
        env.reload();
        // Forward steps only: the undo program is derived from them, so a resumed compensation rebuilds the same list and
        // finds its own rows (fixed seq base) instead of repeating them.
        List<StepRow> done = store.steps(env.handoffId).stream().filter(r -> r.seq() < COMPENSATION_SEQ_BASE).toList();
        HandoffRow row = env.row();
        fencedPhase(env, handle, "COMPENSATING");
        String donor = row.donorInstanceId();
        boolean donorKeeps = donor != null && !HandoffFacts.ownerLeaving(env, donor);
        List<Step> undo = HandoffPrograms.compensation(env, done, donorKeeps);
        int seq = Math.max(COMPENSATION_SEQ_BASE, nextSeq);
        for (Step step : undo) {
            StepOutcome o = loop(env, handle, step, seq++);
            if (o instanceof StepOutcome.Failed f) {
                log.error("handoff {} compensation step {} failed: {}", env.handoffId, step.name(), f.code());
                return Result.fail(failure.code(), failure.redactedMessage() + " Compensation stopped at " + step.name() + ": " + f.code());
            }
        }
        return Result.fail(failure.code(), failure.redactedMessage());
    }

    private void fencedPhase(HandoffEnv env, LeaseHandle handle, String phase) {
        fenced.run(handle, () -> store.updateHandoff(env.handoffId, HandoffStatus.RUNNING, phase, null, null, null,
                null, null, null, null, null, clock.instant()));
        env.reload();
    }

    /**
     * Write the terminal state, the audit record and the notice in one transaction. The transaction is fenced on
     * a fresh lease of the same name, so a lost lease does not leave a handoff active forever.
     */
    private void finish(HandoffEnv env, SpotGroup group, Result r, String unused) {
        env.reload();
        HandoffRow row = env.row();
        boolean ok = !r.failed();
        String name = row.slotId() != null ? "sfh:" + row.slotId() : "sfg:" + row.groupId();
        withLease(env, name, true, handle -> {
            fenced.run(handle, () -> {
                Instant now = clock.instant();
                store.updateHandoff(row.id(), ok ? HandoffStatus.SUCCEEDED : HandoffStatus.FAILED, null, null, null, null,
                        null, null, null, r.code(), r.message(), now);
                if (ok) {
                    audit.handoff("HANDOFF_SUCCEEDED", row, group.getGroupKey(), null, null);
                } else {
                    String action = actionFor(r.code(), row, env);
                    audit.handoff(action, row, group.getGroupKey(), r.code(), "{\"message\":\"" + safe(r.message()) + "\"}");
                    notify(group, row, r);
                }
            });
            return Result.ok();
        });
    }

    static String actionFor(String code, HandoffRow row, HandoffEnv env) {
        return switch (code == null ? "" : code) {
            case HandoffCodes.ABANDONED_UNREACHABLE, HandoffCodes.ABANDONED_NO_SLOT, HandoffCodes.ATTEMPTS_EXHAUSTED -> code;
            case HandoffCodes.TIMEOUT -> "HANDOFF_TIMEOUT";
            case HandoffCodes.FENCE_SKIPPED -> HandoffCodes.FENCE_SKIPPED;
            default -> "HANDOFF_ABORTED";
        };
    }

    private static String safe(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "'");
    }

    private void notify(SpotGroup group, HandoffRow row, Result r) {
        if (group.getClientId() == null) {
            return;
        }
        boolean slotless = HandoffCodes.ABANDONED_NO_SLOT.equals(r.code());
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("groupKey", group.getGroupKey());
        p.put("provider", "AWS");
        p.put("occurredAt", clock.instant().toString());
        p.put("errorCode", r.code());
        p.put("trigger", row.trigger().name());
        // PD-14: a failed or aborted move is HIGH and immediate; a launch with no free volume is MEDIUM.
        p.put("severity", slotless ? "MEDIUM" : "HIGH");
        notifications.record(slotless ? NotificationEvent.STATEFUL_SLOT_STRANDED : NotificationEvent.STATEFUL_HANDOFF_FAILED,
                group.getClientId(), row.cloudAccountId(), group.getId(), row.id(), "sf_failed:" + row.id(), p);
    }
}
