package com.xammer.cloud.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.ResourceDto;
import com.xammer.cloud.dto.XamOpsRightsizingRecommendation;
import com.xammer.cloud.repository.CachedDataRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypeOfferingsRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypeOfferingsResponse;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypesResponse;
import software.amazon.awssdk.services.ec2.model.InstanceTypeInfo;
import software.amazon.awssdk.services.ec2.model.InstanceTypeOffering;
import software.amazon.awssdk.services.ec2.model.MemoryInfo;
import software.amazon.awssdk.services.ec2.model.VCpuInfo;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The XamOps sizing matrix chooses a target from peak CPU alone. These cases pin the checks
 * that now stand between that choice and a recommendation: memory, the burstable credit
 * baseline, and whether the target is actually cheaper.
 */
class XamOpsRightsizingSafetyTest {

    private static final String ACCOUNT_ID = "123456789012";
    private static final String REGION = "us-east-1";

    /** vCPUs and MiB, as EC2's DescribeInstanceTypes reports them. */
    private static final Map<String, int[]> SPECS = Map.of(
            "r5.xlarge", new int[]{4, 32768},
            "m5.xlarge", new int[]{4, 16384},
            "m5a.xlarge", new int[]{4, 16384},
            "c5.large", new int[]{2, 4096},
            "m5.large", new int[]{2, 8192},
            "m5a.large", new int[]{2, 8192},
            "t3.2xlarge", new int[]{8, 32768},
            "t3.medium", new int[]{2, 4096},
            "t3a.medium", new int[]{2, 4096});

    /** Monthly on-demand prices. c5.large -> m5.large and m5a.large cost more. */
    private static final Map<String, Double> PRICES = Map.of(
            "r5.xlarge", 183.96, "m5.xlarge", 140.16, "m5a.xlarge", 125.56,
            "c5.large", 62.05, "m5.large", 70.08, "m5a.large", 62.78,
            "t3.2xlarge", 242.94, "t3.medium", 30.37, "t3a.medium", 27.45);

    private CloudListService cloudListService;
    private MetricsService metricsService;
    private PricingService pricingService;
    private XamOpsRightsizingService service;
    private final CloudAccount account = new CloudAccount();

    @BeforeEach
    void setUp() {
        cloudListService = mock(CloudListService.class);
        metricsService = mock(MetricsService.class);
        pricingService = mock(PricingService.class);
        RedisCacheService redis = mock(RedisCacheService.class);
        AwsClientProvider clients = mock(AwsClientProvider.class);
        CachedDataRepository repository = mock(CachedDataRepository.class);
        when(repository.findById(anyString())).thenReturn(Optional.empty());

        Ec2Client ec2 = mock(Ec2Client.class);
        when(clients.getEc2Client(any(), anyString())).thenReturn(ec2);
        when(ec2.describeInstanceTypeOfferings(any(DescribeInstanceTypeOfferingsRequest.class)))
                .thenReturn(DescribeInstanceTypeOfferingsResponse.builder()
                        .instanceTypeOfferings(SPECS.keySet().stream()
                                .map(t -> InstanceTypeOffering.builder().instanceType(t).build())
                                .toList())
                        .build());
        when(ec2.describeInstanceTypes(ArgumentMatchers.<Consumer<DescribeInstanceTypesRequest.Builder>>any()))
                .thenAnswer(inv -> {
                    Consumer<DescribeInstanceTypesRequest.Builder> consumer = inv.getArgument(0);
                    DescribeInstanceTypesRequest.Builder builder = DescribeInstanceTypesRequest.builder();
                    consumer.accept(builder);
                    String type = builder.build().instanceTypesAsStrings().get(0);
                    int[] spec = SPECS.get(type);
                    return DescribeInstanceTypesResponse.builder()
                            .instanceTypes(InstanceTypeInfo.builder()
                                    .instanceType(type)
                                    .vCpuInfo(VCpuInfo.builder().defaultVCpus(spec[0]).build())
                                    .memoryInfo(MemoryInfo.builder().sizeInMiB((long) spec[1]).build())
                                    .build())
                            .build();
                });

        when(pricingService.getEc2InstanceMonthlyPrice(anyString(), eq(REGION), any()))
                .thenAnswer(inv -> PRICES.getOrDefault(inv.getArgument(0), PricingService.PRICE_UNAVAILABLE));
        when(cloudListService.getAccount(ACCOUNT_ID)).thenReturn(account);

        service = new XamOpsRightsizingService(cloudListService, metricsService, redis, clients, repository,
                new ObjectMapper(), mock(SnapshotFreshnessService.class), pricingService);
    }

