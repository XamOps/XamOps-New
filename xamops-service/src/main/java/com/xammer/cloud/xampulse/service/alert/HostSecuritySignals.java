package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.security.HostFinding;
import com.xammer.cloud.service.security.SecurityFindingIngestService;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpHostSecurityRun;
import com.xammer.cloud.xampulse.domain.XpLogSource;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.dto.XpLogSourceView;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpHostSecurityRunRepository;
import com.xammer.cloud.xampulse.repository.XpLogSourceRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import com.xammer.cloud.xampulse.service.security.HostSecurityAllowListService;
import com.xammer.cloud.xampulse.service.setup.LogSourceService;
import com.xammer.cloud.xampulse.service.setup.SetupStateMachine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
/**
 * Built-in host security rules over the auth logs the agent already collects (T1 and T2: auth.log, secure, syslog,
 * messages, journald). Run each minute by {@link AlertEvaluator} after the predefined alerts. Each hit is written as a
 * Security Center finding (source {@code XAMOPS_HOST}), one per host, rule and source IP or user, updated rather than
 * repeated, so it reaches incidents through the same path as every other security finding.
 *
 * <p>Rules: SSH brute force (20 failures from one IP in 10 minutes, HIGH; or 100 from at least 10 IPs, HIGH), login
 * after failures (a login from an IP with 5 failures in the hour before, CRITICAL), root SSH login (HIGH), password
 * login from the internet (MEDIUM), new local user (HIGH, never {@code ssm-user}), added to sudo/wheel/admin/docker
 * (HIGH), crontab replaced (MEDIUM).
 *
 * <p>Log text is untrusted: no value from a line is put in SQL, and finding text is a fixed template filled only with
 * the instance id, a validated IP, a validated user name, a group from the fixed set and counts.
 */
