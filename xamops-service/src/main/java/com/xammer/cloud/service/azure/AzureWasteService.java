package com.xammer.cloud.service.azure;

import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.Disk;
import com.azure.resourcemanager.compute.models.PowerState;
import com.azure.resourcemanager.compute.models.VirtualMachine;
import com.azure.resourcemanager.compute.models.Snapshot;
import com.azure.resourcemanager.compute.models.AvailabilitySet;
import com.azure.resourcemanager.network.models.NetworkInterface;
import com.azure.resourcemanager.network.models.PublicIpAddress;
import com.azure.resourcemanager.network.models.LoadBalancer;
import com.azure.resourcemanager.network.models.NetworkSecurityGroup;
import com.azure.resourcemanager.network.models.RouteTable;
import com.azure.resourcemanager.sql.models.SqlServer;
import com.azure.resourcemanager.sql.models.SqlDatabase;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CachedData;
import com.xammer.cloud.dto.azure.AzureWasteItem;
import com.xammer.cloud.repository.CachedDataRepository;
import com.xammer.cloud.service.RedisCacheService;
import com.xammer.cloud.service.SnapshotFreshnessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Detects idle and wasteful Azure resources using Azure Resource Manager SDK.
 *
 * Detected categories:
 *  - Unattached Managed Disks (!disk.isAttachedToVirtualMachine())
 *  - Stopped VMs           (PowerState.STOPPED — still incurring compute charges)
 *  - Deallocated VMs       (PowerState.DEALLOCATED — compute stopped, storage still billed)
 *  - Orphaned Public IPs   (!pip.hasAssignedNetworkInterface() && !pip.hasAssignedLoadBalancer())
 *  - Unattached NICs       (nic.innerModel().virtualMachine() == null — NIC exists but no VM attached)
 *  - Old Snapshots         (snapshot older than 90 days — stale backup storage)
 *  - Empty Load Balancers  (no backend pool members — idle LB charge)
 *  - Unused NSGs           (network security group not associated with any subnet or NIC)
 *  - Empty Availability Sets (availability set with no VMs)
 *  - Orphaned Route Tables (route table not associated with any subnet)
 *  - Idle Running VMs      (running VM with avg CPU below 5% over 30 days — Azure Monitor metric)
 *  - Idle SQL Databases    (SQL DB with avg CPU below 5% over 30 days — Azure Monitor metric)
 *  - Empty App Service Plans (paid-tier plan hosting zero apps — ARM REST)
 *  - Idle Storage Accounts (zero transactions over 30 days — Azure Monitor metric)
 *  - Idle Cosmos DB        (zero requests over 30 days — Azure Monitor metric)
 *  - Empty Resource Groups (resource group with no resources — ARM REST)
 *
 * Results are cached in Redis (60-min TTL) + persisted to DB for cross-restart resilience.
 */
@Service
public class AzureWasteService {

    private static final Logger log = LoggerFactory.getLogger(AzureWasteService.class);
    /** Redis key prefix for a subscription's waste scan. Shared so readers cannot drift. */
    public static final String CACHE_PREFIX = "azure:waste:";
    private static final String DB_CACHE_PREFIX = "AZURE_WASTE::";
    private static final int CACHE_TTL_MINUTES = 60;

    /**
     * Window for the idle checks (VM CPU, SQL utilisation, storage transactions, Cosmos requests).
     * Seven days let a weekly or monthly workload read as idle; Azure Monitor keeps 93 days.
     */
    private static final int IDLE_WINDOW_DAYS = 30;

    /** Share of the window's hourly datapoints an average must be based on before it is trusted. */
    private static final double MIN_HOURLY_COVERAGE = 0.7;

    // Monthly savings are USD (AzureWasteItem.BASE_CURRENCY) and resolved from the Azure
    // Retail Prices API where a SKU is known. When a lookup fails the finding is emitted via
    // AzureWasteItem.withUnknownSavings, so it is neither counted as free nor given a stand-in
    // figure. Flat fallbacks for disks, VMs, public IPs and snapshots used to fill that gap and
    // were reported as if they were the resource's real cost.

    /**
     * Cosmos DB minimum provisioned throughput, 400 RU/s. Used only as an explicitly labelled
     * floor for idle provisioned accounts, whose per-container RU/s the account API does not expose.
     */
    private static final double FALLBACK_COSMOS_DB_USD = 23.36;

    /**
     * Grace period before an unattached disk is reported as waste. A disk detached during
     * maintenance or a migration should not be recommended for deletion immediately.
     */
    private static final int UNATTACHED_DISK_MIN_AGE_DAYS = 7;

    // Snapshot age threshold (days) before it's considered waste
    private static final int SNAPSHOT_AGE_DAYS = 90;

    // Idle resource detection thresholds (Azure Monitor — free API)
    private static final double IDLE_VM_CPU_THRESHOLD = 5.0;   // avg CPU % over window
    private static final double IDLE_SQL_CPU_THRESHOLD = 5.0;  // avg DTU/CPU % over window
    private static final String ARM_SCOPE = "https://management.azure.com/.default";
    private static final String ARM_BASE = "https://management.azure.com";

    private final AzureClientProvider clientProvider;
    private final RedisCacheService redisCache;
    private final CachedDataRepository cachedDataRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final SnapshotFreshnessService snapshotFreshnessService;
    private final AzureRetailPricingService retailPricingService;
    private final AzureArmClient armClient;

    public AzureWasteService(AzureClientProvider clientProvider,
                             RedisCacheService redisCache,
                             CachedDataRepository cachedDataRepository,
                             SnapshotFreshnessService snapshotFreshnessService,
                             AzureRetailPricingService retailPricingService,
                             AzureArmClient armClient) {
        this.clientProvider = clientProvider;
        this.redisCache = redisCache;
        this.cachedDataRepository = cachedDataRepository;
        this.snapshotFreshnessService = snapshotFreshnessService;
        this.retailPricingService = retailPricingService;
        this.armClient = armClient;
    }

    /**
     * Returns a list of waste items for the given subscription.
     * Cache strategy: Redis (60-min TTL) → DB snapshot → Azure API.
     * Pass forceRefresh=true to bypass all caches.
     */
    public List<AzureWasteItem> getWasteItems(String subscriptionId, boolean forceRefresh) {
        String cacheKey = CACHE_PREFIX + subscriptionId;
        String dbKey = DB_CACHE_PREFIX + subscriptionId;

        if (!forceRefresh) {
            // 1. Try Redis first
            try {
                Optional<Object> cached = redisCache.get(cacheKey, Object.class);
                if (cached.isPresent()) {
                    List<AzureWasteItem> items = objectMapper.convertValue(
                            cached.get(),
                            objectMapper.getTypeFactory().constructCollectionType(List.class, AzureWasteItem.class));
                    log.info("Returning Redis-cached waste items for {} ({} items)", subscriptionId, items.size());
                    return items;
                }
            } catch (Exception e) {
                log.warn("Redis deserialization failed for waste items for {}: {}", subscriptionId, e.getMessage());
            }

            // 2. Try DB snapshot
            try {
                Optional<CachedData> dbSnapshot = snapshotFreshnessService.ifFresh(
                        cachedDataRepository.findById(dbKey), dbKey);
                if (dbSnapshot.isPresent()) {
                    List<AzureWasteItem> items = objectMapper.readValue(
                            dbSnapshot.get().getJsonData(),
                            new TypeReference<List<AzureWasteItem>>() {});
                    log.info("Returning DB-cached waste items for {} ({} items) — re-warming Redis", subscriptionId, items.size());
                    redisCache.put(cacheKey, items, CACHE_TTL_MINUTES);
                    return items;
                }
            } catch (Exception e) {
                log.warn("DB snapshot load failed for waste items for {}: {}", subscriptionId, e.getMessage());
            }
        }

        // 3. Fetch from Azure API
        ScanResult scan = detectWaste(subscriptionId);
        List<AzureWasteItem> items = scan.items();
        if (scan.failedDetectors().size() >= DETECTOR_COUNT) {
            // Not one check could run (usually a missing Reader role). This used to be cached as
            // "No Waste Detected"; it is an error, and the controller answers 503.
            throw new IllegalStateException("No Azure waste check could run for " + subscriptionId
                    + "; the service principal may lack the Reader role on the subscription.");
        }
        if (!scan.failedDetectors().isEmpty()) {
            // Some checks failed: keep the partial list briefly, name the gaps, and do not let it
            // replace the last complete snapshot.
            log.warn("Azure waste scan for {} was partial; checks that failed: {}",
                    subscriptionId, scan.failedDetectors());
            redisCache.put(cacheKey, items, PARTIAL_CACHE_TTL_MINUTES);
            redisCache.put(PARTIAL_PREFIX + subscriptionId, scan.failedDetectors(), PARTIAL_CACHE_TTL_MINUTES);
            return items;
        }
        redisCache.put(cacheKey, items, CACHE_TTL_MINUTES);
        redisCache.evict(PARTIAL_PREFIX + subscriptionId);
        saveToDb(dbKey, items);
        return items;
    }

