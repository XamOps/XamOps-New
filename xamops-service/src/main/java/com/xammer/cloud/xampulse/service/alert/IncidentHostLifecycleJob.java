package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import com.xammer.cloud.xampulse.service.setup.SetupStateMachine;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Resolves incidents whose hosts no longer exist. An EC2 host counts as gone when the inventory reports it
 * {@code terminated} (or {@code shutting-down}), or when it has been missing from a complete, fresh inventory
 * on {@link #MISSES_REQUIRED} checks in a row. Stopped hosts are left alone, because they can start again.
 * An incident is resolved only when all of its hosts are gone. Anything uncertain (stale or partial inventory,
 * no EC2 rows at all, hosts that are not EC2 instance ids, an agent that checked in recently) leaves the incident open.
 *
 * <p>An Azure VM counts as gone when {@link #MISSES_REQUIRED} complete reads in a row of its subscription's VM list
 * ({@link AzureVmDirectory#list}) do not have it. Each read counts once, however often this job sees it. A stopped or
 * deallocated VM is still listed, so it is left alone, as a stopped EC2 server is. No list, or one that is not the
 * whole subscription, changes nothing.
 *
 * <p>Every host found gone is marked on its agent ({@code gone_at}) before any incident is resolved, and the alert
 * checks skip marked hosts (see {@link ConditionEvaluator#universe}). Without that, the every-minute "Host down" check
 * reopened the resolved incident for the deleted server, with a new email, after every run of this job.
 */
@Component("xpIncidentHostLifecycleJob")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class IncidentHostLifecycleJob {
    private static final Logger log = LoggerFactory.getLogger(IncidentHostLifecycleJob.class);
    static final int MISSES_REQUIRED = 3;
    private static final Pattern INSTANCE = Pattern.compile("^i-[0-9a-f]{8,17}$");

    /** An agent that checked in this recently is on a running server, so its server is never treated as gone. */
    static final Duration RECENTLY_SEEN = Duration.ofMinutes(15);

    private final XpAccountConfigRepository configs;
    private final IncidentService incidents;
    private final InventoryProjectionService inventory;
    private final SchedulingEnvironmentConfig scheduling;
    private final XpAgentRepository agents;
    /** account -> (instance -> consecutive checks it was missing from the inventory). */
    private final Map<Long, Map<String, Integer>> misses = new ConcurrentHashMap<>();
    /** Azure only: the VM-list read each host's last counted miss came from. */
    private final Map<Long, Map<String, Instant>> azureMissReads = new ConcurrentHashMap<>();

    public IncidentHostLifecycleJob(XpAccountConfigRepository configs, IncidentService incidents,
                                    InventoryProjectionService inventory, SchedulingEnvironmentConfig scheduling,
                                    XpAgentRepository agents) {
        this.configs = configs;
        this.incidents = incidents;
        this.inventory = inventory;
        this.scheduling = scheduling;
        this.agents = agents;
    }

    private AzureVmDirectory azureVms;
    private CloudAccountRepository accounts;

    /** Present only while {@code xampulse.azure.enabled} is on; without it Azure hosts are never closed as gone. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAzure(AzureVmDirectory azureVms, CloudAccountRepository accounts) {
        this.azureVms = azureVms;
        this.accounts = accounts;
    }

    /** Several backends run side by side in production: only the one holding the lease runs this job. */
    private com.xammer.cloud.xampulse.service.platform.XpJobLeader jobLeader;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setJobLeader(com.xammer.cloud.xampulse.service.platform.XpJobLeader jobLeader) {
        this.jobLeader = jobLeader;
    }

    private boolean leads() {
        return jobLeader == null || jobLeader.isLeader();
    }

    @Scheduled(fixedDelay = 300_000, initialDelay = 240_000)
    public void tick() {
        if (!scheduling.isSchedulingEnabled() || !leads()) {
            return;
        }
        Instant now = Instant.now();
        for (XpAccountConfig cfg : configs.findAll()) {
            if (cfg.getCloudAccountId() == null || !isActive(cfg)) {
                continue;
            }
            try {
                runForAccount(cfg.getCloudAccountId(), now);
            } catch (RuntimeException e) {
                log.warn("XamPulse host-lifecycle incident check failed for account {}: {}",
                        cfg.getCloudAccountId(), e.getClass().getSimpleName());
            }
        }
    }

    int runForAccount(Long accountId, Instant now) {
        if (azureVms != null && accounts != null) {
            CloudAccount account = accounts.findById(accountId).orElse(null);
            if (XpClouds.isAzure(account)) {
                return runForAzure(account, now);
            }
        }
        List<XpIncident> unresolved = incidents.unresolvedFor(accountId);
        Set<String> hosts = new HashSet<>();
        for (XpIncident i : unresolved) {
            hosts.addAll(i.instanceIds());
        }
        hosts.removeIf(h -> h == null || !INSTANCE.matcher(h).matches());
        if (!hosts.isEmpty()) {
            // A server whose agent checked in recently is running, whatever the inventory says: never closed as gone.
            // Without this, a running server missing from the inventory would be closed, start again at its next
            // check-in and reopen its incident (with a new email) over and over.
            Instant recent = now.minus(RECENTLY_SEEN);
            for (XpAgent a : agents.findByCloudAccountId(accountId)) {
                if (a.getLastSeenAt() != null && a.getLastSeenAt().isAfter(recent)) {
                    hosts.remove(a.getInstanceId());
                }
            }
        }
        Map<String, Integer> counts = misses.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>());
        if (hosts.isEmpty()) {
            counts.clear();
            return 0;
        }
        if (!inventory.isFresh(accountId) || inventory.isPartial(accountId)) {
            return 0; // cannot tell "gone" from "not seen": change nothing, keep the miss counts as they are
        }
        Map<String, String> states = new HashMap<>();
        for (var r : inventory.flatList(accountId)) {
            if (r.getType() != null && r.getType().toUpperCase().contains("EC2") && r.getId() != null
                    && INSTANCE.matcher(r.getId()).matches()) {
                states.put(r.getId(), r.getState() == null ? "" : r.getState().trim().toLowerCase());
            }
        }
        if (states.isEmpty()) {
            return 0; // an empty read says nothing about any host
        }
        Set<String> gone = new HashSet<>();
        for (String host : hosts) {
            String state = states.get(host);
            if (state == null) {
                int n = counts.merge(host, 1, Integer::sum);
                if (n >= MISSES_REQUIRED) {
                    gone.add(host);
                }
            } else {
                counts.remove(host);
                if (isGoneState(state)) {
                    gone.add(host);
                }
            }
        }
        counts.keySet().retainAll(hosts);
        return resolveGone(accountId, gone, counts, now);
    }

    /** The Azure twin of {@link #runForAccount}: the subscription's VM list says which VMs are gone. */
    int runForAzure(CloudAccount account, Instant now) {
        Long accountId = account.getId();
        Set<String> hosts = new HashSet<>();
        for (XpIncident i : incidents.unresolvedFor(accountId)) {
            hosts.addAll(i.instanceIds());
        }
        hosts.removeIf(h -> !HostIds.isAzure(h));
        if (!hosts.isEmpty()) {
            Instant recent = now.minus(RECENTLY_SEEN);
            for (XpAgent a : agents.findByCloudAccountId(accountId)) {
                if (a.getLastSeenAt() != null && a.getLastSeenAt().isAfter(recent)) {
                    hosts.remove(a.getInstanceId());
                }
            }
        }
        Map<String, Integer> counts = misses.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>());
        if (hosts.isEmpty()) {
            counts.clear();
            return 0;
        }
        AzureVmDirectory.VmList list = azureVms.list(account);
        if (list.readAt() == null || !list.complete()) {
            return 0; // no list, or not the whole subscription: cannot tell "gone" from "not listed", change nothing
        }
        Set<String> listed = new HashSet<>();
        for (AzureVmDirectory.AzureVm vm : list.vms()) {
            if (HostIds.isGuid(vm.vmId())) {
                listed.add(HostIds.forAzureVm(vm.vmId()));
            }
        }
        // A miss counts once per read of the list: the same list asked again (it is read at most once a minute, and
        // kept while reads fail) is no new evidence, so three misses mean three reads that lacked the VM.
        Map<String, Instant> counted = azureMissReads.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>());
        Set<String> gone = new HashSet<>();
        for (String host : hosts) {
            if (listed.contains(host)) {
                counts.remove(host);
                counted.remove(host);
            } else if (!list.readAt().equals(counted.get(host))) {
                counted.put(host, list.readAt());
                if (counts.merge(host, 1, Integer::sum) >= MISSES_REQUIRED) {
                    gone.add(host);
                }
            }
        }
        counts.keySet().retainAll(hosts);
        counted.keySet().retainAll(hosts);
        gone.forEach(counted::remove);
        return resolveGone(accountId, gone, counts, now);
    }

    private int resolveGone(Long accountId, Set<String> gone, Map<String, Integer> counts, Instant now) {
        if (gone.isEmpty()) {
            return 0;
        }
        // Marked before the incidents are resolved: the alert checks stop watching these servers, so a resolved
        // incident is not reopened (with a new email) the next minute. If marking fails, nothing is resolved either.
        agents.markGone(accountId, gone, now);
        gone.forEach(counts::remove);
        int resolved = incidents.autoResolveGoneHosts(accountId, gone, now);
        if (resolved > 0) {
            log.info("XamPulse auto-resolved {} incident(s) for terminated hosts in account {}", resolved, accountId);
        }
        return resolved;
    }

    /** An EC2 state that means the server is gone for good (stopped is not: it can start again). */
    public static boolean isGoneState(String state) {
        return "terminated".equals(state) || "shutting-down".equals(state);
    }

    private static boolean isActive(XpAccountConfig cfg) {
        XpAccountState state = SetupStateMachine.parse(cfg.getState());
        return state == XpAccountState.CONNECTED || state == XpAccountState.DEGRADED;
    }
}
