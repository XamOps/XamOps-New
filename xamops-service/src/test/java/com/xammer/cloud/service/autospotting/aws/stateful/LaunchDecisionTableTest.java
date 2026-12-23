package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.service.autospotting.aws.stateful.LaunchDecisionTable.DonorFact;
import com.xammer.cloud.service.autospotting.aws.stateful.LaunchDecisionTable.Facts;
import com.xammer.cloud.service.autospotting.aws.stateful.LaunchDecisionTable.Outcome;
import com.xammer.cloud.service.autospotting.aws.stateful.LaunchDecisionTable.SlotFact;
import com.xammer.cloud.service.autospotting.aws.stateful.PlannedOp.Market;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** One test per row of table 4.4 and the carryover rulings 2, 3 and 4 (AC-SF-19). */
class LaunchDecisionTableTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private final StatefulProperties props = StatefulProperties.approvedDefaults();

    private static SlotFact slot(String name, int index, SlotState state, String owner, boolean activeHandoff,
                                 boolean hasRecipient, boolean available, boolean ownerLeaving) {
        return new SlotFact(UUID.nameUUIDFromBytes(name.getBytes()), name, index, state, owner, owner, activeHandoff,
                hasRecipient, available, ownerLeaving, NOW);
    }

    private static DonorFact donor(String id, SlotFact s, Market market, boolean unhealthy, Instant event, int ageHours) {
        return new DonorFact(id, s.id(), s.activeHandoff(), market, unhealthy, event, NOW.minus(Duration.ofHours(ageHours)));
    }

    private static PlannedOp enable() {
        return new PlannedOp(UUID.randomUUID(), OperationKind.ENABLE, false);
    }

    private Facts facts(PlannedOp planned, boolean exhausted, List<SlotFact> slots, List<DonorFact> donors, boolean expired) {
        return new Facts(planned, exhausted, !slots.isEmpty(), slots, donors, expired, NOW);
    }

    @Test
    void row0AbandonsWithoutFencingWhenThePlannedAttemptsAreUsedUp() {
        SlotFact s = slot("a", 0, SlotState.AVAILABLE, null, false, false, true, false);
        var d = LaunchDecisionTable.decide(facts(enable(), true, List.of(s), List.of(), false), props);
        assertThat(d.row()).isEqualTo("0");
        assertThat(d.outcome()).isEqualTo(Outcome.ABANDON);
        assertThat(d.auditCode()).isEqualTo("HANDOFF_ATTEMPTS_EXHAUSTED");
    }

    @Test
    void row1ClaimsAnAvailableSlotAndPrefersTheLowestIndex() {
        SlotFact s1 = slot("b", 1, SlotState.AVAILABLE, null, false, false, true, false);
        SlotFact s0 = slot("a", 0, SlotState.AVAILABLE, null, false, false, true, false);
        var d = LaunchDecisionTable.decide(facts(null, false, List.of(s1, s0), List.of(), false), props);
        assertThat(d.row()).isEqualTo("1");
        assertThat(d.outcome()).isEqualTo(Outcome.CLAIM);
        assertThat(d.slot().name()).isEqualTo("a");
    }

    @Test
    void row1TrustsDescribeVolumesNotTheDatabaseState() {
        // The database still says PENDING_RELEASE, but EC2 says the volumes are available.
        SlotFact s = slot("a", 0, SlotState.PENDING_RELEASE, null, false, false, true, true);
        var d = LaunchDecisionTable.decide(facts(null, false, List.of(s), List.of(), false), props);
        assertThat(d.row()).isEqualTo("1");
    }

    @Test
    void rowWWaitsForAReleasingSlotUntilTheCutoff() {
        SlotFact s = slot("a", 0, SlotState.PENDING_RELEASE, "i-old", false, false, false, true);
        var d = LaunchDecisionTable.decide(facts(null, false, List.of(s), List.of(), false), props);
        assertThat(d.row()).isEqualTo("W");
        assertThat(d.outcome()).isEqualTo(Outcome.WAIT);
    }

    @Test
    void atTheWCutoffTheTableIsReEvaluatedFromRow1AndRow2IsNotSkipped() {
        // Carryover finding 4: a waiting slot plus a donor. At the cutoff W is "no" and row 2 applies.
        SlotFact releasing = slot("a", 0, SlotState.PENDING_RELEASE, "i-gone", false, false, false, true);
        SlotFact owned = slot("b", 1, SlotState.ATTACHED, "i-od", false, false, false, false);
        DonorFact od = donor("i-od", owned, Market.ON_DEMAND, false, null, 5);
        var d = LaunchDecisionTable.decide(facts(enable(), false, List.of(releasing, owned), List.of(od), true), props);
        assertThat(d.row()).isEqualTo("2");
        assertThat(d.outcome()).isEqualTo(Outcome.MOVE);
        assertThat(d.donor().instanceId()).isEqualTo("i-od");
    }

    @Test
    void atTheWCutoffWithNoDonorRow3AppliesWhenPlanned() {
        SlotFact releasing = slot("a", 0, SlotState.PENDING_RELEASE, "i-gone", false, false, false, true);
        var d = LaunchDecisionTable.decide(facts(enable(), false, List.of(releasing), List.of(), true), props);
        assertThat(d.row()).isEqualTo("3");
        assertThat(d.outcome()).isEqualTo(Outcome.ABANDON);
    }

    @Test
    void aSlotWithAnActiveHandoffThatHasARecipientDoesNotCountTowardW() {
        // Carryover finding 3: two launches in one AZ must not queue behind one slot.
        SlotFact taken = slot("a", 0, SlotState.FENCED, "i-old", true, true, false, false);
        SlotFact other = slot("b", 1, SlotState.ATTACHED, "i-od2", false, false, false, false);
        DonorFact od2 = donor("i-od2", other, Market.ON_DEMAND, false, null, 3);
        var d = LaunchDecisionTable.decide(facts(enable(), false, List.of(taken, other), List.of(od2), false), props);
        assertThat(d.row()).isEqualTo("2");
        assertThat(d.donor().instanceId()).isEqualTo("i-od2");
    }

    @Test
    void aReleaseOnlyHandoffWithNoRecipientStillCountsTowardW() {
        SlotFact releasing = slot("a", 0, SlotState.FENCED, "i-old", true, false, false, true);
        var d = LaunchDecisionTable.decide(facts(null, false, List.of(releasing), List.of(), false), props);
        assertThat(d.row()).isEqualTo("W");
    }

    @Test
    void twoHoldsTakeDifferentDonors() {
        SlotFact s1 = slot("a", 0, SlotState.ATTACHED, "i-1", true, true, false, false);
        SlotFact s2 = slot("b", 1, SlotState.ATTACHED, "i-2", false, false, false, false);
        var d = LaunchDecisionTable.decide(facts(enable(), false, List.of(s1, s2),
                List.of(donor("i-1", s1, Market.ON_DEMAND, false, null, 9), donor("i-2", s2, Market.ON_DEMAND, false, null, 1)), false), props);
        assertThat(d.donor().instanceId()).as("the donor whose slot has an active handoff is excluded").isEqualTo("i-2");
    }

    @Test
    void row2PicksAnInterruptedInstanceFirstThenTheOldest() {
        SlotFact s1 = slot("a", 0, SlotState.ATTACHED, "i-old", false, false, false, false);
        SlotFact s2 = slot("b", 1, SlotState.ATTACHED, "i-new", false, false, false, false);
        SlotFact s3 = slot("c", 2, SlotState.ATTACHED, "i-hit", false, false, false, false);
        DonorFact old = donor("i-old", s1, Market.ON_DEMAND, false, null, 10);
        DonorFact young = donor("i-new", s2, Market.ON_DEMAND, false, null, 1);
        DonorFact hit = donor("i-hit", s3, Market.SPOT, false, NOW.minusSeconds(60), 2);
        assertThat(LaunchDecisionTable.decide(facts(enable(), false, List.of(s1, s2, s3), List.of(old, young, hit), false), props)
                .donor().instanceId()).isEqualTo("i-hit");
        assertThat(LaunchDecisionTable.decide(facts(enable(), false, List.of(s1, s2), List.of(young, old), false), props)
                .donor().instanceId()).isEqualTo("i-old");
    }

    @Test
    void anEventOlderThanTheLookbackNoLongerCounts() {
        SlotFact s = slot("a", 0, SlotState.ATTACHED, "i-1", false, false, false, false);
        DonorFact stale = donor("i-1", s, Market.SPOT, false, NOW.minus(Duration.ofMinutes(11)), 1);
        var d = LaunchDecisionTable.decide(facts(null, false, List.of(s), List.of(stale), false), props);
        assertThat(d.row()).isEqualTo("4");
    }

    @Test
    void anUnhealthyInstanceQualifiesAsADonor() {
        SlotFact s = slot("a", 0, SlotState.ATTACHED, "i-1", false, false, false, false);
        var d = LaunchDecisionTable.decide(facts(null, false, List.of(s), List.of(donor("i-1", s, Market.SPOT, true, null, 1)), false), props);
        assertThat(d.row()).isEqualTo("2");
    }

    @Test
    void donorRuleIiiFollowsTheMarketTheOperationRetiresIncludingCompensationAndRevert() {
        SlotFact od = slot("a", 0, SlotState.ATTACHED, "i-od", false, false, false, false);
        SlotFact sp = slot("b", 1, SlotState.ATTACHED, "i-sp", false, false, false, false);
        List<SlotFact> slots = List.of(od, sp);
        List<DonorFact> donors = List.of(donor("i-od", od, Market.ON_DEMAND, false, null, 1), donor("i-sp", sp, Market.SPOT, false, null, 1));
        // ENABLE retires On-Demand; its compensation retires Spot.
        assertThat(pick(OperationKind.ENABLE, false, slots, donors)).isEqualTo("i-od");
        assertThat(pick(OperationKind.ENABLE, true, slots, donors)).isEqualTo("i-sp");
        // REVERT drains Spot; FALLBACK_ENTER retires Spot; FALLBACK_EXIT retires On-Demand.
        assertThat(pick(OperationKind.REVERT, false, slots, donors)).isEqualTo("i-sp");
        assertThat(pick(OperationKind.FALLBACK_ENTER, false, slots, donors)).isEqualTo("i-sp");
        assertThat(pick(OperationKind.FALLBACK_EXIT, false, slots, donors)).isEqualTo("i-od");
        assertThat(pick(OperationKind.FALLBACK_EXIT, true, slots, donors)).isEqualTo("i-sp");
    }

    private String pick(OperationKind kind, boolean compensating, List<SlotFact> slots, List<DonorFact> donors) {
        PlannedOp op = new PlannedOp(UUID.randomUUID(), kind, compensating);
        return LaunchDecisionTable.decide(facts(op, false, slots, donors, false), props).donor().instanceId();
    }

    @Test
    void row3AndRow4UseTheirOwnProperties() {
        var planned = LaunchDecisionTable.decide(facts(enable(), false, List.of(), List.of(), false), props);
        var ordinary = LaunchDecisionTable.decide(facts(null, false, List.of(), List.of(), false), props);
        assertThat(planned.row()).isEqualTo("3");
        assertThat(ordinary.row()).isEqualTo("4");
        assertThat(planned.outcome()).isEqualTo(Outcome.ABANDON);
        assertThat(ordinary.outcome()).isEqualTo(Outcome.ABANDON);
        assertThat(ordinary.auditCode()).isEqualTo("HANDOFF_ABANDONED_NO_SLOT");
    }

    @Test
    void aCrossAzPairResolvesToRow4NeverAFailedAttach() {
        // The caller passes only the slots and donors of the new instance's AZ: none here.
        var d = LaunchDecisionTable.decide(facts(null, false, List.of(), List.of(), false), props);
        assertThat(d.row()).isEqualTo("4");
    }

    @Test
    void waitCutoffIsTheDeadlineLessTwoPollIntervals() {
        assertThat(LaunchDecisionTable.waitCutoff(NOW.plusSeconds(600), Duration.ofSeconds(2))).isEqualTo(NOW.plusSeconds(596));
    }
}
