package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.Cgroups;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.MetricSpec;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
/**
 * Possible crypto mining on a host, read each minute from data the agent already sends: per-process CPU
 * ({@code process.cpu.utilization}), the host's cores ({@code xp.cpu.core.utilization}), outbound connections to a public
 * address on a mining pool port ({@code xp.net.connections}) and mining pool names the host looked up ({@code xp_dns_names}).
 *
 * <p>A process (host + cgroup + executable) is busy in a minute at 0.80 of a core or more (0.80 of the whole host when
 * its cores are unknown); sustained when busy in 13 of the last 15 complete minutes, one of the newest 2 among them. The
 * host is hit when a sustained process is on the miner list (R1), or overlaps a pool-port connection in 10 of the 15
 * minutes (R2: only a connection the agent ties to that process, or one it ties to no process while the process is new on
 * the host), or a pool lookup in 10 of them, with the process new on the host or started within 10 minutes of the lookup
 * (R3). High CPU alone, a pool port or lookup alone, and pool ports to private addresses never fire. Everything is read
 * from stored data each minute, so a backend restart loses nothing but the first-seen time. A host whose agent is not
 * ACTIVE, is gone, or whose process data is older than 3 minutes is never judged.
 */
@Service("xpCryptoMiningSignals")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class CryptoMiningSignals {
    private static final Logger log = LoggerFactory.getLogger(CryptoMiningSignals.class);
    static final String KEY = PredefinedAlertCatalog.CRYPTO_MINING;
    static final String CORE_METRIC = "xp.cpu.core.utilization";
    static final int WINDOW_MINUTES = 15;
    /** How far back a busy run is followed for its start. */
    static final Duration RUN_READ = Duration.ofMinutes(60);
    static final double CORE_BAR = 0.80;
    static final int HIGH_MINUTES = 13;
    /** One of the newest this many minutes must be busy. */
    static final int NEWEST = 2;
    static final int COMBINED_MINUTES = 10;
    static final Duration LOOKUP_FOR = Duration.ofHours(6);
    static final Duration LOOKUP_BEFORE_RUN = Duration.ofMinutes(10);
    /**
     * Established: samples in 24 distinct hours between 7 days and 24 hours ago (144 hours). A tenant that keeps raw points
     * for less than 7 days has less of that window, so it needs the same share of what it keeps (see {@link #establishedHours}).
     */
    static final Duration HISTORY_FROM = Duration.ofDays(7);
    static final Duration HISTORY_UNTIL = Duration.ofHours(24);
    static final int ESTABLISHED_HOURS = 24;
    /** Raw-point retention when the account has no settings row, and its bounds (as the ingest gateway stamps retain_days). */
    static final int DEFAULT_RETAIN_DAYS = 14;
    static final int MIN_RETAIN_DAYS = 3;
    static final int MAX_RETAIN_DAYS = 30;
    static final Duration HISTORY_CACHE = Duration.ofHours(1);
    static final int HISTORY_NAMES = 50;
    /** A miner-named process or a pool connection seen this recently keeps the host from being healthy. */
    static final Duration RECENT = Duration.ofMinutes(5);
    static final Duration CORES_FOR = Duration.ofMinutes(10);
    static final long FRESH_SEC = HostAppSignals.FRESH_SEC;
    static final int MAX_HOSTS = HostAppSignals.MAX_HOSTS;
    /** Hosts per process CPU read, each with its own floor. */
    static final int CPU_HOST_BATCH = TenantScopedQueryBuilder.PROCESS_CPU_MINUTES_HOSTS;
    /** Extra process CPU reads a minute may spend narrowing reads that hit their row cap down to the host that filled it. */
    static final int MAX_CPU_REREADS = 30;
    /** Systemd units that run short jobs: a process in one is never established. */
    static final Set<String> SHORT_RUN_UNITS = Set.of("cron.service", "crond.service", "atd.service");
    /** Supporting evidence: CPU 30 points busier than 24 hours ago with requests not above 1.2 times theirs. */
    static final double CPU_RISE = 0.30;
    static final double TRAFFIC_RISE = 1.2;
    static final Duration CONTEXT_WINDOW = Duration.ofMinutes(15);
    static final String R1 = "known miner name with sustained CPU";
    static final String R2 = "mining pool port with sustained CPU";
    static final String R3 = "mining pool lookup with sustained CPU";
    private static final double EPS = 1e-9;
    /** One process identity on a host. */
    record Identity(String instanceId, String cg, String name) {
        String key() {
            return instanceId + "\u0000" + cg + "\u0000" + name;
        }
    }
    /**
     * An outbound connection series to a public address on a pool port: its port, local process and Docker container name
     * (each may be empty) and minutes.
     */
    record Conn(int port, String process, String container, TreeSet<Long> minutes) {}
    /** A pool name the host looked up, and the minute (epoch seconds) of its latest lookup. */
    record Lookup(String name, long minute) {}
    /** A host's hit (text without the first-seen time). */
    record Finding(String instanceId, String text) {}
    record Judgement(List<Finding> hits, Map<String, String> healthy) {}
    /** A sustained process that matched at least one rule. */
    private record Match(Identity id, TreeMap<Long, Double> high, long runStart, boolean established, List<String> rules, Lookup lookup,
                         double avg) {}
    /** What was read about one host. */
    private record HostView(int cores, Map<Identity, TreeMap<Long, Double>> busy, List<Conn> conns, List<Lookup> lookups, boolean minerSampled) {}
    private record CachedHours(Instant at, long hours) {}
    /** The process CPU rows read and the hosts whose rows were cut at the row cap (no healthy entry for those). */
    record CpuRead(List<Map<String, Object>> rows, Set<String> cut) {}
    private final ClickHouseExecutor executor;
    private final XpAgentRepository agents;
    private final XpAccountConfigRepository configs;
    private final Clock clock;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    /** Per account: when each host's hit was first seen in a row (its sourceAt). */
    private final Map<Long, Map<String, AppSignals.Seen>> seen = new ConcurrentHashMap<>();
    /** Per account: each process identity's distinct hours of the history window. */
    private final Map<Long, Map<String, CachedHours>> history = new ConcurrentHashMap<>();
    @Autowired
    public CryptoMiningSignals(ClickHouseExecutor executor, XpAgentRepository agents, XpAccountConfigRepository configs) {
        this(executor, agents, configs, Clock.systemUTC());
    }
    CryptoMiningSignals(ClickHouseExecutor executor, XpAgentRepository agents, XpAccountConfigRepository configs, Clock clock) {
        this.executor = executor;
        this.agents = agents;
        this.configs = configs;
        this.clock = clock;
    }
    /**
     * The account's crypto-mining hits now (one per host, resource {@code <instanceId>|mining}) and the hosts judged clean.
     * Nothing is read when the alert is switched off; a failed read is left out of judged (never healthy).
     */
    AppSignals.Reading read(Long accountId, Instant now, Function<String, Boolean> on) {
        if (accountId == null || now == null || !Boolean.TRUE.equals(on.apply(KEY))) {
            return new AppSignals.Reading(List.of(), Map.of(), Set.of());
        }
        List<String> hosts = hosts(accountId);
        if (hosts.isEmpty()) {
            return new AppSignals.Reading(List.of(), Map.of(), Set.of(KEY));
        }
        Judgement judgement;
        try {
            Instant t = now.truncatedTo(ChronoUnit.MINUTES);
            List<Map<String, Object>> fresh = executor.query(builder.processHostScrapes(scope(accountId, now.minus(RECENT), now, hosts)));
            List<Map<String, Object>> cores = executor.query(builder.latestMetrics(scope(accountId, now.minus(CORES_FOR), now, hosts),
                    now.minus(CORES_FOR).getEpochSecond(), List.of(CORE_METRIC)));
            CpuRead cpuRead = cpuMinutes(accountId, t, hosts, cores(cores));
            List<Map<String, Object>> cpu = cpuRead.rows();
            List<Map<String, Object>> miners = executor.query(builder.processNamesMatching(scope(accountId, now.minus(RECENT), now, hosts),
                    CryptoMiningCatalog.MINER_REGEX));
            List<Map<String, Object>> conns = executor.query(builder.poolConnectionMinutes(
                    scope(accountId, t.minus(Duration.ofMinutes(WINDOW_MINUTES)), now, hosts), CryptoMiningCatalog.POOL_PORTS));
            List<Map<String, Object>> lookups = executor.query(builder.poolDnsLookups(scope(accountId, now.minus(LOOKUP_FOR), now, hosts),
                    CryptoMiningCatalog.POOL_DOMAIN_SUFFIXES));
            Map<String, Long> hours = history(accountId, now, candidates(hosts, cores, cpu, miners, conns, lookups, now));
            judgement = judge(hosts, fresh, cores, cpu, miners, conns, lookups, hours, cpuRead.cut(), establishedHours(retainDays(accountId)), now);
        } catch (RuntimeException e) {
            log.warn("XamPulse predefined {} failed for account {}: {}", KEY, accountId, e.getClass().getSimpleName());
            return new AppSignals.Reading(List.of(), Map.of(), Set.of());
        }
        return withSourceAt(accountId, judgement, now);
    }
    /** The hits with their first-seen time as sourceAt, kept per account until the host is healthy or not hit for 15 minutes. */
    private AppSignals.Reading withSourceAt(Long accountId, Judgement judgement, Instant now) {
        Map<String, AppSignals.Seen> mine = seen.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>());
        mine.keySet().removeAll(judgement.healthy().keySet());
        mine.values().removeIf(v -> v.last.isBefore(now.minus(AppSignals.SEEN_FOR)));
        List<AppSignals.Hit> hits = new ArrayList<>();
        for (Finding f : judgement.hits()) {
            String resource = resourceKey(f.instanceId());
            AppSignals.Seen v = mine.computeIfAbsent(AppSignals.healthKey(KEY, resource), k -> new AppSignals.Seen(now));
            v.last = now;
            hits.add(new AppSignals.Hit(KEY, resource, f.instanceId(), f.text(), v.first, true));
        }
        return new AppSignals.Reading(hits, judgement.healthy(), Set.of(KEY));
    }
    static String resourceKey(String instanceId) {
        return instanceId + "|mining";
    }
    /** The account's hosts that can be judged: agent ACTIVE and not gone (as HostAppSignals). */
    private List<String> hosts(Long accountId) {
        List<String> out = new ArrayList<>();
        for (XpAgent a : agents.findByCloudAccountId(accountId)) {
            if ("ACTIVE".equals(a.getState()) && a.getGoneAt() == null && a.getInstanceId() != null && !a.getInstanceId().isBlank()
                    && !out.contains(a.getInstanceId())) {
                out.add(a.getInstanceId());
            }
        }
        Collections.sort(out);
        return out.size() > MAX_HOSTS ? out.subList(0, MAX_HOSTS) : out;
    }
    /**
     * The last hour's process CPU minutes, read in batches of up to 50 hosts with each host's own floor (0.80 of a core:
     * 0.80 / its cores, or 0.80 of the host when its cores are unknown), so one host's size never lowers another's bar. A
     * read that hits its row cap keeps the hosts it read in full; the host it was cut in and the hosts after it are read
     * again, that host on its own. A host that fills the cap on its own, or that could not be read again within the extra
     * reads of this minute, is cut: its hits from what was read still count, but it gets no healthy entry.
     */
    private CpuRead cpuMinutes(Long accountId, Instant t, List<String> hosts, Map<String, Integer> cores) {
        int limit = TenantScopedQueryBuilder.PROCESS_CPU_MINUTES_LIMIT;
        List<Map<String, Object>> rows = new ArrayList<>();
        Set<String> cut = new HashSet<>();
        Deque<List<String>> batches = new ArrayDeque<>();
        for (int i = 0; i < hosts.size(); i += CPU_HOST_BATCH) {
            batches.add(hosts.subList(i, Math.min(hosts.size(), i + CPU_HOST_BATCH)));
        }
        int rereads = 0;
        while (!batches.isEmpty()) {
            List<String> batch = batches.poll();
            Map<String, Double> floors = new LinkedHashMap<>();
            for (String host : batch) {
                floors.put(host, CORE_BAR / Math.max(1, cores.getOrDefault(host, 0)));
            }
            List<Map<String, Object>> part = executor.query(builder.processCpuMinutes(scope(accountId, t.minus(RUN_READ), t, batch), floors, limit));
            if (part.size() < limit) {
                rows.addAll(part);
                continue;
            }
            // Rows come ordered by host: every host before the last row's host was read in full.
            String last = Rows.s(part.get(part.size() - 1), "instance_id");
            Set<String> complete = new HashSet<>();
            for (Map<String, Object> r : part) {
                complete.add(Rows.s(r, "instance_id"));
            }
            complete.remove(last);
            List<String> rest = batch.stream().filter(h -> !complete.contains(h) && !h.equals(last)).toList();
            boolean again = batch.size() > 1 && rereads + (rest.isEmpty() ? 1 : 2) <= MAX_CPU_REREADS;
            for (Map<String, Object> r : part) {
                if (complete.contains(Rows.s(r, "instance_id")) || !again) {
                    rows.add(r);
                }
            }
            if (!again) {
                cut.addAll(batch.stream().filter(h -> !complete.contains(h)).toList());
                continue;
            }
            if (!rest.isEmpty()) {
                batches.addFirst(rest);
                rereads++;
            }
            if (batch.contains(last)) {
                batches.addFirst(List.of(last));
                rereads++;
            }
        }
        return new CpuRead(rows, cut);
    }
    /** The account's raw-point retention in days, as the ingest gateway stamps it (its hot days, 3 to 30, default 14). */
    private int retainDays(Long accountId) {
        int days = configs == null ? DEFAULT_RETAIN_DAYS
                : configs.findByCloudAccountId(accountId).map(XpAccountConfig::getHotDays).orElse(DEFAULT_RETAIN_DAYS);
        return Math.max(MIN_RETAIN_DAYS, Math.min(days, MAX_RETAIN_DAYS));
    }
    /**
     * The distinct history hours a process needs to be established, for a tenant keeping raw points {@code retainDays} days:
     * 24 of the 144 hours between 7 days and 24 hours ago, or the same share (one in six, rounded up) of the part of that
     * window the tenant keeps (3 days: 8 of 48 hours). Being established only ever keeps R2 (a connection with no process)
     * and R3 from firing, so this never asks for more than 24 hours and never adds an alert; without the scaling a short
     * retention would leave nothing established and loosen those rules. With no history kept at all (under 2 days) it is 0:
     * the cgroup alone decides.
     */
    static int establishedHours(int retainDays) {
        long window = HISTORY_FROM.minus(HISTORY_UNTIL).toHours();
        long kept = Math.max(0, Math.min(HISTORY_FROM.toHours(), Math.max(0, retainDays) * 24L) - HISTORY_UNTIL.toHours());
        if (kept >= window) {
            return ESTABLISHED_HOURS;
        }
        return (int) Math.min(ESTABLISHED_HOURS, (kept * ESTABLISHED_HOURS + window - 1) / window);
    }
    private static QueryScope scope(Long accountId, Instant from, Instant to, List<String> hosts) {
        return new QueryScope(List.of(accountId), from, to, List.of(), hosts, List.of(), List.of());
    }
    /** Each identity's distinct history hours, read for those not cached (cached per account for an hour; a failed read is not). */
    private Map<String, Long> history(Long accountId, Instant now, Set<Identity> candidates) {
        Map<String, Long> out = new HashMap<>();
        if (candidates.isEmpty()) {
            return out;
        }
        Map<String, CachedHours> cache = history.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>());
        Instant at = clock.instant();
        cache.values().removeIf(c -> Duration.between(c.at(), at).compareTo(HISTORY_CACHE) >= 0);
        List<Identity> missing = new ArrayList<>();
        for (Identity id : candidates) {
            CachedHours c = cache.get(id.key());
            if (c != null) {
                out.put(id.key(), c.hours());
            } else {
                missing.add(id);
            }
        }
        if (missing.isEmpty()) {
            return out;
        }
        List<String> hosts = missing.stream().map(Identity::instanceId).distinct().sorted().toList();
        List<String> names = missing.stream().map(Identity::name).distinct().sorted().toList();
        Map<String, Long> read = new HashMap<>();
        for (int i = 0; i < names.size(); i += HISTORY_NAMES) {
            List<String> chunk = names.subList(i, Math.min(names.size(), i + HISTORY_NAMES));
            read.putAll(hours(executor.query(builder.processHistoryHours(scope(accountId, now.minus(HISTORY_FROM), now.minus(HISTORY_UNTIL), hosts),
                    chunk))));
        }
        for (Identity id : missing) {
            long h = read.getOrDefault(id.key(), 0L);
            cache.put(id.key(), new CachedHours(at, h));
            out.put(id.key(), h);
        }
        return out;
    }
    // ---- judging (static, over rows, so tests feed rows directly) ----
    /** Distinct history hours per identity key (rows of processHistoryHours). */
    static Map<String, Long> hours(List<Map<String, Object>> historyRows) {
        Map<String, Long> out = new HashMap<>();
        for (Map<String, Object> r : historyRows) {
            out.merge(new Identity(Rows.s(r, "instance_id"), Rows.s(r, "cg"), Rows.s(r, "name")).key(), Rows.l(r, "hours"), Math::max);
        }
        return out;
    }
    /** Distinct logical cores per host (rows of latestMetrics for xp.cpu.core.utilization). */
    static Map<String, Integer> cores(List<Map<String, Object>> coreRows) {
        Map<String, Set<String>> cpus = new HashMap<>();
        for (Map<String, Object> r : coreRows) {
            String cpu = PredefinedHostSignals.labels(Rows.s(r, "labels_key")).get("cpu");
            if (cpu != null && !cpu.isEmpty()) {
                cpus.computeIfAbsent(Rows.s(r, "instance_id"), k -> new HashSet<>()).add(cpu);
            }
        }
        Map<String, Integer> out = new HashMap<>();
        cpus.forEach((host, set) -> out.put(host, set.size()));
        return out;
    }
    /** The sustained processes on hosts with a miner name, pool connection or pool lookup: those whose history is read. */
    static Set<Identity> candidates(List<String> hosts, List<Map<String, Object>> coreRows, List<Map<String, Object>> cpuRows,
                                    List<Map<String, Object>> minerRows, List<Map<String, Object>> connRows, List<Map<String, Object>> lookupRows,
                                    Instant now) {
        long t = now.truncatedTo(ChronoUnit.MINUTES).getEpochSecond();
        long from = t - WINDOW_MINUTES * 60L;
        Map<String, HostView> views = views(hosts, coreRows, cpuRows, minerRows, connRows, lookupRows, now);
        Set<Identity> out = new LinkedHashSet<>();
        views.forEach((host, v) -> {
            boolean signal = v.minerSampled() || !v.lookups().isEmpty() || !poolMinutes(v.conns(), from, t).isEmpty();
            if (!signal) {
                return;
            }
            v.busy().forEach((id, high) -> {
                if (sustained(high, t)) {
                    out.add(id);
                }
            });
        });
        return out;
    }
    /** As below, with the history rows of processHistoryHours. */
    static Judgement judge(List<String> hosts, List<Map<String, Object>> freshRows, List<Map<String, Object>> coreRows,
                           List<Map<String, Object>> cpuRows, List<Map<String, Object>> minerRows, List<Map<String, Object>> connRows,
                           List<Map<String, Object>> lookupRows, List<Map<String, Object>> historyRows, Instant now) {
        return judge(hosts, freshRows, coreRows, cpuRows, minerRows, connRows, lookupRows, hours(historyRows), now);
    }
    /** As below, every host cut when the CPU rows reach the row cap, and established at 24 history hours. */
    static Judgement judge(List<String> hosts, List<Map<String, Object>> freshRows, List<Map<String, Object>> coreRows,
                           List<Map<String, Object>> cpuRows, List<Map<String, Object>> minerRows, List<Map<String, Object>> connRows,
                           List<Map<String, Object>> lookupRows, Map<String, Long> historyHours, Instant now) {
        Set<String> cut = cpuRows.size() >= TenantScopedQueryBuilder.PROCESS_CPU_MINUTES_LIMIT ? new HashSet<>(hosts) : Set.of();
        return judge(hosts, freshRows, coreRows, cpuRows, minerRows, connRows, lookupRows, historyHours, cut, ESTABLISHED_HOURS, now);
    }
    /**
     * Each fresh host's hit (rules R1 to R3) or, when nothing points to mining any more, its healthy text (rows of
     * processHostScrapes, latestMetrics for cores, processCpuMinutes, processNamesMatching, poolConnectionMinutes and
     * poolDnsLookups; {@code historyHours} by identity key; established at {@code establishedHours}). A host in
     * {@code cutHosts} (its CPU rows were cut at the row cap) gives hits but is never healthy.
     */
    static Judgement judge(List<String> hosts, List<Map<String, Object>> freshRows, List<Map<String, Object>> coreRows,
                           List<Map<String, Object>> cpuRows, List<Map<String, Object>> minerRows, List<Map<String, Object>> connRows,
                           List<Map<String, Object>> lookupRows, Map<String, Long> historyHours, Set<String> cutHosts, int establishedHours,
                           Instant now) {
        long t = now.truncatedTo(ChronoUnit.MINUTES).getEpochSecond();
        long from = t - WINDOW_MINUTES * 60L;
        long readStart = t - RUN_READ.toSeconds();
        Set<String> fresh = freshHosts(freshRows, now);
        Map<String, HostView> views = views(hosts, coreRows, cpuRows, minerRows, connRows, lookupRows, now);
        List<Finding> hits = new ArrayList<>();
        Map<String, String> healthy = new LinkedHashMap<>();
        for (String host : new TreeSet<>(hosts)) {
            if (!fresh.contains(host)) {
                continue; // no fresh process data: neither hit nor healthy ("Host down" covers a silent host)
            }
            HostView v = views.get(host);
            TreeSet<Long> pool = poolMinutes(v.conns(), from, t);
            List<Match> matches = new ArrayList<>();
            for (Map.Entry<Identity, TreeMap<Long, Double>> e : v.busy().entrySet()) {
                TreeMap<Long, Double> high = e.getValue();
                if (!sustained(high, t)) {
                    continue;
                }
                Identity id = e.getKey();
                java.util.NavigableMap<Long, Double> inWindow = high.subMap(from, true, t, false);
                long runStart = runStart(high, t);
                boolean established = established(id, historyHours, establishedHours);
                List<String> rules = new ArrayList<>();
                if (CryptoMiningCatalog.minerName(id.name())) {
                    rules.add(R1);
                }
                TreeSet<Long> own = r2Minutes(v.conns(), id, established, from, t);
                long overlap = inWindow.keySet().stream().filter(own::contains).count();
                if (overlap >= COMBINED_MINUTES) {
                    rules.add(R2);
                }
                Lookup lookup = null;
                for (Lookup l : v.lookups()) {
                    if (established && l.minute() < runStart - LOOKUP_BEFORE_RUN.toSeconds()) {
                        continue;
                    }
                    if (inWindow.keySet().stream().filter(m -> m >= l.minute()).count() >= COMBINED_MINUTES) {
                        lookup = l;
                        break;
                    }
                }
                if (lookup != null) {
                    rules.add(R3);
                }
                if (!rules.isEmpty()) {
                    double avg = inWindow.values().stream().mapToDouble(Double::doubleValue).average().orElse(0);
                    matches.add(new Match(id, high, runStart, established, rules, lookup, avg));
                }
            }
            if (!matches.isEmpty()) {
                Match m = chosen(matches, v.conns(), from, t);
                hits.add(new Finding(host, text(host, v, m, pool, historyHours, establishedHours, readStart, from, t)));
            } else if (!cutHosts.contains(host) && !v.minerSampled() && !recentPool(v.conns(), t)) {
                healthy.put(AppSignals.healthKey(KEY, resourceKey(host)), "No crypto mining signs on " + host
                        + " any more: no miner process, no mining pool connection and no sustained unexplained CPU.");
            }
        }
        return new Judgement(hits, healthy);
    }
    private static Map<String, HostView> views(List<String> hosts, List<Map<String, Object>> coreRows, List<Map<String, Object>> cpuRows,
                                               List<Map<String, Object>> minerRows, List<Map<String, Object>> connRows,
                                               List<Map<String, Object>> lookupRows, Instant now) {
        Map<String, Integer> cores = cores(coreRows);
        Set<String> wanted = new HashSet<>(hosts);
        Map<String, Map<Identity, TreeMap<Long, Double>>> busy = new HashMap<>();
        for (Map<String, Object> r : cpuRows) {
            String host = Rows.s(r, "instance_id");
            String name = Rows.s(r, "name");
            Double v = Rows.dOrNull(r, "v");
            long m = Rows.l(r, "m");
            if (!wanted.contains(host) || name.isBlank() || v == null || m <= 0 || CryptoMiningCatalog.agentName(name)) {
                continue;
            }
            int n = cores.getOrDefault(host, 0);
            double used = n > 0 ? v * n : v;
            if (used + EPS < CORE_BAR) {
                continue;
            }
            busy.computeIfAbsent(host, k -> new LinkedHashMap<>())
                    .computeIfAbsent(new Identity(host, Rows.s(r, "cg"), name), k -> new TreeMap<>()).put(m, v);
        }
        Set<String> miners = new HashSet<>();
        for (Map<String, Object> r : minerRows) {
            if (CryptoMiningCatalog.minerName(Rows.s(r, "name"))) {
                miners.add(Rows.s(r, "instance_id"));
            }
        }
        Map<String, List<Conn>> conns = new HashMap<>();
        for (Map<String, Object> r : connRows) {
            Map<String, String> labels = PredefinedHostSignals.labels(Rows.s(r, "labels_key"));
            long p = number(labels.getOrDefault("port", ""));
            int port = p > 0 && p <= 65535 ? (int) p : -1;
            if (!"out".equals(labels.get("direction")) || !"public".equals(labels.get("peer")) || port <= 0
                    || !CryptoMiningCatalog.poolPort(port)) {
                continue; // private, loopback and same-host peers never count
            }
            TreeSet<Long> minutes = new TreeSet<>();
            for (String s : Rows.s(r, "minutes").split(",")) {
                long v = number(s);
                if (v > 0) {
                    minutes.add(v);
                }
            }
            conns.computeIfAbsent(Rows.s(r, "instance_id"), k -> new ArrayList<>())
                    .add(new Conn(port, labels.getOrDefault("process", ""), labels.getOrDefault("container", ""), minutes));
        }
        long lookupFrom = now.minus(LOOKUP_FOR).toEpochMilli();
        Map<String, List<Lookup>> lookups = new HashMap<>();
        for (Map<String, Object> r : lookupRows) {
            long ms = Rows.l(r, "seen_ms");
            String name = Rows.s(r, "name").toLowerCase(Locale.ROOT);
            if (ms < lookupFrom || !CryptoMiningCatalog.poolDomain(name)) {
                continue;
            }
            lookups.computeIfAbsent(Rows.s(r, "instance_id"), k -> new ArrayList<>()).add(new Lookup(name, Math.floorDiv(ms, 60_000L) * 60L));
        }
        Map<String, HostView> out = new HashMap<>();
        for (String host : hosts) {
            List<Lookup> ls = new ArrayList<>(lookups.getOrDefault(host, List.of()));
            ls.sort(Comparator.comparingLong(Lookup::minute).reversed().thenComparing(Lookup::name));
            out.put(host, new HostView(cores.getOrDefault(host, 0), busy.getOrDefault(host, Map.of()), conns.getOrDefault(host, List.of()), ls,
                    miners.contains(host)));
        }
        return out;
    }
    private static Set<String> freshHosts(List<Map<String, Object>> freshRows, Instant now) {
        Set<String> out = new HashSet<>();
        long bar = now.getEpochSecond() - FRESH_SEC;
        for (Map<String, Object> r : freshRows) {
            for (String s : Rows.s(r, "scrapes").split(",")) {
                if (number(s) >= bar) {
                    out.add(Rows.s(r, "instance_id"));
                    break;
                }
            }
        }
        return out;
    }
    /** Busy in 13 of the 15 minutes before {@code t} and in one of the newest 2. */
    static boolean sustained(TreeMap<Long, Double> high, long t) {
        long from = t - WINDOW_MINUTES * 60L;
        if (high.subMap(from, true, t, false).size() < HIGH_MINUTES) {
            return false;
        }
        for (int i = 1; i <= NEWEST; i++) {
            if (high.containsKey(t - i * 60L)) {
                return true;
            }
        }
        return false;
    }
    /** The earliest minute of the busy run ending at the newest busy minute, one-minute gaps allowed. */
    static long runStart(TreeMap<Long, Double> high, long t) {
        Long start = high.lowerKey(t);
        if (start == null) {
            return t;
        }
        while (true) {
            Long prev = high.lowerKey(start);
            if (prev == null || start - prev > 120) {
                return start;
            }
            start = prev;
        }
    }
    /** Runs in a container or a long-running systemd service, and was sampled in {@code hours} distinct hours of the history window. */
    static boolean established(Identity id, Map<String, Long> historyHours, int hours) {
        Cgroups.Where where = Cgroups.parse(id.cg());
        boolean longRunning = where.containerId() != null
                || (where.unit() != null && !where.unit().startsWith("user@") && !SHORT_RUN_UNITS.contains(where.unit()));
        return longRunning && historyHours.getOrDefault(id.key(), 0L) >= hours;
    }
    /**
     * The window's pool connection minutes that count for R2 with process {@code id}: those of a connection the agent ties
     * to that process (same executable name; when the connection names a Docker container, the process must run in one),
     * and those of a connection tied to no process when {@code id} is not established. A connection from another process
     * never counts: a busy service and some other program talking to a public 4444 or 7777 is no mining sign.
     */
    static TreeSet<Long> r2Minutes(List<Conn> conns, Identity id, boolean established, long from, long t) {
        TreeSet<Long> out = new TreeSet<>();
        for (Conn c : conns) {
            boolean counts = c.process() == null || c.process().isBlank() ? !established : fromProcess(c, id);
            if (counts) {
                out.addAll(c.minutes().subSet(from, true, t, false));
            }
        }
        return out;
    }
    /**
     * The connection is held by process {@code id}. The connection names its container by Docker name and the process by
     * the container id in its cgroup, which cannot be compared, so only "in a container" has to agree.
     */
    private static boolean fromProcess(Conn c, Identity id) {
        if (!HostAppSignals.sameProcess(c.process(), id.name())) {
            return false;
        }
        return c.container() == null || c.container().isBlank() || Cgroups.parse(id.cg()).containerId() != null;
    }
    private static TreeSet<Long> poolMinutes(List<Conn> conns, long from, long t) {
        TreeSet<Long> out = new TreeSet<>();
        for (Conn c : conns) {
            out.addAll(c.minutes().subSet(from, true, t, false));
        }
        return out;
    }
    /** A pool connection in the last 5 minutes, the current one included. */
    private static boolean recentPool(List<Conn> conns, long t) {
        long bar = t - RECENT.toSeconds();
        return conns.stream().anyMatch(c -> c.minutes().ceiling(bar) != null);
    }
    /** The process the text is about: a known miner, else the one named on the pool connection, else the busiest new one, else the busiest. */
    private static Match chosen(List<Match> matches, List<Conn> conns, long from, long t) {
        Comparator<Match> busiest = Comparator.comparingDouble(Match::avg).reversed().thenComparing(m -> m.id().key());
        List<Match> sorted = new ArrayList<>(matches);
        sorted.sort(busiest);
        for (Match m : sorted) {
            if (m.rules().contains(R1)) {
                return m;
            }
        }
        for (Match m : sorted) {
            for (Conn c : conns) {
                if (!c.minutes().subSet(from, true, t, false).isEmpty() && fromProcess(c, m.id())) {
                    return m;
                }
            }
        }
        for (Match m : sorted) {
            if (!m.established()) {
                return m;
            }
        }
        return sorted.get(0);
    }
    /**
     * "Possible crypto mining on i-1: process xmrig (no service; new on this host) has used 3.9 CPU cores (97% of the server)
     * since 09:41 UTC, with an outbound connection ... Rule matched: ...". Never an address: the agent stores none.
     */
    private static String text(String host, HostView v, Match m, TreeSet<Long> pool, Map<String, Long> historyHours, int establishedHours,
                               long readStart, long from, long t) {
        Identity id = m.id();
        Cgroups.Where where = Cgroups.parse(id.cg());
        String place = where.containerId() != null ? "container " + where.containerId().substring(0, 12)
                : where.unit() != null ? "service " + where.unit() : "no service";
        String seenBefore = historyHours.getOrDefault(id.key(), 0L) >= Math.max(1, establishedHours) ? "seen on this host before" : "new on this host";
        String cpu = v.cores() > 0
                ? String.format(Locale.ROOT, "%.1f CPU cores (%d%% of the server)", m.avg() * v.cores(), Math.round(m.avg() * 100))
                : String.format(Locale.ROOT, "%d%% of the server's CPU", Math.round(m.avg() * 100));
        String since = m.runStart() <= readStart ? "for more than an hour" : "since " + AppSignals.hhmm(java.time.Instant.ofEpochSecond(m.runStart()));
        StringBuilder out = new StringBuilder("Possible crypto mining on ").append(host).append(": process ").append(id.name())
                .append(" (").append(place).append("; ").append(seenBefore).append(") has used ").append(cpu).append(' ').append(since);
        boolean pooled = false;
        if (!pool.isEmpty()) {
            TreeSet<Integer> ports = new TreeSet<>();
            Set<String> processes = new LinkedHashSet<>();
            for (Conn c : v.conns()) {
                if (!c.minutes().subSet(from, true, t, false).isEmpty()) {
                    ports.add(c.port());
                    processes.add(c.process() == null || c.process().isBlank() ? "an unnamed process" : c.process());
                }
            }
            String portWords = ports.size() == 1 ? "port " + ports.first() + " (a mining pool port)"
                    : "ports " + joinWords(ports.stream().map(String::valueOf).toList()) + " (mining pool ports)";
            out.append(", with an outbound connection to a public address on ").append(portWords).append(" from ")
                    .append(joinWords(List.copyOf(processes))).append(" in ").append(pool.size()).append(" of the last ").append(WINDOW_MINUTES)
                    .append(" minutes");
            pooled = true;
        }
        Lookup lookup = m.lookup() != null ? m.lookup() : v.lookups().isEmpty() ? null : v.lookups().get(0);
        if (lookup != null) {
            out.append("; this server looked up ").append(lookup.name()).append(" (a mining pool) at ")
                    .append(AppSignals.hhmm(java.time.Instant.ofEpochSecond(lookup.minute())));
            pooled = true;
        }
        out.append(". Rule matched: ").append(String.join("; ", m.rules())).append('.');
        if (pooled) {
            out.append(" The agent records neither internet addresses nor command lines, so the pool's address is not known.");
        }
        return out.toString();
    }
    private static String joinWords(List<String> words) {
        if (words.size() <= 1) {
            return words.isEmpty() ? "" : words.get(0);
        }
        return String.join(", ", words.subList(0, words.size() - 1)) + " and " + words.get(words.size() - 1);
    }
    // ---- supporting evidence (e), read only when the incident is written ----
    /**
     * The server's CPU and traced requests over the last 15 minutes against the same 15 minutes 24 hours earlier, and
     * whether the extra CPU is explained by more traffic. Each part is read on its own; "" when nothing could be read.
     */
    public String context(Long accountId, String instanceId, Instant now) {
        if (accountId == null || instanceId == null || instanceId.isBlank() || now == null) {
            return "";
        }
        Instant dayAgo = now.minus(Duration.ofHours(24));
        Double cpuNow = null;
        Double cpuBefore = null;
        try {
            cpuNow = busy(accountId, instanceId, now.minus(CONTEXT_WINDOW), now);
            cpuBefore = busy(accountId, instanceId, dayAgo.minus(CONTEXT_WINDOW), dayAgo);
        } catch (RuntimeException e) {
            log.warn("XamPulse crypto-mining CPU context failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        Long reqNow = null;
        Long reqBefore = null;
        boolean requestsRead = false;
        try {
            reqNow = requests(accountId, instanceId, now.minus(CONTEXT_WINDOW), now);
            reqBefore = requests(accountId, instanceId, dayAgo.minus(CONTEXT_WINDOW), dayAgo);
            requestsRead = true;
        } catch (RuntimeException e) {
            log.warn("XamPulse crypto-mining request context failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        return evidence(cpuNow, cpuBefore, requestsRead, reqNow, reqBefore);
    }
    /** The (e) sentences from what was read: CPU busy now and 24 hours ago (0..1), and requests then (null: no APM data). */
    static String evidence(Double cpuNow, Double cpuBefore, boolean requestsRead, Long reqNow, Long reqBefore) {
        StringBuilder out = new StringBuilder();
        if (cpuNow != null) {
            out.append(String.format(Locale.ROOT, " Server CPU was %d%% busy over the last 15 minutes", Math.round(cpuNow * 100)));
            if (cpuBefore != null) {
                out.append(String.format(Locale.ROOT, " against %d%% at the same time yesterday", Math.round(cpuBefore * 100)));
            }
            out.append('.');
        }
        if (!requestsRead) {
            return out.toString();
        }
        if (reqNow == null && reqBefore == null) {
            out.append(" There are no traced requests on this server to compare.");
            return out.toString();
        }
        long a = reqNow == null ? 0 : reqNow;
        long b = reqBefore == null ? 0 : reqBefore;
        out.append(" Traced requests on this server: ").append(a).append(" over the last 15 minutes against ").append(b)
                .append(" at the same time yesterday.");
        if (cpuNow != null && cpuBefore != null && cpuNow - cpuBefore + EPS >= CPU_RISE && ((a == 0 && b == 0) || a <= TRAFFIC_RISE * b)) {
            out.append(" The extra CPU is not explained by more traffic.");
        }
        return out.toString();
    }
    private Double busy(Long accountId, String instanceId, Instant from, Instant to) {
        QueryScope scope = new QueryScope(List.of(accountId), from, to, List.of(), List.of(instanceId), List.of(), List.of());
        for (Map<String, Object> r : executor.query(builder.alertMetric(scope, new MetricSpec("system.cpu.utilization", "avg", List.of(),
                List.of(new MetricSpec.LabelFilter("state", "=", "idle")))))) {
            if (instanceId.equals(Rows.s(r, "g0"))) {
                Double idle = Rows.dOrNull(r, "v");
                return idle == null ? null : Math.max(0, Math.min(1, 1.0 - idle));
            }
        }
        return null;
    }
    private Long requests(Long accountId, String instanceId, Instant from, Instant to) {
        QueryScope scope = new QueryScope(List.of(accountId), from, to, List.of(), List.of(instanceId), List.of(), List.of());
        for (Map<String, Object> r : executor.query(builder.apmHostRequests(scope))) {
            if (instanceId.equals(Rows.s(r, "instance_id"))) {
                return Rows.l(r, "n");
            }
        }
        return null;
    }
    private static long number(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
