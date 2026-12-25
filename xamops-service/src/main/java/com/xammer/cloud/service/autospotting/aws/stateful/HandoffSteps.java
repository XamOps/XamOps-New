package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import org.springframework.dao.DuplicateKeyException;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionRequest;
import software.amazon.awssdk.services.ec2.model.AttachVolumeRequest;
import software.amazon.awssdk.services.ec2.model.CreateTagsRequest;
import software.amazon.awssdk.services.ec2.model.DetachVolumeRequest;
import software.amazon.awssdk.services.ec2.model.Tag;
import software.amazon.awssdk.services.ec2.model.Volume;
import software.amazon.awssdk.services.ec2.model.VolumeAttachment;
import software.amazon.awssdk.services.ssm.model.DescribeInstanceInformationRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The steps of a handoff (design.md 4.3, 9.1, 9.2). Every mutating step calls
 * {@code ctx.leaseHandle().assertHeld} before its cloud call, and writes its database change inside a
 * fenced transaction; the intent row is recorded by {@link HandoffStepExecutor} before {@code execute} runs.
 * No step deletes anything, forces a detach or changes group configuration.
 */
final class HandoffSteps {

    // Step names, written to spot_stateful_handoff_step.name.
    static final String SELECT_SLOT = "SELECT_SLOT";
    static final String DECIDE_RELEASE = "DECIDE_RELEASE";
    static final String CHECK_PARTIES = "CHECK_PARTIES";
    static final String FENCE = "FENCE";
    static final String DETACH = "DETACH";
    static final String ATTACH = "ATTACH";
    static final String MOUNT_RESUME = "MOUNT_RESUME";
    static final String VERIFY_SLOT = "VERIFY_SLOT";
    static final String TAG_SLOT_STATE = "TAG_SLOT_STATE";
    static final String COMPLETE_HOOK = "COMPLETE_HOOK";
    static final String FLAG_SLOTLESS = "FLAG_SLOTLESS";
    static final String MARK_SLOT = "MARK_SLOT";
    static final String WAIT_DONOR_DETACHED = "WAIT_DONOR_DETACHED";
    static final String RELEASE_FROM_RECIPIENT = "RELEASE_FROM_RECIPIENT";
    static final String UNFENCE_DONOR = "UNFENCE_DONOR";
    static final String DETACH_RECIPIENT = "DETACH_RECIPIENT";
    static final String ATTACH_DONOR = "ATTACH_DONOR";
    static final String MOUNT_DONOR = "MOUNT_DONOR";
    static final String RELEASE_SLOT = "RELEASE_SLOT";
    static final String DRAIN_DONOR = "DRAIN_DONOR";
    static final String REJOIN_DONOR = "REJOIN_DONOR";

    private HandoffSteps() {
    }

    // ---- shared helpers ------------------------------------------------------------------------

