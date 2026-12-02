package com.xammer.cloud.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.repository.CachedDataRepository;
import com.xammer.cloud.repository.CloudAccountRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.Address;
import software.amazon.awssdk.services.ec2.model.DescribeAddressesResponse;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.sts.model.StsException;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The waste scan runs on its own pool, a second request for the same account joins the scan
 * already running, every check runs to the end and the full result is saved, and a scan that
 * cannot reach the account keeps the previously saved results. The AWS clients are mocks;
 * detectors whose client is not stubbed fail fast, which the scan records as a failed check.
 */
class OptimizationServiceWasteScanTest {

    private static final String AWS_ID = "222222222222";
    private static final String EIP_ID = "eipalloc-1";

    private AwsClientProvider awsClientProvider;
    private RedisCacheService redisCache;
    private DashboardDataService dashboardDataService;
    private ThreadPoolTaskExecutor executor;
    private OptimizationService service;
    private CloudAccount account;
    private List<DashboardData.RegionStatus> regions;
    /** Holds blocked AWS calls until the test lets them go; always released in tearDown. */
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void setUp() {
        awsClientProvider = mock(AwsClientProvider.class);
        redisCache = mock(RedisCacheService.class);
        dashboardDataService = mock(DashboardDataService.class);

        // A real bounded pool with the production thread prefix, wide enough that blocked
        // checks never starve the scan's own bookkeeping in these tests.
        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(32);
        executor.setMaxPoolSize(32);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("waste-scan-");
        executor.initialize();

        service = new OptimizationService(mock(CloudAccountRepository.class), awsClientProvider,
                mock(PricingService.class), mock(CloudListService.class), redisCache,
                mock(CachedDataRepository.class), new ObjectMapper(), mock(SnapshotFreshnessService.class),
                executor, dashboardDataService);

        account = new CloudAccount();
        account.setId(1L);
        account.setAwsAccountId(AWS_ID);
        account.setProvider("AWS");
        DashboardData.RegionStatus region = new DashboardData.RegionStatus();
        region.setRegionId("us-east-1");
        regions = List.of(region);
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        executor.shutdown();
    }

    @Test
    void regionalChecksRunOnTheWasteScanPool() throws Exception {
        AtomicReference<String> workerThread = new AtomicReference<>();
        when(awsClientProvider.getEc2Client(eq(account), anyString())).thenAnswer(inv -> {
            workerThread.compareAndSet(null, Thread.currentThread().getName());
            return mock(Ec2Client.class);
        });

        service.getWastedResources(account, regions, true).get(30, TimeUnit.SECONDS);

        assertThat(workerThread.get())
                .startsWith("waste-scan-")
                .doesNotContain("ForkJoinPool");
    }

