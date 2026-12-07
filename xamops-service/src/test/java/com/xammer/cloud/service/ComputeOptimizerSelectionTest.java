package com.xammer.cloud.service;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.computeoptimizer.model.EstimatedMonthlySavings;
import software.amazon.awssdk.services.computeoptimizer.model.InstanceEstimatedMonthlySavings;
import software.amazon.awssdk.services.computeoptimizer.model.InstanceRecommendationOption;
import software.amazon.awssdk.services.computeoptimizer.model.InstanceSavingsOpportunityAfterDiscounts;
import software.amazon.awssdk.services.computeoptimizer.model.LambdaFunctionMemoryRecommendationOption;
import software.amazon.awssdk.services.computeoptimizer.model.SavingsOpportunity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ComputeOptimizerSelectionTest {

    private static InstanceRecommendationOption option(String type, int rank, double saving, double percent) {
        return InstanceRecommendationOption.builder()
                .instanceType(type)
                .rank(rank)
                .savingsOpportunity(SavingsOpportunity.builder()
                        .savingsOpportunityPercentage(percent)
                        .estimatedMonthlySavings(EstimatedMonthlySavings.builder().value(saving).build())
                        .build())
                .build();
    }

    @Test
    void prefersAwsRankOverTheLargestSaving() {
        // m5.large is AWS's first choice; t3.small saves more but AWS ranks it third.
        List<InstanceRecommendationOption> options = List.of(
                option("t3.small", 3, 120.0, 85.0),
                option("m5.large", 1, 70.0, 50.0),
                option("m5a.large", 2, 80.0, 57.0));

        InstanceRecommendationOption chosen = ComputeOptimizerSelection.preferredOption(options,
                InstanceRecommendationOption::rank, o -> OptimizationService.instanceSaving(o).monthly()).orElseThrow();

        assertThat(chosen.instanceType()).isEqualTo("m5.large");
    }

    @Test
    void breaksARankTieOnTheLargerSavingAndSortsMissingRanksLast() {
        List<InstanceRecommendationOption> options = List.of(
                InstanceRecommendationOption.builder().instanceType("unranked")
                        .savingsOpportunity(SavingsOpportunity.builder()
                                .estimatedMonthlySavings(EstimatedMonthlySavings.builder().value(500.0).build())
                                .build())
                        .build(),
                option("a", 1, 10.0, 10.0),
                option("b", 1, 20.0, 20.0));

        InstanceRecommendationOption chosen = ComputeOptimizerSelection.preferredOption(options,
                InstanceRecommendationOption::rank, o -> OptimizationService.instanceSaving(o).monthly()).orElseThrow();

        assertThat(chosen.instanceType()).isEqualTo("b");
    }

    @Test
    void derivesCostsFromAwsSavingsPercentage() {
        // $50 is 25% of the current cost, so current is $200 and recommended $150.
        ComputeOptimizerSelection.Saving saving = OptimizationService.instanceSaving(option("m5.large", 1, 50.0, 25.0));

        assertThat(saving.currentMonthlyCost()).hasValueSatisfying(v -> assertThat(v).isCloseTo(200.0, within(1e-9)));
        assertThat(saving.recommendedMonthlyCost()).hasValueSatisfying(v -> assertThat(v).isCloseTo(150.0, within(1e-9)));
    }

    @Test
    void prefersTheAfterDiscountsSavingWhenAwsSuppliesIt() {
        InstanceRecommendationOption discounted = option("m5.large", 1, 50.0, 25.0).toBuilder()
                .savingsOpportunityAfterDiscounts(InstanceSavingsOpportunityAfterDiscounts.builder()
                        .savingsOpportunityPercentage(10.0)
                        .estimatedMonthlySavings(InstanceEstimatedMonthlySavings.builder().value(12.0).build())
                        .build())
                .build();

        ComputeOptimizerSelection.Saving saving = OptimizationService.instanceSaving(discounted);

        assertThat(saving.afterDiscounts()).isTrue();
        assertThat(saving.monthly()).isEqualTo(12.0);
        assertThat(saving.currentMonthlyCost()).hasValueSatisfying(v -> assertThat(v).isCloseTo(120.0, within(1e-9)));
    }

    @Test
    void aDiscountedSavingWithoutItsPercentageFallsBackToOnDemandFigures() {
        InstanceRecommendationOption partial = option("m5.large", 1, 50.0, 25.0).toBuilder()
                .savingsOpportunityAfterDiscounts(InstanceSavingsOpportunityAfterDiscounts.builder()
                        .estimatedMonthlySavings(InstanceEstimatedMonthlySavings.builder().value(12.0).build())
                        .build())
                .build();

        ComputeOptimizerSelection.Saving saving = OptimizationService.instanceSaving(partial);

        assertThat(saving.afterDiscounts()).isFalse();
        assertThat(saving.monthly()).isEqualTo(50.0);
    }

    @Test
    void lambdaCostsAreUnknownWithoutAPercentageRatherThanInvented() {
        LambdaFunctionMemoryRecommendationOption noPercent = LambdaFunctionMemoryRecommendationOption.builder()
                .memorySize(512).rank(1)
                .savingsOpportunity(SavingsOpportunity.builder()
                        .estimatedMonthlySavings(EstimatedMonthlySavings.builder().value(4.0).build())
                        .build())
                .build();

        ComputeOptimizerSelection.Saving saving = OptimizationService.lambdaSaving(noPercent);

        assertThat(saving.monthly()).isEqualTo(4.0);
        assertThat(saving.currentMonthlyCost()).isEmpty();
    }
}
