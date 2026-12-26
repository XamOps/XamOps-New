package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
/**
 * A service's requests compared with its own last 24 hours: the error rate jumped, the response time jumped, or the
 * requests stopped. Read each minute from the APM minute rollup ({@code xp_span_stats_1m}) over the last 10 minutes;
 * the baseline is the 24 hours ending 15 minutes ago, kept in memory per account for 15 minutes (nothing is stored).
 * Every hit goes through the 3-sightings-in-15-minutes state machine. "Stopped" is judged only while every host the
 * service ran on is still up and reporting (a host that is down is "Host down"), and cannot be told apart from a
 * tracer that stopped exporting, which is why these alerts ship off.
 */
@Service("xpApmBaselineSignals")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ApmBaselineSignals {
    static final Duration WINDOW = Duration.ofMinutes(10);
    static final Duration BASELINE = Duration.ofHours(24);
    /** The baseline ends this long ago, so a problem that just started is not part of "normal". */
    static final Duration BASELINE_GAP = Duration.ofMinutes(15);
    static final Duration CACHE_FOR = Duration.ofMinutes(15);
    static final long BASELINE_MINUTES = BASELINE.toMinutes();
    /** The baseline must have this many requests to say what is normal. */
    static final long MIN_BASELINE_REQUESTS = 500;
    static final long MIN_REQUESTS = RuleCompiler.APM_MIN_CALLS_RATE;
    static final double ERROR_MIN_PCT = 5.0;
    static final double ERROR_TIMES = 3.0;
    static final double ERROR_PLUS_POINTS = 5.0;
    static final double LATENCY_TIMES = 2.0;
    static final double LATENCY_PLUS_MS = 100.0;
    /** Traffic stopped: the baseline had requests in 90% of its minutes and at least 1 a minute on average. */
    static final double TRAFFIC_MINUTES_SHARE = 0.90;
    static final double TRAFFIC_MIN_PER_MINUTE = 1.0;
    /** A host's own metric data must be this recent. */
    static final long FRESH_SEC = 180;
    static final int MAX_HOSTS = 500;
    /** One service's numbers over a window. */
    record Stats(String service, long n, long e, Double p95, long minutes, String topInstance, Set<String> instances) {
        double errorPct() {
            return n == 0 ? 0 : 100.0 * e / n;
        }
    }
    private record Baseline(Instant at, List<Map<String, Object>> rows) {}
    private final ClickHouseExecutor executor;
    private final XpAgentRepository agents;
    private final Clock clock;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private final Map<Long, Baseline> baselines = new ConcurrentHashMap<>();
    /** Per account, when each breach was first seen (for the text). */
    private final Map<Long, Map<String, AppSignals.Seen>> seen = new ConcurrentHashMap<>();
    @Autowired
    public ApmBaselineSignals(ClickHouseExecutor executor, XpAgentRepository agents) {
        this(executor, agents, Clock.systemUTC());
    }
    ApmBaselineSignals(ClickHouseExecutor executor, XpAgentRepository agents, Clock clock) {
        this.executor = executor;
        this.agents = agents;
        this.clock = clock;
    }
    /**
     * The account's error, latency and traffic hits now with the services judged healthy; only the alerts {@code on}
     * says are switched on are read. A failed read throws (the evaluator then judges none of the three).
     */
    AppSignals.Reading read(Long accountId, Instant now, Function<String, Boolean> on) {
        Set<String> wanted = new LinkedHashSet<>();
        for (String key : List.of(PredefinedAlertCatalog.APM_ERROR_SPIKE, PredefinedAlertCatalog.APM_LATENCY_SPIKE, PredefinedAlertCatalog.APM_TRAFFIC_STOPPED)) {
            if (Boolean.TRUE.equals(on.apply(key))) {
                wanted.add(key);
            }
        }
        if (wanted.isEmpty()) {
            return new AppSignals.Reading(List.of(), Map.of(), Set.of());
        }
        List<Map<String, Object>> baseline = baseline(accountId, now);
        List<Map<String, Object>> current = executor.query(builder.apmServiceWindow(scope(accountId, now.minus(WINDOW), now, List.of())));
        Set<String> fresh = wanted.contains(PredefinedAlertCatalog.APM_TRAFFIC_STOPPED) ? freshHosts(accountId, baseline, now) : Set.of();
        AppSignals.Reading all = judge(baseline, current, fresh, now);
        List<AppSignals.Hit> hits = all.hits().stream().filter(h -> wanted.contains(h.key())).toList();
        Map<String, String> healthy = new LinkedHashMap<>();
        all.healthy().forEach((k, v) -> {
            if (wanted.contains(k.substring(0, k.indexOf('\u0000')))) {
                healthy.put(k, v);
            }
        });
        return AppSignals.firstSeen(seen.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>()), new AppSignals.Reading(hits, healthy, wanted), now);
    }
    private static QueryScope scope(Long accountId, Instant from, Instant to, List<String> hosts) {
        return new QueryScope(List.of(accountId), from, to, List.of(), hosts, List.of(), List.of());
    }
    /** The account's 24-hour baseline rows, read again when older than 15 minutes; a failed read is not cached. */
    private List<Map<String, Object>> baseline(Long accountId, Instant now) {
        Instant at = clock.instant();
        Baseline b = baselines.get(accountId);
        if (b != null && Duration.between(b.at(), at).compareTo(CACHE_FOR) < 0) {
            return b.rows();
        }
        List<Map<String, Object>> rows = List.copyOf(executor.query(builder.apmServiceWindow(
                scope(accountId, now.minus(BASELINE).minus(BASELINE_GAP), now.minus(BASELINE_GAP), List.of()))));
        baselines.put(accountId, new Baseline(at, rows));
        return rows;
    }
    /** The baseline's hosts whose agent is ACTIVE and not gone and whose metric data is at most 3 minutes old. */
    private Set<String> freshHosts(Long accountId, List<Map<String, Object>> baseline, Instant now) {
        Set<String> active = new HashSet<>();
        for (XpAgent a : agents.findByCloudAccountId(accountId)) {
            if ("ACTIVE".equals(a.getState()) && a.getGoneAt() == null && a.getInstanceId() != null && !a.getInstanceId().isBlank()) {
                active.add(a.getInstanceId());
            }
        }
        List<String> hosts = new ArrayList<>();
        for (Map<String, Object> r : baseline) {
            for (String h : instances(Rows.s(r, "instances"))) {
                if (active.contains(h) && !hosts.contains(h)) {
                    hosts.add(h);
                }
            }
        }
        if (hosts.isEmpty()) {
            return Set.of();
        }
        java.util.Collections.sort(hosts);
        if (hosts.size() > MAX_HOSTS) {
            hosts = hosts.subList(0, MAX_HOSTS);
        }
        Set<String> fresh = new HashSet<>();
        for (Map<String, Object> r : executor.query(builder.lastHeartbeat(scope(accountId, now.minus(WINDOW), now, hosts)))) {
            if (Rows.l(r, "v") >= now.getEpochSecond() - FRESH_SEC) {
                fresh.add(Rows.s(r, "g0"));
            }
        }
        fresh.retainAll(active);
        return fresh;
    }
    // ---- judging (static, over rows, so tests feed rows directly) ----
    static Map<String, Stats> stats(List<Map<String, Object>> rows) {
        Map<String, Stats> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String service = Rows.s(r, "service");
            if (service.isBlank()) {
                continue;
            }
            Double p95 = Rows.dOrNull(r, "p95");
            out.put(service, new Stats(service, Rows.l(r, "n"), Rows.l(r, "e"), p95 != null && Double.isFinite(p95) ? p95 : null,
                    Rows.l(r, "minutes"), Rows.s(r, "top_instance"), instances(Rows.s(r, "instances"))));
        }
        return out;
    }
    private static Set<String> instances(String joined) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : joined.split(",")) {
            if (!s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }
    /**
     * The three alerts over baseline and current rows of apmServiceWindow; {@code freshHosts}: the hosts up and
     * reporting now. Healthy: error and latency judged (enough requests now and in the baseline) and not breaching;
     * traffic: requests now.
     */
    static AppSignals.Reading judge(List<Map<String, Object>> baselineRows, List<Map<String, Object>> currentRows, Set<String> freshHosts, Instant now) {
        Map<String, Stats> base = stats(baselineRows);
        Map<String, Stats> cur = stats(currentRows);
        List<AppSignals.Hit> hits = new ArrayList<>();
        Map<String, String> healthy = new LinkedHashMap<>();
        for (Stats c : cur.values()) {
            String resource = ApmAlertSignals.SERVICE + c.service();
            if (c.n() > 0) {
                healthy.put(AppSignals.healthKey(PredefinedAlertCatalog.APM_TRAFFIC_STOPPED, resource),
                        String.format(Locale.ROOT, "%s is receiving requests again (%s requests a minute).", c.service(), num((double) c.n() / WINDOW.toMinutes())));
            }
            Stats b = base.get(c.service());
            if (b == null || b.n() < MIN_BASELINE_REQUESTS || c.n() < MIN_REQUESTS) {
                continue; // too little traffic now or in the last 24 hours to say what is normal
            }
            String instance = c.topInstance().isBlank() ? b.topInstance() : c.topInstance();
            double rate = c.errorPct();
            double normal = b.errorPct();
            double errorAt = Math.max(ERROR_MIN_PCT, Math.max(ERROR_TIMES * normal, normal + ERROR_PLUS_POINTS));
            if (rate >= errorAt) {
                if (!instance.isBlank()) {
                    hits.add(new AppSignals.Hit(PredefinedAlertCatalog.APM_ERROR_SPIKE, resource, instance, String.format(Locale.ROOT,
                            "%s: %s%% of %d requests failed in the last 10 minutes (normal %s%% over the last 24 hours; alert at %s%%:"
                                    + " 3 times normal, at least 5 points above it and at least 5%%).",
                            c.service(), num(rate), c.n(), num(normal), num(errorAt)), now, false));
                }
            } else {
                healthy.put(AppSignals.healthKey(PredefinedAlertCatalog.APM_ERROR_SPIKE, resource), String.format(Locale.ROOT,
                        "%s: error rate is back to %s%% (normal %s%%).", c.service(), num(rate), num(normal)));
            }
            if (c.p95() != null && b.p95() != null) {
                double latencyAt = Math.max(LATENCY_TIMES * b.p95(), b.p95() + LATENCY_PLUS_MS);
                if (c.p95() >= latencyAt) {
                    if (!instance.isBlank()) {
                        hits.add(new AppSignals.Hit(PredefinedAlertCatalog.APM_LATENCY_SPIKE, resource, instance, String.format(Locale.ROOT,
                                "%s: p95 response time %d ms over %d requests in the last 10 minutes (normal %d ms over the last 24 hours;"
                                        + " alert at %d ms: 2 times normal and at least 100 ms above it).",
                                c.service(), Math.round(c.p95()), c.n(), Math.round(b.p95()), Math.round(latencyAt)), now, false));
                    }
                } else {
                    healthy.put(AppSignals.healthKey(PredefinedAlertCatalog.APM_LATENCY_SPIKE, resource), String.format(Locale.ROOT,
                            "%s: p95 response time is back to %d ms (normal %d ms).", c.service(), Math.round(c.p95()), Math.round(b.p95())));
                }
            }
        }
        for (Stats b : base.values()) {
            Stats c = cur.get(b.service());
            if (c != null && c.n() > 0) {
                continue;
            }
            double perMinute = (double) b.n() / BASELINE_MINUTES;
            double share = (double) b.minutes() / BASELINE_MINUTES;
            if (share < TRAFFIC_MINUTES_SHARE || perMinute < TRAFFIC_MIN_PER_MINUTE || b.topInstance().isBlank() || b.instances().isEmpty()
                    || !freshHosts.containsAll(b.instances())) {
                continue; // not steady traffic, or a host it ran on is down or gone ("Host down" covers it)
            }
            hits.add(new AppSignals.Hit(PredefinedAlertCatalog.APM_TRAFFIC_STOPPED, ApmAlertSignals.SERVICE + b.service(), b.topInstance(),
                    String.format(Locale.ROOT, "%s received no requests in the last 10 minutes (alert after 10 minutes with none); it normally gets"
                                    + " %s requests a minute (requests in %d%% of minutes over the last 24 hours).",
                            b.service(), num(perMinute), Math.min(100, Math.round(share * 100))), now, false));
        }
        return new AppSignals.Reading(hits, healthy, Set.of(PredefinedAlertCatalog.APM_ERROR_SPIKE, PredefinedAlertCatalog.APM_LATENCY_SPIKE,
                PredefinedAlertCatalog.APM_TRAFFIC_STOPPED));
    }
    /** 18, 0.4, 5.4: whole numbers from 10 up, one decimal below. */
    static String num(double v) {
        if (Math.abs(v) >= 10) {
            return Long.toString(Math.round(v));
        }
        String s = String.format(Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }
}
