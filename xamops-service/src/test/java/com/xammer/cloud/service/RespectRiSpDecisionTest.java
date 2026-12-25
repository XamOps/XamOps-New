package com.xammer.cloud.service;

import com.xammer.cloud.dto.autospotting.RiSpCoverageResponse;
import com.xammer.cloud.service.AutoSpottingService.RespectCheck;
import com.xammer.cloud.service.AutoSpottingService.RespectOutcome;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** PD-49: Respect RI/SP on Enable. None allows, unknown refuses, some keeps the utilization rule. */
class RespectRiSpDecisionTest {

    private static RiSpCoverageResponse coverage(Boolean has, Double ri, Double sp) {
        RiSpCoverageResponse r = new RiSpCoverageResponse();
        r.setHasCommitments(has);
        r.setTotalRiUtilizationPercent(ri);
        r.setTotalSpUtilizationPercent(sp);
        return r;
    }

    @Test
    void noCommitmentsAllowsEnableWithTheNote() {
        RespectCheck c = AutoSpottingService.evaluateRespect(coverage(false, null, null), 90);
        assertThat(c.outcome()).isEqualTo(RespectOutcome.NONE);
        assertThat(AutoSpottingService.NO_COMMITMENTS_NOTE).isEqualTo("No commitments found, so nothing to protect.");
    }

    @Test
    void unknownCommitmentsRefuse() {
        assertThat(AutoSpottingService.evaluateRespect(coverage(null, null, null), 90).outcome())
                .isEqualTo(RespectOutcome.UNKNOWN);
        assertThat(AutoSpottingService.evaluateRespect(null, 90).outcome()).isEqualTo(RespectOutcome.UNKNOWN);
    }

    @Test
    void someCommitmentsKeepTheUtilizationRule() {
        assertThat(AutoSpottingService.evaluateRespect(coverage(true, 50.0, 60.0), 90).outcome())
                .isEqualTo(RespectOutcome.UNDERUTILIZED);
        assertThat(AutoSpottingService.evaluateRespect(coverage(true, 95.0, 92.0), 90).outcome())
                .isEqualTo(RespectOutcome.PASSED);
    }
}
