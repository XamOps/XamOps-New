package com.xammer.cloud.util;

import com.xammer.cloud.util.Ec2RightsizingSafety.InstanceSpec;
import com.xammer.cloud.util.Ec2RightsizingSafety.Measurements;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class Ec2RightsizingSafetyTest {

    private static final InstanceSpec M5_XLARGE = new InstanceSpec(4, 16384);
    private static final InstanceSpec M5_LARGE = new InstanceSpec(2, 8192);
    private static final InstanceSpec T3_LARGE = new InstanceSpec(2, 8192);

    @Test
    void burstBaselinesMatchAwsCreditTable() {
        assertThat(Ec2RightsizingSafety.burstBaselinePercent("t3.nano")).hasValue(5.0);
        assertThat(Ec2RightsizingSafety.burstBaselinePercent("t3.large")).hasValue(30.0);
        assertThat(Ec2RightsizingSafety.burstBaselinePercent("t4g.2xlarge")).hasValue(40.0);
        assertThat(Ec2RightsizingSafety.burstBaselinePercent("t2.xlarge")).hasValue(22.5);
        assertThat(Ec2RightsizingSafety.burstBaselinePercent("t2.2xlarge")).hasValue(17.0);
        assertThat(Ec2RightsizingSafety.burstBaselinePercent("m5.large")).isEmpty();
        assertThat(Ec2RightsizingSafety.burstBaselinePercent(null)).isEmpty();
    }

    @Test
    void halvingFitsWhenPeakCpuDoublesUnderTheCeiling() {
        assertThat(Ec2RightsizingSafety.concern("m5.large", M5_XLARGE, M5_LARGE,
                new Measurements(35.0, 10.0, 30.0))).isEmpty();
    }

    @Test
    void peakCpuThatWouldExceedTheCeilingIsUnsafe() {
        var concern = Ec2RightsizingSafety.concern("m5.large", M5_XLARGE, M5_LARGE,
                new Measurements(45.0, 10.0, 30.0));
        assertThat(concern).isPresent();
        assertThat(concern.get().missingEvidence()).isFalse();
        assertThat(concern.get().reason()).contains("90%");
    }

    @Test
    void burstableTargetNeedsTheAverageUnderItsBaseline() {
        // Same vCPUs, average 25% against t3.large's 30% baseline: fits.
        assertThat(Ec2RightsizingSafety.concern("t3.large", M5_LARGE, T3_LARGE,
                new Measurements(40.0, 25.0, null))).isEmpty();
        // Average 35%: above the baseline.
        var over = Ec2RightsizingSafety.concern("t3.large", M5_LARGE, T3_LARGE,
                new Measurements(40.0, 35.0, null));
        assertThat(over).isPresent();
        assertThat(over.get().missingEvidence()).isFalse();
        assertThat(over.get().reason()).contains("credit baseline");
    }

    @Test
    void switchBetweenBurstableTypesWithTheSameCreditsIsNotHeldToTheBaseline() {
        InstanceSpec t3Medium = new InstanceSpec(2, 4096);
        // t3.medium at 30% average already runs above its 20% baseline; t3a.medium earns the same
        // credits, so the switch changes nothing about throttling and only lowers the price.
        assertThat(Ec2RightsizingSafety.concern("t3.medium", "t3a.medium", t3Medium, t3Medium,
                new Measurements(45.0, 30.0, null))).isEmpty();
        // Downsizing within the family earns fewer credits, so the baseline applies.
        assertThat(Ec2RightsizingSafety.concern("t3.large", "t3.medium", T3_LARGE, t3Medium,
                new Measurements(30.0, 25.0, 20.0))).isPresent();
    }

    @Test
    void burstableTargetWithoutAnAverageIsUnverified() {
        var concern = Ec2RightsizingSafety.concern("t3.large", M5_LARGE, T3_LARGE,
                new Measurements(10.0, null, null));
        assertThat(concern).isPresent();
        assertThat(concern.get().missingEvidence()).isTrue();
    }

    @Test
    void memoryCutWithoutMemoryDataIsUnverified() {
        var concern = Ec2RightsizingSafety.concern("m5.large", M5_XLARGE, M5_LARGE,
                new Measurements(10.0, 5.0, null));
        assertThat(concern).isPresent();
        assertThat(concern.get().missingEvidence()).isTrue();
        assertThat(concern.get().reason()).contains("16 GiB to 8 GiB");
    }

    @Test
    void memoryCutAboveTheCeilingIsUnsafe() {
        // 45% of 16 GiB is 90% of 8 GiB.
        var concern = Ec2RightsizingSafety.concern("m5.large", M5_XLARGE, M5_LARGE,
                new Measurements(10.0, 5.0, 45.0));
        assertThat(concern).isPresent();
        assertThat(concern.get().missingEvidence()).isFalse();
    }

    @Test
    void unknownSpecsCannotBeChecked() {
        var concern = Ec2RightsizingSafety.concern("m5.large", null, M5_LARGE, new Measurements(10.0, 5.0, 10.0));
        assertThat(concern).isPresent();
        assertThat(concern.get().missingEvidence()).isTrue();
    }
}
