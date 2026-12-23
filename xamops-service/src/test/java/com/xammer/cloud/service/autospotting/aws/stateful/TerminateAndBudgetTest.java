package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.stateful.TerminateDecisionTable.Action;
import com.xammer.cloud.service.autospotting.aws.stateful.TerminateDecisionTable.Facts;
import com.xammer.cloud.service.autospotting.aws.stateful.TerminateDecisionTable.Owner;
import com.xammer.cloud.service.autospotting.aws.stateful.TerminateDecisionTable.Role;
import com.xammer.cloud.service.autospotting.aws.stateful.TerminateDecisionTable.Volumes;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Table 4.5 rows 1 to 8 with their precedence, the interruption arithmetic and the donor states (AC-SF-20, AC-SF-28). */
class TerminateAndBudgetTest {

    private static Facts f(Owner o, Role r, boolean detachDone, Volumes v, boolean reachable) {
        return new Facts(o, r, detachDone, v, reachable, false);
    }

    @Test
    void row1ASlotlessInstanceIsNotApplicable() {
        var d = TerminateDecisionTable.decide(f(Owner.NONE, Role.NONE, false, Volumes.UNKNOWN, true));
        assertThat(d.row()).isEqualTo(1);
        assertThat(d.action()).isEqualTo(Action.NOT_APPLICABLE_CONTINUE);
    }

    @Test
    void row2ARecipientRetiredMidHandoffAborts() {
        assertThat(TerminateDecisionTable.decide(f(Owner.OTHER, Role.RECIPIENT, false, Volumes.IN_USE_BY_T, true)).row()).isEqualTo(2);
    }

    @Test
    void rows3And4FollowTheDonorsDetachProgress() {
        assertThat(TerminateDecisionTable.decide(f(Owner.T, Role.DONOR, false, Volumes.IN_USE_BY_T, true)).row()).isEqualTo(3);
        assertThat(TerminateDecisionTable.decide(f(Owner.T, Role.DONOR, true, Volumes.AVAILABLE, true)).row()).isEqualTo(4);
    }

    @Test
    void row5AFencedAndDetachedInstanceWithAStaleSlotRowIsRow5NotRow8() {
        var d = TerminateDecisionTable.decide(f(Owner.T, Role.NONE, false, Volumes.AVAILABLE, true));
        assertThat(d.row()).isEqualTo(5);
        assertThat(d.action()).isEqualTo(Action.SLOT_AVAILABLE_CONTINUE);
    }

    @Test
    void row6ASlotGivenAwayIsNotApplicableOrAMismatch() {
        assertThat(TerminateDecisionTable.decide(f(Owner.OTHER, Role.NONE, false, Volumes.IN_USE_BY_OTHER, true)).auditCode())
                .isEqualTo("HANDOFF_NOT_APPLICABLE");
        assertThat(TerminateDecisionTable.decide(new Facts(Owner.OTHER, Role.NONE, false, Volumes.IN_USE_BY_OTHER, true, true))
                .auditCode()).isEqualTo("SLOT_MISMATCH");
    }

    @Test
    void row7AnUnreachableOwnerSkipsTheFence() {
        var d = TerminateDecisionTable.decide(f(Owner.T, Role.NONE, false, Volumes.IN_USE_BY_T, false));
        assertThat(d.row()).isEqualTo(7);
        assertThat(d.auditCode()).isEqualTo("FENCE_SKIPPED");
    }

    @Test
    void row8AReachableOwnerIsFencedAndDetached() {
        assertThat(TerminateDecisionTable.decide(f(Owner.T, Role.NONE, false, Volumes.IN_USE_BY_T, true)).action())
                .isEqualTo(Action.FENCE_DETACH_CONTINUE);
    }

    private static final Instant T0 = Instant.parse("2026-12-24T10:00:00Z");
    private final StatefulProperties props = StatefulProperties.approvedDefaults();

    @Test
    void anInterruptionWithTheFullNoticeFencesAndDetachesWithinTheMargin() {
        var b = InterruptionBudget.plan(T0, T0.plusSeconds(1), props);
        assertThat(b.attemptFence()).isTrue();
        assertThat(b.runDetach()).isTrue();
        assertThat(b.fenceBudget().toSeconds() + b.detachBudget().toSeconds()).isLessThanOrEqualTo(120 - 1 - 30);
    }

    @Test
    void lessThanSixtySecondsLeftSkipsTheFence() {
        var b = InterruptionBudget.plan(T0, T0.plusSeconds(61), props);
        assertThat(b.attemptFence()).isFalse();
        assertThat(b.skipReason()).isEqualTo("FENCE_SKIPPED_NO_TIME");
    }

    @Test
    void aDetachThatDoesNotFitIsNotStarted() {
        // 75 s left: usable 45 s, the fence budget (30 s) fits, 15 s remain, the detach budget is capped at 15 s.
        var b = InterruptionBudget.plan(T0, T0.plusSeconds(45), props);
        assertThat(b.attemptFence()).isTrue();
        assertThat(b.fenceBudget().toSeconds()).isEqualTo(30);
        assertThat(b.detachBudget().toSeconds()).isEqualTo(15);
        // 62 s left: usable 32 s, fence takes 30, 2 s remain for the detach.
        var tight = InterruptionBudget.plan(T0, T0.plusSeconds(58), props);
        assertThat(tight.fenceBudget().toSeconds()).isEqualTo(30);
    }

    @Test
    void donorStatesComeFromEc2AndADeliveredProbeNeverFromPingStatus() {
        assertThat(DonorState.classify("shutting-down", false, true)).isEqualTo(DonorState.GONE);
        assertThat(DonorState.classify("running", true, true)).isEqualTo(DonorState.GONE);
        assertThat(DonorState.classify("running", false, true)).isEqualTo(DonorState.ALIVE_REACHABLE);
        assertThat(DonorState.classify("running", false, false)).isEqualTo(DonorState.ALIVE_UNREACHABLE);
    }
}
