package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.ResourceDto;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAgentInfo;
import com.xammer.cloud.xampulse.dto.XpInstanceCandidate;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.InstanceInformation;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * EC2 instances an account could observe, grouped by region. Reads the existing inventory plane (honouring
 * {@code isFresh}) and falls back to a live describe through the connection role when the plane is stale. Adds
 * the SSM-managed flag, whether the plan covers the instance, and the agent's last-seen state. For an Azure account the
 * candidates are the subscription's VMs as Azure lists them ({@link AzureVmDirectory}), with host ids {@code az-<vmId>}.
 */
@Service("xpInstanceCandidateService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class InstanceCandidateService {

    private static final Logger log = LoggerFactory.getLogger(InstanceCandidateService.class);
    private static final String EC2 = "EC2 Instance";
    private static final String SSM = "SSM Managed Instance";
    private static final ObjectMapper JSON = new ObjectMapper();
    /** An agent that has not reported for this long is STALE. Heartbeats are every 30 s. */
    public static final Duration STALE_AFTER = Duration.ofMinutes(5);

    /** Raw instance as seen by inventory or a live describe. */
    public record Seen(String instanceId, String name, String region, String state, Map<String, String> tags, String platform) {}

    public record Snapshot(List<Seen> instances, Set<String> ssmManaged,
                           Set<String> ssmCompleteRegions, boolean live) {}

    private final InventoryProjectionService inventory;
    private final AwsClientProvider aws;
    private final XpAgentRepository agents;
    private final XpAccountRegionRepository regions;

    private AzureVmDirectory azureVms;

    /** Present only while {@code xampulse.azure.enabled} is on. */
    @Autowired(required = false)
    public void setAzureVms(AzureVmDirectory azureVms) {
        this.azureVms = azureVms;
    }

    public InstanceCandidateService(InventoryProjectionService inventory, AwsClientProvider aws, XpAgentRepository agents,
                                    XpAccountRegionRepository regions) {
        this.inventory = inventory;
        this.aws = aws;
        this.agents = agents;
        this.regions = regions;
    }

    /** Inventory first; live describe only when the plane is not fresh. */
    /** One instance as the inventory plane knows it, for scope checks. Cached for a minute; no live fallback. */
    public record Lookup(Seen seen, boolean ssmManaged) {}

    private final com.github.benmanes.caffeine.cache.Cache<Long, Snapshot> inventoryCache =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(60)).maximumSize(2000).build();

    /** Empty when the inventory plane does not know the instance (yet). */
    public java.util.Optional<Lookup> inventoryLookup(Long accountId, String instanceId) {
        Snapshot s = inventoryCache.get(accountId, id -> {
            List<Seen> seen = new ArrayList<>();
            for (ResourceDto r : inventory.byType(id, EC2)) {
                Map<String, String> d = r.getDetails() == null ? Map.of() : r.getDetails();
                seen.add(new Seen(r.getId(), r.getName() == null ? r.getId() : r.getName(), r.getRegion(), r.getState(), d, null));
            }
            Set<String> ssm = new HashSet<>();
            for (ResourceDto r : inventory.byType(id, SSM)) {
                ssm.add(r.getId());
            }
            return new Snapshot(seen, ssm, completeRegions(seen), false);
        });
        return s.instances().stream().filter(i -> i.instanceId().equals(instanceId)).findFirst()
                .map(i -> new Lookup(i, s.ssmManaged().contains(instanceId)));
    }

    /** Direct AWS lookups allowed per connected account per minute (the desired-state endpoint is public). */
    static final int LIVE_LOOKUPS_PER_MINUTE = 30;

    private final com.github.benmanes.caffeine.cache.Cache<String, java.util.Optional<Lookup>> liveLookups =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(5)).maximumSize(5000).build();
    private final com.github.benmanes.caffeine.cache.Cache<Long, java.util.concurrent.atomic.AtomicInteger> liveBudget =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(1)).maximumSize(10_000).build();

    /**
     * One instance straight from AWS, for when the inventory has not caught up: Resource Explorer can take a long
     * while to show a new instance (an Auto Scaling group scaling out) or a tag that was just added, and tag targeting
     * should not wait for it. Answers are cached for five minutes, and an account gets at most
     * {@link #LIVE_LOOKUPS_PER_MINUTE} lookups a minute, so made-up instance ids cannot drive calls into the
     * customer's account. Empty when the instance is not in that region, the budget is spent or AWS refuses.
     */
    public java.util.Optional<Lookup> liveLookup(CloudAccount account, String instanceId, String region, boolean needSsmState) {
        String key = account.getId() + "|" + region + "|" + instanceId;
        java.util.Optional<Lookup> cached = liveLookups.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        if (liveBudget.get(account.getId(), k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet() > LIVE_LOOKUPS_PER_MINUTE) {
            return java.util.Optional.empty(); // not cached: the next run after the minute asks again
        }
        java.util.Optional<Lookup> out = java.util.Optional.empty();
        try {
            Ec2Client ec2 = aws.getEc2Client(account, region);
            for (Reservation res : ec2.describeInstances(r -> r.instanceIds(instanceId)).reservations()) {
                for (Instance i : res.instances()) {
                    Map<String, String> tags = new HashMap<>();
                    i.tags().forEach(t -> tags.put(t.key(), t.value()));
                    Seen seen = new Seen(i.instanceId(), tags.getOrDefault("Name", i.instanceId()), region,
                            i.state() == null ? "unknown" : i.state().nameAsString(), tags,
                            i.platformAsString() != null && i.platformAsString().equalsIgnoreCase("windows") ? "WINDOWS" : "LINUX");
                    boolean managed = false;
                    if (needSsmState) {
                        SsmClient s = aws.getSsmClient(account, region);
                        managed = s.describeInstanceInformation(r -> r.filters(software.amazon.awssdk.services.ssm.model.InstanceInformationStringFilter
                                        .builder().key("InstanceIds").values(instanceId).build()))
                                .instanceInformationList().stream()
                                .anyMatch(info -> info.pingStatus() == software.amazon.awssdk.services.ssm.model.PingStatus.ONLINE);
                    }
                    out = java.util.Optional.of(new Lookup(seen, managed));
                }
            }
        } catch (RuntimeException e) {
            // Not in this region (InvalidInstanceID.NotFound), or the role may not describe it: not covered here.
            log.debug("XamPulse live lookup of {} in {} for account {}: {}", instanceId, region, account.getId(), e.toString());
        }
        liveLookups.put(key, out);
        return out;
    }

    public Snapshot snapshot(CloudAccount account) {
        Long id = account.getId();
        if (inventory.isFresh(id)) {
            List<Seen> seen = new ArrayList<>();
            for (ResourceDto r : inventory.byType(id, EC2)) {
                Map<String, String> d = r.getDetails() == null ? Map.of() : r.getDetails();
                seen.add(new Seen(r.getId(), r.getName() == null ? r.getId() : r.getName(), r.getRegion(), r.getState(), d, null));
            }
            Set<String> ssm = new HashSet<>();
            for (ResourceDto r : inventory.byType(id, SSM)) {
                ssm.add(r.getId());
            }
            return new Snapshot(seen, ssm, completeRegions(seen), false);
        }
        return live(account);
    }

    private Snapshot live(CloudAccount account) {
        List<Seen> seen = new ArrayList<>();
        Set<String> ssm = new HashSet<>();
        Set<String> ssmCompleteRegions = new HashSet<>();
        List<String> regionNames = new ArrayList<>();
        try {
            Ec2Client ec2 = aws.getEc2Client(account, "us-east-1");
            ec2.describeRegions().regions().forEach(r -> regionNames.add(r.regionName()));
        } catch (RuntimeException e) {
            log.warn("XamPulse live instance listing: could not list regions for account {}: {}", account.getId(), e.toString());
        }
        for (String region : regionNames) {
            try {
                Ec2Client ec2 = aws.getEc2Client(account, region);
                for (Reservation res : ec2.describeInstancesPaginator().reservations()) {
                    for (Instance i : res.instances()) {
                        Map<String, String> tags = new HashMap<>();
                        i.tags().forEach(t -> tags.put(t.key(), t.value()));
                        seen.add(new Seen(i.instanceId(), tags.getOrDefault("Name", i.instanceId()), region,
                                i.state() == null ? "unknown" : i.state().nameAsString(), tags,
                                i.platformAsString() != null && i.platformAsString().equalsIgnoreCase("windows") ? "WINDOWS" : "LINUX"));
                    }
                }
            } catch (RuntimeException e) {
                // A region that is disabled or denied must not hide the others.
                log.debug("XamPulse live EC2 listing skipped region {} for account {}: {}", region, account.getId(), e.toString());
                continue;
            }
            try {
                SsmClient s = aws.getSsmClient(account, region);
                for (InstanceInformation info : s.describeInstanceInformationPaginator().instanceInformationList()) {
                    // Registered is not enough: a node in ConnectionLost/Inactive never runs the association, so it
                    // must not be offered as installable (State Manager then reports "Success" with zero targets).
                    if (info.pingStatus() == software.amazon.awssdk.services.ssm.model.PingStatus.ONLINE) {
                        ssm.add(info.instanceId());
                    }
                }
                ssmCompleteRegions.add(region);
            } catch (RuntimeException e) {
                // EC2 discovery succeeded, but SSM eligibility is unknown. The SDK interceptor records permission gaps.
                log.debug("XamPulse live SSM listing incomplete in region {} for account {}: {}", region, account.getId(), e.toString());
            }
        }
        return new Snapshot(seen, ssm, ssmCompleteRegions, true);
    }

    private static Set<String> completeRegions(List<Seen> seen) {
        Set<String> regions = new HashSet<>();
        seen.stream().map(Seen::region).filter(java.util.Objects::nonNull).forEach(regions::add);
        return regions;
    }

    public List<String> activeRegions(Snapshot s) {
        TreeSet<String> out = new TreeSet<>();
        s.instances().forEach(i -> {
            if (i.region() != null) {
                out.add(i.region());
            }
        });
        return List.copyOf(out);
    }

    /** All candidates for an account with scope and agent state, sorted by region then name. */
    public List<XpInstanceCandidate> candidates(CloudAccount account) {
        if (XpClouds.isAzure(account)) {
            return azureCandidates(account);
        }
        Snapshot s = snapshot(account);
        Map<String, XpAgent> agentById = new HashMap<>();
        agents.findByCloudAccountId(account.getId()).forEach(a -> agentById.put(a.getInstanceId(), a));
        Map<String, XpAccountRegion> regionRows = new HashMap<>();
        regions.findByCloudAccountId(account.getId()).forEach(r -> regionRows.put(r.getRegion(), r));
        List<XpInstanceCandidate> out = new ArrayList<>();
        for (Seen i : s.instances()) {
            XpAgent a = agentById.get(i.instanceId());
            Boolean managed = s.ssmCompleteRegions().contains(i.region())
                    ? s.ssmManaged().contains(i.instanceId()) : null;
            out.add(new XpInstanceCandidate(i.instanceId(), i.name(), i.region(), i.platform(), i.state(), i.tags(),
                    managed, inScope(regionRows.get(i.region()), i, Boolean.TRUE.equals(managed)), a == null || a.getCollectionLevel() == null ? "T1" : a.getCollectionLevel(),
                    agentInfo(a, Instant.now())));
        }
        out.sort(Comparator.comparing(XpInstanceCandidate::region, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(XpInstanceCandidate::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)));
        return out;
    }

    /**
     * The subscription's VMs as last listed, never read on this thread (empty until the first list arrives, and while
     * Azure is off). The state is the VM's power state ({@code running}, {@code stopped}, {@code deallocated}, ...),
     * {@code unknown} when Azure did not say. Systems Manager does not apply, so {@code ssmManaged} is null.
     */
    private List<XpInstanceCandidate> azureCandidates(CloudAccount account) {
        if (azureVms == null) {
            return List.of();
        }
        Map<String, XpAgent> agentById = new HashMap<>();
        agents.findByCloudAccountId(account.getId()).forEach(a -> agentById.put(a.getInstanceId(), a));
        Map<String, XpAccountRegion> regionRows = new HashMap<>();
        regions.findByCloudAccountId(account.getId()).forEach(r -> regionRows.put(r.getRegion(), r));
        Instant now = Instant.now();
        List<XpInstanceCandidate> out = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        for (AzureVmDirectory.AzureVm vm : azureVms.list(account).vms()) {
            if (!HostIds.isGuid(vm.vmId())) {
                continue;
            }
            String hostId = HostIds.forAzureVm(vm.vmId());
            listed.add(hostId);
            XpAgent a = agentById.get(hostId);
            Seen seen = new Seen(hostId, vm.name() == null ? hostId : vm.name(), vm.location(),
                    vm.powerState() == null ? "unknown" : vm.powerState(), vm.tags(), azurePlatform(vm.osType()));
            out.add(new XpInstanceCandidate(hostId, seen.name(), seen.region(), seen.platform(), seen.state(), seen.tags(),
                    null, inScope(regionRows.get(vm.location()), seen, false), levelOf(a), agentInfo(a, now)));
        }
        // VMs the plan names or that have an agent, but that the list does not show (not read yet, the read failing, or
        // the VM deleted in Azure): still rows, so Agents shows them and their collection level can be changed.
        TreeMap<String, String> unlisted = new TreeMap<>();
        for (XpAccountRegion row : regionRows.values()) {
            for (String id : targetIds(row)) {
                if (HostIds.isAzure(id) && !listed.contains(id)) {
                    unlisted.put(id, row.getRegion());
                }
            }
        }
        agentById.forEach((id, a) -> {
            if (HostIds.isAzure(id) && !listed.contains(id)) {
                unlisted.putIfAbsent(id, a.getRegion());
            }
        });
        unlisted.forEach((hostId, location) -> {
            XpAgent a = agentById.get(hostId);
            Seen seen = new Seen(hostId, hostId, location, "unknown", Map.of(), null);
            out.add(new XpInstanceCandidate(hostId, hostId, location, null, "unknown", Map.of(), null,
                    inScope(regionRows.get(location), seen, false), levelOf(a), agentInfo(a, now)));
        });
        return out; // listed VMs by location, then name; the unlisted ones after them, by id
    }

    private static String levelOf(XpAgent a) {
        return a == null || a.getCollectionLevel() == null ? "T1" : a.getCollectionLevel();
    }

    /** LINUX or WINDOWS from Azure's osType; null when Azure did not say. */
    static String azurePlatform(String osType) {
        if (osType == null) {
            return null;
        }
        return "windows".equalsIgnoreCase(osType) ? "WINDOWS" : "linux".equalsIgnoreCase(osType) ? "LINUX" : null;
    }

    /** Whether the plan on this region row covers the instance. */
    public static boolean inScope(XpAccountRegion row, Seen i, boolean ssmManaged) {
        if (row == null) {
            return false;
        }
        switch (String.valueOf(row.getTargetMode())) {
            case "ALL_MANAGED":
                return ssmManaged;
            case "TAG":
                // Tagged, or added by id next to the tag rule.
                if (targetIds(row).contains(i.instanceId())) {
                    return true;
                }
                return row.getObserveTagKey() != null && i.tags() != null
                        && i.tags().containsKey(row.getObserveTagKey())
                        && (row.getObserveTagValue() == null || row.getObserveTagValue().isEmpty()
                        || row.getObserveTagValue().equals(i.tags().get(row.getObserveTagKey())));
            default:
                return targetIds(row).contains(i.instanceId());
        }
    }

    public static Set<String> targetIds(XpAccountRegion row) {
        String json = row.getTargetInstanceIdsJson();
        if (json == null || json.isBlank()) {
            return Set.of();
        }
        try {
            List<String> ids = JSON.readValue(json, new TypeReference<List<String>>() {});
            return new HashSet<>(ids);
        } catch (Exception e) {
            return Set.of();
        }
    }

    public static XpAgentInfo agentInfo(XpAgent a, Instant now) {
        if (a == null) {
            return new XpAgentInfo(null, null, "NONE");
        }
        String status;
        if ("REVOKED".equals(a.getState())) {
            status = "REVOKED";
        } else if ("PAUSED".equals(a.getState())) {
            status = "NONE"; // collection switched off by an admin; the contract has no PAUSED value
        } else if (a.getLastSeenAt() == null) {
            status = "PENDING";
        } else if (Duration.between(a.getLastSeenAt(), now).compareTo(STALE_AFTER) > 0) {
            status = "STALE";
        } else {
            status = "ACTIVE";
        }
        return new XpAgentInfo(a.getAgentVersion(), a.getLastSeenAt(), status, tracingOf(a.getInstallJson()), installOf(a.getInstallJson()));
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper INSTALL_JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    static XpAgentInfo.Tracing tracingOf(String json) {
        com.fasterxml.jackson.databind.JsonNode n = installNode(json);
        String state = n == null ? "" : n.path("tracer").asText("");
        return state.isEmpty() ? null : new XpAgentInfo.Tracing(state, emptyToNull(n.path("tracerReason").asText("")));
    }

    static XpAgentInfo.Install installOf(String json) {
        com.fasterxml.jackson.databind.JsonNode n = installNode(json);
        if (n == null || n.path("result").asText("").isEmpty()) {
            return null;
        }
        Instant at = null;
        try {
            at = n.hasNonNull("at") ? Instant.parse(n.get("at").asText()) : null;
        } catch (java.time.format.DateTimeParseException ignored) {
            // shown without a time
        }
        return new XpAgentInfo.Install(emptyToNull(n.path("release").asText("")), n.get("result").asText(), emptyToNull(n.path("detail").asText("")), at);
    }

    private static com.fasterxml.jackson.databind.JsonNode installNode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return INSTALL_JSON.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return null;
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() || "null".equals(s) ? null : s;
    }
}