    /** A scan's findings and the checks that could not run. */
    private record ScanResult(List<AzureWasteItem> items, List<String> failedDetectors) {}

    /**
     * Detectors that could not run in the scan on this thread. Each detector catches its own errors,
     * so a missing role made every one of them fail quietly and the scan reported "No Waste
     * Detected", cached for an hour and snapshotted for two days. Recording the failures lets the
     * scan tell "nothing found" from "could not look".
     */
    private static final ThreadLocal<List<String>> FAILED_DETECTORS = new ThreadLocal<>();

    /** How many detectors a scan runs; when all of them fail the scan as a whole has failed. */
    private static final int DETECTOR_COUNT = 15;

    /** Redis key prefix naming the checks that failed in the cached (partial) scan. */
    public static final String PARTIAL_PREFIX = "azure:waste-partial:";

    /** TTL for a partial scan, matching the AWS waste scan's partial-result TTL. */
    private static final int PARTIAL_CACHE_TTL_MINUTES = 10;

    private static void recordFailure(String detector) {
        List<String> failures = FAILED_DETECTORS.get();
        if (failures != null) {
            failures.add(detector);
        }
    }

    /** The checks that could not run in the cached scan, or an empty list when it was complete. */
    public List<String> partialScanFailures(String subscriptionId) {
        try {
            return redisCache.get(PARTIAL_PREFIX + subscriptionId, new TypeReference<List<String>>() {})
                    .orElse(List.of());
        } catch (Exception e) {
            return List.of();
        }
    }

    private void saveToDb(String dbKey, List<AzureWasteItem> items) {
        try {
            String json = objectMapper.writeValueAsString(items);
            CachedData entity = cachedDataRepository.findById(dbKey).orElse(new CachedData());
            entity.setCacheKey(dbKey);
            entity.setJsonData(json);
            entity.setLastUpdated(LocalDateTime.now(ZoneId.of("Asia/Kolkata")));
            cachedDataRepository.save(entity);
            log.info("✅ DB snapshot saved for Azure waste: {}", dbKey);
        } catch (Exception e) {
            log.warn("Failed to save DB snapshot for Azure waste {}: {}", dbKey, e.getMessage());
        }
    }

    private ScanResult detectWaste(String subscriptionId) {
        // Sign in first and let a failure propagate. Every detector below swallows its own
        // errors, so with an expired secret or a wrong tenant each one failed quietly, the empty
        // result was cached, and the page reported "No Waste Detected" for a subscription it could
        // not read. A propagated failure reaches the controller as a 503 and is not cached.
        armClient.getToken(subscriptionId);

        List<AzureWasteItem> result = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        FAILED_DETECTORS.set(failed);
        try {
            AzureResourceManager azure = clientProvider.getAzureClient(subscriptionId);

            detectUnattachedDisks(azure, result);
            detectVirtualMachines(azure, result);
            detectOrphanedPublicIps(azure, result);
            detectUnattachedNics(azure, result);
            detectOldSnapshots(azure, result);
            detectEmptyLoadBalancers(azure, result);
            detectUnusedNetworkSecurityGroups(azure, result);
            detectEmptyAvailabilitySets(azure, result);
            detectOrphanedRouteTables(azure, result);
            detectIdleRunningVms(azure, subscriptionId, result);
            detectIdleSqlDatabases(azure, subscriptionId, result);

            // REST-based detectors over free ARM APIs (no extra SDK deps). Each in its own try: one
            // shared try meant a failure in the first silently skipped the other three.
            String token = null;
            try {
                token = getBearerToken(subscriptionId);
            } catch (Exception e) {
                log.warn("Could not run REST-based waste detectors for {}: {}", subscriptionId, e.getMessage());
                failed.addAll(List.of("App Service plans", "storage accounts", "Cosmos DB", "resource groups"));
            }
            if (token != null) {
                runRestDetector("App Service plans", subscriptionId, token, result, this::detectEmptyAppServicePlans);
                runRestDetector("storage accounts", subscriptionId, token, result, this::detectIdleStorageAccounts);
                runRestDetector("Cosmos DB", subscriptionId, token, result, this::detectIdleCosmosDb);
                runRestDetector("resource groups", subscriptionId, token, result, this::detectEmptyResourceGroups);
            }

        } catch (Exception e) {
            // Reaching here means the scan as a whole failed (the detectors catch their own
            // errors). Returning the empty list cached it as "no waste".
            log.error("Failed to detect waste for subscription {}: {}", subscriptionId, e.getMessage(), e);
            throw new IllegalStateException("Azure waste scan failed for " + subscriptionId + ": " + e.getMessage(), e);
        } finally {
            FAILED_DETECTORS.remove();
        }

        // Sort by monthly savings descending (highest potential savings first)
        result.sort(Comparator.comparingDouble(AzureWasteItem::getMonthlySavings).reversed());
        log.info("Waste detection complete for {}: {} items found", subscriptionId, result.size());
        // "idle VMs" and "idle SQL databases" can be recorded twice (token and listing); count each once.
        return new ScanResult(result, failed.stream().distinct().collect(java.util.stream.Collectors.toList()));
    }

    /** The REST detectors' shape: subscription, bearer token, findings list. */
    @FunctionalInterface
    private interface RestDetector {
        void detect(String subscriptionId, String token, List<AzureWasteItem> result) throws Exception;
    }

    private void runRestDetector(String name, String subscriptionId, String token,
                                 List<AzureWasteItem> result, RestDetector detector) {
        try {
            detector.detect(subscriptionId, token, result);
        } catch (Exception e) {
            log.warn("Azure waste check '{}' failed for {}: {}", name, subscriptionId, e.getMessage());
            recordFailure(name);
        }
    }

