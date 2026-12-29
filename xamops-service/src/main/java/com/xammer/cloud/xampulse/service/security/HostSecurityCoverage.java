package com.xammer.cloud.xampulse.service.security;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.security.HostRuleCoverageProvider;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpHostSecurity;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpLogSourceRepository;
import com.xammer.cloud.xampulse.service.alert.HostSecuritySignals;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which hosts of an account the built-in host security rules can actually judge, so an account the rules cannot see is
 * never shown as all clear. Per host: NOT_AWS (Azure account), NOT_COVERED_T0 (collection level T0 sends no logs),
 * AGENT_NOT_REPORTING (agent not ACTIVE or gone), NO_AUTH_LOGS (no SSH, sudo, cron or user-change line in 24 hours),
 * COVERED, or UNKNOWN (the read failed). For the account: whether the IP rules can be judged (an enabled custom
 * redaction rule that masks IP addresses makes them CANNOT_JUDGE).
 *
 * <p>Cached 15 minutes per account; a result with a failed read is not cached.
 */
@Service("xpHostSecurityCoverage")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class HostSecurityCoverage implements HostRuleCoverageProvider {
    private static final Logger log = LoggerFactory.getLogger(HostSecurityCoverage.class);
    public static final String COVERED = "COVERED";
    public static final String NO_AUTH_LOGS = "NO_AUTH_LOGS";
    public static final String NOT_COVERED_T0 = "NOT_COVERED_T0";
    public static final String AGENT_NOT_REPORTING = "AGENT_NOT_REPORTING";
    public static final String NOT_AWS = "NOT_AWS";
    public static final String UNKNOWN = "UNKNOWN";
    public static final String JUDGED = "JUDGED";
    public static final String CANNOT_JUDGE = "CANNOT_JUDGE";
    public static final String IP_RULES_MASKED = "An account redaction rule masks IP addresses in logs, so SSH brute force, login after "
            + "failures and password login from the internet cannot be judged on this account.";
    static final Duration CACHE_FOR = Duration.ofMinutes(15);
    static final Duration PRESENCE_WINDOW = Duration.ofHours(24);
    static final int PRESENCE_BATCH = 100;
    static final int MAX_LISTED = 500;
    private static final int MAX_CACHED = 2_000;

    private final XpAgentRepository agents;
    private final CloudAccountRepository accounts;
    private final XpLogSourceRepository logSources;
    private final ClickHouseExecutor executor;
    private final Clock clock;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();
    private boolean rulesEnabled;

    private record Cached(XpHostSecurity.Coverage coverage, Instant at) {}

    @Autowired
    public HostSecurityCoverage(XpAgentRepository agents, CloudAccountRepository accounts, XpLogSourceRepository logSources,
                                ClickHouseExecutor executor) {
        this(agents, accounts, logSources, executor, Clock.systemUTC());
    }

    HostSecurityCoverage(XpAgentRepository agents, CloudAccountRepository accounts, XpLogSourceRepository logSources,
                         ClickHouseExecutor executor, Clock clock) {
        this.agents = agents;
        this.accounts = accounts;
        this.logSources = logSources;
        this.executor = executor;
        this.clock = clock;
    }

    @Value("${xampulse.security.host-rules.enabled:false}")
    void setRulesEnabled(boolean rulesEnabled) {
        this.rulesEnabled = rulesEnabled;
    }

    public boolean rulesEnabled() {
        return rulesEnabled;
    }

    /** The account's coverage summary for the Security Center coverage body; empty while the host rules are off. */
    @Override
    public Map<String, Object> summaryFor(Long cloudAccountId) {
        if (!rulesEnabled || cloudAccountId == null) {
            return Map.of();
        }
        XpHostSecurity.Coverage c = coverageFor(cloudAccountId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", c.status());
        out.put("ipRules", c.ipRules());
        out.put("hostCount", c.hostCount());
        out.put("coveredCount", c.coveredCount());
        out.put("notCoveredCount", c.notCoveredCount());
        out.put("unknownCount", c.unknownCount());
        out.put("message", c.message());
        return out;
    }

    /** Coverage of the host rules for one account. The caller checks access. */
    public XpHostSecurity.Coverage coverageFor(Long accountId) {
        Instant now = clock.instant();
        Cached hit = cache.get(accountId);
        if (hit != null && hit.at().plus(CACHE_FOR).isAfter(now)) {
            return hit.coverage();
        }
        boolean[] failed = {false};
        XpHostSecurity.Coverage c = compute(accountId, now, failed);
        if (!failed[0]) {
            if (cache.size() >= MAX_CACHED) {
                cache.clear();
            }
            cache.put(accountId, new Cached(c, now));
        } else {
            cache.remove(accountId);
        }
        return c;
    }

    private XpHostSecurity.Coverage compute(Long accountId, Instant now, boolean[] failed) {
        CloudAccount account = accounts.findById(accountId).orElse(null);
        boolean aws = account != null && XamPulseAccessGuard.isAws(account);
        List<XpAgent> agentRows = agents.findByCloudAccountId(accountId);
        // One row per instance; an ACTIVE, not-gone row wins over an older one.
        TreeMap<String, XpAgent> byInstance = new TreeMap<>();
        for (XpAgent a : agentRows) {
            if (a.getInstanceId() == null || a.getInstanceId().isBlank()) {
                continue;
            }
            XpAgent prev = byInstance.get(a.getInstanceId());
            if (prev == null || (!reporting(prev) && reporting(a))) {
                byInstance.put(a.getInstanceId(), a);
            }
        }
        String ipRules;
        try {
            ipRules = HostSecuritySignals.ipsMasked(logSources.findByCloudAccountId(accountId)) ? CANNOT_JUDGE : JUDGED;
        } catch (RuntimeException e) {
            log.warn("XamPulse host security coverage: log sources unreadable for account {}: {}", accountId, e.getClass().getSimpleName());
            ipRules = UNKNOWN;
            failed[0] = true;
        }
        Set<String> judgeable = aws ? HostSecuritySignals.judgeableHosts(agentRows).keySet() : Set.of();
        Set<String> present = new HashSet<>();
        boolean presenceFailed = false;
        if (!judgeable.isEmpty()) {
            List<String> ids = new ArrayList<>(judgeable);
            try {
                for (int i = 0; i < ids.size(); i += PRESENCE_BATCH) {
                    List<String> batch = List.copyOf(ids.subList(i, Math.min(ids.size(), i + PRESENCE_BATCH)));
                    QueryScope scope = new QueryScope(List.of(accountId), now.minus(PRESENCE_WINDOW), now, List.of(), batch, List.of(), List.of());
                    for (Map<String, Object> r : executor.query(builder.hostAuthPresence(scope))) {
                        String id = Rows.s(r, "instance_id");
                        if (batch.contains(id) && Rows.l(r, "c") > 0) {
                            present.add(id);
                        }
                    }
                }
            } catch (RuntimeException e) {
                log.warn("XamPulse host security coverage: auth log presence unreadable for account {}: {}", accountId, e.getClass().getSimpleName());
                presenceFailed = true;
                failed[0] = true;
            }
        }
        List<XpHostSecurity.Host> hosts = new ArrayList<>();
        int covered = 0;
        int notCovered = 0;
        int unknown = 0;
        for (XpAgent a : byInstance.values()) {
            String status;
            String message;
            if (!aws) {
                status = NOT_AWS;
                message = "Host rules run on AWS accounts only.";
            } else if ("T0".equals(a.getCollectionLevel())) {
                status = NOT_COVERED_T0;
                message = "Not covered: collection level T0 sends no logs, so the host rules cannot see this host.";
            } else if (!reporting(a)) {
                status = AGENT_NOT_REPORTING;
                message = "The agent is not reporting, so nothing is judged on this host.";
            } else if (!judgeable.contains(a.getInstanceId())) {
                status = UNKNOWN;
                message = "More hosts than the host rules check on one account; this host is not judged.";
            } else if (presenceFailed) {
                status = UNKNOWN;
                message = "Coverage could not be checked right now.";
            } else if (present.contains(a.getInstanceId())) {
                status = COVERED;
                message = "Auth logs arrive; the host rules judge this host.";
            } else {
                status = NO_AUTH_LOGS;
                message = "No SSH, sudo, cron or user-change line arrived in the last 24 hours; check that auth logs are collected.";
            }
            switch (status) {
                case COVERED -> covered++;
                case UNKNOWN -> unknown++;
                default -> notCovered++;
            }
            if (hosts.size() < MAX_LISTED) {
                hosts.add(new XpHostSecurity.Host(a.getInstanceId(), a.getRegion(), status, message));
            }
        }
        int total = byInstance.size();
        String status;
        if (total == 0) {
            status = "NO_HOSTS";
        } else if (covered == total) {
            status = JUDGED.equals(ipRules) ? COVERED : "PARTIAL";
        } else if (covered > 0) {
            status = "PARTIAL";
        } else if (notCovered > 0) {
            status = "NOT_COVERED";
        } else {
            status = UNKNOWN;
        }
        return new XpHostSecurity.Coverage(status, ipRules, CANNOT_JUDGE.equals(ipRules) ? IP_RULES_MASKED : null, total, covered,
                notCovered, unknown, message(aws, total, covered, notCovered, unknown, ipRules), now, List.copyOf(hosts));
    }

    private static boolean reporting(XpAgent a) {
        return "ACTIVE".equals(a.getState()) && a.getGoneAt() == null;
    }

    private static String message(boolean aws, int total, int covered, int notCovered, int unknown, String ipRules) {
        if (total == 0) {
            return "No host agent is installed on this account, so the host rules judge nothing.";
        }
        if (!aws) {
            return "Host rules run on AWS accounts only; no host on this account is judged.";
        }
        StringBuilder m = new StringBuilder();
        m.append(covered).append(" of ").append(total).append(total == 1 ? " host is" : " hosts are").append(" judged by the host rules.");
        if (notCovered > 0) {
            m.append(' ').append(notCovered).append(notCovered == 1 ? " host is" : " hosts are").append(" not covered.");
        }
        if (unknown > 0) {
            m.append(' ').append(unknown).append(unknown == 1 ? " host" : " hosts").append(" could not be checked.");
        }
        if (CANNOT_JUDGE.equals(ipRules)) {
            m.append(" IP-based rules cannot be judged: a redaction rule masks IP addresses.");
        } else if (UNKNOWN.equals(ipRules)) {
            m.append(" Whether IP-based rules can be judged could not be checked.");
        }
        return m.toString();
    }
}
