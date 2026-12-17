package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpHostJvms;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The Java card of the host page: every JVM on one host, from the xp.jvm.* metrics the agent reads from each JVM's
 * performance counters. A JVM is identified by its {@code jvm} label (container name, else jar or main class), which
 * stays the same across restarts, so a crash shows as its heap dropping and its uptime starting again.
 */
@Service("xpJvmQueryService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class JvmQueryService {

    static final List<String> LATEST = List.of("xp.jvm.heap.used", "xp.jvm.heap.committed", "xp.jvm.heap.max", "xp.jvm.heap.utilization",
            "xp.jvm.metaspace.used", "xp.jvm.threads", "xp.jvm.uptime", "xp.jvm.info");
    /** "Now" is the latest point within this long before the range ends. */
    static final Duration RECENT = Duration.ofMinutes(15);
    /** Garbage collection and the heap's floor are judged over this window, as the predefined alerts judge them. */
    static final Duration JUDGED = Duration.ofMinutes(5);
    static final int MAX_JVMS = 40;

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public JvmQueryService(QueryScopeFactory scopes, ClickHouseExecutor executor) {
        this.scopes = scopes;
        this.executor = executor;
    }

    public XpHostJvms jvms(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        QueryScope authorised = scopes.build(user, List.of(accountId), from, to);
        return jvmsInScope(new QueryScope(authorised.accountIds(), from, to, List.of(), List.of(instanceId), List.of(), List.of()), instanceId);
    }

    /** The JVMs of one host in an already authorised scope (the scope's instance filter names that host). */
    XpHostJvms jvmsInScope(QueryScope range, String instanceId) {
        Instant from = range.from();
        Instant to = range.to();
        Instant recentFrom = max(from, to.minus(RECENT));
        Instant judgedFrom = max(from, to.minus(JUDGED));
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);

        Map<String, Acc> jvms = new TreeMap<>();
        latest(executor.query(builder.latestMetricsBetween(range.withRange(recentFrom, to), recentFrom.getEpochSecond(), to.getEpochSecond(), LATEST)), jvms);
        for (Map<String, Object> r : executor.query(builder.counterIncreaseByLabel(range.withRange(judgedFrom, to), "xp.jvm.gc.time", "jvm"))) {
            Double inc = Rows.dOrNull(r, "inc");
            Double secs = Rows.dOrNull(r, "secs");
            if (inc != null && secs != null && secs > 0) {
                acc(jvms, Rows.s(r, "g1")).gcSharePct = round1(Math.min(1.0, inc / secs) * 100);
            }
        }
        for (Map<String, Object> r : executor.query(builder.labelWindowAgg(range.withRange(judgedFrom, to), "xp.jvm.heap.utilization", "min", "jvm"))) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null && Double.isFinite(v)) {
                acc(jvms, Rows.s(r, "g1")).heapFloorPct = round1(v * 100);
            }
        }
        // Over the range: heap in use is the sum of the generations' series, the maximum one series, collection time a rate.
        for (Map<String, Object> r : executor.query(builder.metricSeries(range,
                new MetricSpec("xp.jvm.heap.used", "avg", List.of("jvm", "generation"), List.of()), plan))) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null) {
                acc(jvms, Rows.s(r, "g0")).point(Rows.l(r, "t")).used += v;
                acc(jvms, Rows.s(r, "g0")).point(Rows.l(r, "t")).haveUsed = true;
            }
        }
        for (Map<String, Object> r : executor.query(builder.metricSeries(range,
                new MetricSpec("xp.jvm.heap.max", "max", List.of("jvm"), List.of()), plan))) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null) {
                acc(jvms, Rows.s(r, "g0")).point(Rows.l(r, "t")).max = v;
            }
        }
        for (Map<String, Object> r : executor.query(builder.metricSeries(range,
                new MetricSpec("xp.jvm.gc.time", "rate", List.of("jvm"), List.of()), plan))) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null && Double.isFinite(v)) {
                acc(jvms, Rows.s(r, "g0")).point(Rows.l(r, "t")).gc = round1(Math.min(1.0, Math.max(0.0, v)) * 100);
            }
        }

        List<XpHostJvms.Jvm> out = new ArrayList<>();
        for (Map.Entry<String, Acc> e : jvms.entrySet()) {
            if (e.getKey().isEmpty() || out.size() >= MAX_JVMS) {
                continue;
            }
            out.add(e.getValue().toJvm(e.getKey()));
        }
        return new XpHostJvms(instanceId, from, to, plan.stepSec(), out);
    }

    /** Folds the latest point of each series into its JVM: generations add up, and the newest info row names the pid. */
    static void latest(List<Map<String, Object>> rows, Map<String, Acc> jvms) {
        for (Map<String, Object> r : rows) {
            Map<String, String> l = labels(Rows.s(r, "labels_key"));
            String name = l.get("jvm");
            Double v = Rows.dOrNull(r, "v");
            if (name == null || name.isEmpty() || v == null) {
                continue;
            }
            Acc a = acc(jvms, name);
            long ts = Rows.l(r, "last_ts");
            a.lastSeen = Math.max(a.lastSeen, ts);
            if (l.containsKey("container.name")) {
                a.container = l.get("container.name");
            }
            switch (Rows.s(r, "metric")) {
                case "xp.jvm.heap.used" -> a.heapUsed = (a.heapUsed == null ? 0 : a.heapUsed) + v;
                case "xp.jvm.heap.committed" -> a.heapCommitted = v;
                case "xp.jvm.heap.max" -> a.heapMax = v;
                case "xp.jvm.heap.utilization" -> a.heapUsedPct = round1(v * 100);
                case "xp.jvm.metaspace.used" -> a.metaspace = v;
                case "xp.jvm.uptime" -> a.uptime = v;
                case "xp.jvm.threads" -> {
                    if ("live".equals(l.get("state"))) {
                        a.threadsLive = v;
                    } else if ("daemon".equals(l.get("state"))) {
                        a.threadsDaemon = v;
                    }
                }
                case "xp.jvm.info" -> {
                    if (ts >= a.infoTs) { // a restart within the window leaves the old pid's row behind
                        a.infoTs = ts;
                        a.pid = emptyToNull(l.get("pid"));
                        a.version = emptyToNull(l.get("version"));
                        a.vm = emptyToNull(l.get("vm"));
                        a.main = emptyToNull(l.get("main"));
                    }
                }
                default -> { }
            }
        }
    }

    static Map<String, String> labels(String key) {
        Map<String, String> m = new HashMap<>();
        for (String kv : key.split(",")) {
            int eq = kv.indexOf('=');
            if (eq > 0) {
                m.put(kv.substring(0, eq), kv.substring(eq + 1));
            }
        }
        return m;
    }

    private static Acc acc(Map<String, Acc> jvms, String name) {
        return jvms.computeIfAbsent(name, k -> new Acc());
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    static Double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    static final class Acc {
        String container;
        String pid;
        String version;
        String vm;
        String main;
        Double heapUsed;
        Double heapCommitted;
        Double heapMax;
        Double heapUsedPct;
        Double heapFloorPct;
        Double metaspace;
        Double threadsLive;
        Double threadsDaemon;
        Double uptime;
        Double gcSharePct;
        long lastSeen;
        long infoTs = Long.MIN_VALUE;
        final TreeMap<Long, P> points = new TreeMap<>();

        P point(long t) {
            return points.computeIfAbsent(t, k -> new P());
        }

        XpHostJvms.Jvm toJvm(String name) {
            List<XpHostJvms.Point> series = new ArrayList<>(points.size());
            long seriesLast = 0;
            for (Map.Entry<Long, P> e : points.entrySet()) {
                P p = e.getValue();
                series.add(new XpHostJvms.Point(e.getKey(), p.haveUsed ? p.used : null, p.max, p.gc));
                if (p.haveUsed) {
                    seriesLast = e.getKey();
                }
            }
            long seen = Math.max(lastSeen, seriesLast);
            return new XpHostJvms.Jvm(name, container, pid, version, vm, main, heapUsed, heapCommitted, heapMax, heapUsedPct,
                    heapFloorPct, metaspace, threadsLive, threadsDaemon, uptime, gcSharePct,
                    seen > 0 ? Instant.ofEpochSecond(seen) : null, series);
        }
    }

    static final class P {
        double used;
        boolean haveUsed;
        Double max;
        Double gc;
    }
}
