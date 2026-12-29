package com.xammer.cloud.service;

import com.xammer.cloud.repository.AsgSpotConfigRepository;
import com.xammer.cloud.repository.AutoSpottingSettingsRepository;
import com.xammer.cloud.repository.ClientRepository;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.DailySpotSavingsRepository;
import com.xammer.cloud.repository.DbAgentConfigRepository;
import com.xammer.cloud.repository.DiskAlertStateRepository;
import com.xammer.cloud.repository.DiskPolicyRepository;
import com.xammer.cloud.repository.EbsVolumeActionRepository;
import com.xammer.cloud.repository.FinOpsReportScheduleRepository;
import com.xammer.cloud.repository.KubernetesClusterConfigRepository;
import com.xammer.cloud.repository.KubernetesClusterRepository;
import com.xammer.cloud.repository.ResourceLabelAssignmentRepository;
import com.xammer.cloud.repository.ServiceLabelAssignmentRepository;
import com.xammer.cloud.repository.SpotOptimizationEventRepository;
import com.xammer.cloud.repository.SreInvestigationRepository;
import com.xammer.cloud.repository.StatefulAsgConfigRepository;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.services.sts.StsClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Account deletion after Azure AutoSpotting was removed: its VMSS config repository is
 * gone, so {@code vmss_spot_config} is cleared through the hasColumn-guarded orphan-table
 * sweep instead. Deleting an Azure account must work whether or not the table still exists.
 */
class AwsAccountServiceDeleteAccountTest {

    private static final String VMSS_DELETE = "DELETE FROM vmss_spot_config WHERE account_id = :id";

