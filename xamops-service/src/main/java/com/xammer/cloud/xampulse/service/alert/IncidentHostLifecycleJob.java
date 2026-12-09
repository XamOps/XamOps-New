package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.service.setup.SetupStateMachine;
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
 * no EC2 rows at all, hosts that are not EC2 instance ids) leaves the incident open.
 */
@Component("xpIncidentHostLifecycleJob")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class IncidentHostLifecycleJob {
    private static final Logger log = LoggerFactory.getLogger(IncidentHostLifecycleJob.class);
    static final int MISSES_REQUIRED = 3;
    private static final Pattern INSTANCE = Pattern.compile("^i-[0-9a-f]{8,17}$");

    private final XpAccountConfigRepository configs;
    private final IncidentService incidents;
    private final InventoryProjectionService inventory;
    private final SchedulingEnvironmentConfig scheduling;
    /** account -> (instance -> consecutive checks it was missing from the inventory). */
    private final Map<Long, Map<String, Integer>> misses = new ConcurrentHashMap<>();

    public IncidentHostLifecycleJob(XpAccountConfigRepository configs, IncidentService incidents,
                                    InventoryProjectionService inventory, SchedulingEnvironmentConfig scheduling) {
        this.configs = configs;
        this.incidents = incidents;
        this.inventory = inventory;
        this.scheduling = scheduling;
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
        List<XpIncident> unresolved = incidents.unresolvedFor(accountId);
        Set<String> hosts = new HashSet<>();
        for (XpIncident i : unresolved) {
            hosts.addAll(i.instanceIds());
        }
        hosts.removeIf(h -> h == null || !INSTANCE.matcher(h).matches());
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
                if (state.equals("terminated") || state.equals("shutting-down")) {
                    gone.add(host);
                }
            }
        }
        counts.keySet().retainAll(hosts);
        int resolved = incidents.autoResolveGoneHosts(accountId, gone, now);
        if (resolved > 0) {
            log.info("XamPulse auto-resolved {} incident(s) for terminated hosts in account {}", resolved, accountId);
        }
        return resolved;
    }

    private static boolean isActive(XpAccountConfig cfg) {
        XpAccountState state = SetupStateMachine.parse(cfg.getState());
        return state == XpAccountState.CONNECTED || state == XpAccountState.DEGRADED;
    }
}
