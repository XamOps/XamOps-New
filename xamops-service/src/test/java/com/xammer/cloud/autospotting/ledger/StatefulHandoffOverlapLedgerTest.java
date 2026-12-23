package com.xammer.cloud.autospotting.ledger;

import com.xammer.cloud.service.autospotting.ledger.calc.CalcInputs.EndCause;
import com.xammer.cloud.service.autospotting.ledger.calc.EntryCalc;
import com.xammer.cloud.service.autospotting.ledger.calc.SavingsCalculator;
import org.junit.jupiter.api.Test;

import static com.xammer.cloud.autospotting.ledger.LedgerTestInputs.spotInstance;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ledger impact of a stateful handoff (stateful design 10, PD-09, AC-SF-17). A launch held by the hook is a real, billed
 * instance, and a Spot instance that is held in {@code Pending:Wait} is already Spot, so it opens a SPOT interval the
 * moment it appears. While the donor still runs, the held instance exceeds the desired capacity: that stretch books the
 * existing reason {@code OVER_DESIRED}. The overlap costs exactly its Spot time and earns no counterfactual, so it is
 * deducted from the savings shown and billed with no new reason code and no change to the calculator.
 */
class StatefulHandoffOverlapLedgerTest {

    private final SavingsCalculator calculator = new SavingsCalculator();

    private EntryCalc calc(LedgerTestInputs b) {
        return calculator.calculate(b.build()).orElseThrow();
    }

    private static LedgerTestInputs withHeldLaunch(String from, String to) {
        LedgerTestInputs b = LedgerTestInputs.steady("2026-10-01");
        b.intervals.add(spotInstance("held-1", "m5.xlarge", "2026-10-01T" + from + "Z", "2026-10-01T" + to + "Z", EndCause.TERMINATED));
        return b;
    }

    @Test
    void aHeldLaunchOverlappingTheDonorCostsExactlyItsSpotTimeAndEarnsNoSavings() {
        EntryCalc steady = calc(LedgerTestInputs.steady("2026-10-01"));
        EntryCalc held = calc(withHeldLaunch("10:00:00", "10:05:00"));
        // 0.057 USD per hour for 300 seconds.
        assertThat(held.spotCost().subtract(steady.spotCost())).isEqualByComparingTo("0.0047500000");
        assertThat(held.counterfactualCost()).isEqualByComparingTo(steady.counterfactualCost());
        assertThat(steady.grossSavings().subtract(held.grossSavings())).isEqualByComparingTo("0.0047500000");
        assertThat(held.exclusions()).anySatisfy(x -> {
            assertThat(x.reason()).isEqualTo("OVER_DESIRED");
            assertThat(x.unitSeconds()).isEqualByComparingTo("300");
        });
    }

    @Test
    void theOverlapHoursAreTheLengthOfTheOverlapAndGrowWithTheHold() {
        EntryCalc fiveMinutes = calc(withHeldLaunch("10:00:00", "10:05:00"));
        EntryCalc tenMinutes = calc(withHeldLaunch("10:00:00", "10:10:00"));
        assertThat(tenMinutes.exclusions()).anySatisfy(x -> {
            assertThat(x.reason()).isEqualTo("OVER_DESIRED");
            assertThat(x.unitSeconds()).isEqualByComparingTo("600");
        });
        assertThat(tenMinutes.spotCost().subtract(fiveMinutes.spotCost())).isEqualByComparingTo("0.0047500000");
    }

    @Test
    void theSameInputsGiveTheSameResultAgain() {
        LedgerTestInputs b = withHeldLaunch("10:00:00", "10:05:00");
        EntryCalc a = calc(b);
        EntryCalc c = calc(b);
        assertThat(c.spotCost()).isEqualByComparingTo(a.spotCost());
        assertThat(c.grossSavings()).isEqualByComparingTo(a.grossSavings());
        assertThat(c.exclusions()).hasSameSizeAs(a.exclusions());
    }

    @Test
    void slotVolumeStorageIsNotAnInputOfTheLedger() {
        // PD-09: slot storage is the customer's normal cost and stays out of savings; the calculator has no volume input.
        assertThat(java.util.Arrays.stream(com.xammer.cloud.service.autospotting.ledger.calc.CalcInputs.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)).noneMatch(n -> n.toLowerCase().contains("volume")
                || n.toLowerCase().contains("snapshot") || n.toLowerCase().contains("slot"));
    }

    @Test
    void theObserverOpensAnIntervalForEveryInstanceOfTheGroupWhateverItsLifecycleState() throws Exception {
        // A launch held in Pending:Wait and a donor in Terminating:Wait are real, billed instance-hours (design 10): the
        // observer reads asg.instances() and must not filter on the Auto Scaling lifecycle state.
        String src = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/xammer/cloud/service/autospotting/ledger/observe/AwsLedgerObserver.java"));
        int loop = src.indexOf("for (var i : asg.instances())");
        assertThat(loop).isGreaterThan(0);
        String body = src.substring(loop, src.indexOf('}', loop));
        assertThat(body).doesNotContain("lifecycleState").doesNotContain("InService").doesNotContain("Pending");
    }
}
