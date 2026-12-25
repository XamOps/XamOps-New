package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.stateful.HandoffSteps.*;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.StepRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.spi.Step;

import java.util.ArrayList;
import java.util.List;

/**
 * The step lists of a handoff, derived deterministically from the persisted handoff row so any instance can
 * rebuild them on resume (design.md 9.1). Step {@code seq 0} is always the decision step (SELECT_SLOT or
 * DECIDE_RELEASE); {@link #forward} lists the steps from {@code seq 1}. {@link #compensation} lists the
 * undo steps by the step reached (design.md 9.3).
 */
final class HandoffPrograms {

    private HandoffPrograms() {
    }

    /** The decision step at seq 0. */
    static Step decision(HandoffEnv env) {
        return env.row().trigger() == Trigger.LAUNCH_HOOK ? new SelectSlot(env) : new DecideRelease(env);
    }

    /** The steps after the decision, from seq 1. */
    static List<Step> forward(HandoffEnv env) {
        HandoffRow row = env.row();
        String decision = row.decision() == null ? "NOOP" : row.decision();
        boolean hook = row.hookName() != null;
        boolean terminate = row.trigger() == Trigger.TERMINATE_HOOK;
        List<Step> steps = new ArrayList<>();
        switch (decision) {
            case "CLAIM" -> {
                steps.add(new CheckParties(env));
                steps.add(new Attach(env, false));
                steps.add(new MountResume(env, false));
                steps.add(new VerifySlot(env));
                steps.add(new TagSlotState(env));
                steps.add(new CompleteHook(env, "CONTINUE"));
            }
            case "MOVE" -> {
                steps.add(new CheckParties(env));
                // F-1: out of the load balancer and drained before writes stop, so no request reaches a fenced donor.
                steps.add(new DrainDonor(env, true));
                steps.add(new Fence(env));
                steps.add(new Detach(env));
                steps.add(new Attach(env, false));
                steps.add(new MountResume(env, false));
                steps.add(new VerifySlot(env));
                steps.add(new TagSlotState(env));
                steps.add(new CompleteHook(env, "CONTINUE"));
            }
            case "ABANDON" -> steps.add(new CompleteHook(env, "ABANDON"));
            case "SLOTLESS_CONTINUE" -> {
                steps.add(new FlagSlotless(env));
                steps.add(new CompleteHook(env, "CONTINUE"));
            }
            case "FENCE_DETACH" -> {
                // F-1: an interruption keeps its timing; the donor only leaves its target groups at fence start.
                steps.add(new DrainDonor(env, false));
                steps.add(new Fence(env));
                steps.add(new Detach(env));
                if (terminate && hook) {
                    steps.add(new CompleteHook(env, "CONTINUE"));
                }
            }
            case "PENDING_RELEASE" -> {
                steps.add(new MarkSlot(env, SlotState.PENDING_RELEASE));
                if (terminate && hook) {
                    steps.add(new CompleteHook(env, "CONTINUE"));
                }
            }
            case "AVAILABLE" -> {
                steps.add(new MarkSlot(env, SlotState.AVAILABLE));
                if (terminate && hook) {
                    steps.add(new CompleteHook(env, "CONTINUE"));
                }
            }
            case "ABORT_RECIPIENT" -> {
                steps.add(new ReleaseFromRecipient(env));
                if (hook) {
                    steps.add(new CompleteHook(env, "CONTINUE"));
                }
            }
            case "WAIT_DONOR" -> {
                steps.add(new WaitDonorDetached(env));
                if (hook) {
                    steps.add(new CompleteHook(env, "CONTINUE"));
                }
            }
            default -> {
                // NOOP: a terminate hook still has to be completed; an event-only handoff has nothing to do.
                if (hook && (terminate || row.trigger() == Trigger.LAUNCH_HOOK)) {
                    steps.add(new CompleteHook(env, "CONTINUE"));
                }
            }
        }
        return steps;
    }

    /**
     * The undo steps for a failure, by the step reached. {@code donorKeeps} is true when the donor is still a
     * running instance that is not leaving (it can take its volume back).
     */
    static List<Step> compensation(HandoffEnv env, List<StepRow> done, boolean donorKeeps) {
        HandoffRow row = env.row();
        boolean fenceTouched = ran(done, HandoffSteps.FENCE);
        boolean detachDone = doneStep(done, HandoffSteps.DETACH);
        // An attach that failed after the call may still have put the volume on the recipient (for example a volume that
        // would be deleted at termination): any attach that ran counts, so the volume is taken off the recipient first.
        boolean attachDone = ran(done, HandoffSteps.ATTACH);
        boolean mountDone = doneStep(done, HandoffSteps.MOUNT_RESUME);
        boolean interruption = row.trigger() == Trigger.INTERRUPTION;
        List<Step> steps = new ArrayList<>();
        if (interruption) {
            // The donor is leaving whatever happens; the volume survives termination. Only the slot row is released.
            steps.add(new ReleaseSlot(env));
            return steps;
        }
        if (attachDone && !mountDone) {
            steps.add(new DetachRecipient(env));
        }
        if (detachDone || attachDone) {
            if (donorKeeps) {
                steps.add(new Attach(env, true));
                steps.add(new MountResume(env, true));
            } else {
                steps.add(new ReleaseSlot(env));
            }
        } else if (fenceTouched && donorKeeps) {
            steps.add(new UnfenceDonor(env));
        }
        if (ran(done, HandoffSteps.DRAIN_DONOR) && donorKeeps) {
            steps.add(new RejoinDonor(env)); // the donor keeps serving: back into its target groups (F-1)
        }
        if (row.hookName() != null) {
            boolean terminate = row.trigger() == Trigger.TERMINATE_HOOK;
            steps.add(new CompleteHook(env, terminate ? "CONTINUE" : "ABANDON"));
        }
        return steps;
    }

    private static boolean ran(List<StepRow> steps, String name) {
        return steps.stream().anyMatch(s -> s.name().equals(name) && !"SKIPPED".equals(s.status()));
    }

    private static boolean doneStep(List<StepRow> steps, String name) {
        return steps.stream().anyMatch(s -> s.name().equals(name) && "DONE".equals(s.status()));
    }
}
