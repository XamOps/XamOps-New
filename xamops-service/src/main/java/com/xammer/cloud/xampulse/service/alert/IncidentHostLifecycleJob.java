package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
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

    public IncidentHostLifecycleJob(XpAccountConfigRepository configs, IncidentService incidents,
                                    InventoryProjectionService inventory, SchedulingEnvironmentConfig scheduling,
                                    XpAgentRepository agents) {
        this.configs = configs;
        this.incidents = incidents;
        this.inventory = inventory;
        this.scheduling = scheduling;
        this.agents = agents;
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
                if (state.equals("terminated") || state.equals("shutting-down")) {
                    gone.add(host);
                }
            }
        }
        counts.keySet().retainAll(hosts);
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

    private static boolean isActive(XpAccountConfig cfg) {
        XpAccountState state = SetupStateMachine.parse(cfg.getState());
        return state == XpAccountState.CONNECTED || state == XpAccountState.DEGRADED;
    }
}