@Service("xpHostSecuritySignals")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class HostSecuritySignals {
    private static final Logger log = LoggerFactory.getLogger(HostSecuritySignals.class);
    public static final String SSH_BRUTE_FORCE = "ssh-brute-force";
    public static final String SSH_BRUTE_FORCE_DISTRIBUTED = "ssh-brute-force-distributed";
    public static final String SSH_LOGIN_AFTER_FAILURES = "ssh-login-after-failures";
    public static final String SSH_ROOT_LOGIN = "ssh-root-login";
    public static final String SSH_PASSWORD_LOGIN_INTERNET = "ssh-password-login-internet";
    public static final String LOCAL_USER_CREATED = "local-user-created";
    public static final String ADMIN_GROUP_ADDED = "admin-group-added";
    public static final String CRONTAB_REPLACED = "crontab-replaced";
    /** Every rule key, in the order the coverage and the UI list them. */
    public static final List<String> RULE_KEYS = List.of(SSH_BRUTE_FORCE, SSH_BRUTE_FORCE_DISTRIBUTED, SSH_LOGIN_AFTER_FAILURES,
            SSH_ROOT_LOGIN, SSH_PASSWORD_LOGIN_INTERNET, LOCAL_USER_CREATED, ADMIN_GROUP_ADDED, CRONTAB_REPLACED);
    /** The rules that need the source IP; skipped for an account whose redaction masks IPs. */
    public static final List<String> IP_RULE_KEYS = List.of(SSH_BRUTE_FORCE, SSH_BRUTE_FORCE_DISTRIBUTED, SSH_LOGIN_AFTER_FAILURES,
            SSH_PASSWORD_LOGIN_INTERNET);
    static final int MAX_HOSTS = 500;
    static final int BATCH = 25;
    static final int MAX_FINDINGS = 200;
    static final int FAILURE_LIMIT = 10_000;
    static final int EVENT_LIMIT = 2_000;
    static final Duration FAILURE_READ = Duration.ofMinutes(75);
    static final Duration EVENT_READ = Duration.ofMinutes(15);
    static final Duration BEFORE_LOGIN = Duration.ofMinutes(60);
    static final int BURST_MINUTES = 10;
    static final long PER_IP = 20;
    static final long DISTRIBUTED_TOTAL = 100;
    static final int DISTRIBUTED_IPS = 10;
    static final long FAILURES_BEFORE_LOGIN = 5;
    static final String SSM_USER = "ssm-user";
    /** The reads a run can fail on, as stored in {@code xp_host_security_run.failed_reads}. */
    public static final String READ_FAILURES = "failures";
    public static final String READ_EVENTS = "events";
    /** The run itself failed (outside the two reads, e.g. writing the findings). */
    public static final String READ_RUN = "run";
    private static final String UNSAFE_USER = "a user whose name has unexpected characters";
    private final ClickHouseExecutor executor;
    private final XpAccountConfigRepository configs;
    private final XpAgentRepository agents;
    private final CloudAccountRepository accounts;
    private final XpLogSourceRepository logSources;
    private final HostSecurityAllowListService allowLists;
    private final SecurityFindingIngestService ingest;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    /** Where each account's latest run outcome is kept for coverage; optional so a slice without JPA still runs the rules. */
    private XpHostSecurityRunRepository runs;
    private boolean rulesEnabled;
    private boolean notificationsEnabled;
    public HostSecuritySignals(ClickHouseExecutor executor, XpAccountConfigRepository configs, XpAgentRepository agents,
                               CloudAccountRepository accounts, XpLogSourceRepository logSources,
                               HostSecurityAllowListService allowLists, SecurityFindingIngestService ingest) {
        this.executor = executor;
        this.configs = configs;
        this.agents = agents;
        this.accounts = accounts;
        this.logSources = logSources;
        this.allowLists = allowLists;
        this.ingest = ingest;
    }
    @Value("${xampulse.security.host-rules.enabled:false}")
    void setRulesEnabled(boolean rulesEnabled) {
        this.rulesEnabled = rulesEnabled;
    }
    /** Off (the observe period): findings are saved as already notified, so nothing is emailed or pushed for them. */
    @Value("${xampulse.security.host-rules.notifications.enabled:false}")
    void setNotificationsEnabled(boolean notificationsEnabled) {
        this.notificationsEnabled = notificationsEnabled;
    }
    @Autowired(required = false)
    void setRuns(XpHostSecurityRunRepository runs) {
        this.runs = runs;
    }
    public boolean rulesEnabled() {
        return rulesEnabled;
    }
    /** Every connected AWS account, each in its own try/catch; nothing is read while the rules flag is off. */
    public void evaluateAll(Instant now) {
        if (!rulesEnabled) {
            return;
        }
        for (XpAccountConfig config : configs.findAll()) {
            if (config.getCloudAccountId() == null || !active(config)) {
                continue;
            }
            try {
                evaluateAccount(config.getCloudAccountId(), now);
            } catch (RuntimeException e) {
                log.warn("XamPulse host security rules failed for account {}: {}", config.getCloudAccountId(), e.getClass().getSimpleName());
                recordRun(config.getCloudAccountId(), now, Set.of(READ_RUN), e);
            }
        }
    }
    private static boolean active(XpAccountConfig config) {
        XpAccountState state = SetupStateMachine.parse(config.getState());
        return state == XpAccountState.CONNECTED || state == XpAccountState.DEGRADED;
    }
    void evaluateAccount(Long accountId, Instant now) {
        CloudAccount account = accounts.findById(accountId).orElse(null);
        if (account == null || !XamPulseAccessGuard.isAws(account)) {
            return; // findings need an AWS account id; Azure hosts are reported as not covered
        }
        Map<String, String> hosts = judgeableHosts(agents.findByCloudAccountId(accountId));
        if (hosts.isEmpty()) {
            return;
        }
        HostSecurityAllowListService.AllowList allow = allowLists.matcher(accountId);
        boolean masked = ipsMasked(logSources.findByCloudAccountId(accountId));
        List<String> ids = new ArrayList<>(hosts.keySet());
        List<HostFinding> found = new ArrayList<>();
        Set<String> failedReads = new LinkedHashSet<>();
        RuntimeException firstError = null;
        for (int i = 0; i < ids.size(); i += BATCH) {
            List<String> batchIds = ids.subList(i, Math.min(ids.size(), i + BATCH));
            Map<String, String> batch = new LinkedHashMap<>();
            batchIds.forEach(id -> batch.put(id, hosts.get(id)));
            // Each read on its own: a failing failures read must not stop the user, group and crontab rules, and the
            // other way round. A failed read judges nothing from it and is recorded for coverage.
            List<Map<String, Object>> failures = List.of();
            if (!masked) {
                try {
                    failures = executor.query(builder.hostSshFailures(scope(accountId, now.minus(FAILURE_READ), now, batchIds), FAILURE_LIMIT));
                } catch (RuntimeException e) {
                    log.warn("XamPulse host security rules failed for account {} (SSH failures read): {}", accountId, e.getClass().getSimpleName());
                    failedReads.add(READ_FAILURES);
                    firstError = firstError == null ? e : firstError;
                }
            }
            List<Map<String, Object>> events = List.of();
            try {
                events = executor.query(builder.hostAuthEvents(scope(accountId, now.minus(EVENT_READ), now, batchIds), EVENT_LIMIT));
            } catch (RuntimeException e) {
                log.warn("XamPulse host security rules failed for account {} (auth events read): {}", accountId, e.getClass().getSimpleName());
                failedReads.add(READ_EVENTS);
                firstError = firstError == null ? e : firstError;
            }
            found.addAll(judge(batch, failures, events, allow, masked, now));
        }
        found.sort(Comparator.comparingInt(f -> severityRank(f.severity())));
        if (found.size() > MAX_FINDINGS) {
            log.warn("XamPulse host security rules for account {}: {} hits, only the first {} written", accountId, found.size(), MAX_FINDINGS);
            found = found.subList(0, MAX_FINDINGS);
        }
        for (HostFinding f : found) {
            ingest.ingestHostFinding(account, f, !notificationsEnabled);
        }
        recordRun(accountId, now, failedReads, firstError);
    }
    /**
     * Keeps the account's latest run outcome for coverage: the time, which reads failed and the short exception class.
     * Never throws: a failed write only means coverage shows the run as not finished recently.
     */
    void recordRun(Long accountId, Instant now, Set<String> failedReads, RuntimeException error) {
        if (runs == null || accountId == null) {
            return;
        }
        try {
            XpHostSecurityRun run = runs.findById(accountId).orElseGet(XpHostSecurityRun::new);
            run.setCloudAccountId(accountId);
            run.setLastRunAt(now);
            if (failedReads == null || failedReads.isEmpty()) {
                run.setLastOkAt(now);
                run.setFailedReads(null);
                run.setReason(null);
            } else {
                run.setFailedReads(clip(String.join(",", failedReads), 64));
                run.setReason(error == null ? null : clip(error.getClass().getSimpleName(), 64));
            }
            runs.save(run);
        } catch (RuntimeException e) {
            log.warn("XamPulse host security rules: run outcome not saved for account {}: {}", accountId, e.getClass().getSimpleName());
        }
    }
    private static String clip(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }
    private static QueryScope scope(Long accountId, Instant from, Instant to, List<String> instanceIds) {
        return new QueryScope(List.of(accountId), from, to, List.of(), List.copyOf(instanceIds), List.of(), List.of());
    }
    /**
     * The hosts that send auth logs and can be judged, instance id to region: agent ACTIVE, not gone, instance id set,
     * collection level not T0 (none means T1). Sorted, at most 500.
     */
    public static Map<String, String> judgeableHosts(List<XpAgent> agentRows) {
        TreeMap<String, String> out = new TreeMap<>();
        for (XpAgent a : agentRows) {
            if ("ACTIVE".equals(a.getState()) && a.getGoneAt() == null && a.getInstanceId() != null && !a.getInstanceId().isBlank()
                    && !"T0".equals(a.getCollectionLevel())) {
                out.putIfAbsent(a.getInstanceId(), a.getRegion());
            }
        }
        Map<String, String> capped = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : out.entrySet()) {
            if (capped.size() >= MAX_HOSTS) {
                break;
            }
            capped.put(e.getKey(), e.getValue());
        }
        return capped;
    }
    /** Whether an enabled log source of the account has a custom redaction rule that masks IP addresses. */
    public static boolean ipsMasked(List<XpLogSource> sources) {
        List<String> patterns = new ArrayList<>();
        for (XpLogSource s : sources) {
            if (!s.isEnabled()) {
                continue;
            }
            for (XpLogSourceView.RedactionRule r : LogSourceService.toView(s).redaction()) {
                patterns.add(r.pattern());
            }
        }
        return HostAuthPatterns.maskIps(patterns);
    }
    private static int severityRank(String severity) {
        return switch (severity) {
            case "CRITICAL" -> 0;
            case "HIGH" -> 1;
            default -> 2;
        };
    }
    // ---- judging (static, over rows, so tests feed rows directly) ----
    /** Per IP: failures per source and minute. */
    private static final class IpFailures {
        final Map<String, TreeMap<Long, Long>> bySource = new LinkedHashMap<>();
        void add(String source, long minuteMs, long c) {
            bySource.computeIfAbsent(source, k -> new TreeMap<>()).merge(minuteMs, c, Long::sum);
        }
        /** Failures in minutes [fromMs, toMs], the larger of the per-source counts (journald and file copy the same lines). */
        long count(long fromMs, long toMs) {
            long best = 0;
            for (TreeMap<Long, Long> minutes : bySource.values()) {
                long sum = 0;
                for (long c : minutes.subMap(fromMs, true, toMs, true).values()) {
                    sum += c;
                }
                best = Math.max(best, sum);
            }
            return best;
        }
        /** The newest minute with a failure in [fromMs, toMs], or -1. */
        long lastMinute(long fromMs, long toMs) {
            long last = -1;
            for (TreeMap<Long, Long> minutes : bySource.values()) {
                Long k = minutes.floorKey(toMs);
                if (k != null && k >= fromMs) {
                    last = Math.max(last, k);
                }
            }
            return last;
        }
    }
    /**
     * The findings for one batch of hosts ({@code hosts}: instance id to region) from rows of
     * {@link TenantScopedQueryBuilder#hostSshFailures} and {@link TenantScopedQueryBuilder#hostAuthEvents}. A row whose
     * host is not in the batch is dropped. {@code ipsMasked}: the account's redaction masks IPs, so the IP rules are not
     * judged. One finding per host, rule and subject, with the newest evidence.
     */
    static List<HostFinding> judge(Map<String, String> hosts, List<Map<String, Object>> failureRows, List<Map<String, Object>> eventRows,
                                   HostSecurityAllowListService.AllowList allow, boolean ipsMasked, Instant now) {
        HostSecurityAllowListService.AllowList allowed = allow == null ? HostSecurityAllowListService.AllowList.EMPTY : allow;
        Map<String, Map<String, IpFailures>> failures = new LinkedHashMap<>(); // host -> ip -> counts
        if (!ipsMasked) {
            for (Map<String, Object> r : failureRows) {
                String host = Rows.s(r, "instance_id");
                String ip = Rows.s(r, "ip");
                if (!hosts.containsKey(host) || !HostAuthPatterns.validIp(ip)) {
                    continue;
                }
                failures.computeIfAbsent(host, k -> new LinkedHashMap<>()).computeIfAbsent(ip, k -> new IpFailures())
                        .add(Rows.s(r, "source"), Rows.l(r, "minute_ms"), Rows.l(r, "c"));
            }
        }
        Map<String, HostFinding> out = new LinkedHashMap<>();
        long nowMinute = now.truncatedTo(ChronoUnit.MINUTES).toEpochMilli();
        long burstFrom = nowMinute - (BURST_MINUTES - 1) * 60_000L;
        for (Map.Entry<String, Map<String, IpFailures>> h : failures.entrySet()) {
            String host = h.getKey();
            long total = 0;
            int ips = 0;
            long last = -1;
            for (Map.Entry<String, IpFailures> e : h.getValue().entrySet()) {
                String ip = e.getKey();
                if (allowed.allowsIp(ip)) {
                    continue;
                }
                long n = e.getValue().count(burstFrom, nowMinute);
                if (n <= 0) {
                    continue;
                }
                long at = e.getValue().lastMinute(burstFrom, nowMinute);
                total += n;
                ips++;
                last = Math.max(last, at);
                if (n >= PER_IP) {
                    put(out, new HostFinding(SSH_BRUTE_FORCE, ip, "HIGH",
                            "SSH brute force on " + host + " from " + ip,
                            String.format(Locale.ROOT, "%d failed SSH logins from %s on %s in the last 10 minutes (alert at 20 from one address).", n, ip, host),
                            "Check whether " + ip + " should reach SSH on this host. If not, block it in the security group or network ACL, keep"
                                    + " password login off (PasswordAuthentication no) and consider fail2ban. If it is a known bastion or scanner,"
                                    + " add it to the host-rules allow-list.",
                            host, hosts.get(host), null, ip, Instant.ofEpochMilli(at)));
                }
            }
            if (total >= DISTRIBUTED_TOTAL && ips >= DISTRIBUTED_IPS) {
                put(out, new HostFinding(SSH_BRUTE_FORCE_DISTRIBUTED, "*", "HIGH",
                        "Distributed SSH brute force on " + host,
                        String.format(Locale.ROOT, "%d failed SSH logins from %d addresses on %s in the last 10 minutes (alert at 100 from at least 10"
                                + " addresses).", total, ips, host),
                        "Limit who can reach SSH on this host: allow only your bastion or VPN ranges in the security group, or use SSM Session"
                                + " Manager and close port 22. Keep password login off (PasswordAuthentication no).",
                        host, hosts.get(host), null, null, Instant.ofEpochMilli(last)));
            }
        }
        long eventsFrom = now.minus(EVENT_READ).toEpochMilli();
        for (Map<String, Object> r : eventRows) {
            String host = Rows.s(r, "instance_id");
            long ts = Rows.l(r, "ts_ms");
            if (!hosts.containsKey(host) || ts < eventsFrom || ts > now.toEpochMilli()) {
                continue;
            }
            Optional<HostAuthPatterns.Event> parsed = HostAuthPatterns.event(Rows.s(r, "source"), Rows.s(r, "service"),
                    Rows.s(r, "log_path"), Rows.s(r, "container_id"), Rows.s(r, "body"));
            if (parsed.isEmpty()) {
                continue;
            }
            HostAuthPatterns.Event e = parsed.get();
            Instant at = Instant.ofEpochMilli(ts);
            String region = hosts.get(host);
            String user = HostAuthPatterns.safeUser(e.user());
            String who = user == null ? UNSAFE_USER : user;
            boolean userAllowed = user != null && allowed.allowsUser(user);
            switch (e.kind()) {
                case ACCEPTED -> {
                    String ip = HostAuthPatterns.validIp(e.ip()) ? e.ip() : null;
                    boolean ipAllowed = ip != null && allowed.allowsIp(ip);
                    if (ipAllowed || userAllowed) {
                        continue;
                    }
                    String from = ip == null ? "an unknown address" : ip;
                    if (!ipsMasked && ip != null) {
                        IpFailures before = failures.getOrDefault(host, Map.of()).get(ip);
                        long loginMinute = at.truncatedTo(ChronoUnit.MINUTES).toEpochMilli();
                        long n = before == null ? 0 : before.count(loginMinute - BEFORE_LOGIN.toMillis(), loginMinute);
                        if (n >= FAILURES_BEFORE_LOGIN) {
                            put(out, new HostFinding(SSH_LOGIN_AFTER_FAILURES, ip, "CRITICAL",
                                    "SSH login after failed logins on " + host + " from " + ip,
                                    String.format(Locale.ROOT, "%s logged in over SSH on %s from %s, which had %d failed SSH logins on this host in the hour"
                                            + " before (alert at 5).", who, host, ip, n),
                                    "Treat the host as possibly compromised: check the session (last, who, the auth log), rotate the password or"
                                            + " key of " + who + ", block " + ip + " and review recent changes on the host.",
                                    host, region, user, ip, at));
                        }
                    }
                    if ("root".equals(e.user())) {
                        put(out, new HostFinding(SSH_ROOT_LOGIN, ip == null ? "root" : ip, "HIGH",
                                "Root SSH login on " + host,
                                "root logged in over SSH on " + host + " from " + from + " (" + method(e.method()) + ").",
                                "Log in as a named user and use sudo instead: set PermitRootLogin no in sshd_config. If this login was not"
                                        + " expected, rotate root's keys and check the session.",
                                host, region, "root", ip, at));
                    }
                    if (!ipsMasked && ip != null && HostAuthPatterns.publicIp(ip)
                            && ("password".equals(e.method()) || "keyboard-interactive/pam".equals(e.method()))) {
                        put(out, new HostFinding(SSH_PASSWORD_LOGIN_INTERNET, ip, "MEDIUM",
                                "SSH password login from the internet on " + host,
                                who + " logged in over SSH with a password on " + host + " from the internet address " + ip + ".",
                                "Use SSH keys or SSM Session Manager instead of passwords: set PasswordAuthentication no in sshd_config, and"
                                        + " allow SSH only from your bastion or VPN ranges.",
                                host, region, user, ip, at));
                    }
                }
                case NEW_USER -> {
                    if (SSM_USER.equals(e.user()) || userAllowed) {
                        continue; // the SSM agent creates ssm-user
                    }
                    put(out, new HostFinding(LOCAL_USER_CREATED, subject(e.user()), "HIGH",
                            "New local user on " + host,
                            "The local user " + who + " was created on " + host + ".",
                            "Check who created " + who + " and why. If it was not planned, lock or remove the account (usermod -L, userdel),"
                                    + " check its ~/.ssh/authorized_keys and review what else changed on the host.",
                            host, region, user, null, at));
                }
                case GROUP_ADD -> {
                    if (e.group() == null || !HostAuthPatterns.ADMIN_GROUPS.contains(e.group()) || userAllowed) {
                        continue;
                    }
                    put(out, new HostFinding(ADMIN_GROUP_ADDED, subject(e.user()), "HIGH",
                            "User added to an admin group on " + host,
                            who + " was added to the " + e.group() + " group on " + host + ".",
                            "Check that " + who + " should have admin rights on this host. If not, remove it from the group (gpasswd -d) and"
                                    + " review what it ran with those rights.",
                            host, region, user, null, at));
                }
                case CRON_REPLACE -> {
                    if (userAllowed) {
                        continue;
                    }
                    put(out, new HostFinding(CRONTAB_REPLACED, subject(e.user()), "MEDIUM",
                            "Crontab changed on " + host,
                            "The crontab of " + who + " was replaced on " + host + ".",
                            "Review the crontab (crontab -l -u <user>) for jobs you do not expect, such as downloads or miners. If you use a"
                                    + " deployment tool that writes crontabs, add its user to the host-rules allow-list.",
                            host, region, user, null, at));
                }
                default -> {
                }
            }
        }
        return new ArrayList<>(out.values());
    }
    /** The subject a user-keyed finding is de-duplicated on; only ever hashed into the finding id, never shown. */
    private static String subject(String rawUser) {
        String u = rawUser == null ? "" : rawUser;
        return u.length() > 256 ? u.substring(0, 256) : u;
    }
    private static String method(String m) {
        return switch (m == null ? "" : m) {
            case "publickey" -> "SSH key";
            case "password" -> "password";
            case "keyboard-interactive/pam" -> "keyboard-interactive password";
            case "gssapi-with-mic" -> "Kerberos";
            case "hostbased" -> "host-based";
            default -> "unknown method";
        };
    }
    /** One per host, rule and subject: the newest evidence wins. */
    private static void put(Map<String, HostFinding> out, HostFinding f) {
        String key = f.ruleKey() + "\u0000" + f.instanceId() + "\u0000" + f.subjectKey();
        HostFinding had = out.get(key);
        if (had == null || f.evidenceAt().isAfter(had.evidenceAt())) {
            out.put(key, f);
        }
    }
}
