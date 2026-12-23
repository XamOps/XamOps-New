package com.xammer.cloud.service.autospotting.aws.stateful;

/**
 * The terminate decision table (design.md 4.5): what a terminate hook does for instance T. Rows are evaluated
 * in numeric order and the first match wins. H (a handoff in flight) is read before V (the real volume state)
 * and V before O (the database owner), because a handoff in flight and EC2 are more reliable than a slot row
 * that a crashed handler may not have updated.
 */
public final class TerminateDecisionTable {

    private TerminateDecisionTable() {
    }

    /** Who owns the slot T holds, according to the database. */
    public enum Owner { NONE, T, OTHER }

    /** T's role in an active handoff on that slot. */
    public enum Role { NONE, DONOR, RECIPIENT }

    /** The EC2 state of the slot's volumes. */
    public enum Volumes { AVAILABLE, IN_USE_BY_T, IN_USE_BY_OTHER, UNKNOWN }

    /** What the hook does. */
    public enum Action {
        NOT_APPLICABLE_CONTINUE,
        ABORT_RECIPIENT_CONTINUE,
        HEARTBEAT_UNTIL_DETACHED_CONTINUE,
        CONTINUE,
        SLOT_AVAILABLE_CONTINUE,
        MISMATCH_OR_NOT_APPLICABLE_CONTINUE,
        SKIP_FENCE_PENDING_RELEASE_CONTINUE,
        FENCE_DETACH_CONTINUE
    }

    public record Facts(Owner owner, Role role, boolean detachDone, Volumes volumes, boolean reachable,
                        boolean dbOwnerDisagreesWithEc2) {
    }

    public record Decision(int row, Action action, String auditCode) {
    }

    public static Decision decide(Facts f) {
        if (f.owner() == Owner.NONE && f.role() == Role.NONE) {
            return new Decision(1, Action.NOT_APPLICABLE_CONTINUE, "HANDOFF_NOT_APPLICABLE");
        }
        if (f.role() == Role.RECIPIENT) {
            return new Decision(2, Action.ABORT_RECIPIENT_CONTINUE, "HANDOFF_ABORTED");
        }
        if (f.role() == Role.DONOR && !f.detachDone()) {
            return new Decision(3, Action.HEARTBEAT_UNTIL_DETACHED_CONTINUE, null);
        }
        if (f.role() == Role.DONOR) {
            return new Decision(4, Action.CONTINUE, null);
        }
        if (f.volumes() == Volumes.AVAILABLE) {
            return new Decision(5, Action.SLOT_AVAILABLE_CONTINUE, "SLOT_REPAIRED");
        }
        if (f.volumes() == Volumes.IN_USE_BY_OTHER || f.owner() == Owner.OTHER) {
            return new Decision(6, Action.MISMATCH_OR_NOT_APPLICABLE_CONTINUE,
                    f.dbOwnerDisagreesWithEc2() ? "SLOT_MISMATCH" : "HANDOFF_NOT_APPLICABLE");
        }
        if (f.owner() == Owner.T && !f.reachable()) {
            return new Decision(7, Action.SKIP_FENCE_PENDING_RELEASE_CONTINUE, "FENCE_SKIPPED");
        }
        return new Decision(8, Action.FENCE_DETACH_CONTINUE, null);
    }
}