    private void instance(String type, String platform, double peakCpu, Double avgCpu, Double peakMemory) {
        Map<String, String> details = new HashMap<>();
        details.put("Type", type);
        if (platform != null) {
            details.put("Platform", platform);
        }
        ResourceDto dto = new ResourceDto("i-1", "web-1", "EC2 Instance", REGION, "running", null, details);
        when(cloudListService.getAllResources(account, false))
                .thenReturn(CompletableFuture.completedFuture(List.of(dto)));
        when(metricsService.getMaxCpuUtilizationSample(ACCOUNT_ID, "i-1", REGION, 14))
                .thenReturn(Optional.of(new MetricsService.CpuUtilizationSample(peakCpu, 14, 14, avgCpu)));
        when(metricsService.getPeakMemoryUsedPercent(eq(ACCOUNT_ID), eq("i-1"), eq(REGION), anyInt(), anyLong(),
                anyInt())).thenReturn(Optional.ofNullable(peakMemory));
    }

    @Test
    void memoryCutWithoutMemoryMetricsIsShownButNotCounted() {
        // r5.xlarge (32 GiB) at 5% CPU: the matrix proposes m5.xlarge / m5a.xlarge (16 GiB).
        instance("r5.xlarge", "Linux/UNIX", 5.0, 3.0, null);

        List<XamOpsRightsizingRecommendation> recs = service.getLiveRecommendations(ACCOUNT_ID, true);

        assertThat(recs).hasSize(1);
        XamOpsRightsizingRecommendation rec = recs.get(0);
        assertThat(rec.isSavingsUnknown()).isTrue();
        assertThat(rec.getEstimatedMonthlySavings()).isZero();
        assertThat(rec.isIntelApplicable()).isFalse();
        assertThat(rec.isAmdApplicable()).isFalse();
        assertThat(rec.getIntelBlockedReason()).contains("32 GiB to 16 GiB").contains("CloudWatch agent");
    }

    @Test
    void memoryCutThatFitsTheMeasuredPeakIsCounted() {
        // Peak 30% of 32 GiB is about 60% of 16 GiB, under the 80% ceiling.
        instance("r5.xlarge", "Linux/UNIX", 5.0, 3.0, 30.0);

        XamOpsRightsizingRecommendation rec = service.getLiveRecommendations(ACCOUNT_ID, true).get(0);

        assertThat(rec.isSavingsUnknown()).isFalse();
        assertThat(rec.getEstimatedMonthlySavings()).isEqualTo(Math.round((183.96 - 125.56) * 100.0) / 100.0);
        assertThat(rec.isIntelApplicable()).isTrue();
        assertThat(rec.isAmdApplicable()).isTrue();
        // Measured peak scaled to the target, not the sheet's static band.
        assertThat(rec.getProjectedMaxUtil()).isEqualTo("~5%");
    }

    @Test
    void memoryCutAboveTheMeasuredPeakIsDropped() {
        // Peak 50% of 32 GiB would fill 100% of 16 GiB.
        instance("r5.xlarge", "Linux/UNIX", 5.0, 3.0, 50.0);

        assertThat(service.getLiveRecommendations(ACCOUNT_ID, true)).isEmpty();
    }

    @Test
    void targetsThatCostMoreAreDropped() {
        // c5.large at 5%: the matrix proposes m5.large and m5a.large, both dearer than c5.large.
        instance("c5.large", "Linux/UNIX", 5.0, 3.0, null);

        assertThat(service.getLiveRecommendations(ACCOUNT_ID, true)).isEmpty();
    }

    @Test
    void burstableTargetAboveItsCreditBaselineIsDropped() {
        // t3.2xlarge (8 vCPU) at 7% average: on t3.medium (2 vCPU) that is 28%, above its 20% baseline.
        instance("t3.2xlarge", "Linux/UNIX", 8.0, 7.0, 10.0);

        assertThat(service.getLiveRecommendations(ACCOUNT_ID, true)).isEmpty();
    }

    @Test
    void pricesTheInstanceForItsOwnOperatingSystem() {
        instance("r5.xlarge", "Windows", 5.0, 3.0, 30.0);

        service.getLiveRecommendations(ACCOUNT_ID, true);

        verify(pricingService).getEc2InstanceMonthlyPrice("r5.xlarge", REGION, "Windows");
        verify(pricingService).getEc2InstanceMonthlyPrice("m5a.xlarge", REGION, "Windows");
    }
}
