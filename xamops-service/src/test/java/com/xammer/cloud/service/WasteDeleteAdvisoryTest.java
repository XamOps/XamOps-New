package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.cloudwatchlogs.model.DeleteLogGroupRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A finding whose fix is a configuration change (retention, tiering, downsizing) must not be
 * acted on by deleting the resource, even though Delete is keyed on the resource type alone.
 */
class WasteDeleteAdvisoryTest {

    private static final String ACCOUNT = "111122223333";
    private final AwsClientProvider aws = mock(AwsClientProvider.class);
    private final DashboardDataService dashboard = mock(DashboardDataService.class);
    private final CloudWatchLogsClient logs = mock(CloudWatchLogsClient.class);
    private WasteDeleteService service;

    @BeforeEach
    void setUp() {
        CloudAccount account = new CloudAccount();
        account.setId(5L);
        account.setAccessType("read-write");
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        when(accounts.findByAwsAccountId(ACCOUNT)).thenReturn(List.of(account));
        when(aws.getCloudWatchLogsClient(any(), anyString())).thenReturn(logs);
        service = new WasteDeleteService(aws, accounts, dashboard, mock(SpotGroupRepository.class),
                mock(AutoSpottingAuditWriter.class), mock(PlatformTransactionManager.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "deleteEnabled", true);
    }

    @Test
    void deleteIsOffByDefaultAndMakesNoAwsCall() {
        WasteDeleteService off = new WasteDeleteService(aws, mock(CloudAccountRepository.class), dashboard,
                mock(SpotGroupRepository.class), mock(AutoSpottingAuditWriter.class),
                mock(PlatformTransactionManager.class));

        assertThatThrownBy(() -> off.deleteResource(ACCOUNT, "eni-1", "ENI", "us-east-1", false, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("recommendations only");
        verifyNoInteractions(aws);
        verifyNoInteractions(dashboard);
    }

    @Test
    void advisoryFindingIsRefusedBeforeAnyAwsCall() {
        when(dashboard.getWasteSnapshot("waste-" + ACCOUNT)).thenReturn(List.of(
                DashboardData.WastedResource.withUnknownSavings("/app/api", "/app/api", "CloudWatch Log Group",
                        "us-east-1", "No retention policy").advisory()));

        assertThatThrownBy(() -> service.deleteResource(ACCOUNT, "/app/api", "CloudWatch Log Group", "us-east-1",
                false, null)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("recommendation only");
        verifyNoInteractions(aws);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"EC2 Instance", "RDS Instance", "EKS Cluster",
            "S3 Bucket", "DynamoDB Table", "ECR Repository", "ElastiCache Cluster", "EBS Volume", "Snapshot",
            "DB Snapshot"})
    void recommendationOnlyTypesAreRefusedEvenWithoutASavedFinding(String type) {
        assertThatThrownBy(() -> service.deleteResource(ACCOUNT, "res-1", type, "us-east-1", false, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("recommendation only");
        verifyNoInteractions(aws);
    }

    @Test
    void flaggedAutoScalingGroupIsRefused() {
        when(dashboard.getWasteSnapshot("waste-" + ACCOUNT)).thenReturn(List.of(
                DashboardData.WastedResource.withNoCostImpact("web", "web", "Auto Scaling Group", "us-east-1",
                        "No scale-in/scale-out activity in 30 days").advisory()));

        assertThatThrownBy(() -> service.deleteResource(ACCOUNT, "web", "Auto Scaling Group", "us-east-1",
                true, null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(aws);
    }

    @Test
    void ordinaryFindingStillDeletes() {
        when(dashboard.getWasteSnapshot("waste-" + ACCOUNT)).thenReturn(List.of(
                DashboardData.WastedResource.withNoCostImpact("/old", "/old", "Log Group", "us-east-1",
                        "Empty and created over 60 days ago")));

        service.deleteResource(ACCOUNT, "/old", "Log Group", "us-east-1", false, null);

        verify(logs).deleteLogGroup(any(DeleteLogGroupRequest.class));
    }
}