    private final CloudAccountRepository cloudAccountRepository = mock(CloudAccountRepository.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final List<String> recordedSql = new ArrayList<>();
    private boolean vmssTableExists;
    /** Further tables whose information_schema probe reports the asked-for column. */
    private final Set<String> tablesWithColumns = new HashSet<>();

    private AwsAccountService service;

    @BeforeEach
    void setUp() {
        StsClient stsClient = mock(StsClient.class);
        // getCallerIdentity() returns null; the constructor catches the resulting NPE.
        service = new AwsAccountService(cloudAccountRepository, mock(ClientRepository.class),
                mock(AwsClientProvider.class), stsClient, mock(CacheService.class),
                mock(ApplicationEventPublisher.class),
                mock(com.xammer.cloud.service.cur.CurAutoRegistrationService.class));

        ReflectionTestUtils.setField(service, "resourceLabelAssignmentRepository",
                mock(ResourceLabelAssignmentRepository.class));
        ReflectionTestUtils.setField(service, "serviceLabelAssignmentRepository",
                mock(ServiceLabelAssignmentRepository.class));
        ReflectionTestUtils.setField(service, "ebsVolumeActionRepository", mock(EbsVolumeActionRepository.class));
        ReflectionTestUtils.setField(service, "spotOptimizationEventRepository",
                mock(SpotOptimizationEventRepository.class));
        ReflectionTestUtils.setField(service, "dailySpotSavingsRepository", mock(DailySpotSavingsRepository.class));
        ReflectionTestUtils.setField(service, "asgSpotConfigRepository", mock(AsgSpotConfigRepository.class));
        ReflectionTestUtils.setField(service, "statefulAsgConfigRepository", mock(StatefulAsgConfigRepository.class));
        ReflectionTestUtils.setField(service, "diskPolicyRepository", mock(DiskPolicyRepository.class));
        ReflectionTestUtils.setField(service, "diskAlertStateRepository", mock(DiskAlertStateRepository.class));
        ReflectionTestUtils.setField(service, "autoSpottingSettingsRepository",
                mock(AutoSpottingSettingsRepository.class));
        ReflectionTestUtils.setField(service, "finOpsReportScheduleRepository",
                mock(FinOpsReportScheduleRepository.class));
        ReflectionTestUtils.setField(service, "dbAgentConfigRepository", mock(DbAgentConfigRepository.class));
        ReflectionTestUtils.setField(service, "kubernetesClusterConfigRepository",
                mock(KubernetesClusterConfigRepository.class));
        ReflectionTestUtils.setField(service, "kubernetesClusterRepository", mock(KubernetesClusterRepository.class));
        ReflectionTestUtils.setField(service, "userCloudAccountAccessRepository",
                mock(UserCloudAccountAccessRepository.class));
        ReflectionTestUtils.setField(service, "sreInvestigationRepository", mock(SreInvestigationRepository.class));
        ReflectionTestUtils.setField(service, "redisCacheService", mock(RedisCacheService.class));
        ReflectionTestUtils.setField(service, "entityManager", entityManager);

        when(entityManager.createNativeQuery(anyString())).thenAnswer(inv -> {
            recordedSql.add(inv.getArgument(0));
            return fakeQuery();
        });
    }

    /**
     * A per-call Query whose information_schema probe reports a column only for
     * {@code vmss_spot_config}, and only while the test says that table exists.
     */
    private Query fakeQuery() {
        Query query = mock(Query.class);
        Map<String, Object> params = new HashMap<>();
        when(query.setParameter(anyString(), any())).thenAnswer(inv -> {
            params.put(inv.getArgument(0), inv.getArgument(1));
            return query;
        });
        when(query.getSingleResult()).thenAnswer(inv ->
                (vmssTableExists && "vmss_spot_config".equals(params.get("table")))
                        || tablesWithColumns.contains(params.get("table")) ? 1L : 0L);
        when(query.executeUpdate()).thenReturn(0);
        when(query.getResultList()).thenReturn(List.of());
        return query;
    }

    @Test
    void deleteAccountById_azureAccount_succeedsWhenVmssTableIsGone() {
        vmssTableExists = false;

        assertThatCode(() -> service.deleteAccountById(7L)).doesNotThrowAnyException();

        verify(cloudAccountRepository).deleteById(7L);
        assertThat(recordedSql).noneMatch(sql -> sql.startsWith("DELETE FROM vmss_spot_config"));
    }

    @Test
    void deleteAccountById_clearsLingeringVmssRows() {
        vmssTableExists = true;

        service.deleteAccountById(7L);

        assertThat(recordedSql).filteredOn(VMSS_DELETE::equals).hasSize(1);
        verify(cloudAccountRepository).deleteById(7L);
    }

    @Test
    void deleteAccountById_clearsUsageRollupTablesOfItsClusters() {
        List<String> usageTables = List.of("k8s_workload_usage_sample", "k8s_workload_usage_hourly",
                "k8s_workload_usage_daily", "k8s_workload_identity");
        tablesWithColumns.add("kubernetes_cluster_config");
        tablesWithColumns.addAll(usageTables);

        service.deleteAccountById(7L);

        for (String table : usageTables) {
            assertThat(recordedSql).as(table).filteredOn(("DELETE FROM " + table + " WHERE cluster_config_id IN "
                    + "(SELECT id FROM kubernetes_cluster_config WHERE cloud_account_id = :id)")::equals)
                    .hasSize(1);
        }
        verify(cloudAccountRepository).deleteById(7L);
    }

    @Test
    void deleteAccountById_clearsSpotInterruptionHistoryOfItsClusters() {
        tablesWithColumns.add("kubernetes_cluster_config");
        tablesWithColumns.add("k8s_spot_interruption_event");

        service.deleteAccountById(7L);

        assertThat(recordedSql).filteredOn(("DELETE FROM k8s_spot_interruption_event WHERE cluster_config_id IN "
                + "(SELECT id FROM kubernetes_cluster_config WHERE cloud_account_id = :id)")::equals)
                .hasSize(1);
        verify(cloudAccountRepository).deleteById(7L);
    }

    @Test
    void deleteAccountById_skipsUsageRollupTablesWhereTheyDoNotExist() {
        tablesWithColumns.add("kubernetes_cluster_config");

        service.deleteAccountById(7L);

        assertThat(recordedSql).noneMatch(sql -> sql.startsWith("DELETE FROM k8s_workload_"));
        verify(cloudAccountRepository).deleteById(7L);
    }
    @Test
    void deleteAccountById_withAnActiveAutoSpottingGroup_isRefusedAndDeletesNothing() {
        com.xammer.cloud.service.autospotting.core.AccountDeletionGuard guard =
                mock(com.xammer.cloud.service.autospotting.core.AccountDeletionGuard.class);
        org.mockito.Mockito.doThrow(new com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException(
                List.of(), "/autospotting/accounts/7/revert-all")).when(guard).assertDeletable(7L);
        ReflectionTestUtils.setField(service, "accountDeletionGuard", guard);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deleteAccountById(7L))
                .isInstanceOf(com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException.class);
        verify(cloudAccountRepository, org.mockito.Mockito.never()).deleteById(any());
        assertThat(recordedSql).isEmpty();
    }
    @Test
    void deleteAccountById_neverTouchesAutoSpottingTables() {
        service.deleteAccountById(7L);
        assertThat(recordedSql).noneMatch(sql -> sql.contains("spot_") || sql.contains("autospotting_")
                || sql.contains("ledger") || sql.contains("statement"));
    }

