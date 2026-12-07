package com.xammer.cloud.service.azure;

import com.xammer.cloud.dto.azure.AzureRightsizingRecommendation;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AzureRightsizingAccuracyTest {

    /**
     * In these series the number in the name is a position, not the vCPU count: DS4_v2 has 8
     * vCPUs and DS2_v2 has 2, so halving the number proposed a quarter of the VM.
     */
    @ParameterizedTest
    @ValueSource(strings = {"Standard_DS4_v2", "Standard_DS5_v2", "Standard_D4_v2", "Standard_D5_v2",
            "Standard_D4", "Standard_DS4", "Standard_A4", "Standard_G4", "Standard_GS4"})
    void legacyNumberedSizesAreNotSteppedDown(String size) {
        assertThat(AzureRightsizingService.nextSmallerSku(size)).isEmpty();
        assertThat(AzureRightsizingService.hasLegacySizeNumbering(size)).isTrue();
    }

    @Test
    void currentGenerationSizesStillStepDown() {
        assertThat(AzureRightsizingService.nextSmallerSku("Standard_D4s_v3")).contains("Standard_D2s_v3");
        assertThat(AzureRightsizingService.nextSmallerSku("Standard_A4_v2")).contains("Standard_A2_v2");
        assertThat(AzureRightsizingService.nextSmallerSku("Standard_F16s_v2")).contains("Standard_F8s_v2");
        assertThat(AzureRightsizingService.hasLegacySizeNumbering("Standard_D4s_v5")).isFalse();
    }

    @Test
    void aksNodesAreRecognisedByResourceGroupOrTag() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(AzureRightsizingService.isAksNode(
                "/subscriptions/s/resourceGroups/MC_rg_cluster_eastus/providers/Microsoft.Compute/virtualMachines/n1",
                mapper.readTree("{}"))).isTrue();
        assertThat(AzureRightsizingService.isAksNode(
                "/subscriptions/s/resourceGroups/app/providers/Microsoft.Compute/virtualMachines/vm1",
                mapper.readTree("{\"aks-managed-poolName\":\"np1\"}"))).isTrue();
        assertThat(AzureRightsizingService.isAksNode(
                "/subscriptions/s/resourceGroups/app/providers/Microsoft.Compute/virtualMachines/vm1",
                mapper.readTree("{\"env\":\"prod\"}"))).isFalse();
    }

    private static AzureRightsizingRecommendation commitment(String target, double monthly) {
        AzureRightsizingRecommendation rec = new AzureRightsizingRecommendation();
        rec.setTargetSku(target);
        rec.setMonthlySavings(monthly);
        rec.setSolution(target.startsWith("Savings Plan") ? "Consider a savings plan for compute." : "Buy it.");
        return rec;
    }

    @Test
    void reservationsAndSavingsPlansAreAlternativesNotAdded() {
        List<AzureRightsizingRecommendation> commitments = new ArrayList<>(List.of(
                commitment("Reserved ×2 (3yr, Single)", 70.0),
                commitment("Reserved ×1 (3yr, Single)", 30.0),
                commitment("Savings Plan (3yr, Shared)", 60.0)));

        List<AzureRightsizingRecommendation> kept = AzureRightsizingService.keepOneCommitmentFamily(commitments);

        assertThat(kept).extracting(AzureRightsizingRecommendation::getTargetSku)
                .containsExactly("Reserved ×2 (3yr, Single)", "Reserved ×1 (3yr, Single)");
        assertThat(kept.get(0).getSolution()).contains("savings plan worth about $60.00/month");
    }

    @Test
    void aNonVmReservationLabelledSavingsPlanIsNotTreatedAsTheAlternative() {
        // A SQL reservation's SKU is not a VM size, so the parser labels it "Savings Plan".
        AzureRightsizingRecommendation sqlReservation = commitment("Savings Plan (3yr, Shared)", 90.0);
        sqlReservation.setSolution("Buy reserved capacity for SQL Database.");
        List<AzureRightsizingRecommendation> commitments = new ArrayList<>(List.of(
                commitment("Reserved ×1 (3yr, Single)", 30.0), sqlReservation));

        assertThat(AzureRightsizingService.keepOneCommitmentFamily(commitments)).hasSize(2);
    }

    @Test
    void aSingleCommitmentFamilyIsKeptWhole() {
        List<AzureRightsizingRecommendation> plansOnly = new ArrayList<>(List.of(
                commitment("Savings Plan (1yr, Shared)", 10.0)));
        assertThat(AzureRightsizingService.keepOneCommitmentFamily(plansOnly)).hasSize(1);
        assertThat(Optional.ofNullable(plansOnly.get(0).getSolution())).contains("Consider a savings plan for compute.");
    }
}
