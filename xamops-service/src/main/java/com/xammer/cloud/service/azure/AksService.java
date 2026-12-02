package com.xammer.cloud.service.azure;

import com.azure.resourcemanager.AzureResourceManager;
import com.fasterxml.jackson.core.type.TypeReference;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.KubernetesCluster;
import com.xammer.cloud.dto.azure.AksClusterDto;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.KubernetesClusterConfigRepository;
import com.xammer.cloud.repository.KubernetesClusterRepository;
import com.xammer.cloud.service.AgentDataTransformerService;
import com.xammer.cloud.service.RedisCacheService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

@Slf4j
@Service
public class AksService {

    private static final String CACHE_PREFIX = "AKS_CLUSTERS::";
    private static final int CACHE_TTL_MINUTES = 60;

    private final AzureClientProvider azureClientProvider;
    private final CloudAccountRepository cloudAccountRepository;
    private final KubernetesClusterRepository kubernetesClusterRepository;
    private final RedisCacheService redisCacheService;
    private final KubernetesClusterConfigRepository kubernetesClusterConfigRepository;
    private final AgentDataTransformerService agentDataTransformerService;

    public AksService(AzureClientProvider azureClientProvider,
                      CloudAccountRepository cloudAccountRepository,
                      KubernetesClusterRepository kubernetesClusterRepository,
                      RedisCacheService redisCacheService,
                      KubernetesClusterConfigRepository kubernetesClusterConfigRepository,
                      AgentDataTransformerService agentDataTransformerService) {
        this.azureClientProvider = azureClientProvider;
        this.cloudAccountRepository = cloudAccountRepository;
        this.kubernetesClusterRepository = kubernetesClusterRepository;
        this.redisCacheService = redisCacheService;
        this.kubernetesClusterConfigRepository = kubernetesClusterConfigRepository;
        this.agentDataTransformerService = agentDataTransformerService;
    }

    /**
     * Returns all AKS clusters for a given Azure subscription.
     * Results are Redis-cached for 60 minutes.
     *
     * @param subscriptionId Azure subscription ID
     * @param forceRefresh   When true, bypasses the Redis cache.
     */
    public List<AksClusterDto> getClusters(String subscriptionId, boolean forceRefresh) {
        String cacheKey = CACHE_PREFIX + subscriptionId;

        if (forceRefresh) {
            redisCacheService.evict(cacheKey);
        } else {
            Optional<List<AksClusterDto>> cached = redisCacheService.get(
                    cacheKey, new TypeReference<List<AksClusterDto>>() {});
            if (cached.isPresent()) {
                log.info("Redis cache HIT for AKS clusters: subscription={}", subscriptionId);
                return cached.get();
            }
        }

        log.info("Fetching AKS clusters from Azure API for subscription: {}", subscriptionId);

        CloudAccount account = cloudAccountRepository.findByAzureSubscriptionId(subscriptionId)
                .orElseThrow(() -> new IllegalStateException("Azure account not found: " + subscriptionId));

        try {
            AzureResourceManager azure = azureClientProvider.getAzureClient(subscriptionId);

            // Which clusters have a live agent: see readAgentStatus.
            Set<String> connectedNames = new HashSet<>();
            Set<String> staleNames = new HashSet<>();
            // These are XamOps's own records. A failure reading them (for example a database
            // missing a newer column) failed the whole page, although the cluster list comes from
            // Azure. The clusters are still listed; only their agent status is reported unknown.
            final boolean agentStatusUnknown = !readAgentStatus(account, connectedNames, staleNames);

            List<AksClusterDto> result = StreamSupport
                    .stream(azure.kubernetesClusters().list().spliterator(), false)
                    .map(aks -> {
                        try {
                            int nodeCount = aks.agentPools().values().stream()
                                    .mapToInt(pool -> pool.count())
                                    .sum();

                            String state = "Unknown";
                            try {
                                if (aks.innerModel().provisioningState() != null) {
                                    state = aks.innerModel().provisioningState().toString();
                                }
                            } catch (Exception ignored) {}

                            String power = null;
                            try {
                                power = AksDashboardService.powerStateCode(aks.powerState());
                            } catch (Exception ignored) {}

                            boolean connected = connectedNames.contains(aks.name());
                            return AksClusterDto.builder()
                                    .name(aks.name())
                                    .resourceGroup(aks.resourceGroupName())
                                    .location(aks.regionName())
                                    .kubernetesVersion(aks.version())
                                    .provisioningState(state)
                                    .powerState(power)
                                    .nodeCount(nodeCount)
                                    .connected(connected)
                                    .agentStale(!connected && staleNames.contains(aks.name()))
                                    .agentStatusUnknown(agentStatusUnknown)
                                    .build();
                        } catch (Exception e) {
                            log.warn("Failed to map AKS cluster {}: {}", aks.name(), e.getMessage());
                            return AksClusterDto.builder()
                                    .name(aks.name())
                                    .resourceGroup(aks.resourceGroupName())
                                    .location(aks.regionName())
                                    .provisioningState("Unknown")
                                    .nodeCount(0)
                                    .connected(false)
                                    .agentStatusUnknown(agentStatusUnknown)
                                    .build();
                        }
                    })
                    .collect(Collectors.toList());

            // A list with unknown agent status is not cached, so the next visit reads it again
            // instead of showing "status unavailable" for an hour after the problem is fixed.
            if (!agentStatusUnknown) {
                redisCacheService.put(cacheKey, result, CACHE_TTL_MINUTES);
            }
            return result;

        } catch (Exception e) {
            // Returning an empty list here made a permissions or network failure read as
            // "No AKS clusters found". Fail instead, so the page can say the list could not be read.
            log.error("Failed to fetch AKS clusters for subscription {}: {}", subscriptionId, e.getMessage());
            throw new IllegalStateException("Could not list AKS clusters from Azure: " + e.getMessage(), e);
        }
    }