    // ---- AutoSpotting-only accounts (design 5.3, OQ-27, OQ-49) ----

    private com.xammer.cloud.service.autospotting.core.AccountDeletionGuard guard;
    private com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService asConnection;

    private void wireGuards(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.DeletionRule rule) {
        guard = mock(com.xammer.cloud.service.autospotting.core.AccountDeletionGuard.class);
        asConnection = mock(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.class);
        when(asConnection.deletionRule(7L)).thenReturn(rule);
        ReflectionTestUtils.setField(service, "accountDeletionGuard", guard);
        ReflectionTestUtils.setField(service, "asConnectionService", asConnection);
    }

    @Test
    void deleteAccountById_autoSpottingOnlyUsesTheWiderGuardAndKeepsTheRowWhenItRefuses() {
        wireGuards(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.DeletionRule.NO_CONVERTED_GROUPS);
        org.mockito.Mockito.doThrow(new com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException(
                List.of(), "/p")).when(guard).assertNoConvertedGroups(7L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deleteAccountById(7L))
                .isInstanceOf(com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException.class);
        verify(guard, org.mockito.Mockito.never()).assertDeletable(7L);
        verify(asConnection, org.mockito.Mockito.never()).onAccountDeleted(any(), any());
        verify(cloudAccountRepository, org.mockito.Mockito.never()).deleteById(7L);
    }

    @Test
    void deleteAccountById_autoSpottingOnlyWithNoConvertedGroupsDeletesTheConnectionRowThenTheAccount() {
        wireGuards(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.DeletionRule.NO_CONVERTED_GROUPS);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(guard, asConnection, cloudAccountRepository);
        service.deleteAccountById(7L);
        order.verify(guard).assertNoConvertedGroups(7L);
        order.verify(asConnection).onAccountDeleted(org.mockito.ArgumentMatchers.eq(7L), any());
        order.verify(cloudAccountRepository).deleteById(7L);
    }

    @Test
    void deleteAccountById_otherAccountsKeepTheOriginalGuard() {
        wireGuards(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.DeletionRule.STANDARD);
        service.deleteAccountById(7L);
        verify(guard).assertDeletable(7L);
        verify(guard, org.mockito.Mockito.never()).assertNoConvertedGroups(7L);
    }

    @Test
    void deleteAccountById_aRoleMissingForMoreThanTheGracePeriodNoLongerBlocks() {
        wireGuards(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.DeletionRule.ROLE_GONE);
        service.deleteAccountById(7L);
        verify(guard, org.mockito.Mockito.never()).assertDeletable(7L);
        verify(guard, org.mockito.Mockito.never()).assertNoConvertedGroups(7L);
        verify(cloudAccountRepository).deleteById(7L);
    }
    @Test
    void deleteAccountById_aRoleGoneAccountReleasesItsGroupsBeforeTheConnectionAndAccountGo() {
        wireGuards(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.DeletionRule.ROLE_GONE);
        com.xammer.cloud.domain.CloudAccount account = new com.xammer.cloud.domain.CloudAccount();
        account.setId(7L);
        when(cloudAccountRepository.findById(7L)).thenReturn(java.util.Optional.of(account));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(asConnection, cloudAccountRepository);
        service.deleteAccountById(7L);
        order.verify(asConnection).releaseGroupsForDeletion(account);
        order.verify(asConnection).onAccountDeleted(org.mockito.ArgumentMatchers.eq(7L), any());
        order.verify(cloudAccountRepository).deleteById(7L);
    }
    @Test
    void deleteAccountById_aGroupThatCannotBeReleasedStopsTheDeletion() {
        wireGuards(com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService.DeletionRule.ROLE_GONE);
        com.xammer.cloud.domain.CloudAccount account = new com.xammer.cloud.domain.CloudAccount();
        account.setId(7L);
        when(cloudAccountRepository.findById(7L)).thenReturn(java.util.Optional.of(account));
        org.mockito.Mockito.doThrow(new com.xammer.cloud.service.autospotting.core.AutoSpottingApiException(
                org.springframework.http.HttpStatus.CONFLICT, "AS_ONLY_RELEASE_INCOMPLETE", "x"))
                .when(asConnection).releaseGroupsForDeletion(account);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deleteAccountById(7L))
                .isInstanceOf(com.xammer.cloud.service.autospotting.core.AutoSpottingApiException.class);
        verify(asConnection, org.mockito.Mockito.never()).onAccountDeleted(any(), any());
        verify(cloudAccountRepository, org.mockito.Mockito.never()).deleteById(7L);
    }
}
