package com.xammer.cloud.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CachedData;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.RiSpCoverageResponse;
import com.xammer.cloud.repository.AsgSpotConfigRepository;
import com.xammer.cloud.repository.AutoSpottingSettingsRepository;
import com.xammer.cloud.repository.CachedDataRepository;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.DailySpotSavingsRepository;
import com.xammer.cloud.repository.SpotOptimizationEventRepository;
import com.xammer.cloud.service.autospotting.AutoSpottingFeatureFlags;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.costexplorer.model.CoverageHours;
import software.amazon.awssdk.services.costexplorer.model.DataUnavailableException;
import software.amazon.awssdk.services.costexplorer.model.GetReservationCoverageRequest;
import software.amazon.awssdk.services.costexplorer.model.GetReservationCoverageResponse;
import software.amazon.awssdk.services.costexplorer.model.GetReservationUtilizationRequest;
import software.amazon.awssdk.services.costexplorer.model.GetReservationUtilizationResponse;
import software.amazon.awssdk.services.costexplorer.model.GetSavingsPlansUtilizationRequest;
import software.amazon.awssdk.services.costexplorer.model.ReservationAggregates;
import software.amazon.awssdk.services.costexplorer.model.Coverage;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Commitments: an account with no RIs and no Savings Plans says so (no 0% coverage next to "100% unused RIs"), a Cost
 * Explorer failure is "unknown" and never 0, and a stored snapshot older than 24 hours is read again.
 */
class AutoSpottingServiceRiSpCoverageTest {
    private static final String AWS_ID = "012345678901";
    private final ObjectMapper mapper = new ObjectMapper();
    private final AwsClientProvider clients = mock(AwsClientProvider.class);
    private final RedisCacheService redis = mock(RedisCacheService.class);
    private final CachedDataRepository cached = mock(CachedDataRepository.class);
    private final CostExplorerClient ce = mock(CostExplorerClient.class);
    private AutoSpottingService service;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        when(clients.getCostExplorerClient(any())).thenReturn(ce);
        service = new AutoSpottingService(clients, mock(CloudAccountRepository.class), mock(SpotPricingService.class),
                mock(SpotOptimizationEventRepository.class), mock(DailySpotSavingsRepository.class),
                mock(AutoSpottingSettingsRepository.class), mock(AsgSpotConfigRepository.class), redis, cached, mapper,
                new AutoSpottingFeatureFlags(false, false, false, false));
        account = new CloudAccount();
        account.setId(7L);
        account.setProvider("AWS");
        account.setAwsAccountId(AWS_ID);
        when(redis.get(any(String.class), eq(RiSpCoverageResponse.class))).thenReturn(Optional.empty());
    }

    private void noCommitments() {
        when(ce.getReservationUtilization(any(GetReservationUtilizationRequest.class)))
                .thenThrow(DataUnavailableException.builder().message("no data").build());
        when(ce.getSavingsPlansUtilization(any(GetSavingsPlansUtilizationRequest.class)))
                .thenThrow(DataUnavailableException.builder().message("no data").build());
    }

    @Test
    void anAccountWithNoRisAndNoSavingsPlansHasNoCommitmentsAndNoCoverageNumber() {
        noCommitments();
        RiSpCoverageResponse r = service.getRiSpCoverage(account, true);
        assertThat(r.getHasCommitments()).isFalse();
        assertThat(r.getHasRi()).isFalse();
        assertThat(r.getHasSp()).isFalse();
        assertThat(r.getTotalRiUtilizationPercent()).isNull();
        assertThat(r.getTotalSpUtilizationPercent()).isNull();
        assertThat(r.getCoverageError()).isNull();
    }

    @Test
    void aCostExplorerErrorIsUnknownWithAReasonNeverZero() {
        when(ce.getReservationUtilization(any(GetReservationUtilizationRequest.class)))
                .thenThrow(AwsServiceException.builder().message("AccessDenied secret").build());
        when(ce.getSavingsPlansUtilization(any(GetSavingsPlansUtilizationRequest.class)))
                .thenThrow(AwsServiceException.builder().message("AccessDenied secret").build());
        RiSpCoverageResponse r = service.getRiSpCoverage(account, true);
        assertThat(r.getHasCommitments()).isNull();
        assertThat(r.getTotalRiUtilizationPercent()).isNull();
        assertThat(r.getTotalSpUtilizationPercent()).isNull();
        assertThat(r.getCoverageError()).isNotBlank().doesNotContain("secret");
        verify(redis, never()).put(any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void reservedInstancesGiveTheirCoverage() {
        when(ce.getReservationUtilization(any(GetReservationUtilizationRequest.class))).thenReturn(
                GetReservationUtilizationResponse.builder().total(ReservationAggregates.builder()
                        .purchasedHours("720").utilizationPercentage("80").build()).build());
        when(ce.getSavingsPlansUtilization(any(GetSavingsPlansUtilizationRequest.class)))
                .thenThrow(DataUnavailableException.builder().message("no data").build());
        when(ce.getReservationCoverage(any(GetReservationCoverageRequest.class))).thenReturn(
                GetReservationCoverageResponse.builder().total(Coverage.builder().coverageHours(
                        CoverageHours.builder().coverageHoursPercentage("42.5").build()).build()).build());
        RiSpCoverageResponse r = service.getRiSpCoverage(account, true);
        assertThat(r.getHasCommitments()).isTrue();
        assertThat(r.getHasRi()).isTrue();
        assertThat(r.getHasSp()).isFalse();
        assertThat(r.getTotalRiUtilizationPercent()).isEqualTo(42.5);
        assertThat(r.getRiUtilizationPercent()).isEqualTo(80.0);
        assertThat(r.getSpUtilizationPercent()).isNull();
        assertThat(r.getTotalSpUtilizationPercent()).isNull();
    }

    @Test
    void aStoredSnapshotOlderThanADayIsReadAgain() throws Exception {
        RiSpCoverageResponse old = new RiSpCoverageResponse();
        old.setHasCommitments(Boolean.TRUE);
        old.setCollectedAt(Instant.now().minusSeconds(3 * 24 * 3600).toString());
        CachedData snapshot = new CachedData();
        snapshot.setJsonData(mapper.writeValueAsString(old));
        when(cached.findById("AUTOSPOTTING_RISP::" + AWS_ID)).thenReturn(Optional.of(snapshot));
        noCommitments();
        RiSpCoverageResponse r = service.getRiSpCoverage(account, false);
        assertThat(r.getHasCommitments()).isFalse(); // the fresh read, not the 3-day-old snapshot
    }

    @Test
    void aFreshSnapshotIsServed() throws Exception {
        RiSpCoverageResponse fresh = new RiSpCoverageResponse();
        fresh.setHasCommitments(Boolean.FALSE);
        fresh.setCollectedAt(Instant.now().minusSeconds(3600).toString());
        CachedData snapshot = new CachedData();
        snapshot.setJsonData(mapper.writeValueAsString(fresh));
        when(cached.findById("AUTOSPOTTING_RISP::" + AWS_ID)).thenReturn(Optional.of(snapshot));
        assertThat(service.getRiSpCoverage(account, false).getHasCommitments()).isFalse();
        verify(clients, never()).getCostExplorerClient(any());
    }
}