    /**
     * Fills the names of clusters whose agent is connected or stale.
     *
     * <p>A cluster counts as connected if EITHER data source is live:
     * <ol>
     *   <li>prometheus_url set — the kubeconfig-style path, where the XamOps server queries the
     *       cluster's Prometheus directly.</li>
     *   <li>the agent has pushed data — the only path AKS onboarding actually creates.</li>
     * </ol>
     * Checking only (1) meant every agent-onboarded cluster showed "Deploy Agent" forever, because
     * nothing in the guide or the UI ever sets prometheus_url for AKS.
     *
     * <p>Agent data rows are kept for 14 days, so their mere existence said "Connected" for two
     * weeks after an agent stopped. Connected also needs a check-in within 15 minutes, the same
     * liveness rule the EKS side uses (KubernetesClusterConfig.isAgentActive).
     *
     * @return false when XamOps's own records could not be read, so the status is unknown
     */
    boolean readAgentStatus(CloudAccount account, Set<String> connectedNames, Set<String> staleNames) {
        try {
            kubernetesClusterRepository.findByCloudAccountId(account.getId()).stream()
                    .filter(c -> c.getPrometheusUrl() != null && !c.getPrometheusUrl().isBlank())
                    .map(KubernetesCluster::getClusterName)
                    .forEach(connectedNames::add);

            kubernetesClusterConfigRepository.findByCloudAccountId(account.getId())
                    .forEach(cfg -> {
                        try {
                            if (agentDataTransformerService.hasAgentData(cfg.getId())) {
                                if (cfg.isAgentActive()) {
                                    connectedNames.add(cfg.getClusterName());
                                } else {
                                    staleNames.add(cfg.getClusterName());
                                }
                            }
                        } catch (Exception e) {
                            log.warn("Could not check agent data for cluster {}: {}",
                                    cfg.getClusterName(), e.getMessage());
                        }
                    });
            return true;
        } catch (Exception e) {
            log.error("Could not read AKS agent status for account {}; listing clusters without it: {}",
                    account.getId(), e.getMessage());
            connectedNames.clear();
            staleNames.clear();
            return false;
        }
    }

    /** Drops the cached cluster list, e.g. after a cluster turned out to be deleted in Azure. */
    public void evictClusters(String subscriptionId) {
        redisCacheService.evict(CACHE_PREFIX + subscriptionId);
    }

    public void savePrometheusUrl(String subscriptionId, String clusterName, String prometheusUrl) {
        CloudAccount account = cloudAccountRepository.findByAzureSubscriptionId(subscriptionId)
                .orElseThrow(() -> new RuntimeException("Azure account not found: " + subscriptionId));

        Optional<KubernetesCluster> existing = kubernetesClusterRepository
                .findByCloudAccount_IdAndClusterName(account.getId(), clusterName);

        KubernetesCluster cluster = existing.orElse(new KubernetesCluster());
        cluster.setClusterName(clusterName);
        cluster.setCloudAccount(account);
        cluster.setPrometheusUrl(prometheusUrl);
        kubernetesClusterRepository.save(cluster);
        log.info("Saved prometheusUrl for AKS cluster {} (subscription {})", clusterName, subscriptionId);
    }
}
