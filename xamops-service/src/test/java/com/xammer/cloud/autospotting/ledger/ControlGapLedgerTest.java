package com.xammer.cloud.autospotting.ledger;
import com.xammer.cloud.service.autospotting.ledger.calc.CalcInputs;
import com.xammer.cloud.service.autospotting.ledger.calc.CalcInputs.ControlGap;
import com.xammer.cloud.service.autospotting.ledger.calc.CalcInputs.RevertOp;
import com.xammer.cloud.service.autospotting.ledger.calc.CanonicalJson;
import com.xammer.cloud.service.autospotting.ledger.calc.EntryCalc;
import com.xammer.cloud.service.autospotting.ledger.calc.SavingsCalculator;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Optional;
import static com.xammer.cloud.autospotting.ledger.LedgerTestInputs.at;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Time in which XamOps could not control the account (role missing, stack unreadable, permissions denied) is not
 * measured, so it is not billed. A steady day is 3 Spot units x 24 h x 0.192 = 13.824 counterfactual.
 */
class ControlGapLedgerTest {
    private final SavingsCalculator calculator = new SavingsCalculator();

    private EntryCalc one(LedgerTestInputs b) {
        Optional<EntryCalc> e = calculator.calculate(b.build());
        assertThat(e).isPresent();
        return e.get();
    }

    private static void cost(EntryCalc e, String expected) {
        assertThat(e.counterfactualCost()).isEqualByComparingTo(new BigDecimal(expected));
    }

    @Test
    void aGapInsideTheDayRemovesExactlyThoseSeconds() {
        LedgerTestInputs b = LedgerTestInputs.steady("2026-10-01");
        b.controlGaps.add(new ControlGap(at("2026-10-01T10:00:00Z"), at("2026-10-01T10:30:00Z"), "ROLE_MISSING"));
        EntryCalc e = one(b);
        cost(e, "13.5360000000");
        assertThat(e.exclusions()).anySatisfy(x -> assertThat(x.reason()).isEqualTo("CONNECTION_NOT_CONTROLLED"));
    }

    @Test
    void aGapThatSpansMidnightSplitsOnBothDays() {
        ControlGap gap = new ControlGap(at("2026-09-30T22:00:00Z"), at("2026-10-01T02:00:00Z"), "STACK_UNREADABLE");
        LedgerTestInputs before = LedgerTestInputs.steady("2026-09-30");
        before.controlGaps.add(gap);
        cost(one(before), "12.6720000000");
        LedgerTestInputs after = LedgerTestInputs.steady("2026-10-01");
        after.controlGaps.add(gap);
        cost(one(after), "12.6720000000");
    }

    @Test
    void anOpenGapExcludesToTheEndOfTheDay() {
        LedgerTestInputs b = LedgerTestInputs.steady("2026-10-01");
        b.controlGaps.add(new ControlGap(at("2026-10-01T12:00:00Z"), null, "PERMISSIONS_DENIED"));
        cost(one(b), "6.9120000000");
    }

    @Test
    void aGapBeforeTheDayThatIsStillOpenExcludesTheWholeDay() {
        LedgerTestInputs b = LedgerTestInputs.steady("2026-10-01");
        b.controlGaps.add(new ControlGap(at("2026-09-28T00:00:00Z"), null, "ROLE_MISSING"));
        EntryCalc e = one(b);
        cost(e, "0");
        assertThat(e.billable()).isFalse();
    }

    @Test
    void aGapOverlappingARevertWindowIsNotCountedTwice() {
        LedgerTestInputs b = LedgerTestInputs.steady("2026-10-01");
        b.revertOps.add(new RevertOp("op1", at("2026-10-01T10:00:00Z"), at("2026-10-01T11:00:00Z"), null));
        b.controlGaps.add(new ControlGap(at("2026-10-01T10:30:00Z"), at("2026-10-01T11:30:00Z"), "ROLE_MISSING"));
        // 10:00 to 11:30 is out: 22.5 h measured, 3 x 22.5 x 0.192
        cost(one(b), "12.9600000000");
    }

    @Test
    void inputsWithoutAGapHashExactlyAsBefore() {
        LedgerTestInputs b = LedgerTestInputs.steady("2026-10-01");
        CalcInputs none = b.build();
        assertThat(none.controlGaps()).isNull();
        assertThat(CanonicalJson.compact(none)).doesNotContain("controlGaps");
        CalcInputs legacy = new CalcInputs(none.calcVersion(), none.provider(), none.currency(), none.windowStart(),
                none.windowEnd(), none.group(), none.goLiveAt(), none.contract(), none.feeBasis(),
                none.reconciledTier(), none.transitions(), none.revertOps(), none.intervals(),
                none.capacitySamples(), none.spotPrices(), none.odPrices(), none.original(),
                none.commitmentsStatus(), none.commitments());
        assertThat(CanonicalJson.hash(legacy)).isEqualTo(CanonicalJson.hash(none));
        b.controlGaps.add(new ControlGap(at("2026-10-01T10:00:00Z"), null, "ROLE_MISSING"));
        assertThat(CanonicalJson.hash(b.build())).isNotEqualTo(CanonicalJson.hash(none));
        assertThat(CanonicalJson.read(CanonicalJson.compact(b.build()), CalcInputs.class)).isEqualTo(b.build());
    }
}
