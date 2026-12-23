package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.stateful.PlannedOp.Market;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The launch decision table (design.md 4.4): which slot does a new instance N get. A pure function of facts
 * the caller read from the database, {@code DescribeVolumes} and Auto Scaling, so every row is unit tested.
 * The first matching row wins, in the order 0, W, 1, 2, 3, 4; the row id goes to the audit record
 * {@code HANDOFF_DECISION}.
 *
 * <h2>Rulings on the carryover findings</h2>
 * <ul>
 *   <li>Finding 3 (fact W): a slot counts toward W only when it will become claimable without a recipient
 *       already assigned. A slot with an active handoff that already has a recipient is taken by that
 *       recipient and never counts, so two concurrent launches in one AZ do not queue behind one slot. A slot
 *       whose active handoff has no recipient (a terminate-hook or interruption release) is still
 *       releasing for the next launch and does count, because that is the case row W exists for.</li>
 *   <li>Finding 4 (row W cutoff): at the cutoff the table is evaluated again from row 1 with W treated as
 *       "no". Row 2 is therefore reached before rows 3 and 4, never skipped.</li>
 *   <li>Finding 2 (donor rule iii): see {@link PlannedOp#retiredMarket()}.</li>
 * </ul>
 */
public final class LaunchDecisionTable {

    private LaunchDecisionTable() {
    }

    /** A slot of the new instance's AZ, as read now. */
    public record SlotFact(java.util.UUID id, String name, int index, SlotState state, String ownerInstanceId,
                           String lastOwnerInstanceId, boolean activeHandoff, boolean activeHandoffHasRecipient,
                           boolean allVolumesAvailable, boolean ownerLeaving, Instant updatedAt) {
    }

    /** An instance of N's AZ that owns a slot. */
    public record DonorFact(String instanceId, java.util.UUID slotId, boolean slotHasActiveHandoff,
                            Market market, boolean unhealthy, Instant lastEventAt, Instant launchTime) {
    }

    /** Everything the table looks at. */
    public record Facts(
            /** A planned operation (ENABLE, FALLBACK_*, REVERT) is running on the group. Null when none. */
            PlannedOp planned,
            /** The attempt count of the planned operation has reached {@code max-planned-handoff-attempts}. */
            boolean attemptsExhausted,
            /** The AZ has slot rows at all (audit only). */
            boolean azHasSlots,
            List<SlotFact> slots,
            List<DonorFact> donors,
            /** The row W wait cutoff has passed. */
            boolean waitExpired,
            Instant now) {
        public Facts {
            slots = slots == null ? List.of() : List.copyOf(slots);
            donors = donors == null ? List.of() : List.copyOf(donors);
        }

        public boolean isPlanned() {
            return planned != null;
        }
    }

    /** What to do with N. */
    public enum Outcome {
        /** Attach the slot to N, mount, continue. */
        CLAIM,
        /** Move the slot from the donor to N. */
        MOVE,
        /** Heartbeat the hook and evaluate again after {@code ssm-poll-interval}. */
        WAIT,
        /** Abandon N; the old instances are untouched. */
        ABANDON,
        /** Continue N with no slot, flagged slot-less. */
        CONTINUE_FLAGGED
    }

    /** The decision: row id (for the audit record), outcome, and the chosen slot and donor when any. */
    public record Decision(String row, Outcome outcome, SlotFact slot, DonorFact donor, String auditCode) {
    }

    /** Evaluate the table. */
    public static Decision decide(Facts f, StatefulProperties props) {
        if (f.isPlanned() && f.attemptsExhausted()) {
            return new Decision("0", Outcome.ABANDON, null, null, "HANDOFF_ATTEMPTS_EXHAUSTED");
        }
        boolean w = !f.waitExpired() && waiting(f);
        if (w) {
            return new Decision("W", Outcome.WAIT, null, null, null);
        }
        Optional<SlotFact> available = pickAvailable(f);
        if (available.isPresent()) {
            return new Decision("1", Outcome.CLAIM, available.get(), null, null);
        }
        Optional<DonorFact> donor = pickDonor(f, props);
        if (donor.isPresent()) {
            SlotFact slot = f.slots().stream().filter(s -> s.id().equals(donor.get().slotId())).findFirst().orElse(null);
            return new Decision("2", Outcome.MOVE, slot, donor.get(), null);
        }
        if (f.isPlanned()) {
            return new Decision("3", noSlot(props.plannedLaunchNoSlot()), null, null, "HANDOFF_ABANDONED_NO_SLOT");
        }
        return new Decision("4", noSlot(props.slotlessLaunch()), null, null, "HANDOFF_ABANDONED_NO_SLOT");
    }

    private static Outcome noSlot(StatefulProperties.NoSlotOutcome v) {
        return v == StatefulProperties.NoSlotOutcome.CONTINUE_FLAGGED ? Outcome.CONTINUE_FLAGGED : Outcome.ABANDON;
    }

    /**
     * Fact A: a slot of the AZ with no active handoff whose volumes are all {@code available} according to
     * {@code DescribeVolumes}, never according to the database state. Preferred: a slot last used by an
     * instance that has an interruption or rebalance event (it is the data the event made free), then the
     * lowest slot index (PD-36).
     */
    static Optional<SlotFact> pickAvailable(Facts f) {
        List<DonorFact> eventful = f.donors();
        List<SlotFact> candidates = new ArrayList<>();
        for (SlotFact s : f.slots()) {
            if (!s.activeHandoff() && s.allVolumesAvailable()) {
                candidates.add(s);
            }
        }
        return candidates.stream().min(Comparator
                .comparing((SlotFact s) -> !(s.lastOwnerInstanceId() != null && eventful.stream()
                        .anyMatch(d -> d.lastEventAt() != null && s.lastOwnerInstanceId().equals(d.instanceId()))))
                .thenComparingInt(SlotFact::index));
    }

    /** Fact W: a slot of the AZ will become claimable shortly (see the class comment for finding 3). */
    static boolean waiting(Facts f) {
        for (SlotFact s : f.slots()) {
            if (s.activeHandoff() && s.activeHandoffHasRecipient()) {
                continue;
            }
            if (s.allVolumesAvailable() && !s.activeHandoff()) {
                continue;
            }
            boolean releasing = s.state() == SlotState.PENDING_RELEASE || s.state() == SlotState.DETACHING
                    || s.state() == SlotState.FENCED
                    || (!s.allVolumesAvailable() && (s.ownerInstanceId() == null || s.ownerLeaving()));
            if (releasing) {
                return true;
            }
        }
        return false;
    }

    /**
     * Fact D: a qualifying donor of the AZ that owns a slot with no active handoff, by (i) an interruption or
     * rebalance event within {@code event-lookback}, (ii) an unhealthy instance, or (iii) when a planned
     * operation runs, an instance of the market it retires. An interrupted instance first, then the oldest
     * launch (PD-36). A donor whose slot has an active handoff is excluded.
     */
    static Optional<DonorFact> pickDonor(Facts f, StatefulProperties props) {
        Duration lookback = props.eventLookback();
        Market retired = f.isPlanned() ? f.planned().retiredMarket() : null;
        List<DonorFact> out = new ArrayList<>();
        for (DonorFact d : f.donors()) {
            if (d.slotHasActiveHandoff()) {
                continue;
            }
            boolean event = d.lastEventAt() != null && f.now() != null
                    && !d.lastEventAt().isBefore(f.now().minus(lookback));
            boolean qualifies = event || d.unhealthy() || (retired != null && d.market() == retired);
            if (qualifies) {
                out.add(d);
            }
        }
        Instant far = Instant.MAX;
        return out.stream().min(Comparator
                .comparing((DonorFact d) -> !(d.lastEventAt() != null && f.now() != null
                        && !d.lastEventAt().isBefore(f.now().minus(lookback))))
                .thenComparing(d -> d.launchTime() == null ? far : d.launchTime()));
    }

    /** The instant after which a row W wait ends: the hook deadline less two poll intervals (4.4). */
    public static Instant waitCutoff(Instant hookDeadline, Duration pollInterval) {
        return hookDeadline.minus(pollInterval.multipliedBy(2));
    }
}