    private static String q(String s) {
        return s == null ? "null" : "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** Change the slot row with compare-and-set on its version; retries once after a concurrent change. */
    static void setSlot(HandoffEnv env, LeaseHandle handle, SlotState state, String owner, String lastOwner,
                        boolean bumpGeneration) {
        env.fencedWrite(handle, () -> {
            for (int i = 0; i < 3; i++) {
                SlotRow s = env.store.slot(env.slot().id()).orElseThrow();
                Instant now = env.clock.instant();
                Instant avail = state == SlotState.AVAILABLE ? (s.availableSince() == null ? now : s.availableSince()) : null;
                if (env.store.updateSlot(s.id(), s.version(), state, owner, lastOwner, bumpGeneration, avail, now)) {
                    return;
                }
            }
            throw new IllegalStateException("slot row changed concurrently");
        });
    }

    static SsmCommands.Invocation invocation(HandoffEnv env, String action, String token, String instanceId, long generation,
                                             boolean format, Duration budget) {
        SlotRow s = env.slot();
        return new SsmCommands.Invocation(action, token, instanceId, s.id().toString(), generation, s.mountPath(),
                env.volumeIds(), env.devices(), format, (int) Math.max(1, budget.toSeconds()));
    }

    static boolean planned(HandoffRow r) {
        return r.trigger() == Trigger.LAUNCH_HOOK || r.trigger() == Trigger.TERMINATE_HOOK;
    }

    /** Whether an SSM instance reports PingStatus Online (necessary, never sufficient). */
    static boolean ssmOnline(HandoffEnv env, String instanceId) {
        var res = env.aws.describeInstanceInformationForHandoff(DescribeInstanceInformationRequest.builder()
                .filters(f -> f.key("InstanceIds").values(instanceId)).build());
        return res.instanceInformationList().stream().anyMatch(i -> "Online".equals(i.pingStatusAsString()));
    }

    static Duration remaining(HandoffEnv env) {
        return Duration.between(env.clock.instant(), env.row().deadlineAt());
    }

    private static StepOutcome ssmFailure(SsmCommands.Result r, String what) {
        Integer code = r.exitCode();
        if (code != null && code == StatefulDocument.EXIT_WRONG_TARGET) {
            return HandoffStep.failed(ErrorKind.VALIDATION, HandoffCodes.SLOT_MISMATCH, what + " reached the wrong instance.");
        }
        if (code != null && code == StatefulDocument.EXIT_STALE) {
            return HandoffStep.failed(ErrorKind.CONFLICT, "STALE", what + " was superseded by a newer generation.");
        }
        if (code != null && code == StatefulDocument.EXIT_PATH_IN_USE) {
            return HandoffStep.failed(ErrorKind.CONFLICT, "PATH_IN_USE", "The mount path is in use on the instance.");
        }
        if (code != null && code == StatefulDocument.EXIT_NO_FILESYSTEM) {
            return HandoffStep.failed(ErrorKind.CONFLICT, "NO_FILESYSTEM", "The volume has no usable filesystem.");
        }
        if (code != null && code == StatefulDocument.EXIT_HOOK_MISSING) {
            return HandoffStep.failed(ErrorKind.VALIDATION, "STATEFUL_HOOK_SCRIPT_MISSING",
                    "A hook script is missing or not executable on the instance.");
        }
        String label = r.kind() == SsmCommands.Result.Kind.TIMED_OUT_CANCELLED ? "TIMED_OUT" : "FAILED";
        return HandoffStep.failed(ErrorKind.CONFLICT, what.toUpperCase(java.util.Locale.ROOT).replace(' ', '_') + "_" + label,
                what + " did not complete" + (code == null ? "." : " (exit " + code + ")."));
    }

    static StepOutcome pauseExceeded() {
        return HandoffStep.failed(ErrorKind.CONFLICT, HandoffCodes.WRITE_PAUSE_EXCEEDED,
                "The move would pause writes for longer than allowed, so it was stopped and the old instance kept its data.");
    }

    // ---- seq 0: choose the slot or the release path --------------------------------------------

    /** SELECT_SLOT (launch hook): the launch decision table, reserving the slot in one fenced transaction. */
    static final class SelectSlot extends HandoffStep {
        SelectSlot(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return SELECT_SLOT;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            if (row.decision() != null) {
                return done("{\"row\":" + q(row.decisionRow()) + ",\"decision\":" + q(row.decision()) + "}");
            }
            Instant now = env.clock.instant();
            Instant cutoff = LaunchDecisionTable.waitCutoff(row.deadlineAt(), env.props.ssmPollInterval());
            LaunchDecisionTable.Facts facts = HandoffFacts.launchFacts(env, row, now, cutoff);
            LaunchDecisionTable.Decision d = LaunchDecisionTable.decide(facts, env.props);
            if (d.outcome() == LaunchDecisionTable.Outcome.WAIT) {
                env.heartbeat();
                return new StepOutcome.InProgress(env.props.ssmPollInterval(), "{\"row\":\"W\"}");
            }
            ctx.leaseHandle().assertHeld(ctx.callTimeout());
            String decision = switch (d.outcome()) {
                case CLAIM -> "CLAIM";
                case MOVE -> "MOVE";
                case ABANDON -> "ABANDON";
                case CONTINUE_FLAGGED -> "SLOTLESS_CONTINUE";
                default -> throw new IllegalStateException("unexpected " + d.outcome());
            };
            try {
                env.fencedWrite(ctx.leaseHandle(), () -> {
                    if (d.slot() != null && d.slot().state() != SlotState.AVAILABLE && d.outcome() == LaunchDecisionTable.Outcome.CLAIM) {
                        SlotRow s = env.store.slot(d.slot().id()).orElseThrow();
                        env.store.updateSlot(s.id(), s.version(), SlotState.AVAILABLE, null, null, false,
                                s.availableSince() == null ? now : s.availableSince(), now);
                    }
                    env.store.updateHandoff(row.id(), HandoffStatus.RUNNING, null, d.slot() == null ? null : d.slot().id(),
                            decision, d.row(), null, d.donor() == null ? null : d.donor().instanceId(),
                            facts.planned() == null ? null : facts.planned().operationId(), null, null, now);
                    if (facts.planned() != null) {
                        env.store.setPlannedPhase(row.id(), facts.planned().compensating() ? "COMPENSATING" : "FORWARD");
                    }
                    env.audit.handoff("HANDOFF_DECISION", row, env.groupName, null,
                            "{\"row\":" + q(d.row()) + ",\"decision\":" + q(decision) + ",\"azHasSlots\":" + facts.azHasSlots() + "}");
                    if (d.auditCode() != null) {
                        env.audit.handoff(d.auditCode(), row, env.groupName, d.auditCode(), "{\"row\":" + q(d.row()) + "}");
                    }
                });
            } catch (DuplicateKeyException e) {
                // Another handoff reserved the slot first: wait and evaluate the table again (design.md 4.4).
                env.heartbeat();
                return new StepOutcome.InProgress(env.props.ssmPollInterval(), "{\"row\":\"busy\"}");
            }
            return done("{\"row\":" + q(d.row()) + ",\"decision\":" + q(decision) + "}");
        }
    }

    /** DECIDE_RELEASE (terminate hook, interruption, rebalance): table 4.5 or the interruption budget. */
    static final class DecideRelease extends HandoffStep {
        DecideRelease(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return DECIDE_RELEASE;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            if (row.decision() != null) {
                return done("{\"decision\":" + q(row.decision()) + "}");
            }
            String t = row.donorInstanceId();
            Instant now = env.clock.instant();
            List<SlotRow> slots = env.store.slots(env.groupId);
            SlotRow owned = slots.stream().filter(s -> t.equals(s.ownerInstanceId())).findFirst().orElse(null);
            String decision;
            String auditCode = null;
            String tableRow = null;
            if (row.trigger() == Trigger.REBALANCE) {
                decision = "NOOP";
            } else if (row.trigger() == Trigger.INTERRUPTION) {
                if (owned == null) {
                    decision = "NOOP";
                } else {
                    InterruptionBudget b = InterruptionBudget.plan(row.eventTime() == null ? row.createdAt() : row.eventTime(), now, env.props);
                    decision = b.attemptFence() ? "FENCE_DETACH" : "PENDING_RELEASE";
                    auditCode = b.attemptFence() ? null : HandoffCodes.FENCE_SKIPPED;
                }
            } else {
                SlotRow target = owned;
                if (target == null) {
                    // O is another instance or none: look for a slot whose volumes T still holds.
                    target = slots.stream().filter(s -> holdsVolume(s, t)).findFirst().orElse(null);
                }
                TerminateDecisionTable.Decision td = TerminateDecisionTable.decide(terminateFacts(owned, target, t));
                tableRow = Integer.toString(td.row());
                auditCode = td.auditCode();
                decision = switch (td.action()) {
                    case NOT_APPLICABLE_CONTINUE, CONTINUE, MISMATCH_OR_NOT_APPLICABLE_CONTINUE -> "NOOP";
                    case ABORT_RECIPIENT_CONTINUE -> "ABORT_RECIPIENT";
                    case HEARTBEAT_UNTIL_DETACHED_CONTINUE -> "WAIT_DONOR";
                    case SLOT_AVAILABLE_CONTINUE -> "AVAILABLE";
                    case SKIP_FENCE_PENDING_RELEASE_CONTINUE -> "PENDING_RELEASE";
                    case FENCE_DETACH_CONTINUE -> "FENCE_DETACH";
                };
                owned = decision.equals("NOOP") || decision.equals("ABORT_RECIPIENT") || decision.equals("WAIT_DONOR") ? null : target;
            }
            SlotRow reserve = decision.equals("FENCE_DETACH") || decision.equals("PENDING_RELEASE") || decision.equals("AVAILABLE")
                    ? owned : null;
            ctx.leaseHandle().assertHeld(ctx.callTimeout());
            final String dec = decision;
            final String code = auditCode;
            final String trow = tableRow;
            try {
                env.fencedWrite(ctx.leaseHandle(), () -> {
                    env.store.updateHandoff(row.id(), HandoffStatus.RUNNING, null, reserve == null ? null : reserve.id(),
                            dec, trow, null, t, null, null, null, now);
                    env.audit.handoff("HANDOFF_DECISION", row, env.groupName, null,
                            "{\"row\":" + q(trow) + ",\"decision\":" + q(dec) + "}");
                    if (code != null) {
                        env.audit.handoff(code, row, env.groupName, null, "{\"instance\":" + q(t) + "}");
                    }
                });
            } catch (DuplicateKeyException e) {
                // The slot already has an active handoff (a launch hold that took it): follow it (row 3 and 4).
                env.fencedWrite(ctx.leaseHandle(), () -> env.store.updateHandoff(row.id(), HandoffStatus.RUNNING, null, null,
                        "WAIT_DONOR", dec, null, t, null, null, null, now));
            }
            return done("{\"decision\":" + q(dec) + "}");
        }

        private boolean holdsVolume(SlotRow s, String instanceId) {
            Map<String, Volume> vols = env.volumes(s.volumeIds());
            return vols.values().stream().anyMatch(v -> HandoffEnv.attachmentTo(v, instanceId) != null);
        }

        private TerminateDecisionTable.Facts terminateFacts(SlotRow owned, SlotRow target, String t) {
            TerminateDecisionTable.Owner owner = owned != null ? TerminateDecisionTable.Owner.T
                    : target != null && target.ownerInstanceId() != null ? TerminateDecisionTable.Owner.OTHER
                    : TerminateDecisionTable.Owner.NONE;
            TerminateDecisionTable.Role role = TerminateDecisionTable.Role.NONE;
            boolean detachDone = false;
            if (target != null) {
                var active = env.store.activeOnSlot(target.id());
                if (active.isPresent() && !active.get().id().equals(env.handoffId)) {
                    HandoffRow h = active.get();
                    if (t.equals(h.recipientInstanceId())) {
                        role = TerminateDecisionTable.Role.RECIPIENT;
                    } else if (t.equals(h.donorInstanceId())) {
                        role = TerminateDecisionTable.Role.DONOR;
                        detachDone = target.state() == SlotState.DETACHING || target.state() == SlotState.AVAILABLE
                                || env.allAvailable(target);
                    }
                }
            }
            TerminateDecisionTable.Volumes vols = TerminateDecisionTable.Volumes.UNKNOWN;
            boolean disagree = false;
            if (target != null) {
                Map<String, Volume> v = env.volumes(target.volumeIds());
                if (!v.isEmpty() && v.values().stream().allMatch(x -> "available".equals(x.stateAsString()))) {
                    vols = TerminateDecisionTable.Volumes.AVAILABLE;
                } else if (v.values().stream().anyMatch(x -> HandoffEnv.attachmentTo(x, t) != null)) {
                    vols = TerminateDecisionTable.Volumes.IN_USE_BY_T;
                } else if (v.values().stream().anyMatch(x -> !x.attachments().isEmpty())) {
                    vols = TerminateDecisionTable.Volumes.IN_USE_BY_OTHER;
                    disagree = target.ownerInstanceId() != null && v.values().stream()
                            .noneMatch(x -> HandoffEnv.attachmentTo(x, target.ownerInstanceId()) != null);
                }
            }
            boolean reachable = ssmOnline(env, t);
            return new TerminateDecisionTable.Facts(owner, role, detachDone, vols, reachable, disagree);
        }
    }

    // ---- planned and claim path ----------------------------------------------------------------

    /** CHECK_PARTIES: before the first mutation, D alive and reachable (or gone) and N Online and answering. */
    static final class CheckParties extends HandoffStep {
        CheckParties(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return CHECK_PARTIES;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            Duration probe = Duration.ofSeconds(env.props.probeSeconds());
            String n = row.recipientInstanceId();
            String d = row.donorInstanceId();
            if (d != null && "MOVE".equals(row.decision())) {
                DonorState st = DonorState.classify(env.ec2State(d), env.allAvailable(env.slot()), true);
                if (st != DonorState.GONE) {
                    ctx.leaseHandle().assertHeld(ctx.callTimeout());
                    SsmCommands.Result r = env.ssm().run(invocation(env, "probe", ctx.idempotencyToken(), d,
                            env.slot().generation(), false, probe), probe);
                    if (!r.success()) {
                        return abandon(r.exitCode() != null && r.exitCode() == StatefulDocument.EXIT_HOOK_MISSING
                                ? "STATEFUL_HOOK_SCRIPT_MISSING" : HandoffCodes.ABANDONED_UNREACHABLE,
                                "The old instance does not answer.");
                    }
                }
            }
            if (n != null) {
                Instant waitEnd = env.clock.instant().plusSeconds(env.props.recipientSsmWaitSeconds());
                boolean online = ssmOnline(env, n);
                while (!online && env.clock.instant().isBefore(waitEnd) && remaining(env).compareTo(Duration.ofSeconds(30)) > 0) {
                    env.heartbeat();
                    env.sleeper.sleep(env.props.ssmPollInterval().multipliedBy(5));
                    online = ssmOnline(env, n);
                }
                if (!online) {
                    return abandon(HandoffCodes.ABANDONED_UNREACHABLE, "The new instance is not Online in Systems Manager.");
                }
                ctx.leaseHandle().assertHeld(ctx.callTimeout());
                SsmCommands.Result r = env.ssm().run(invocation(env, "probe", ctx.idempotencyToken(), n,
                        env.slot().generation(), false, probe), probe);
                // A new instance is Online in Systems Manager before its user data has written the hook scripts
                // (live test 2026-12-24): probe again until the recipient wait ends. Each probe is read-only and gets its own
                // derived token, so a retry is a new command and not the finished one found again.
                int retry = 0;
                while (!r.success() && r.exitCode() != null && r.exitCode() == StatefulDocument.EXIT_HOOK_MISSING
                        && env.clock.instant().isBefore(waitEnd) && remaining(env).compareTo(Duration.ofSeconds(30)) > 0) {
                    env.heartbeat();
                    env.sleeper.sleep(env.props.ssmPollInterval().multipliedBy(5));
                    ctx.leaseHandle().assertHeld(ctx.callTimeout());
                    r = env.ssm().run(invocation(env, "probe", java.util.UUID.nameUUIDFromBytes((ctx.idempotencyToken() + "-probe-" + (++retry))
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(), n,
                            env.slot().generation(), false, probe), probe);
                }
                if (!r.success()) {
                    return abandon(r.exitCode() != null && r.exitCode() == StatefulDocument.EXIT_HOOK_MISSING
                            ? "STATEFUL_HOOK_SCRIPT_MISSING" : HandoffCodes.ABANDONED_UNREACHABLE,
                            "The new instance does not answer.");
                }
            }
            return done("{\"parties\":\"ok\"}");
        }

        private StepOutcome abandon(String code, String msg) {
            return failed(ErrorKind.CONFLICT, code, msg);
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet();
        }
    }

    /** FENCE: flush, stop writes and unmount on the donor. A gone donor is skipped. */
    static final class Fence extends HandoffStep {
        Fence(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return FENCE;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            String d = row.donorInstanceId();
            if (d == null) {
                return done("{\"skipped\":\"no_donor\"}");
            }
            if (DonorState.classify(env.ec2State(d), env.allAvailable(env.slot()), true) == DonorState.GONE) {
                return done("{\"skipped\":\"donor_gone\"}");
            }
            boolean interruption = row.trigger() == Trigger.INTERRUPTION;
            Duration budget = interruption
                    ? InterruptionBudget.plan(row.eventTime() == null ? row.createdAt() : row.eventTime(), env.clock.instant(), env.props).fenceBudget()
                    : Duration.ofSeconds(env.props.fenceSeconds());
            if (budget.isZero()) {
                return done("{\"skipped\":\"no_time\"}");
            }
            int attempts = 1 + (interruption ? 0 : env.props.plannedStepRetries());
            SsmCommands.Result last = null;
            for (int i = 0; i < attempts; i++) {
                ctx.leaseHandle().assertHeld(ctx.callTimeout());
                env.heartbeat();
                last = env.ssm().run(invocation(env, "fence", ctx.idempotencyToken(), d, env.slot().generation(), false, budget), budget);
                if (last.success()) {
                    setSlot(env, ctx.leaseHandle(), SlotState.FENCED, d, null, false);
                    return done("{\"fenced\":true,\"attempts\":" + (i + 1) + "}");
                }
                Integer code = last.exitCode();
                if (code != null && (code == StatefulDocument.EXIT_WRONG_TARGET || code == StatefulDocument.EXIT_STALE)) {
                    break;
                }
            }
            return ssmFailure(last, "Fence");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            HandoffRow row = env.row();
            if (row.donorInstanceId() == null) {
                return notYet();
            }
            SsmCommands.Result r = env.ssm().probe(invocation(env, "fence", ctx.idempotencyToken(), row.donorInstanceId(),
                    env.slot().generation(), false, Duration.ofSeconds(env.props.fenceSeconds())));
            return r.success() ? done("{\"fenced\":true,\"adopted\":true}") : notYet();
        }
    }

    /** DETACH: never forced; waits for {@code available}. A gone donor is skipped (EC2 detaches at termination). */
    static final class Detach extends HandoffStep {
        Detach(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return DETACH;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            String d = row.donorInstanceId();
            if (d == null) {
                return done("{\"skipped\":\"no_donor\"}");
            }
            boolean interruption = row.trigger() == Trigger.INTERRUPTION;
            Duration budget = interruption
                    ? InterruptionBudget.plan(row.eventTime() == null ? row.createdAt() : row.eventTime(), env.clock.instant(), env.props).detachBudget()
                    : Duration.ofSeconds(env.props.detachSeconds());
            if (budget.isZero()) {
                return done("{\"skipped\":\"no_time\"}");
            }
            return detachFrom(ctx, d, budget, true);
        }

        /** Detach every volume of the slot that is attached to {@code instanceId} and wait for {@code available}. */
        StepOutcome detachFrom(StepContext ctx, String instanceId, Duration budget, boolean markSlot) {
            if (markSlot) {
                setSlot(env, ctx.leaseHandle(), SlotState.DETACHING, instanceId, null, false);
            }
            Map<String, Volume> vols = env.volumes(env.volumeIds());
            for (Volume v : vols.values()) {
                VolumeAttachment a = HandoffEnv.attachmentTo(v, instanceId);
                if (a != null && !"detaching".equals(a.stateAsString())) {
                    ctx.leaseHandle().assertHeld(ctx.callTimeout());
                    env.aws.detachVolume(DetachVolumeRequest.builder().volumeId(v.volumeId()).instanceId(instanceId).build());
                } else if (a == null && !v.attachments().isEmpty()) {
                    return failed(ErrorKind.CONFLICT, HandoffCodes.SLOT_MISMATCH, "A slot volume is attached to another instance.");
                }
            }
            Instant end = markSlot ? env.capToPause(env.clock.instant().plus(budget)) : env.clock.instant().plus(budget);
            while (!env.allAvailable(env.slot())) {
                if (!env.clock.instant().isBefore(end)) {
                    return markSlot && env.pauseExceeded() ? pauseExceeded()
                            : failed(ErrorKind.TRANSIENT, "DETACH_TIMEOUT", "The volume did not become available in time.");
                }
                env.heartbeat();
                env.sleeper.sleep(env.props.ssmPollInterval());
            }
            if (markSlot) {
                setSlot(env, ctx.leaseHandle(), SlotState.AVAILABLE, null, instanceId, false);
            }
            return done("{\"detached\":true}");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return env.allAvailable(env.slot()) ? done("{\"detached\":true,\"adopted\":true}") : notYet();
        }
    }

    /** ATTACH to the recipient (or, in compensation, back to the donor). Waits for {@code available} first. */
    static final class Attach extends HandoffStep {
        private final boolean toDonor;

        Attach(HandoffEnv env, boolean toDonor) {
            super(env);
            this.toDonor = toDonor;
        }

        @Override
        public String name() {
            return toDonor ? ATTACH_DONOR : ATTACH;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            String target = toDonor ? row.donorInstanceId() : row.recipientInstanceId();
            if (target == null) {
                return failed(ErrorKind.VALIDATION, HandoffCodes.RECIPIENT_GONE, "There is no instance to attach to.");
            }
            Duration budget = Duration.ofSeconds(env.props.attachSeconds());
            Instant end = toDonor ? env.clock.instant().plus(budget) : env.capToPause(env.clock.instant().plus(budget));
            List<String> ids = env.volumeIds();
            // A volume still detaching from a gone donor becomes available by itself.
            while (true) {
                Map<String, Volume> vols = env.volumes(ids);
                boolean ready = true;
                for (Volume v : vols.values()) {
                    if (HandoffEnv.attachmentTo(v, target) != null) {
                        continue;
                    }
                    if (!v.attachments().isEmpty() || !"available".equals(v.stateAsString())) {
                        ready = false;
                    }
                }
                if (ready) {
                    break;
                }
                if (!env.clock.instant().isBefore(end)) {
                    return !toDonor && env.pauseExceeded() ? pauseExceeded()
                            : failed(ErrorKind.TRANSIENT, "ATTACH_VOLUME_NOT_AVAILABLE", "The volume did not become available in time.");
                }
                env.heartbeat();
                env.sleeper.sleep(env.props.ssmPollInterval());
            }
            Map<String, Volume> vols = env.volumes(ids);
            List<String> requestIds = new ArrayList<>();
            for (Volume v : vols.values()) {
                if (HandoffEnv.attachmentTo(v, target) == null) {
                    ctx.leaseHandle().assertHeld(ctx.callTimeout());
                    var res = env.aws.attachVolume(AttachVolumeRequest.builder().volumeId(v.volumeId()).instanceId(target)
                            .device(env.slot().deviceMap().getOrDefault(v.volumeId(), "/dev/sdf")).build());
                    if (res.responseMetadata() != null && res.responseMetadata().requestId() != null) {
                        requestIds.add(res.responseMetadata().requestId());
                    }
                }
            }
            Instant attachEnd = toDonor ? env.clock.instant().plus(budget) : env.capToPause(env.clock.instant().plus(budget));
            while (true) {
                Map<String, Volume> now = env.volumes(ids);
                boolean allIn = now.values().stream().allMatch(v -> {
                    VolumeAttachment a = HandoffEnv.attachmentTo(v, target);
                    return a != null && "attached".equals(a.stateAsString());
                });
                if (allIn) {
                    for (Volume v : now.values()) {
                        // Returning a volume to its donor is never refused: the handoff already fails and alerts, and the
                        // data is safest back on the instance that wrote it.
                        if (!toDonor && Boolean.TRUE.equals(HandoffEnv.attachmentTo(v, target).deleteOnTermination())) {
                            return failed(ErrorKind.VALIDATION, HandoffCodes.VOLUME_DOT,
                                    "A slot volume would be deleted when its instance terminates.");
                        }
                    }
                    break;
                }
                if (!env.clock.instant().isBefore(attachEnd)) {
                    return !toDonor && env.pauseExceeded() ? pauseExceeded()
                            : failed(ErrorKind.TRANSIENT, "ATTACH_TIMEOUT", "The volume did not attach in time.");
                }
                env.heartbeat();
                env.sleeper.sleep(env.props.ssmPollInterval());
            }
            setSlot(env, ctx.leaseHandle(), SlotState.FENCED, target, row.donorInstanceId(), false);
            return new StepOutcome.Done("{\"attached\":" + q(target) + "}", requestIds);
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            HandoffRow row = env.row();
            String target = toDonor ? row.donorInstanceId() : row.recipientInstanceId();
            if (target == null) {
                return notYet();
            }
            Map<String, Volume> vols = env.volumes(env.volumeIds());
            boolean all = !vols.isEmpty() && vols.values().stream().allMatch(v -> HandoffEnv.attachmentTo(v, target) != null);
            return all ? done("{\"attached\":" + q(target) + ",\"adopted\":true}") : notYet();
        }
    }

    /** MOUNT_RESUME on the recipient: {@code attach} (in compensation: {@code unfence} on the donor). */
    static final class MountResume extends HandoffStep {
        private final boolean onDonor;

        MountResume(HandoffEnv env, boolean onDonor) {
            super(env);
            this.onDonor = onDonor;
        }

        @Override
        public String name() {
            return onDonor ? MOUNT_DONOR : MOUNT_RESUME;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            String target = onDonor ? row.donorInstanceId() : row.recipientInstanceId();
            Duration budget = Duration.ofSeconds(env.props.mountSeconds());
            boolean interruption = row.trigger() == Trigger.INTERRUPTION;
            int attempts = 1 + (interruption ? 0 : env.props.plannedStepRetries());
            if (!onDonor && env.pauseDeadline() != null) {
                if (env.pauseExceeded()) {
                    return pauseExceeded();
                }
                Duration left = Duration.between(env.clock.instant(), env.pauseDeadline());
                budget = left.compareTo(budget) < 0 ? left : budget;
            }
            long generation = onDonor ? env.slot().generation() : env.slot().generation() + 1;
            SsmCommands.Result last = null;
            for (int i = 0; i < attempts; i++) {
                if (!onDonor && i > 0 && env.pauseExceeded()) {
                    return pauseExceeded();
                }
                ctx.leaseHandle().assertHeld(ctx.callTimeout());
                env.heartbeat();
                last = env.ssm().run(invocation(env, onDonor ? "unfence" : "attach", ctx.idempotencyToken(), target, generation,
                        env.slot().firstUse() && !onDonor, budget), budget);
                if (last.success()) {
                    return done("{\"mounted\":" + q(target) + ",\"attempts\":" + (i + 1) + "}");
                }
                Integer code = last.exitCode();
                if (code != null && (code == StatefulDocument.EXIT_PATH_IN_USE || code == StatefulDocument.EXIT_NO_FILESYSTEM
                        || code == StatefulDocument.EXIT_STALE || code == StatefulDocument.EXIT_WRONG_TARGET)) {
                    break;
                }
            }
            return ssmFailure(last, onDonor ? "Unfence" : "Mount");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            HandoffRow row = env.row();
            String target = onDonor ? row.donorInstanceId() : row.recipientInstanceId();
            long generation = onDonor ? env.slot().generation() : env.slot().generation() + 1;
            SsmCommands.Result r = env.ssm().probe(invocation(env, onDonor ? "unfence" : "attach", ctx.idempotencyToken(),
                    target, generation, false, Duration.ofSeconds(env.props.mountSeconds())));
            return r.success() ? done("{\"mounted\":" + q(target) + ",\"adopted\":true}") : notYet();
        }
    }

    /** VERIFY_SLOT: EC2 shows every volume in use by the recipient with DeleteOnTermination false; the slot is ATTACHED. */
    static final class VerifySlot extends HandoffStep {
        VerifySlot(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return VERIFY_SLOT;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            String n = env.row().recipientInstanceId();
            Map<String, Volume> vols = env.volumes(env.volumeIds());
            for (Volume v : vols.values()) {
                VolumeAttachment a = HandoffEnv.attachmentTo(v, n);
                if (a == null || !"in-use".equals(v.stateAsString())) {
                    return failed(ErrorKind.CONFLICT, HandoffCodes.SLOT_MISMATCH, "A slot volume is not attached to the new instance.");
                }
                if (Boolean.TRUE.equals(a.deleteOnTermination())) {
                    return failed(ErrorKind.VALIDATION, HandoffCodes.VOLUME_DOT, "A slot volume would be deleted at termination.");
                }
            }
            long expected = env.slot().generation() + 1;
            setSlot(env, ctx.leaseHandle(), SlotState.ATTACHED, n, null, true);
            env.fencedWrite(ctx.leaseHandle(), () -> {
                if (env.slot().firstUse()) {
                    env.store.clearFirstUse(env.slot().id());
                }
            });
            return done("{\"verified\":true,\"generation\":" + expected + "}");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            env.reload();
            return env.slot() != null && env.slot().state() == SlotState.ATTACHED
                    && env.row().recipientInstanceId() != null
                    && env.row().recipientInstanceId().equals(env.slot().ownerInstanceId())
                    ? done("{\"verified\":true,\"adopted\":true}") : notYet();
        }
    }

    /** TAG_SLOT_STATE: best-effort label for the customer's console; a failure never fails the handoff. */
    static final class TagSlotState extends HandoffStep {
        TagSlotState(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return TAG_SLOT_STATE;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            SlotRow s = env.slot();
            try {
                ctx.leaseHandle().assertHeld(ctx.callTimeout());
                env.aws.labelVolume(CreateTagsRequest.builder().resources(s.volumeIds())
                        .tags(Tag.builder().key("xamops:slot-state").value(s.state().name()).build(),
                                Tag.builder().key("xamops:slot-owner").value(s.ownerInstanceId() == null ? "none" : s.ownerInstanceId()).build())
                        .build());
                return done("{\"tagged\":true}");
            } catch (software.amazon.awssdk.core.exception.SdkException e) {
                HandoffRow row = env.row();
                env.fencedWrite(ctx.leaseHandle(), () -> env.audit.handoff("SLOT_TAG_FAILED", row, env.groupName, null,
                        "{\"slot\":" + q(s.name()) + "}"));
                return done("{\"tagged\":false}");
            }
        }
    }

    /** COMPLETE_HOOK: complete the lifecycle action with CONTINUE or ABANDON. A repeat is done when the probe agrees. */
    static final class CompleteHook extends HandoffStep {
        private final String result;

        CompleteHook(HandoffEnv env, String result) {
            super(env);
            this.result = result;
        }

        @Override
        public String name() {
            return COMPLETE_HOOK;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            if (row.hookName() == null) {
                return done("{\"skipped\":\"no_hook\"}");
            }
            String instance = HandoffEnv.hookInstance(row);
            if (hookCompleted(instance)) {
                return done("{\"hook\":\"already_completed\"}");
            }
            ctx.leaseHandle().assertHeld(ctx.callTimeout());
            try {
                CompleteLifecycleActionRequest.Builder b = CompleteLifecycleActionRequest.builder()
                        .autoScalingGroupName(env.groupName).lifecycleHookName(row.hookName())
                        .instanceId(instance).lifecycleActionResult(result);
                if (row.hookActionToken() != null) {
                    b.lifecycleActionToken(row.hookActionToken());
                }
                var res = env.aws.completeLifecycleAction(b.build());
                return new StepOutcome.Done("{\"hook\":" + q(result) + "}", res.responseMetadata() == null
                        || res.responseMetadata().requestId() == null ? List.of() : List.of(res.responseMetadata().requestId()));
            } catch (software.amazon.awssdk.awscore.exception.AwsServiceException e) {
                if (hookCompleted(instance)) {
                    return done("{\"hook\":\"already_completed\"}");
                }
                throw e;
            }
        }

        private boolean hookCompleted(String instance) {
            String lc = env.lifecycleState(instance);
            return lc == null || !(lc.equals("Pending:Wait") || lc.equals("Terminating:Wait"));
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            HandoffRow row = env.row();
            String instance = row.trigger() == Trigger.TERMINATE_HOOK ? row.donorInstanceId() : row.recipientInstanceId();
            return instance != null && hookCompleted(instance) ? done("{\"hook\":\"already_completed\"}") : notYet();
        }
    }

    /** FLAG_SLOTLESS: the instance continues with no slot; recorded for the customer. */
    static final class FlagSlotless extends HandoffStep {
        FlagSlotless(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return FLAG_SLOTLESS;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            HandoffRow row = env.row();
            env.fencedWrite(ctx.leaseHandle(), () -> env.audit.handoff("SLOTLESS_INSTANCE_SERVING", row, env.groupName, null,
                    "{\"instance\":" + q(row.recipientInstanceId()) + "}"));
            return done("{\"slotless\":" + q(row.recipientInstanceId()) + "}");
        }
    }

    // ---- release path (terminate hook, interruption) -------------------------------------------

    /** MARK_SLOT: database only. PENDING_RELEASE or AVAILABLE; EC2 detaches the volume at termination. */
    static final class MarkSlot extends HandoffStep {
        private final SlotState state;

        MarkSlot(HandoffEnv env, SlotState state) {
            super(env);
            this.state = state;
        }

        @Override
        public String name() {
            return MARK_SLOT;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            if (env.slot() == null) {
                return done("{\"skipped\":\"no_slot\"}");
            }
            String donor = env.row().donorInstanceId();
            setSlot(env, ctx.leaseHandle(), state, state == SlotState.PENDING_RELEASE ? donor : null, donor, false);
            return done("{\"slot\":" + q(state.name()) + "}");
        }
    }

    /** WAIT_DONOR_DETACHED (table 4.5 row 3): heartbeat the terminate hook until the other handoff has detached. */
    static final class WaitDonorDetached extends HandoffStep {
        WaitDonorDetached(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return WAIT_DONOR_DETACHED;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            Instant end = env.clock.instant().plusSeconds(Math.max(1, env.props.termHookTimeoutSeconds() - 30L));
            String t = env.row().donorInstanceId();
            while (env.clock.instant().isBefore(end)) {
                boolean busy = env.store.slots(env.groupId).stream().anyMatch(s -> t.equals(s.ownerInstanceId())
                        && s.state() != SlotState.AVAILABLE && s.state() != SlotState.DETACHING
                        && env.store.activeOnSlot(s.id()).isPresent());
                if (!busy) {
                    return done("{\"waited\":true}");
                }
                env.heartbeat();
                env.sleeper.sleep(env.props.ssmPollInterval());
            }
            return done("{\"waited\":\"timeout\"}");
        }
    }

    /** RELEASE_FROM_RECIPIENT (table 4.5 row 2): detach what the retired recipient holds; its handoff compensates. */
    static final class ReleaseFromRecipient extends HandoffStep {
        ReleaseFromRecipient(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return RELEASE_FROM_RECIPIENT;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            String t = env.row().donorInstanceId();
            for (SlotRow s : env.store.slots(env.groupId)) {
                for (Volume v : env.volumes(s.volumeIds()).values()) {
                    if (HandoffEnv.attachmentTo(v, t) != null) {
                        ctx.leaseHandle().assertHeld(ctx.callTimeout());
                        env.aws.detachVolume(DetachVolumeRequest.builder().volumeId(v.volumeId()).instanceId(t).build());
                    }
                }
            }
            return done("{\"released\":" + q(t) + "}");
        }
    }

    // ---- compensation --------------------------------------------------------------------------

    /** UNFENCE_DONOR: bump the slot generation past any late command, then unfence the donor. */
    static final class UnfenceDonor extends HandoffStep {
        UnfenceDonor(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return UNFENCE_DONOR;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            HandoffRow row = env.row();
            String d = row.donorInstanceId();
            // The generation moves ahead of a fence that may still be queued; the document then rejects it as STALE.
            // Two bumps: the stored generation ends at base + 2 whatever the slot state.
            setSlot(env, ctx.leaseHandle(), SlotState.FENCED, d, null, true);
            setSlot(env, ctx.leaseHandle(), SlotState.FENCED, d, null, true);
            Duration budget = Duration.ofSeconds(env.props.mountSeconds());
            ctx.leaseHandle().assertHeld(ctx.callTimeout());
            SsmCommands.Result r = env.ssm().run(invocation(env, "unfence", ctx.idempotencyToken(), d, env.slot().generation(), false, budget), budget);
            if (!r.success()) {
                return ssmFailure(r, "Unfence");
            }
            setSlot(env, ctx.leaseHandle(), SlotState.ATTACHED, d, null, false);
            return done("{\"unfenced\":" + q(d) + "}");
        }
    }

    /** DETACH_RECIPIENT: detach the slot volumes from the recipient so they can go back to the donor. */
    static final class DetachRecipient extends HandoffStep {
        DetachRecipient(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return DETACH_RECIPIENT;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            String n = env.row().recipientInstanceId();
            if (n == null) {
                return done("{\"skipped\":\"no_recipient\"}");
            }
            Detach d = new Detach(env);
            return d.detachFrom(ctx, n, Duration.ofSeconds(env.props.detachSeconds()), false);
        }
    }

    /** RELEASE_SLOT: leave the slot AVAILABLE (nobody to take it back) or give it back to a live donor in the DB. */
    static final class ReleaseSlot extends HandoffStep {
        ReleaseSlot(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return RELEASE_SLOT;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            if (env.slot() == null) {
                return done("{\"skipped\":\"no_slot\"}");
            }
            if (env.allAvailable(env.slot())) {
                setSlot(env, ctx.leaseHandle(), SlotState.AVAILABLE, null, env.row().donorInstanceId(), false);
            }
            return done("{\"slot\":\"AVAILABLE\"}");
        }
    }

    // ---- F-1: the donor leaves its load balancer target groups before the fence -------------------

    /** The target groups the Auto Scaling group registers its instances in (classic load balancers are not drained). */
    static List<String> targetGroups(HandoffEnv env) {
        return env.aws.describeGroupsForHandoff(software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsRequest
                        .builder().autoScalingGroupNames(env.groupName).build())
                .autoScalingGroups().stream().findFirst().map(g -> g.targetGroupARNs()).orElse(List.of());
    }

    /** The target groups of {@code all} that this client's HANDOFF_ASG session may write (review #4). */
    static List<String> writable(HandoffEnv env, List<String> all) {
        List<String> scoped = env.aws.targetGroupArns();
        return all.stream().filter(tg -> scoped != null && scoped.contains(tg)).toList();
    }

    /** The donor's registrations in {@code tg} that are not gone yet (any state but {@code unused}). */
    static List<software.amazon.awssdk.services.elasticloadbalancingv2.model.TargetHealthDescription> registrations(
            HandoffEnv env, String tg, String instanceId) {
        return env.aws.describeTargetHealth(software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthRequest
                        .builder().targetGroupArn(tg).targets(t -> t.id(instanceId)).build())
                .targetHealthDescriptions().stream()
                .filter(d -> d.targetHealth() == null || !"unused".equals(d.targetHealth().stateAsString()))
                .toList();
    }

    /**
     * DRAIN_DONOR (F-1): take the donor out of every target group of the Auto Scaling group, so the load balancer sends
     * it no new requests, and (for a planned move) wait for its connections to drain before the fence. The wait is
     * capped by the longest deregistration delay of those target groups, by {@code step-timeout.drain}, and by the
     * time the handoff has left minus 60 s for the move itself. It never fails the move: a drain that could not be
     * done or did not finish is recorded and the move goes on (the data is safe either way; only requests are at risk).
     * An interruption only deregisters (the 2-minute notice keeps its timing).
     */
    static final class DrainDonor extends HandoffStep {
        private final boolean wait;

        DrainDonor(HandoffEnv env, boolean wait) {
            super(env);
            this.wait = wait;
        }

        @Override
        public String name() {
            return DRAIN_DONOR;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            String d = env.row().donorInstanceId();
            if (d == null) {
                return done("{\"skipped\":\"no_donor\"}");
            }
            if (env.slot() != null && DonorState.classify(env.ec2State(d), env.allAvailable(env.slot()), true) == DonorState.GONE) {
                return done("{\"skipped\":\"donor_gone\"}");
            }
            List<String> tgs;
            int deregistered = 0;
            try {
                List<String> all = targetGroups(env);
                tgs = writable(env, all);
                if (tgs.size() < all.size()) {
                    // Review #4: the session may drain only the target groups it was built for; a group whose target
                    // groups changed since gets a new session at the next handoff.
                    incomplete(ctx, d, "target_group_not_in_session", null);
                }
                if (env.aws.targetGroupScopeError() != null) {
                    // Round-2 review #4: the session's target groups come from a failed read (last good list or none).
                    incomplete(ctx, d, "target_group_scope_read_failed", env.aws.targetGroupScopeError());
                }
                for (String tg : tgs) {
                    var regs = registrations(env, tg, d);
                    if (regs.isEmpty()) {
                        continue;
                    }
                    ctx.leaseHandle().assertHeld(ctx.callTimeout());
                    env.aws.deregisterTargets(software.amazon.awssdk.services.elasticloadbalancingv2.model.DeregisterTargetsRequest.builder()
                            .targetGroupArn(tg).targets(regs.stream().map(r -> r.target()).toList()).build());
                    deregistered++;
                }
            } catch (software.amazon.awssdk.core.exception.SdkException e) {
                String code = fail(e).code();
                incomplete(ctx, d, "not_done", code);
                return done("{\"drain\":\"not_done\",\"reason\":\"" + code + "\"}");
            }
            if (!wait || deregistered == 0) {
                return done("{\"targetGroups\":" + tgs.size() + ",\"deregistered\":" + deregistered + ",\"waited\":false}");
            }
            Duration cap = Duration.ofSeconds(Math.min(env.props.drainSeconds(), deregistrationDelay(tgs)));
            Duration left = remaining(env).minusSeconds(60);
            if (left.compareTo(cap) < 0) {
                cap = left.isNegative() ? Duration.ZERO : left;
            }
            Instant start = env.clock.instant();
            Instant end = start.plus(cap);
            boolean drained = false;
            String cutShort = null;
            try {
                while (true) {
                    drained = tgs.stream().allMatch(tg -> registrations(env, tg, d).isEmpty());
                    if (drained || !env.clock.instant().isBefore(end)) {
                        break;
                    }
                    // Review #6: a Spot interruption of the donor while it drains: stop waiting and fence now, so the
                    // flush keeps the time the 2-minute notice leaves.
                    cutShort = interruptedOrLeaving(d);
                    if (cutShort != null) {
                        break;
                    }
                    env.heartbeat();
                    env.sleeper.sleep(env.props.ssmPollInterval());
                }
            } catch (software.amazon.awssdk.core.exception.SdkException e) {
                drained = false;
            }
            long waited = Duration.between(start, env.clock.instant()).toSeconds();
            if (!drained && cutShort == null) {
                incomplete(ctx, d, "still_registered", null);
            }
            return done("{\"targetGroups\":" + tgs.size() + ",\"deregistered\":" + deregistered + ",\"drained\":" + drained
                    + ",\"waitedSeconds\":" + waited + (cutShort == null ? "" : ",\"cutShort\":\"" + cutShort + "\"") + "}");
        }

        /**
         * Review #8: a drain that AWS refused (for example a connection stack without the drain permission) or that did
         * not finish is visible in the audit trail, not only in the step output.
         */
        private void incomplete(StepContext ctx, String donor, String what, String code) {
            env.fencedWrite(ctx.leaseHandle(), () -> env.audit.handoff("DONOR_DRAIN_INCOMPLETE", env.row(), env.groupName, code,
                    "{\"donor\":\"" + donor + "\",\"drain\":\"" + what + "\"}"));
        }

        /** Why the donor must be fenced now (an active interruption handoff names it, or EC2 is stopping it), or null. */
        private String interruptedOrLeaving(String donor) {
            boolean interrupted = env.store.activeHandoffs(env.groupId).stream()
                    .anyMatch(h -> h.trigger() == Trigger.INTERRUPTION && donor.equals(h.donorInstanceId()))
                    // Round-2 review #6: also a notice only recorded (RECORD_ONLY), which leaves no active row.
                    || env.store.interruptionNoticed(env.groupId, donor, env.row().createdAt().minus(InterruptionBudget.NOTICE));
            if (interrupted) {
                return "interruption";
            }
            String state = env.ec2State(donor);
            return state != null && !"running".equals(state) ? "donor_" + state : null;
        }

        /** The longest {@code deregistration_delay.timeout_seconds} of the target groups (AWS default 300). */
        private long deregistrationDelay(List<String> tgs) {
            long max = 0;
            for (String tg : tgs) {
                long v = 300;
                try {
                    for (var a : env.aws.describeTargetGroupAttributes(software.amazon.awssdk.services.elasticloadbalancingv2.model
                            .DescribeTargetGroupAttributesRequest.builder().targetGroupArn(tg).build()).attributes()) {
                        if ("deregistration_delay.timeout_seconds".equals(a.key())) {
                            v = Long.parseLong(a.value());
                        }
                    }
                } catch (RuntimeException e) {
                    v = 300;
                }
                max = Math.max(max, v);
            }
            return max;
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet(); // deregistering again is harmless; execute is the probe
        }
    }

    /** Target states in which a target is (or is about to be) served by its load balancer. */
    static final java.util.Set<String> SERVING = java.util.Set.of("initial", "healthy", "unhealthy", "unavailable");

    /** REJOIN_DONOR (compensation of F-1): a donor that keeps its volume goes back into the group's target groups. */
    static final class RejoinDonor extends HandoffStep {
        RejoinDonor(HandoffEnv env) {
            super(env);
        }

        @Override
        public String name() {
            return REJOIN_DONOR;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            env.reload();
            String d = env.row().donorInstanceId();
            if (d == null || !"running".equals(env.ec2State(d))) {
                return done("{\"skipped\":\"donor_not_running\"}");
            }
            int registered = 0;
            List<String> all;
            try {
                all = targetGroups(env);
            } catch (software.amazon.awssdk.core.exception.SdkException e) {
                String code = fail(e).code();
                env.fencedWrite(ctx.leaseHandle(), () -> env.audit.handoff("DONOR_REJOIN_FAILED", env.row(), env.groupName, code,
                        "{\"donor\":\"" + d + "\",\"reason\":\"target_groups_unreadable\",\"registered\":0}"));
                return done("{\"rejoin\":\"not_done\",\"reason\":\"" + code + "\",\"registered\":0}");
            }
            List<String> inScope = writable(env, all);
            // Round-2 review #3: a target group the session may not write is not skipped silently (DRAIN_DONOR audits
            // the same case): the donor stays out of it, which an operator must see.
            List<String> notInSession = all.stream().filter(tg -> !inScope.contains(tg)).toList();
            // Round-2 review #5: one target group's error does not stop the others; the audit has the real count and the
            // failed ARNs. The step still ends Done so the compensation reaches COMPLETE_HOOK (review #5).
            List<String> failed = new java.util.ArrayList<>();
            String lastCode = null;
            for (String tg : inScope) {
                try {
                    var regs = registrations(env, tg, d);
                    // A draining or absent target is not serving: register it again (ELB accepts RegisterTargets while a
                    // target drains). Review #1: a draining donor used to count as joined and was left out for good.
                    if (regs.stream().anyMatch(r -> r.targetHealth() != null && SERVING.contains(r.targetHealth().stateAsString()))) {
                        continue;
                    }
                    var targets = regs.isEmpty()
                            ? List.of(software.amazon.awssdk.services.elasticloadbalancingv2.model.TargetDescription.builder().id(d).build())
                            : regs.stream().map(r -> r.target()).toList();
                    ctx.leaseHandle().assertHeld(ctx.callTimeout());
                    env.aws.registerTargets(software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsRequest.builder()
                            .targetGroupArn(tg).targets(targets).build());
                    registered++;
                } catch (software.amazon.awssdk.core.exception.SdkException e) {
                    failed.add(tg);
                    lastCode = fail(e).code();
                }
            }
            String scopeError = env.aws.targetGroupScopeError();
            if (!notInSession.isEmpty() || !failed.isEmpty() || scopeError != null) {
                String code = lastCode != null ? lastCode : scopeError;
                int ok = registered;
                env.fencedWrite(ctx.leaseHandle(), () -> env.audit.handoff("DONOR_REJOIN_FAILED", env.row(), env.groupName, code,
                        "{\"donor\":\"" + d + "\",\"reason\":\"" + (notInSession.isEmpty() ? "register_failed"
                                : failed.isEmpty() ? "target_group_not_in_session" : "target_group_not_in_session,register_failed")
                                + "\",\"registered\":" + ok + ",\"failedTargetGroups\":" + arns(failed)
                                + ",\"notInSession\":" + arns(notInSession)
                                + (scopeError == null ? "" : ",\"scopeReadError\":\"" + scopeError + "\"") + "}"));
                return done("{\"registered\":" + registered + ",\"rejoin\":\""
                        + (failed.isEmpty() && notInSession.isEmpty() ? "stale_scope" : "not_done") + "\",\"failed\":" + failed.size()
                        + ",\"notInSession\":" + notInSession.size() + (code == null ? "" : ",\"reason\":\"" + code + "\"") + "}");
            }
            return done("{\"registered\":" + registered + "}");
        }

        private static String arns(List<String> list) {
            return list.stream().map(s -> "\"" + s + "\"").collect(java.util.stream.Collectors.joining(",", "[", "]"));
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet();
        }
    }
}
