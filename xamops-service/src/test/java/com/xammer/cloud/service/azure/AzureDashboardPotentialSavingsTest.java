package com.xammer.cloud.service.azure;

import com.xammer.cloud.dto.azure.AzureRightsizingRecommendation;
import com.xammer.cloud.dto.azure.AzureWasteItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Azure dashboard's Potential Savings follows the Azure FinOps rule: billable waste plus priced
 * rightsizing, a resource in both counted once at its waste figure. It used to be waste only.
 */
class AzureDashboardPotentialSavingsTest {

    private static AzureWasteItem waste(String name, double savings, boolean unknown) {
        AzureWasteItem w = new AzureWasteItem();
        w.setResourceName(name);
        w.setMonthlySavings(savings);
        w.setSavingsUnknown(unknown);
        return w;
    }

    private static AzureRightsizingRecommendation resize(String name, double savings, boolean unknown) {
        AzureRightsizingRecommendation r = new AzureRightsizingRecommendation();
        r.setResourceName(name);
        r.setMonthlySavings(savings);
        r.setSavingsUnknown(unknown);
        return r;
    }

    @Test
    void addsRightsizingToWaste() {
        assertThat(AzureDashboardService.potentialSavings(
                List.of(waste("plan-1", 80.0, false)),
                List.of(resize("vm-1", 20.0, false)))).isEqualTo(100.0);
    }

    @Test
    void aResourceInBothListsCountsOnceAtItsWasteFigure() {
        assertThat(AzureDashboardService.potentialSavings(
                List.of(waste("VM-Idle", 120.0, false)),
                List.of(resize("vm-idle", 40.0, false), resize("vm-2", 10.0, false)))).isEqualTo(130.0);
    }

    @Test
    void unpricedItemsAddNothing() {
        assertThat(AzureDashboardService.potentialSavings(
                List.of(waste("a", 50.0, true), waste("b", 5.0, false)),
                List.of(resize("c", 99.0, true)))).isEqualTo(5.0);
    }

    @Test
    void noRightsizingCachedMeansWasteOnly() {
        assertThat(AzureDashboardService.potentialSavings(List.of(waste("a", 7.5, false)), List.of())).isEqualTo(7.5);
    }
}
