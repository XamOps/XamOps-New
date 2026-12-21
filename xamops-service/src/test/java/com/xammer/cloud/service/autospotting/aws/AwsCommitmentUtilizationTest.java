package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.AwsClientProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.costexplorer.model.DataUnavailableException;
import software.amazon.awssdk.services.costexplorer.model.GetReservationUtilizationRequest;
import software.amazon.awssdk.services.costexplorer.model.GetReservationUtilizationResponse;
import software.amazon.awssdk.services.costexplorer.model.GetSavingsPlansUtilizationRequest;
import software.amazon.awssdk.services.costexplorer.model.GetSavingsPlansUtilizationResponse;
import software.amazon.awssdk.services.costexplorer.model.ReservationAggregates;
import software.amazon.awssdk.services.costexplorer.model.SavingsPlansUtilization;
import software.amazon.awssdk.services.costexplorer.model.SavingsPlansUtilizationAggregates;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AC-ELG-04: the commitment utilization read behind the COMMITMENT_UTILIZATION warning. An account with no
 * commitments passes, the lowest of RI and Savings Plans utilization wins, a result is cached for 24 hours and then
 * read again, and a failed read is never cached. Cost Explorer is mocked: no AWS call.
 */
class AwsCommitmentUtilizationTest {

    private final CostExplorerClient ce = mock(CostExplorerClient.class);
    private final AtomicLong nanos = new AtomicLong();
    private final CloudAccount account = FakeAws.account();
    private AwsCommitmentUtilization utilization;

    @BeforeEach
    void setUp() {
        AwsClientProvider clients = mock(AwsClientProvider.class);
        when(clients.getCostExplorerClient(any())).thenReturn(ce);
        utilization = new AwsCommitmentUtilization(clients, 80.0,
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC), nanos::get);
    }

    private void reservations(String purchasedHours, String percent) {
        when(ce.getReservationUtilization(any(GetReservationUtilizationRequest.class))).thenReturn(
                GetReservationUtilizationResponse.builder().total(ReservationAggregates.builder()
                        .purchasedHours(purchasedHours).utilizationPercentage(percent).build()).build());
    }

    private void savingsPlans(String commitment, String percent) {
        when(ce.getSavingsPlansUtilization(any(GetSavingsPlansUtilizationRequest.class))).thenReturn(
                GetSavingsPlansUtilizationResponse.builder().total(SavingsPlansUtilizationAggregates.builder()
                        .utilization(SavingsPlansUtilization.builder().totalCommitment(commitment)
                                .utilizationPercentage(percent).build()).build()).build());
    }

    private void noData() {
        when(ce.getReservationUtilization(any(GetReservationUtilizationRequest.class)))
                .thenThrow(DataUnavailableException.builder().message("none").build());
        when(ce.getSavingsPlansUtilization(any(GetSavingsPlansUtilizationRequest.class)))
                .thenThrow(DataUnavailableException.builder().message("none").build());
    }

    @Test
    void anAccountWithNoCommitmentsPasses() {
        noData();
        assertThat(utilization.utilization(account)).isEmpty();
    }

    @Test
    void zeroPurchasedHoursAndZeroCommitmentCountAsNoCommitments() {
        reservations("0", "0");
        savingsPlans("0.0", "0");
        assertThat(utilization.utilization(account)).isEmpty();
    }

    @Test
    void theLowestOfReservationAndSavingsPlansUtilizationIsReturned() {
        reservations("720", "91.5");
        savingsPlans("40.0", "62.25");
        assertThat(utilization.utilization(account)).contains(62.25);
    }

    @Test
    void oneKindOfCommitmentAloneIsReturned() {
        reservations("720", "55.0");
        when(ce.getSavingsPlansUtilization(any(GetSavingsPlansUtilizationRequest.class)))
                .thenThrow(DataUnavailableException.builder().message("none").build());
        assertThat(utilization.utilization(account)).contains(55.0);
    }

    @Test
    void aResultIsCachedForTwentyFourHoursAndThenReadAgain() {
        reservations("720", "70.0");
        savingsPlans("0", "0");
        assertThat(utilization.utilization(account)).contains(70.0);
        assertThat(utilization.utilization(account)).contains(70.0);
        verify(ce, times(1)).getReservationUtilization(any(GetReservationUtilizationRequest.class));

        nanos.addAndGet(AwsCommitmentUtilization.TTL.toNanos() - 1);
        utilization.utilization(account);
        verify(ce, times(1)).getReservationUtilization(any(GetReservationUtilizationRequest.class));

        nanos.addAndGet(2);
        reservations("720", "90.0");
        assertThat(utilization.utilization(account)).as("older than 24 h refreshes").contains(90.0);
        verify(ce, times(2)).getReservationUtilization(any(GetReservationUtilizationRequest.class));
    }

    @Test
    void anAccountWithNoCommitmentsIsCachedToo() {
        noData();
        utilization.utilization(account);
        utilization.utilization(account);
        verify(ce, times(1)).getReservationUtilization(any(GetReservationUtilizationRequest.class));
    }

    @Test
    void aFailedReadIsAnAwsReadExceptionAndIsNotCached() {
        when(ce.getReservationUtilization(any(GetReservationUtilizationRequest.class)))
                .thenThrow(AwsServiceException.builder().statusCode(500).message("boom").build());
        assertThatThrownBy(() -> utilization.utilization(account)).isInstanceOf(AwsReadException.class);
        reservations("720", "88.0");
        savingsPlans("0", "0");
        assertThat(utilization.utilization(account)).as("the next call reads again").contains(88.0);
    }

    @Test
    void theThresholdIsTheConfiguredPercent() {
        assertThat(utilization.thresholdPercent()).isEqualTo(80.0);
    }
}