    private void detectUnattachedDisks(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (Disk disk : azure.disks().list()) {
                try {
                    if (disk.isAttachedToVirtualMachine()) {
                        continue;
                    }
                    // A disk detached seconds ago during maintenance is not waste. Require it
                    // to have been idle for a minimum period before recommending deletion.
                    if (isRecentlyDetached(disk)) {
                        log.debug("Skipping recently detached disk {} (within {} day grace period)",
                                disk.name(), UNATTACHED_DISK_MIN_AGE_DAYS);
                        continue;
                    }
                    // Disks retained by Azure Backup or Site Recovery are managed elsewhere.
                    if (hasProtectedTag(disk.tags())) {
                        log.debug("Skipping disk {} — carries a retention/protection tag", disk.name());
                        continue;
                    }
                    // A pvc- disk backs a Kubernetes PersistentVolume. It can read as unattached
                    // while its pod is rescheduled, and deleting it destroys the volume's data.
                    if (isKubernetesManaged(disk.id(), disk.name(), disk.resourceGroupName(), disk.tags())) {
                        log.debug("Skipping AKS-managed disk {} — backs a PersistentVolume", disk.name());
                        continue;
                    }

                    String region = disk.regionName() != null ? disk.regionName() : "";
                    String sku = disk.sku() != null && disk.sku().accountType() != null
                            ? disk.sku().accountType().toString() : null;
                    Optional<Double> price = sku == null ? Optional.empty()
                            : retailPricingService.getManagedDiskMonthlyPriceUsd(sku, disk.sizeInGB(), region);

                    String reason = String.format(
                            "Managed disk (%s, %d GB) has no VM attachment — incurring storage cost with no workload",
                            sku != null ? sku : "unknown SKU", disk.sizeInGB());

                    result.add(price
                            .map(p -> new AzureWasteItem(disk.id(), disk.name(), "Unattached Disk", region, reason, p))
                            // Unpriced rather than a flat 128 GB HDD rate presented as this disk's cost.
                            .orElseGet(() -> AzureWasteItem.withUnknownSavings(disk.id(), disk.name(),
                                    "Unattached Disk", region, reason)));
                } catch (Exception e) {
                    log.warn("Error processing disk {}: {}", disk.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list disks for waste detection: {}", e.getMessage());
            recordFailure("unattached disks");
        }
    }

    /**
     * True when the disk was detached within the grace period, or when the detach time is
     * unknown and the disk was created recently.
     */
    private boolean isRecentlyDetached(Disk disk) {
        try {
            OffsetDateTime cutoff = OffsetDateTime.now().minusDays(UNATTACHED_DISK_MIN_AGE_DAYS);
            OffsetDateTime lastOwnership = disk.innerModel().lastOwnershipUpdateTime();
            if (lastOwnership != null) {
                return lastOwnership.isAfter(cutoff);
            }
            OffsetDateTime created = disk.innerModel().timeCreated();
            return created != null && created.isAfter(cutoff);
        } catch (Exception e) {
            log.debug("Could not determine detach age for disk {}: {}", disk.name(), e.getMessage());
            return false;
        }
    }

    /**
     * Identifies what a public IP is attached to, beyond the NIC and load-balancer cases
     * the SDK exposes directly.
     *
     * <p>Inspects {@code ipConfiguration.id}, which for a NAT Gateway, Application Gateway,
     * Azure Firewall, Bastion or VPN Gateway points at that resource.
     *
     * @return a human-readable resource type, or null when the IP is genuinely unattached
     */
    private String attachedResourceType(PublicIpAddress pip) {
        try {
            var inner = pip.innerModel();
            String configId = inner.ipConfiguration() != null ? inner.ipConfiguration().id() : null;
            if (configId == null || configId.isBlank()) {
                // Some resource types reference the IP without populating ipConfiguration.
                if (inner.natGateway() != null) {
                    return "NAT Gateway";
                }
                return null;
            }
            String lower = configId.toLowerCase();
            if (lower.contains("/natgateways/")) return "NAT Gateway";
            if (lower.contains("/applicationgateways/")) return "Application Gateway";
            if (lower.contains("/azurefirewalls/")) return "Azure Firewall";
            if (lower.contains("/bastionhosts/")) return "Bastion Host";
            if (lower.contains("/virtualnetworkgateways/")) return "VPN/ExpressRoute Gateway";
            if (lower.contains("/loadbalancers/")) return "Load Balancer";
            if (lower.contains("/networkinterfaces/")) return "Network Interface";
            // An ipConfiguration exists but is an unrecognised type — assume it is in use
            // rather than recommending deletion of something we do not understand.
            return "attached resource";
        } catch (Exception e) {
            log.debug("Could not determine attachment for public IP {}: {}", pip.name(), e.getMessage());
            // Fail safe: do not recommend deleting an IP we could not evaluate.
            return "unknown";
        }
    }

    /** Returns the VM size, or "unknown" when unavailable. */
    private String vmSize(VirtualMachine vm) {
        try {
            return vm.size() != null ? vm.size().toString() : "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }

    /**
     * Resolves a VM's monthly compute list price, falling back to a conservative floor when
     * the Retail Prices lookup fails.
     */
    private Optional<Double> resolveVmMonthlyPrice(String size, String region) {
        if (size == null || "unknown".equals(size)) {
            return Optional.empty();
        }
        Optional<Double> price = retailPricingService.getVmMonthlyPriceUsd(size, region);
        if (price.isEmpty()) {
            log.debug("No retail price for VM size {} in {}; reporting the saving as unknown", size, region);
        }
        return price;
    }

    /** True when a SKU name denotes the free Basic tier. */
    private boolean isBasicSku(String skuName) {
        return skuName != null && skuName.toLowerCase().contains("basic");
    }

    /**
     * True when a SQL database tier is billed under the DTU model rather than vCore.
     *
     * <p>DTU databases publish {@code dtu_consumption_percent}; vCore databases publish
     * {@code cpu_percent}. Querying the wrong one returns no data.
     */
    private boolean isDtuModel(String edition) {
        if (edition == null || edition.isBlank()) {
            return false;
        }
        String lower = edition.toLowerCase();
        return lower.equals("basic") || lower.equals("standard") || lower.equals("premium");
    }

    /**
     * True when a SQL tier scales its own compute, making a low average expected rather
     * than a sign of over-provisioning.
     */
    private boolean isAutoScalingSqlTier(String edition, SqlDatabase db) {
        String lower = edition == null ? "" : edition.toLowerCase();
        if (lower.contains("hyperscale")) {
            return true;
        }
        try {
            // Serverless is expressed through the service objective name on the vCore
            // model, e.g. "GP_S_Gen5_2" (General Purpose, Serverless, Gen5, 2 vCores).
            String objective = db.currentServiceObjectiveName() == null
                    ? "" : db.currentServiceObjectiveName().toLowerCase();
            return objective.contains("serverless")
                    || objective.startsWith("gp_s_")
                    || objective.startsWith("hs_")
                    || objective.contains("_s_gen");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * True when a resource carries a tag indicating it is intentionally retained, e.g. by
     * Azure Backup, Site Recovery, or an explicit operator hold.
     */
    private boolean hasProtectedTag(Map<String, String> tags) {
        if (tags == null || tags.isEmpty()) {
            return false;
        }
        return tags.keySet().stream()
                .map(String::toLowerCase)
                .anyMatch(k -> k.contains("asr") || k.contains("recovery") || k.contains("backup")
                        || k.contains("donotdelete") || k.contains("do-not-delete") || k.contains("retain"));
    }

    private void detectVirtualMachines(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (VirtualMachine vm : azure.virtualMachines().list()) {
                try {
                    PowerState powerState = vm.powerState();
                    String region = vm.regionName() != null ? vm.regionName() : "";

                    if (PowerState.STOPPED.equals(powerState)) {
                        // "Stopped" (not deallocated) still bills full compute. Price the actual
                        // SKU: a flat constant understated a Standard_E16s_v5 by roughly 50x.
                        String size = vmSize(vm);
                        String reason = String.format("VM (%s) is stopped but not deallocated, so it still incurs "
                                + "full compute charges — deallocate to stop billing", size);
                        // A failed price lookup is reported as unknown. A flat $7.59 floor used to
                        // stand in for it, understating a large VM's compute many times over.
                        result.add(resolveVmMonthlyPrice(size, region)
                                .map(price -> new AzureWasteItem(vm.id(), vm.name(), "Stopped VM", region,
                                        reason, price))
                                .orElseGet(() -> AzureWasteItem.withUnknownSavings(vm.id(), vm.name(),
                                        "Stopped VM", region, reason)));
                    } else if (PowerState.DEALLOCATED.equals(powerState)) {
                        // Compute has already stopped. The only remaining charge is the attached
                        // storage, and realizing it requires deleting the VM and its disks — so
                        // this is reported as a finding without a compute-sized savings claim.
                        result.add(AzureWasteItem.withUnknownSavings(
                                vm.id(),
                                vm.name(),
                                "Deallocated VM",
                                region,
                                "VM is deallocated — compute is not billed, but attached disks still are. "
                                        + "Delete the VM and its disks to eliminate the remaining cost."
                        ));
                    }
                } catch (Exception e) {
                    log.warn("Error processing VM {}: {}", vm.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list VMs for waste detection: {}", e.getMessage());
            recordFailure("stopped and deallocated VMs");
        }
    }

    private void detectOrphanedPublicIps(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (PublicIpAddress pip : azure.publicIpAddresses().list()) {
                try {
                    if (pip.hasAssignedNetworkInterface() || pip.hasAssignedLoadBalancer()) {
                        continue;
                    }
                    // A public IP can also be consumed by a NAT Gateway, Application Gateway,
                    // Azure Firewall, Bastion or VPN Gateway. None of those set
                    // hasAssignedNetworkInterface or hasAssignedLoadBalancer, so checking only
                    // those two flags labelled live infrastructure IPs as orphaned.
                    String attachedTo = attachedResourceType(pip);
                    if (attachedTo != null) {
                        log.debug("Skipping public IP {} — in use by {}", pip.name(), attachedTo);
                        continue;
                    }

                    String region = pip.regionName() != null ? pip.regionName() : "";
                    String reason = "Public IP is not attached to any resource — incurring idle IP cost";
                    result.add(retailPricingService.getPublicIpMonthlyPriceUsd(region)
                            .map(price -> new AzureWasteItem(pip.id(), pip.name(), "Orphaned Public IP",
                                    region, reason, price))
                            .orElseGet(() -> AzureWasteItem.withUnknownSavings(pip.id(), pip.name(),
                                    "Orphaned Public IP", region, reason)));
                } catch (Exception e) {
                    log.warn("Error processing public IP {}: {}", pip.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list public IPs for waste detection: {}", e.getMessage());
            recordFailure("public IPs");
        }
    }

    private void detectUnattachedNics(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (NetworkInterface nic : azure.networkInterfaces().list()) {
                try {
                    // NICs carry no charge in Azure.
                    if (nic.innerModel().virtualMachine() == null) {
                        result.add(AzureWasteItem.withNoCostImpact(
                                nic.id(),
                                nic.name(),
                                "Unattached NIC",
                                nic.regionName() != null ? nic.regionName() : "",
                                "Network interface not attached to any virtual machine — resource hygiene issue"
                        ));
                    }
                } catch (Exception e) {
                    log.warn("Error processing NIC {}: {}", nic.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list NICs for waste detection: {}", e.getMessage());
            recordFailure("network interfaces");
        }
    }

    /** Snapshots older than {@link #SNAPSHOT_AGE_DAYS} days — stale backup storage still billed. */
    private void detectOldSnapshots(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            OffsetDateTime cutoff = OffsetDateTime.now().minus(SNAPSHOT_AGE_DAYS, ChronoUnit.DAYS);
            List<Snapshot> snapshots = new ArrayList<>();
            for (Snapshot snapshot : azure.snapshots().list()) {
                snapshots.add(snapshot);
            }
            // The newest snapshot of each source disk is never proposed, whatever its age. When
            // the disk itself has been deleted it is the only remaining copy of that data, and
            // when it still exists it is the latest restore point. Same rule as the AWS RDS and
            // GCP snapshot detectors.
            Map<String, List<Snapshot>> bySource = new java.util.HashMap<>();
            for (Snapshot snapshot : snapshots) {
                bySource.computeIfAbsent(snapshotSourceKey(snapshot), k -> new ArrayList<>()).add(snapshot);
            }
            java.util.Set<String> newestPerSource = new java.util.HashSet<>();
            for (List<Snapshot> group : bySource.values()) {
                group.stream()
                        .max(Comparator.comparing(AzureWasteService::snapshotCreated,
                                Comparator.nullsFirst(Comparator.naturalOrder())))
                        .ifPresent(newest -> newestPerSource.add(newest.id()));
            }

            for (Snapshot snapshot : snapshots) {
                try {
                    OffsetDateTime created = snapshotCreated(snapshot);
                    if (created != null && created.isBefore(cutoff)) {
                        // Guards the same way the unattached-disk detector does. Age alone is not
                        // evidence a snapshot is unwanted: a snapshot kept by a backup policy is
                        // deliberately old, and one belonging to a retired VM may be the only
                        // remaining copy of that data.
                        if (hasProtectedTag(snapshot.tags())) {
                            log.debug("Skipping snapshot {} — carries a retention or protection tag",
                                    snapshot.name());
                            continue;
                        }
                        if (isKubernetesManaged(snapshot.id(), snapshot.name(),
                                snapshot.resourceGroupName(), snapshot.tags())) {
                            log.debug("Skipping AKS-managed snapshot {}", snapshot.name());
                            continue;
                        }
                        if (newestPerSource.contains(snapshot.id())) {
                            log.debug("Skipping snapshot {} — newest copy of its source disk", snapshot.name());
                            continue;
                        }

                        long ageDays = ChronoUnit.DAYS.between(created, OffsetDateTime.now());
                        String region = snapshot.regionName() != null ? snapshot.regionName() : "";
                        String reason = "Snapshot is " + ageDays + " days old and a newer snapshot of the same "
                                + "disk exists — consider deleting stale backups to save storage cost";

                        // An incremental snapshot stores only the blocks changed since the one
                        // before it, so deleting it frees just the blocks no other snapshot of
                        // the disk still references. Azure does not report that figure, and every
                        // snapshot reaching this point has a newer sibling.
                        boolean incremental = snapshot.innerModel() != null
                                && Boolean.TRUE.equals(snapshot.innerModel().incremental());
                        if (incremental) {
                            result.add(AzureWasteItem.withUnknownSavings(snapshot.id(), snapshot.name(),
                                    "Old Snapshot", region, reason + ". It is incremental, so the saving is only "
                                            + "the data no other snapshot shares and cannot be measured."));
                            continue;
                        }

                        String sku = snapshot.innerModel() != null && snapshot.innerModel().sku() != null
                                && snapshot.innerModel().sku().name() != null
                                ? snapshot.innerModel().sku().name().toString() : null;
                        Optional<Double> monthlyCost = snapshotMonthlyCost(sku, snapshot.sizeInGB(), region);
                        result.add(monthlyCost
                                .map(cost -> new AzureWasteItem(snapshot.id(), snapshot.name(), "Old Snapshot",
                                        region, reason, cost))
                                .orElseGet(() -> AzureWasteItem.withUnknownSavings(snapshot.id(), snapshot.name(),
                                        "Old Snapshot", region, reason)));
                    }
                } catch (Exception e) {
                    log.warn("Error processing snapshot {}: {}", snapshot.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list snapshots for waste detection: {}", e.getMessage());
            recordFailure("snapshots");
        }
    }

    private static OffsetDateTime snapshotCreated(Snapshot snapshot) {
        return snapshot.innerModel() != null ? snapshot.innerModel().timeCreated() : null;
    }

    /**
     * The disk a snapshot was taken from, lower-cased; a snapshot with no recorded source is its
     * own group, so it is always the newest of its group and is never proposed.
     */
    private static String snapshotSourceKey(Snapshot snapshot) {
        try {
            var creation = snapshot.innerModel() == null ? null : snapshot.innerModel().creationData();
            String source = creation == null ? null : creation.sourceResourceId();
            if (source != null && !source.isBlank()) {
                return source.toLowerCase(java.util.Locale.ROOT);
            }
        } catch (Exception ignored) {
            // fall through
        }
        return "(no source)" + snapshot.id();
    }

    /**
     * Monthly cost of a full snapshot, from the Standard HDD rate for its size, or empty when
     * no rate could be found. A flat fallback used to stand in for a failed lookup and was
     * reported as if it were the real figure.
     */
    private Optional<Double> snapshotMonthlyCost(String skuName, int sizeGb, String region) {
        if (sizeGb <= 0 || region == null || region.isBlank()) {
            return Optional.empty();
        }
        try {
            // Standard HDD is the storage class Azure bills snapshots against.
            Optional<Double> tierPrice =
                    retailPricingService.getManagedDiskMonthlyPriceUsd("Standard_LRS", sizeGb, region);
            if (tierPrice.isPresent() && tierPrice.get() > 0) {
                return tierPrice;
            }
        } catch (Exception e) {
            log.debug("Snapshot price lookup failed for {} {}GB in {}: {}",
                    skuName, sizeGb, region, e.getMessage());
        }
        return Optional.empty();
    }

    /** Load balancers with no backend pool members — paying for an idle LB. */
    private void detectEmptyLoadBalancers(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (LoadBalancer lb : azure.loadBalancers().list()) {
                try {
                    // Both conditions must hold. With OR, a load balancer that had a populated
                    // backend pool but used only inbound-NAT rules (no load-balancing rules) was
                    // reported as empty.
                    boolean noBackends = lb.backends() == null || lb.backends().isEmpty();
                    boolean noRules = lb.loadBalancingRules() == null || lb.loadBalancingRules().isEmpty();
                    // Inbound NAT rules are traffic too. A jump-host load balancer forwards SSH
                    // or RDP to specific VMs using only NAT rules and no load-balancing rules, so
                    // checking backends and LB rules alone reported it as idle while it was the
                    // only way into those machines.
                    boolean noNatRules = lb.inboundNatRules() == null || lb.inboundNatRules().isEmpty();
                    boolean noOutboundRules = lb.innerModel() == null
                            || lb.innerModel().outboundRules() == null
                            || lb.innerModel().outboundRules().isEmpty();
                    if (!noBackends || !noRules || !noNatRules || !noOutboundRules) {
                        continue;
                    }
                    // Basic-SKU load balancers are free, so flagging them invented cost.
                    if (isBasicSku(lb.sku() == null ? null : lb.sku().toString())) {
                        log.debug("Skipping Basic-SKU load balancer {} — no standing charge", lb.name());
                        continue;
                    }
                    if (isKubernetesManaged(lb.id(), lb.name(), lb.resourceGroupName(), lb.tags())) {
                        log.debug("Skipping AKS-managed load balancer {} — recreated by the cluster",
                                lb.name());
                        continue;
                    }
                    // Only load balancers with no rules of any kind reach here, and Azure does not
                    // charge a Standard load balancer by the hour when no rules are configured
                    // (Load Balancer pricing FAQ). It was booked at a flat $18.25/month; it is a
                    // clean-up item, not a saving.
                    result.add(AzureWasteItem.withNoCostImpact(
                            lb.id(),
                            lb.name(),
                            "Empty Load Balancer",
                            lb.regionName() != null ? lb.regionName() : "",
                            "Load balancer has no backend pool members and no rules. Azure does not bill "
                                    + "a Standard load balancer hourly with no rules configured, so removing it "
                                    + "is clean-up rather than a saving."
                    ));
                } catch (Exception e) {
                    log.warn("Error processing load balancer {}: {}", lb.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list load balancers for waste detection: {}", e.getMessage());
            recordFailure("load balancers");
        }
    }

    /**
     * Whether a resource is managed by AKS, and therefore must not be recommended for deletion.
     *
     * <p>AKS provisions load balancers, public IPs and disks into a node resource group and its
     * cloud-controller reconciles them continuously. Deleting one is at best futile — the
     * controller recreates it within minutes — and at worst breaks the cluster: a
     * {@code pvc-} disk backs a live PersistentVolume, and removing the cluster's load
     * balancer drops all ingress.
     *
     * <p>UAT showed three "Empty Load Balancer" findings all named {@code kubernetes} worth
     * ₹1,800/month each, and an "Unattached Disk" named {@code pvc-51120e77-…}. All four were
     * AKS-managed. This mirrors the Auto Scaling Group guard on the AWS side.
     *
     * @param resourceId    full ARM resource id, used to spot the {@code MC_} node resource group
     * @param name          resource name
     * @param resourceGroup owning resource group, may be null
     * @param tags          resource tags, may be null
     */
    private boolean isKubernetesManaged(String resourceId, String name, String resourceGroup,
                                        Map<String, String> tags) {
        // AKS names its cluster load balancers exactly "kubernetes" / "kubernetes-internal",
        // and dynamically provisioned disks "pvc-<uuid>".
        if (name != null) {
            String n = name.toLowerCase();
            if (n.equals("kubernetes") || n.equals("kubernetes-internal") || n.startsWith("pvc-")) {
                return true;
            }
        }
        // AKS places managed infrastructure in a node resource group named MC_<rg>_<cluster>_<region>.
        if (resourceGroup != null && resourceGroup.toUpperCase().startsWith("MC_")) {
            return true;
        }
        if (resourceId != null && resourceId.toUpperCase().contains("/RESOURCEGROUPS/MC_")) {
            return true;
        }
        // Kubernetes writes ownership tags on resources it provisions.
        if (tags != null) {
            for (Map.Entry<String, String> tag : tags.entrySet()) {
                String key = tag.getKey() == null ? "" : tag.getKey().toLowerCase();
                if (key.startsWith("kubernetes.io/")
                        || key.startsWith("k8s.io/")
                        || key.equals("aks-managed-cluster-name")
                        || key.startsWith("aks-managed")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Network security groups not associated with any subnet or NIC — orphaned config. */
    private void detectUnusedNetworkSecurityGroups(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (NetworkSecurityGroup nsg : azure.networkSecurityGroups().list()) {
                try {
                    boolean noSubnets = nsg.listAssociatedSubnets() == null || nsg.listAssociatedSubnets().isEmpty();
                    boolean noNics = nsg.networkInterfaceIds() == null || nsg.networkInterfaceIds().isEmpty();
                    if (noSubnets && noNics) {
                        // NSGs carry no charge; this is a blast-radius finding.
                        result.add(AzureWasteItem.withNoCostImpact(
                                nsg.id(),
                                nsg.name(),
                                "Unused NSG",
                                nsg.regionName() != null ? nsg.regionName() : "",
                                "Network security group not associated with any subnet or NIC — safe to remove"
                        ));
                    }
                } catch (Exception e) {
                    log.warn("Error processing NSG {}: {}", nsg.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list NSGs for waste detection: {}", e.getMessage());
            recordFailure("network security groups");
        }
    }

    /** Availability sets with no VMs — orphaned grouping config. */
    private void detectEmptyAvailabilitySets(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (AvailabilitySet as : azure.availabilitySets().list()) {
                try {
                    if (as.virtualMachineIds() == null || as.virtualMachineIds().isEmpty()) {
                        // Availability sets are free.
                        result.add(AzureWasteItem.withNoCostImpact(
                                as.id(),
                                as.name(),
                                "Empty Availability Set",
                                as.regionName() != null ? as.regionName() : "",
                                "Availability set contains no virtual machines — orphaned configuration"
                        ));
                    }
                } catch (Exception e) {
                    log.warn("Error processing availability set {}: {}", as.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list availability sets for waste detection: {}", e.getMessage());
            recordFailure("availability sets");
        }
    }

    /** Route tables not associated with any subnet — orphaned network config. */
    private void detectOrphanedRouteTables(AzureResourceManager azure, List<AzureWasteItem> result) {
        try {
            for (RouteTable rt : azure.routeTables().list()) {
                try {
                    if (rt.listAssociatedSubnets() == null || rt.listAssociatedSubnets().isEmpty()) {
                        // Route tables are free.
                        result.add(AzureWasteItem.withNoCostImpact(
                                rt.id(),
                                rt.name(),
                                "Orphaned Route Table",
                                rt.regionName() != null ? rt.regionName() : "",
                                "Route table not associated with any subnet — orphaned network configuration"
                        ));
                    }
                } catch (Exception e) {
                    log.warn("Error processing route table {}: {}", rt.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list route tables for waste detection: {}", e.getMessage());
            recordFailure("route tables");
        }
    }

    /**
     * Detects RUNNING VMs that are effectively idle (avg CPU below threshold over 30 days)
     * using the free Azure Monitor metrics API. These are the costliest kind of waste —
     * a VM that's powered on and billing full compute but doing almost nothing.
     */
    private void detectIdleRunningVms(AzureResourceManager azure, String subscriptionId, List<AzureWasteItem> result) {
        String token;
        try {
            token = getBearerToken(subscriptionId);
        } catch (Exception e) {
            log.warn("Could not obtain ARM token for idle VM detection: {}", e.getMessage());
            recordFailure("idle VMs");
            return;
        }

        try {
            for (VirtualMachine vm : azure.virtualMachines().list()) {
                try {
                    // Only consider running VMs — stopped/deallocated are caught by detectVirtualMachines
                    if (!PowerState.RUNNING.equals(vm.powerState())) continue;

                    // An AKS node sits in the cluster's node resource group and is replaced by the
                    // cluster if removed. Low CPU on a node pool member is a cluster-sizing
                    // question, not a VM the customer should deallocate.
                    if (isKubernetesManaged(vm.id(), vm.name(), vm.resourceGroupName(), vm.tags())) {
                        log.debug("Skipping AKS node {} in idle-VM detection", vm.name());
                        continue;
                    }

                    Double avgCpu = queryAverageMetric(vm.id(), "Percentage%20CPU", token, MIN_HOURLY_COVERAGE);
                    if (avgCpu != null && avgCpu < IDLE_VM_CPU_THRESHOLD) {
                        String region = vm.regionName() != null ? vm.regionName() : "";
                        String size = vmSize(vm);
                        // Burstable sizes and sizes with no smaller step get no rightsizing row (the
                        // rightsizing service skips them), so leaving them unpriced here meant an
                        // idle VM was priced nowhere. For these the only action is deallocating, which
                        // frees the whole compute charge, so that is the saving.
                        Optional<Double> listPrice = size == null || "unknown".equals(size)
                                ? Optional.empty() : retailPricingService.getVmMonthlyPriceUsd(size, region);
                        // Older series (Dv2, DSv2, A, G) do have smaller sizes, but their names
                        // cannot be stepped down, so they are not "no smaller size" VMs.
                        boolean noDownsizeStep = size != null && (size.startsWith("Standard_B")
                                || (AzureRightsizingService.nextSmallerSku(size).isEmpty()
                                        && !AzureRightsizingService.hasLegacySizeNumbering(size)));
                        if (noDownsizeStep && listPrice.isPresent()) {
                            result.add(new AzureWasteItem(
                                    vm.id(),
                                    vm.name(),
                                    "Idle Running VM",
                                    region,
                                    String.format("VM (%s) is running but averaged only %.1f%% CPU over the last 30 days. "
                                            + "There is no smaller size to move to, so deallocate it when it is not "
                                            + "needed (CloudSitter can schedule this) to save about $%.2f/month.",
                                            size, avgCpu, listPrice.get()),
                                    Math.round(listPrice.get() * 100.0) / 100.0));
                            continue;
                        }
                        // The recommendation offers two mutually exclusive actions with very
                        // different value: deallocating frees the whole compute charge, while
                        // downsizing frees a fraction of it. Booking the full price for a
                        // recommendation whose text says "downsize or deallocate" overstated the
                        // saving whenever the customer downsizes, so this reports the compute
                        // charge as unpriced and leaves the quantified figure to the rightsizing
                        // service, which knows the target SKU.
                        result.add(AzureWasteItem.withUnknownSavings(
                                vm.id(),
                                vm.name(),
                                "Idle Running VM",
                                region,
                                String.format("VM (%s) is running but averaged only %.1f%% CPU over the last 30 days "
                                        + "— consider downsizing or deallocating. Full compute cost is "
                                        + "about %s/month; the saving depends on which action you take.",
                                        size, avgCpu,
                                        listPrice.map(p -> String.format("$%.2f", p)).orElse("unknown"))
                        ));
                    }
                } catch (Exception e) {
                    log.warn("Error checking idle CPU for VM {}: {}", vm.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list VMs for idle detection: {}", e.getMessage());
            recordFailure("idle VMs");
        }
    }

    /**
     * Queries Azure Monitor for the average value of a metric over the last 30 days.
     * Returns null if no data is available. Uses the free Monitor metrics REST API.
     * @param metricName URL-encoded metric name (e.g. "Percentage%20CPU" for VMs, "cpu_percent" for SQL DBs)
     */
    private Double queryAverageMetric(String resourceId, String metricName, String token, double minCoverage) {
        try {
            String url = ARM_BASE + resourceId
                    + "/providers/Microsoft.Insights/metrics"
                    + "?metricnames=" + metricName
                    + "&timespan=P" + IDLE_WINDOW_DAYS + "D"
                    + "&interval=PT1H"
                    + "&aggregation=Average"
                    + "&api-version=2018-01-01";

            String body = armGet(url, token);
            if (body == null) return null;

            JsonNode root = objectMapper.readTree(body);
            JsonNode valueArr = root.path("value");
            if (!valueArr.isArray() || valueArr.isEmpty()) return null;

            JsonNode timeSeries = valueArr.get(0).path("timeseries");
            if (!timeSeries.isArray() || timeSeries.isEmpty()) return null;
            JsonNode dataArr = timeSeries.get(0).path("data");
            if (!dataArr.isArray() || dataArr.isEmpty()) return null;

            double sum = 0.0;
            int count = 0;
            for (JsonNode point : dataArr) {
                JsonNode avg = point.path("average");
                if (!avg.isMissingNode() && !avg.isNull()) {
                    sum += avg.asDouble();
                    count++;
                }
            }
            if (count == 0) return null;
            // An average over a few hours is not a month's behaviour. A VM created yesterday, or
            // one switched on for a day, read as idle on whatever it did in that time.
            if (count < minCoverage * IDLE_WINDOW_DAYS * 24) {
                log.debug("Skipping {} for {}: {} of {} hourly datapoints", metricName, resourceId, count,
                        IDLE_WINDOW_DAYS * 24);
                return null;
            }
            return sum / count;
        } catch (Exception e) {
            log.debug("Azure Monitor metric query failed for {} ({}): {}", resourceId, metricName, e.getMessage());
            return null;
        }
    }

    /**
     * Detects Azure SQL databases that are effectively idle (avg CPU below threshold over 30 days)
     * using the free Azure Monitor metrics API. Skips system databases.
     */
    private void detectIdleSqlDatabases(AzureResourceManager azure, String subscriptionId, List<AzureWasteItem> result) {
        String token;
        try {
            token = getBearerToken(subscriptionId);
        } catch (Exception e) {
            log.warn("Could not obtain ARM token for idle SQL detection: {}", e.getMessage());
            recordFailure("idle SQL databases");
            return;
        }

        try {
            for (SqlServer server : azure.sqlServers().list()) {
                try {
                    for (SqlDatabase db : server.databases().list()) {
                        try {
                            if ("master".equalsIgnoreCase(db.name())) continue;

                            // Elastic-pool members do not have their own compute allocation —
                            // the pool is the billing unit. Recommending a per-database tier
                            // change is meaningless and the "savings" would be fictional.
                            if (db.elasticPoolName() != null && !db.elasticPoolName().isBlank()) {
                                log.debug("Skipping SQL DB {}/{}: member of elastic pool {}",
                                        server.name(), db.name(), db.elasticPoolName());
                                continue;
                            }

                            String edition = db.edition() == null ? "" : db.edition().toString();

                            // Serverless and Hyperscale already autoscale compute and bill on
                            // actual usage, so low average CPU is the expected steady state
                            // rather than over-provisioning.
                            if (isAutoScalingSqlTier(edition, db)) {
                                log.debug("Skipping SQL DB {}/{}: tier {} scales compute automatically",
                                        server.name(), db.name(), edition);
                                continue;
                            }

                            // vCore-model databases report cpu_percent; DTU-model databases
                            // report dtu_consumption_percent. Querying only cpu_percent left
                            // every DTU database (Basic/Standard/Premium) permanently invisible.
                            String metricName = isDtuModel(edition) ? "dtu_consumption_percent" : "cpu_percent";
                            Double avgUtilisation = queryAverageMetric(db.id(), metricName, token, MIN_HOURLY_COVERAGE);

                            // Fall back to the other metric if the first returns nothing, since
                            // edition strings do not map perfectly onto the two billing models.
                            if (avgUtilisation == null) {
                                String fallbackMetric = "cpu_percent".equals(metricName)
                                        ? "dtu_consumption_percent" : "cpu_percent";
                                avgUtilisation = queryAverageMetric(db.id(), fallbackMetric, token, MIN_HOURLY_COVERAGE);
                                if (avgUtilisation != null) {
                                    metricName = fallbackMetric;
                                }
                            }

                            if (avgUtilisation != null && avgUtilisation < IDLE_SQL_CPU_THRESHOLD) {
                                // Unpriced: the advice is to scale the tier down, and what that saves
                                // depends on the tier chosen. A flat $15 was shown for every database
                                // whatever it cost, as if it were the measured saving.
                                result.add(AzureWasteItem.withUnknownSavings(
                                        db.id(),
                                        server.name() + "/" + db.name(),
                                        "Idle SQL Database",
                                        db.regionName() != null ? db.regionName() : "",
                                        String.format("SQL database (%s) averaged only %.1f%% %s over the last "
                                                        + "30 days — consider scaling down the service tier",
                                                edition.isBlank() ? "unknown tier" : edition,
                                                avgUtilisation, metricName)
                                ));
                            }
                        } catch (Exception e) {
                            log.warn("Error checking idle CPU for SQL DB {}/{}: {}", server.name(), db.name(), e.getMessage());
                        }
                    }
                } catch (Exception e) {
                    log.warn("Error listing databases for SQL server {}: {}", server.name(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to list SQL servers for idle detection: {}", e.getMessage());
            recordFailure("idle SQL databases");
        }
    }

    /** Acquires an ARM bearer token for the subscription's service principal. */
    /**
     * Bearer token for ARM, cached by {@link AzureArmClient}.
     * Previously re-fetched three or more times per scan.
     */
    private String getBearerToken(String subscriptionId) {
        return armClient.getToken(subscriptionId);
    }

    /**
     * Authenticated ARM GET. Returns null when there is no data.
     *
     * <p>Delegates to {@link AzureArmClient}, which reuses one {@link java.net.http.HttpClient}
     * with timeouts and logs authorization and throttling failures at warn rather than
     * collapsing them to a silent null at debug.
     */
    private String armGet(String url, String token) {
        return armClient.getQuietly(url, token).orElse(null);
    }

    /** Lists every ARM {@code value} entry, following {@code nextLink} to the end. */
    private List<JsonNode> armList(String url, String token) {
        return armClient.list(url, token);
    }

    /**
     * Queries Azure Monitor for the SUM of a metric over the last 30 days (free API).
     * Used for "is this resource being used at all" checks (Transactions, requests, etc.).
     * Returns null if no data is available.
     */
    private Double queryTotalMetric(String resourceId, String metricName, String token) {
        try {
            String url = ARM_BASE + resourceId
                    + "/providers/Microsoft.Insights/metrics"
                    + "?metricnames=" + metricName
                    + "&timespan=P" + IDLE_WINDOW_DAYS + "D"
                    + "&interval=P1D"
                    + "&aggregation=Total"
                    + "&api-version=2018-01-01";

            String body = armGet(url, token);
            if (body == null) return null;

            JsonNode root = objectMapper.readTree(body);
            JsonNode valueArr = root.path("value");
            if (!valueArr.isArray() || valueArr.isEmpty()) return null;

            JsonNode timeSeries = valueArr.get(0).path("timeseries");
            if (!timeSeries.isArray() || timeSeries.isEmpty()) return null;
            JsonNode dataArr = timeSeries.get(0).path("data");
            if (!dataArr.isArray() || dataArr.isEmpty()) return null;

            double sum = 0.0;
            boolean any = false;
            for (JsonNode point : dataArr) {
                JsonNode total = point.path("total");
                if (!total.isMissingNode() && !total.isNull()) {
                    sum += total.asDouble();
                    any = true;
                }
            }
            return any ? sum : null;
        } catch (Exception e) {
            log.debug("Azure Monitor total-metric query failed for {} ({}): {}", resourceId, metricName, e.getMessage());
            return null;
        }
    }

    /** App Service Plans on a paid tier hosting zero apps — billing with no workload. */
    private void detectEmptyAppServicePlans(String subscriptionId, String token, List<AzureWasteItem> result) {
        String url = ARM_BASE + "/subscriptions/" + subscriptionId
                + "/providers/Microsoft.Web/serverfarms?api-version=2023-12-01";
        for (JsonNode plan : armList(url, token)) {
            try {
                int sites = plan.path("properties").path("numberOfSites").asInt(-1);
                String tier = plan.path("sku").path("tier").asText("");
                boolean paidTier = !tier.isBlank()
                        && !"Free".equalsIgnoreCase(tier) && !"Shared".equalsIgnoreCase(tier)
                        && !"Dynamic".equalsIgnoreCase(tier);
                if (sites == 0 && paidTier) {
                    // Priced from the plan's own SKU, OS, instance count and region. Every plan was
                    // given the Basic B1 price ($13.14), so a Standard or Premium plan's saving was
                    // understated several times over and shown as exact.
                    String sku = plan.path("sku").path("name").asText("");
                    int instances = Math.max(1, plan.path("sku").path("capacity").asInt(1));
                    boolean linux = plan.path("properties").path("reserved").asBoolean(false);
                    String location = plan.path("location").asText("");
                    String armRegion = location.toLowerCase(java.util.Locale.ROOT).replace(" ", "");
                    Optional<Double> perInstance = retailPricingService.getAppServicePlanMonthlyPriceUsd(sku, linux, armRegion);
                    String reason = "App Service Plan (" + tier + " tier" + (sku.isBlank() ? "" : ", " + sku)
                            + (instances > 1 ? ", " + instances + " instances" : "")
                            + ") is hosting no apps — billing for unused compute";
                    if (perInstance.isPresent()) {
                        result.add(new AzureWasteItem(plan.path("id").asText(""), plan.path("name").asText(""),
                                "Empty App Service Plan", armRegion, reason,
                                Math.round(perInstance.get() * instances * 100.0) / 100.0));
                    } else {
                        result.add(AzureWasteItem.withUnknownSavings(plan.path("id").asText(""),
                                plan.path("name").asText(""), "Empty App Service Plan", armRegion, reason));
                    }
                }
            } catch (Exception e) {
                log.warn("Error processing App Service Plan: {}", e.getMessage());
            }
        }
    }

    /**
     * Blob list price per GB per month by access tier, Standard LRS.
     *
     * <p>Used only to size the finding. A storage account has no per-instance charge at all — the
     * whole bill is capacity plus transactions — so the cost of an idle account is whatever it
     * holds. It was previously priced at a flat fallback, the list price of a
     * 128 GB Standard HDD managed disk: a different product, and a figure that had no relationship
     * to the account whether it held nothing or fifty terabytes.
     */
    private static double blobGbMonthUsd(String accessTier) {
        if (accessTier == null) {
            return 0.0184;
        }
        return switch (accessTier.toLowerCase()) {
            case "cool" -> 0.0100;
            case "cold" -> 0.0036;
            case "archive" -> 0.00099;
            default -> 0.0184; // Hot
        };
    }

    /** Storage accounts with effectively zero transactions over 30 days — likely abandoned. */
    private void detectIdleStorageAccounts(String subscriptionId, String token, List<AzureWasteItem> result) {
        String url = ARM_BASE + "/subscriptions/" + subscriptionId
                + "/providers/Microsoft.Storage/storageAccounts?api-version=2023-01-01";
        for (JsonNode sa : armList(url, token)) {
            try {
                String id = sa.path("id").asText("");
                if (id.isEmpty()) continue;
                Double txns = queryTotalMetric(id, "Transactions", token);
                if (txns == null || txns >= 1.0) {
                    continue;
                }

                String name = sa.path("name").asText("");
                String region = sa.path("location").asText("");
                String accessTier = sa.path("properties").path("accessTier").asText(null);

                // UsedCapacity is emitted daily, so an average over the window is the account's
                // stored volume.
                Double usedBytes = queryAverageMetric(id, "UsedCapacity", token, 0.0);

                if (usedBytes == null) {
                    result.add(AzureWasteItem.withUnknownSavings(id, name, "Idle Storage Account", region,
                            "No transactions over the last 30 days. Stored capacity could not be read, so "
                                    + "the saving is unknown — a storage account is billed on capacity and "
                                    + "transactions, with no charge for the account itself."));
                    continue;
                }

                double usedGb = usedBytes / 1_073_741_824.0;
                if (usedGb < 0.01) {
                    // An empty account is billed nothing. Still worth surfacing as clutter, but
                    // it must not inflate the savings total.
                    result.add(AzureWasteItem.withNoCostImpact(id, name, "Idle Storage Account", region,
                            "No transactions over the last 30 days and effectively no data stored. Costs "
                                    + "nothing to keep; delete only to reduce clutter."));
                    continue;
                }

                double monthlyUsd = usedGb * blobGbMonthUsd(accessTier);
                result.add(new AzureWasteItem(id, name, "Idle Storage Account", region,
                        String.format("No transactions over the last 30 days while storing %.2f GB in the %s "
                                + "tier. Review for deletion, or move to a cooler tier.",
                                usedGb, accessTier == null ? "Hot" : accessTier),
                        monthlyUsd));
            } catch (Exception e) {
                log.warn("Error processing storage account: {}", e.getMessage());
            }
        }
    }

    /**
     * Whether a Cosmos DB account is in serverless mode.
     *
     * <p>Serverless accounts have no provisioned throughput: they bill per request unit consumed.
     * An idle serverless account therefore has no throughput charge at all, which is the opposite
     * of the assumption behind {@code FALLBACK_COSMOS_DB_USD} — a 400 RU/s provisioned minimum.
     */
    private static boolean isServerlessCosmosAccount(JsonNode account) {
        for (JsonNode capability : account.path("properties").path("capabilities")) {
            if ("EnableServerless".equalsIgnoreCase(capability.path("name").asText(""))) {
                return true;
            }
        }
        return false;
    }

    /** Cosmos DB accounts with zero requests over 30 days — provisioned throughput billed with no usage. */
    private void detectIdleCosmosDb(String subscriptionId, String token, List<AzureWasteItem> result) {
        String url = ARM_BASE + "/subscriptions/" + subscriptionId
                + "/providers/Microsoft.DocumentDB/databaseAccounts?api-version=2023-11-15";
        for (JsonNode acc : armList(url, token)) {
            try {
                String id = acc.path("id").asText("");
                if (id.isEmpty()) continue;
                Double reqs = queryTotalMetric(id, "TotalRequests", token);
                if (reqs == null || reqs >= 1.0) {
                    continue;
                }

                String name = acc.path("name").asText("");
                String region = acc.path("location").asText("");
                int replicaCount = Math.max(1, acc.path("properties").path("locations").size());

                if (isServerlessCosmosAccount(acc)) {
                    // Nothing is charged for idle throughput here, only for stored data. Reporting
                    // the 400 RU/s provisioned minimum against a serverless account invented a
                    // charge that does not exist on the invoice.
                    result.add(AzureWasteItem.withUnknownSavings(id, name, "Idle Cosmos DB", region,
                            "Serverless account served no requests over the last 30 days. Serverless bills "
                                    + "per request, so there is no idle throughput charge — the only cost is "
                                    + "stored data. Delete it to reclaim that."));
                    continue;
                }

                // Provisioned or autoscale. The account-level API does not expose per-container
                // RU/s, and an autoscale container idles at 10% of its maximum, so the true figure
                // needs a per-container walk. The 400 RU/s manual minimum is the floor, multiplied
                // by the number of regions the account is replicated to — each replica is billed
                // its own throughput.
                double floorUsd = FALLBACK_COSMOS_DB_USD * replicaCount;
                result.add(new AzureWasteItem(id, name, "Idle Cosmos DB", region,
                        String.format("Served no requests over the last 30 days while provisioned across %d "
                                + "region(s). At least %.2f USD/month of throughput is billed regardless of "
                                + "usage; the actual figure depends on the RU/s set per container. Scale "
                                + "down, switch to serverless, or delete.", replicaCount, floorUsd),
                        floorUsd));
            } catch (Exception e) {
                log.warn("Error processing Cosmos DB account: {}", e.getMessage());
            }
        }
    }

    /** Resource groups containing no resources — clutter / orphaned config. */
    private void detectEmptyResourceGroups(String subscriptionId, String token, List<AzureWasteItem> result) {
        String url = ARM_BASE + "/subscriptions/" + subscriptionId
                + "/resourcegroups?api-version=2021-04-01";
        for (JsonNode rg : armList(url, token)) {
            try {
                String rgName = rg.path("name").asText("");
                if (rgName.isEmpty()) continue;
                String resUrl = ARM_BASE + "/subscriptions/" + subscriptionId
                        + "/resourceGroups/" + rgName + "/resources?api-version=2021-04-01";
                // An empty resource group is a free container.
                if (armList(resUrl, token).isEmpty()) {
                    result.add(AzureWasteItem.withNoCostImpact(
                            rg.path("id").asText(""),
                            rgName,
                            "Empty Resource Group",
                            rg.path("location").asText(""),
                            "Resource group contains no resources — safe to remove for hygiene"
                    ));
                }
            } catch (Exception e) {
                log.warn("Error processing resource group: {}", e.getMessage());
            }
        }
    }
}