    @Test
    void secondScanForTheSameAccountJoinsTheFirst() throws Exception {
        CountDownLatch rdsCalled = new CountDownLatch(1);
        when(awsClientProvider.getRdsClient(eq(account), anyString())).thenAnswer(inv -> {
            rdsCalled.countDown();
            release.await(30, TimeUnit.SECONDS);
            return mock(RdsClient.class);
        });

        CompletableFuture<List<DashboardData.WastedResource>> first = service.getWastedResources(account, regions, true);
        assertThat(rdsCalled.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(service.wasteScanStatus(AWS_ID).running()).isTrue();
        CompletableFuture<List<DashboardData.WastedResource>> second = service.getWastedResources(account, regions, true);

        release.countDown();
        List<DashboardData.WastedResource> firstResult = first.get(30, TimeUnit.SECONDS);
        // Both callers receive the one scan's result.
        assertThat(second.get(30, TimeUnit.SECONDS)).isSameAs(firstResult);
        // Two RDS detectors, one region: two calls for one scan, four if the second request had
        // started its own.
        verify(awsClientProvider, times(2)).getRdsClient(eq(account), anyString());
        assertThat(service.wasteScanStatus(AWS_ID).running()).isFalse();

        // Once the scan has finished, the next request starts a fresh one.
        service.getWastedResources(account, regions, true).get(30, TimeUnit.SECONDS);
        verify(awsClientProvider, times(4)).getRdsClient(eq(account), anyString());
    }

    @Test
    void callerTakesWhatIsReadyAtItsLimitButTheScanFinishesAndSavesEverything() throws Exception {
        ReflectionTestUtils.setField(service, "wasteScanCallerWaitSeconds", 1L);
        Ec2Client ec2 = elasticIpClient();
        // EC2 answers after the caller has stopped waiting.
        when(awsClientProvider.getEc2Client(eq(account), anyString())).thenAnswer(inv -> {
            Thread.sleep(3000);
            return ec2;
        });

        long start = System.nanoTime();
        List<DashboardData.WastedResource> early = service.getWastedResources(account, regions, true)
                .get(20, TimeUnit.SECONDS);
        long tookMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(tookMillis).isLessThan(2500);
        assertThat(early).extracting(DashboardData.WastedResource::getResourceId).doesNotContain(EIP_ID);

        // Nothing is dropped: the scan carries on and saves the Elastic IP it found afterwards.
        awaitScanFinished();
        verify(dashboardDataService).saveWasteSnapshot(eq("waste-" + AWS_ID),
                argThat(saved -> saved.stream().anyMatch(r -> EIP_ID.equals(r.getResourceId()))));
        assertThat(service.wasteScanStatus(AWS_ID).lastOutcome())
                .isEqualTo(OptimizationService.WasteScanOutcome.INCOMPLETE);
    }

    @Test
    void unreachableAccountKeepsThePreviouslySavedResults() throws Exception {
        StsException tokenRejected = (StsException) StsException.builder()
                .message("The security token included in the request is invalid.")
                .statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder()
                        .errorCode("InvalidClientTokenId")
                        .errorMessage("The security token included in the request is invalid.")
                        .build())
                .build();
        when(awsClientProvider.getEc2Client(eq(account), anyString())).thenThrow(tokenRejected);

        service.getWastedResources(account, regions, true).get(30, TimeUnit.SECONDS);

        OptimizationService.WasteScanStatus status = service.wasteScanStatus(AWS_ID);
        assertThat(status.running()).isFalse();
        assertThat(status.lastOutcome()).isEqualTo(OptimizationService.WasteScanOutcome.FAILED);
        assertThat(status.lastMessage()).contains("Account unreachable").contains("InvalidClientTokenId");
        // A broken scan must not replace good data with an empty list.
        verify(dashboardDataService, never()).saveWasteSnapshot(anyString(), any());
        verify(redisCache, never()).put(eq("wastedResources-" + AWS_ID), any(), anyInt());
    }

    @Test
    void safetyLimitEndsAScanWhoseChecksHang() throws Exception {
        ReflectionTestUtils.setField(service, "wasteScanMaxSeconds", 2L);
        Ec2Client ec2 = elasticIpClient();
        when(awsClientProvider.getEc2Client(eq(account), anyString())).thenReturn(ec2);
        // The RDS checks hang for the whole test, like an AWS call that never answers.
        when(awsClientProvider.getRdsClient(eq(account), anyString())).thenAnswer(inv -> {
            release.await(60, TimeUnit.SECONDS);
            return mock(RdsClient.class);
        });

        long start = System.nanoTime();
        List<DashboardData.WastedResource> result = service.getWastedResources(account, regions, true)
                .get(20, TimeUnit.SECONDS);
        long tookMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(tookMillis).isLessThan(10_000);
        assertThat(result).extracting(DashboardData.WastedResource::getResourceId).contains(EIP_ID);
        assertThat(service.wasteScanStatus(AWS_ID).running()).isFalse();
        assertThat(service.wasteScanStatus(AWS_ID).lastOutcome())
                .isEqualTo(OptimizationService.WasteScanOutcome.INCOMPLETE);
        verify(dashboardDataService).saveWasteSnapshot(eq("waste-" + AWS_ID),
                argThat(saved -> saved.stream().anyMatch(r -> EIP_ID.equals(r.getResourceId()))));
    }

    /** An EC2 client with one unassociated Elastic IP, which the Elastic IP detector reports. */
    private static Ec2Client elasticIpClient() {
        Ec2Client ec2 = mock(Ec2Client.class);
        when(ec2.describeAddresses()).thenReturn(DescribeAddressesResponse.builder()
                .addresses(Address.builder().allocationId(EIP_ID).publicIp("203.0.113.10").build())
                .build());
        return ec2;
    }

    private void awaitScanFinished() throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (service.wasteScanStatus(AWS_ID).running()) {
            if (System.nanoTime() > until) {
                throw new AssertionError("The waste scan did not finish");
            }
            Thread.sleep(50);
        }
    }
}
