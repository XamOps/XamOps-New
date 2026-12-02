package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.Ec2RightsizingRealized;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.repository.Ec2RightsizingRealizedRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceState;
import software.amazon.awssdk.services.ec2.model.InstanceStateName;
import software.amazon.awssdk.services.ec2.model.Reservation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class Ec2RightsizingRealizationServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-12T08:30:00Z");

    private AwsClientProvider awsClientProvider;
    private Ec2RightsizingRealizedRepository repository;
    private Ec2Client ec2;
    private Ec2RightsizingRealizationService service;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        awsClientProvider = mock(AwsClientProvider.class);
        repository = mock(Ec2RightsizingRealizedRepository.class);
        ec2 = mock(Ec2Client.class);
        account = new CloudAccount();
        account.setId(7L);
        account.setAwsAccountId("600134457560");
        when(awsClientProvider.getEc2Client(any(), anyString())).thenReturn(ec2);
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service = new Ec2RightsizingRealizationService(awsClientProvider, repository,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static DashboardData.OptimizationRecommendation rec(String id, String from, String to,
                                                                double current, double recommended) {
        DashboardData.OptimizationRecommendation r = new DashboardData.OptimizationRecommendation(
                "EC2", id, from, to, current - recommended, "CPUOverprovisioned", current, recommended);
        r.setRegion("ap-south-1");
        r.setInstanceName("matters-assist-x86");
        return r;
    }

    private void liveInstance(String id, String type, InstanceStateName state) {
        Instance instance = Instance.builder().instanceId(id).instanceType(type)
                .state(InstanceState.builder().name(state).build()).build();
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenReturn(DescribeInstancesResponse.builder()
                .reservations(Reservation.builder().instances(instance).build()).build());
    }

    @Test
    void recordsWhenTheRecommendationDisappearsAndTheInstanceRunsExactlyTheRecommendedType() {
        liveInstance("i-02b5d70927a0a3b36", "r6i.large", InstanceStateName.RUNNING);

        List<Ec2RightsizingRealized> written = service.recordRealized(account,
                List.of(rec("i-02b5d70927a0a3b36", "t3.xlarge", "r6i.large", 130.82, 94.90)), List.of());

        assertThat(written).hasSize(1);
        ArgumentCaptor<Ec2RightsizingRealized> saved = ArgumentCaptor.forClass(Ec2RightsizingRealized.class);
        verify(repository).save(saved.capture());
        Ec2RightsizingRealized row = saved.getValue();
        assertThat(row.getCloudAccountId()).isEqualTo(7L);
        assertThat(row.getInstanceId()).isEqualTo("i-02b5d70927a0a3b36");
        assertThat(row.getInstanceName()).isEqualTo("matters-assist-x86");
        assertThat(row.getRegion()).isEqualTo("ap-south-1");
        assertThat(row.getOldType()).isEqualTo("t3.xlarge");
        assertThat(row.getNewType()).isEqualTo("r6i.large");
        assertThat(row.getOldMonthlyCost()).isEqualTo(130.82);
        assertThat(row.getNewMonthlyCost()).isEqualTo(94.90);
        assertThat(row.getMonthlySavings()).isCloseTo(35.92, org.assertj.core.data.Offset.offset(0.001));
        assertThat(row.getDetectedAt()).isEqualTo(NOW);
    }

    @Test
    void sameFamilyButDifferentSizeIsNotRecorded() {
        liveInstance("i-1", "r6i.xlarge", InstanceStateName.RUNNING);

        assertThat(service.recordRealized(account,
                List.of(rec("i-1", "t3.xlarge", "r6i.large", 130.82, 94.90)), List.of())).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void unchangedInstanceIsNotRecordedEvenThoughTheRecommendationDisappeared() {
        liveInstance("i-1", "t3.xlarge", InstanceStateName.RUNNING);

        assertThat(service.recordRealized(account,
                List.of(rec("i-1", "t3.xlarge", "r6i.large", 130.82, 94.90)), List.of())).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void terminatedInstanceIsNotRecorded() {
        liveInstance("i-1", "r6i.large", InstanceStateName.TERMINATED);

        assertThat(service.recordRealized(account,
                List.of(rec("i-1", "t3.xlarge", "r6i.large", 130.82, 94.90)), List.of())).isEmpty();
    }

    @Test
    void instanceThatNoLongerExistsIsNotRecorded() {
        when(ec2.describeInstances(any(DescribeInstancesRequest.class)))
                .thenReturn(DescribeInstancesResponse.builder().build());

        assertThat(service.recordRealized(account,
                List.of(rec("i-1", "t3.xlarge", "r6i.large", 130.82, 94.90)), List.of())).isEmpty();
    }

    @Test
    void recommendationStillListedIsNotChecked() {
        DashboardData.OptimizationRecommendation r = rec("i-1", "t3.xlarge", "r6i.large", 130.82, 94.90);

        assertThat(service.recordRealized(account, List.of(r), List.of(r))).isEmpty();
        verify(ec2, never()).describeInstances(any(DescribeInstancesRequest.class));
    }

    @Test
    void alreadyRecordedChangeIsNotCountedTwice() {
        when(repository.existsByCloudAccountIdAndInstanceIdAndOldTypeAndNewType(
                eq(7L), eq("i-1"), eq("t3.xlarge"), eq("r6i.large"))).thenReturn(true);

        assertThat(service.recordRealized(account,
                List.of(rec("i-1", "t3.xlarge", "r6i.large", 130.82, 94.90)), List.of())).isEmpty();
        verify(ec2, never()).describeInstances(any(DescribeInstancesRequest.class));
    }

    @Test
    void awsFailureRecordsNothingAndDoesNotThrow() {
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenThrow(new RuntimeException("throttled"));

        assertThat(service.recordRealized(account,
                List.of(rec("i-1", "t3.xlarge", "r6i.large", 130.82, 94.90)), List.of())).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void nonEc2RecommendationsAreIgnored() {
        DashboardData.OptimizationRecommendation ebs = new DashboardData.OptimizationRecommendation(
                "EBS", "vol-1", "gp2", "gp3", 5.0, "", 20.0, 15.0);
        ebs.setRegion("ap-south-1");

        assertThat(service.recordRealized(account, List.of(ebs), List.of())).isEmpty();
        verify(ec2, never()).describeInstances(any(DescribeInstancesRequest.class));
    }

    @Test
    void currentMonthReadsOnlyThisUtcMonthAndTotalsIt() {
        Ec2RightsizingRealized a = row("i-1", 35.92);
        Ec2RightsizingRealized b = row("i-2", 11.83);
        when(repository.findByCloudAccountIdAndDetectedAtGreaterThanEqualAndDetectedAtLessThanOrderByDetectedAtDesc(
                eq(7L), eq(Instant.parse("2026-06-01T00:00:00Z")), eq(Instant.parse("2026-07-01T00:00:00Z"))))
                .thenReturn(List.of(a, b));

        Ec2RightsizingRealizationService.MonthlyRealized month = service.getCurrentMonth(account);

        assertThat(month.month()).isEqualTo("2026-06");
        assertThat(month.totalMonthlySavings()).isEqualTo(47.75);
        assertThat(month.items()).extracting(Ec2RightsizingRealizationService.Item::instanceId)
                .containsExactly("i-1", "i-2");
        assertThat(month.items().get(0).detectedAt()).isEqualTo(NOW.toString());
    }

    @Test
    void newMonthStartsAtZero() {
        when(repository.findByCloudAccountIdAndDetectedAtGreaterThanEqualAndDetectedAtLessThanOrderByDetectedAtDesc(
                anyLong(), any(), any())).thenReturn(List.of());

        Ec2RightsizingRealizationService.MonthlyRealized month = new Ec2RightsizingRealizationService(
                awsClientProvider, repository, Clock.fixed(Instant.parse("2026-07-01T00:00:00Z"), ZoneOffset.UTC))
                .getCurrentMonth(account);

        assertThat(month.month()).isEqualTo("2026-07");
        assertThat(month.totalMonthlySavings()).isZero();
        assertThat(month.items()).isEmpty();
    }

    private static Ec2RightsizingRealized row(String id, double savings) {
        Ec2RightsizingRealized r = new Ec2RightsizingRealized();
        r.setInstanceId(id);
        r.setRegion("ap-south-1");
        r.setOldType("t3.xlarge");
        r.setNewType("r6i.large");
        r.setOldMonthlyCost(100.0);
        r.setNewMonthlyCost(100.0 - savings);
        r.setMonthlySavings(savings);
        r.setDetectedAt(NOW);
        return r;
    }
}
