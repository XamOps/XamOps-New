package com.xammer.cloud.service.azure;

import com.azure.core.http.rest.PagedIterable;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.containerservice.models.KubernetesCluster;
import com.xammer.cloud.controller.azure.AksController;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.azure.AksClusterDto;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.KubernetesClusterConfigRepository;
import com.xammer.cloud.repository.KubernetesClusterRepository;
import com.xammer.cloud.service.AgentDataTransformerService;
import com.xammer.cloud.service.RedisCacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * A failure reading XamOps's own agent records must not hide the clusters Azure returned, and a
 * failed list must not show SDK or SQL text to the client.
 */
class AksClusterListResilienceTest {

    private static final String SUB = "4d5d91d7-1399-4ba0-aab0-e727a408c1ee";

    private AzureClientProvider clientProvider;
    private CloudAccountRepository accountRepo;
    private KubernetesClusterRepository clusterRepo;
    private KubernetesClusterConfigRepository configRepo;
    private RedisCacheService redis;
    private AksService service;

    @BeforeEach
    void setUp() {
        clientProvider = mock(AzureClientProvider.class);
        accountRepo = mock(CloudAccountRepository.class);
        clusterRepo = mock(KubernetesClusterRepository.class);
        configRepo = mock(KubernetesClusterConfigRepository.class);
        redis = mock(RedisCacheService.class);
        when(redis.get(anyString(), any(com.fasterxml.jackson.core.type.TypeReference.class)))
                .thenReturn(Optional.empty());
        service = new AksService(clientProvider, accountRepo, clusterRepo, redis, configRepo,
                mock(AgentDataTransformerService.class));

        CloudAccount account = new CloudAccount();
        account.setId(7L);
        when(accountRepo.findByAzureSubscriptionId(SUB)).thenReturn(Optional.of(account));
    }

    @SuppressWarnings("unchecked")
    private void azureReturns(String... names) {
        AzureResourceManager azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        List<KubernetesCluster> clusters = java.util.Arrays.stream(names).map(n -> {
            KubernetesCluster aks = mock(KubernetesCluster.class);
            when(aks.name()).thenReturn(n);
            when(aks.resourceGroupName()).thenReturn("rg");
            when(aks.regionName()).thenReturn("centralindia");
            when(aks.agentPools()).thenReturn(Map.of());
            return aks;
        }).toList();
        PagedIterable<KubernetesCluster> paged = mock(PagedIterable.class);
        when(paged.spliterator()).thenAnswer(i -> clusters.spliterator());
        when(azure.kubernetesClusters().list()).thenReturn(paged);
        when(clientProvider.getAzureClient(SUB)).thenReturn(azure);
    }

    @Test
    void agentRecordFailureStillListsClustersWithStatusUnknown() {
        azureReturns("aks-prod", "aks-dev");
        when(configRepo.findByCloudAccountId(7L))
                .thenThrow(new RuntimeException("JDBC exception executing SQL [ERROR: column "
                        + "kcc1_0.agent_key_issued_at does not exist]"));

        List<AksClusterDto> result = service.getClusters(SUB, false);

        assertEquals(List.of("aks-prod", "aks-dev"), result.stream().map(AksClusterDto::getName).toList());
        assertTrue(result.stream().allMatch(AksClusterDto::isAgentStatusUnknown));
        assertTrue(result.stream().noneMatch(AksClusterDto::isConnected));
        // Not cached, so the status comes back as soon as the records can be read again.
        verify(redis, never()).put(anyString(), any(), anyInt());
    }

    @Test
    void healthyRecordsGiveKnownStatusAndAreCached() {
        azureReturns("aks-prod");
        when(clusterRepo.findByCloudAccountId(7L)).thenReturn(List.of());
        when(configRepo.findByCloudAccountId(7L)).thenReturn(List.of());

        List<AksClusterDto> result = service.getClusters(SUB, false);

        assertEquals(1, result.size());
        assertFalse(result.get(0).isAgentStatusUnknown());
        verify(redis).put(eq("AKS_CLUSTERS::" + SUB), any(), eq(60));
    }

    @Test
    void failedListShowsPlainMessageWithoutInternalText() {
        AksService failing = mock(AksService.class);
        when(failing.getClusters(SUB, false)).thenThrow(new IllegalStateException(
                "Could not list AKS clusters from Azure: JDBC exception executing SQL [select kcc1_0.id ...]"));
        AksController controller = new AksController(failing,
                mock(AksDashboardService.class), mock(AksDashboardSyncService.class));

        ResponseEntity<?> response = controller.getClusters(SUB, false);

        assertEquals(HttpStatus.BAD_GATEWAY, response.getStatusCode());
        String body = String.valueOf(response.getBody());
        assertTrue(body.contains("We couldn't load your AKS clusters right now"), body);
        assertFalse(body.contains("JDBC") || body.contains("select") || body.contains("Azure:"), body);
    }
}
