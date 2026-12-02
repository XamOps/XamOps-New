package com.xammer.cloud.service.azure;

import com.xammer.cloud.dto.azure.AzureReservationData;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A principal missing both read roles gets one short sentence and each role once. Each denied
 * check used to append the same long paragraph, so the page printed the instructions twice.
 */
class AzureReservationPermissionMessageTest {

    private static AzureArmClient.AzureArmException denied() {
        return new AzureArmClient.AzureArmException(
                "Azure denied access (HTTP 403). Check the service principal's role assignments. URL: x");
    }

    @Test
    void bothDenialsGiveOneSentenceAndBothRoles() {
        AzureReservationData data = new AzureReservationData();
        AzureReservationService.reportInventoryFailure(data, "reservations",
                AzureReservationService.RESERVATIONS_READER, denied());
        AzureReservationService.reportInventoryFailure(data, "savings plans",
                AzureReservationService.SAVINGS_PLAN_READER, denied());

        assertThat(data.getInventoryMissingRoles()).containsExactly("Reservations Reader", "Savings plan Reader");
        assertThat(data.getInventoryUnavailableReason())
                .isEqualTo("XamOps does not yet have permission to read reservations and savings plans for this Azure tenant.");
    }

    @Test
    void oneDenialNamesOnlyThatList() {
        AzureReservationData data = new AzureReservationData();
        AzureReservationService.reportInventoryFailure(data, "savings plans",
                AzureReservationService.SAVINGS_PLAN_READER, denied());

        assertThat(data.getInventoryMissingRoles()).containsExactly("Savings plan Reader");
        assertThat(data.getInventoryUnavailableReason()).contains("savings plans").doesNotContain("reservations and");
    }

    @Test
    void otherErrorsAreShortAndNotRoles() {
        AzureReservationData data = new AzureReservationData();
        AzureReservationService.reportInventoryFailure(data, "reservations",
                AzureReservationService.RESERVATIONS_READER,
                new AzureArmClient.AzureArmException("Azure returned HTTP 500 for https://management.azure.com/..."));

        assertThat(data.getInventoryMissingRoles()).isEmpty();
        assertThat(data.getInventoryUnavailableReason()).isEqualTo("Azure returned an error for reservations.");
    }
}
