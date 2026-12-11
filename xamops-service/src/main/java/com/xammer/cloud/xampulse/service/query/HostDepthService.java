package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpHostDiskPerf;
import com.xammer.cloud.xampulse.dto.XpHostNetHealth;
import com.xammer.cloud.xampulse.service.insight.ThrottleRadarService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The host page's disk performance and network health, from counters the agent already sends (hostmetrics disk and
 * network scrapers, and the xampulse_ec2 receiver's /proc/net counters). Rates are the builder's per-series rates
 * ({@link TenantScopedQueryBuilder#metricSeries} with "rate": restarts leave a gap, never a spike); range values are exact
 * counter increases ({@link TenantScopedQueryBuilder#counterIncrease}), the way Throttle Radar reads them.
 *
 * <p>Two derived values divide counters of the same series and the same step, never subtract them: the average time one
 * operation took (time spent on reads over reads done), and the retransmitted share (segments sent again over segments
 * sent; the kernel counts a retransmission in RetransSegs only, so the two never overlap). Listen drops and listen
 * overflows do overlap (every overflow is also a drop) and are shown side by side, never added.
 */
@Service("xpHostDepthService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class HostDepthService {

    static final String DISK_OPS = "system.disk.operations", DISK_OP_TIME = "system.disk.operation_time",
            DISK_IO_TIME = "system.disk.io_time", DISK_WEIGHTED = "system.disk.weighted_io_time";
    static final String TCP_SEGMENTS = "xp.tcp.segments", LISTEN_QUEUE = "xp.tcp.listen_queue",
            NIC_ERRORS = "system.network.errors", NIC_DROPPED = "system.network.dropped",
            CONNTRACK_COUNT = "system.network.conntrack.count", CONNTRACK_MAX = "system.network.conntrack.max";
    /** A step with fewer segments sent than this is too little traffic for its retransmitted share to mean anything. */
    static final double MIN_SEGMENTS_PER_STEP = 1_000;
    /** "Now" for the connection-tracking table: its newest value within this long before the range ends. */
    static final Duration RECENT = Duration.ofMinutes(15);

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public HostDepthService(QueryScopeFactory scopes, ClickHouseExecutor executor) {
        this.scopes = scopes;
        this.executor = executor;
    }

    private QueryScope hostScope(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        QueryScope authorised = scopes.build(user, List.of(accountId), from, to);
        return new QueryScope(authorised.accountIds(), from, to, List.of(), List.of(instanceId), List.of(), List.of());
    }

    // ------------------------------------------------------------------ disk

    public XpHostDiskPerf diskPerf(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        QueryScope range = hostScope(user, accountId, instanceId, from, to);
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);
        MetricSpec.LabelFilter whole = new MetricSpec.LabelFilter("device", "=~", HostQueryService.WHOLE_DISK);
        DiskInputs in = new DiskInputs(
                rateRows(range, plan, DISK_OPS, List.of("device", "direction"), List.of(whole)),
                rateRows(range, plan, DISK_OP_TIME, List.of("device", "direction"), List.of(whole)),
                rateRows(range, plan, DISK_IO_TIME, List.of("device"), List.of(whole)),
                rateRows(range, plan, DISK_WEIGHTED, List.of("device"), List.of(whole)),
                increase(range, DISK_OPS, List.of(whole, new MetricSpec.LabelFilter("direction", "=", "read")), "device"),
                increase(range, DISK_OPS, List.of(whole, new MetricSpec.LabelFilter("direction", "=", "write")), "device"),
                increase(range, DISK_OP_TIME, List.of(whole, new MetricSpec.LabelFilter("direction", "=", "read")), "device"),
                increase(range, DISK_OP_TIME, List.of(whole, new MetricSpec.LabelFilter("direction", "=", "write")), "device"),
                increase(range, DISK_IO_TIME, List.of(whole), "device"),
                increase(range, DISK_WEIGHTED, List.of(whole), "device"));
        return new XpHostDiskPerf(instanceId, from, to, plan.stepSec(), disks(in));
    }

    /** A counter's measured increase over the range and the seconds it covers. */
    record Inc(double inc, double secs) {
        Double rate() {
            return secs > 0 ? inc / secs : null;
        }
    }

    /** Rate rows ({@code t, g0[, g1], v}) and range increases per device, as the store returns them. */
    record DiskInputs(List<Map<String, Object>> ops, List<Map<String, Object>> opTime, List<Map<String, Object>> ioTime,
                      List<Map<String, Object>> weighted, Map<String, Inc> readOps, Map<String, Inc> writeOps,
                      Map<String, Inc> readTime, Map<String, Inc> writeTime, Map<String, Inc> busy, Map<String, Inc> queue) {}

    /** Pure: one entry per whole disk that reported anything, in device order. */
    static List<XpHostDiskPerf.Disk> disks(DiskInputs in) {
        Map<String, TreeMap<Long, Double>> readOps = byDevice(in.ops(), "read"), writeOps = byDevice(in.ops(), "write");
        Map<String, TreeMap<Long, Double>> readTime = byDevice(in.opTime(), "read"), writeTime = byDevice(in.opTime(), "write");
        Map<String, TreeMap<Long, Double>> busy = byDevice(in.ioTime(), null), queue = byDevice(in.weighted(), null);
        TreeSet<String> devices = new TreeSet<>();
        List.of(readOps, writeOps, readTime, writeTime, busy, queue).forEach(m -> devices.addAll(m.keySet()));
        List.of(in.readOps(), in.writeOps(), in.busy(), in.queue()).forEach(m -> devices.addAll(m.keySet()));
        List<XpHostDiskPerf.Disk> out = new ArrayList<>();
        for (String d : devices) {
            Map<String, List<double[]>> series = new LinkedHashMap<>();
            TreeMap<Long, Double> readMs = perOperationMs(readTime.get(d), readOps.get(d));
            TreeMap<Long, Double> writeMs = perOperationMs(writeTime.get(d), writeOps.get(d));
            TreeMap<Long, Double> busyPct = scaled(busy.get(d), 100, 100.0);
            put(series, "read_ms", readMs);
            put(series, "write_ms", writeMs);
            put(series, "read_iops", readOps.get(d));
            put(series, "write_iops", writeOps.get(d));
            put(series, "busy_pct", busyPct);
            put(series, "queue", queue.get(d));
            Map.Entry<Long, Double> peakRead = peak(readMs), peakWrite = peak(writeMs), peakQueue = peak(queue.get(d));
            Inc busyInc = in.busy().get(d);
            out.add(new XpHostDiskPerf.Disk(d,
                    msPerOperation(in.readTime().get(d), in.readOps().get(d)), msPerOperation(in.writeTime().get(d), in.writeOps().get(d)),
                    rateOf(in.readOps().get(d)), rateOf(in.writeOps().get(d)),
                    busyInc == null || busyInc.rate() == null ? null : Math.min(100.0, busyInc.rate() * 100),
                    rateOf(in.queue().get(d)),
                    peakRead == null ? null : peakRead.getValue(), peakRead == null ? null : peakRead.getKey(),
                    peakWrite == null ? null : peakWrite.getValue(), peakWrite == null ? null : peakWrite.getKey(),
                    peakQueue == null ? null : peakQueue.getValue(), series));
        }
        return out;
    }

    /** Range average time per operation in ms: time spent over operations done. Null when no operation was done. */
    static Double msPerOperation(Inc time, Inc ops) {
        if (time == null || ops == null || ops.inc() <= 0) {
            return null;
        }
        return Math.max(0, time.inc()) / ops.inc() * 1000.0;
    }

    /** Per step: seconds spent per second over operations per second = seconds per operation, in ms. Idle steps have none. */
    static TreeMap<Long, Double> perOperationMs(TreeMap<Long, Double> time, TreeMap<Long, Double> ops) {
        TreeMap<Long, Double> out = new TreeMap<>();
        if (time == null || ops == null) {
            return out;
        }
        ops.forEach((t, o) -> {
            Double s = time.get(t);
            if (s != null && o != null && o > 0) {
                out.put(t, Math.max(0, s) / o * 1000.0);
            }
        });
        return out;
    }

    // ------------------------------------------------------------------ network

    public XpHostNetHealth netHealth(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        QueryScope range = hostScope(user, accountId, instanceId, from, to);
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);
        MetricSpec.LabelFilter nic = new MetricSpec.LabelFilter("device", "=~", HostQueryService.PHYSICAL_NIC);
        Instant recentFrom = to.minus(RECENT).isBefore(from) ? from : to.minus(RECENT);
        Map<String, Double> now = new LinkedHashMap<>();
        Map<String, Long> nowTs = new LinkedHashMap<>();
        for (Map<String, Object> r : executor.query(builder.latestMetricsBetween(range.withRange(recentFrom, to), recentFrom.getEpochSecond(),
                to.getEpochSecond(), List.of(CONNTRACK_COUNT, CONNTRACK_MAX)))) {
            Double v = Rows.dOrNull(r, "v");
            String metric = Rows.s(r, "metric");
            long ts = Rows.l(r, "last_ts");
            if (v != null && Double.isFinite(v) && ts >= nowTs.getOrDefault(metric, Long.MIN_VALUE)) {
                now.put(metric, v);
                nowTs.put(metric, ts);
            }
        }
        NetInputs in = new NetInputs(plan.stepSec(),
                increase(range, TCP_SEGMENTS, List.of(), "type"), increase(range, LISTEN_QUEUE, List.of(), "event"),
                increase(range, NIC_ERRORS, List.of(nic), "direction"), increase(range, NIC_DROPPED, List.of(nic), "direction"),
                rateRows(range, plan, TCP_SEGMENTS, List.of("type"), List.of()),
                rateRows(range, plan, LISTEN_QUEUE, List.of("event"), List.of()),
                rateRows(range, plan, NIC_ERRORS, List.of("direction"), List.of(nic)),
                rateRows(range, plan, NIC_DROPPED, List.of("direction"), List.of(nic)),
                rows(range, plan, new MetricSpec(CONNTRACK_COUNT, "max", List.of(), List.of())),
                rows(range, plan, new MetricSpec(CONNTRACK_MAX, "max", List.of(), List.of())),
                now.get(CONNTRACK_COUNT), now.get(CONNTRACK_MAX));
        return netHealth(instanceId, from, to, in);
    }

    /** Range increases by label value, rate rows ({@code t, g0, v}), gauge rows ({@code t, v}) and the table's newest size. */
    record NetInputs(int stepSec, Map<String, Inc> segments, Map<String, Inc> listen, Map<String, Inc> errors, Map<String, Inc> dropped,
                     List<Map<String, Object>> segmentRates, List<Map<String, Object>> listenRates, List<Map<String, Object>> errorRates,
                     List<Map<String, Object>> dropRates, List<Map<String, Object>> conntrackCount, List<Map<String, Object>> conntrackMax,
                     Double conntrackNow, Double conntrackMaxNow) {}

    /** Pure. */
    static XpHostNetHealth netHealth(String instanceId, Instant from, Instant to, NetInputs in) {
        Map<String, List<double[]>> series = new LinkedHashMap<>();

        XpHostNetHealth.Tcp tcp = null;
        Inc out = in.segments().get("out"), retrans = in.segments().get("retrans");
        Inc drops = in.listen().get("drop"), overflows = in.listen().get("overflow");
        if (out != null || retrans != null || drops != null || overflows != null) {
            boolean enough = out != null && retrans != null && out.inc() >= ThrottleRadarService.MIN_SEGMENTS;
            Double share = enough ? retrans.inc() / out.inc() : null;
            String retransLevel = share == null ? null : share >= ThrottleRadarService.RETRANS_CRIT ? "CRITICAL"
                    : share >= ThrottleRadarService.RETRANS_WARN ? "WARNING" : "OK";
            String listenLevel = overflows == null ? null : overflows.inc() <= 0 ? "OK"
                    : overflows.rate() != null && overflows.rate() >= ThrottleRadarService.LISTEN_OVERFLOW_CRIT_PER_SEC ? "CRITICAL" : "WARNING";
            tcp = new XpHostNetHealth.Tcp(out == null ? null : out.inc(), retrans == null ? null : retrans.inc(),
                    share == null ? null : share * 100, enough, retransLevel,
                    drops == null ? null : drops.inc(), overflows == null ? null : overflows.inc(), listenLevel);
        }
        Map<String, TreeMap<Long, Double>> segs = byLabel(in.segmentRates());
        TreeMap<Long, Double> retransPct = new TreeMap<>();
        TreeMap<Long, Double> outRate = segs.getOrDefault("out", new TreeMap<>());
        TreeMap<Long, Double> retransRate = segs.getOrDefault("retrans", new TreeMap<>());
        outRate.forEach((t, o) -> {
            Double r = retransRate.get(t);
            if (r != null && o != null && o * in.stepSec() >= MIN_SEGMENTS_PER_STEP) {
                retransPct.put(t, Math.max(0, r) / o * 100);
            }
        });
        put(series, "retrans_pct", retransPct);
        Map<String, TreeMap<Long, Double>> listen = byLabel(in.listenRates());
        put(series, "listen_drops", listen.get("drop"));
        put(series, "listen_overflows", listen.get("overflow"));

        XpHostNetHealth.Nic nic = null;
        if (!in.errors().isEmpty() || !in.dropped().isEmpty()) {
            nic = new XpHostNetHealth.Nic(incOf(in.errors().get("receive")), incOf(in.errors().get("transmit")),
                    incOf(in.dropped().get("receive")), incOf(in.dropped().get("transmit")));
        }
        Map<String, TreeMap<Long, Double>> errors = byLabel(in.errorRates()), dropped = byLabel(in.dropRates());
        put(series, "nic_errors_in", errors.get("receive"));
        put(series, "nic_errors_out", errors.get("transmit"));
        put(series, "nic_dropped_in", dropped.get("receive"));
        put(series, "nic_dropped_out", dropped.get("transmit"));

        TreeMap<Long, Double> count = gauge(in.conntrackCount()), max = gauge(in.conntrackMax());
        TreeMap<Long, Double> fill = new TreeMap<>();
        count.forEach((t, c) -> {
            Map.Entry<Long, Double> m = max.floorEntry(t) != null ? max.floorEntry(t) : max.ceilingEntry(t);
            if (m != null && m.getValue() > 0) {
                fill.put(t, Math.min(100, c / m.getValue() * 100));
            }
        });
        put(series, "conntrack_pct", fill);
        put(series, "conntrack_count", count);
        XpHostNetHealth.Conntrack conntrack = null;
        if (in.conntrackNow() != null || in.conntrackMaxNow() != null || !count.isEmpty()) {
            Double nowFill = in.conntrackNow() != null && in.conntrackMaxNow() != null && in.conntrackMaxNow() > 0
                    ? in.conntrackNow() / in.conntrackMaxNow() : null;
            String level = nowFill == null ? null : nowFill >= ThrottleRadarService.CONNTRACK_CRIT ? "CRITICAL"
                    : nowFill >= ThrottleRadarService.CONNTRACK_WARN ? "WARNING" : "OK";
            Map.Entry<Long, Double> peakFill = peak(fill);
            conntrack = new XpHostNetHealth.Conntrack(in.conntrackNow(), in.conntrackMaxNow(), peakFill == null ? null : peakFill.getValue(), level);
        }
        return new XpHostNetHealth(instanceId, from, to, in.stepSec(), tcp, nic, conntrack, series);
    }

    // ------------------------------------------------------------------ helpers

    private List<Map<String, Object>> rateRows(QueryScope range, TenantScopedQueryBuilder.MetricPlan plan, String metric,
                                               List<String> groupBy, List<MetricSpec.LabelFilter> filters) {
        return rows(range, plan, new MetricSpec(metric, "rate", groupBy, filters));
    }

    private List<Map<String, Object>> rows(QueryScope range, TenantScopedQueryBuilder.MetricPlan plan, MetricSpec spec) {
        List<Map<String, Object>> r = executor.query(builder.metricSeries(range, spec, plan));
        return r == null ? List.of() : r;
    }

    private Map<String, Inc> increase(QueryScope range, String metric, List<MetricSpec.LabelFilter> filters, String group) {
        Map<String, Inc> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = executor.query(builder.counterIncrease(range, metric, filters, group));
        for (Map<String, Object> r : rows == null ? List.<Map<String, Object>>of() : rows) {
            String g = Rows.s(r, "g0");
            Double inc = Rows.dOrNull(r, "inc");
            Double secs = Rows.dOrNull(r, "secs");
            if (!g.isEmpty() && inc != null && secs != null && secs > 0) {
                out.put(g, new Inc(Math.max(0, inc), secs));
            }
        }
        return out;
    }

    /** Rate rows grouped by device (g0) and, when given, one direction (g1), as epoch ms to value. */
    static Map<String, TreeMap<Long, Double>> byDevice(List<Map<String, Object>> rows, String direction) {
        Map<String, TreeMap<Long, Double>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Double v = Rows.dOrNull(r, "v");
            String device = Rows.s(r, "g0");
            if (v == null || !Double.isFinite(v) || device.isEmpty() || (direction != null && !direction.equals(Rows.s(r, "g1")))) {
                continue;
            }
            out.computeIfAbsent(device, k -> new TreeMap<>()).put(Rows.l(r, "t") * 1000L, Math.max(0, v));
        }
        return out;
    }

    /** Rate rows grouped by one label (g0), as epoch ms to value. */
    static Map<String, TreeMap<Long, Double>> byLabel(List<Map<String, Object>> rows) {
        Map<String, TreeMap<Long, Double>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Double v = Rows.dOrNull(r, "v");
            String g = Rows.s(r, "g0");
            if (v != null && Double.isFinite(v) && !g.isEmpty()) {
                out.computeIfAbsent(g, k -> new TreeMap<>()).put(Rows.l(r, "t") * 1000L, Math.max(0, v));
            }
        }
        return out;
    }

    /** Ungrouped rows ({@code t, v}) as epoch ms to value. */
    static TreeMap<Long, Double> gauge(List<Map<String, Object>> rows) {
        TreeMap<Long, Double> out = new TreeMap<>();
        for (Map<String, Object> r : rows) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null && Double.isFinite(v)) {
                out.put(Rows.l(r, "t") * 1000L, v);
            }
        }
        return out;
    }

    private static TreeMap<Long, Double> scaled(TreeMap<Long, Double> in, double factor, double cap) {
        TreeMap<Long, Double> out = new TreeMap<>();
        if (in != null) {
            in.forEach((t, v) -> out.put(t, Math.min(cap, v * factor)));
        }
        return out;
    }

    private static Map.Entry<Long, Double> peak(TreeMap<Long, Double> s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        Map.Entry<Long, Double> best = null;
        for (Map.Entry<Long, Double> e : s.entrySet()) {
            if (best == null || e.getValue() > best.getValue()) {
                best = e;
            }
        }
        return best;
    }

    private static Double rateOf(Inc i) {
        return i == null ? null : i.rate();
    }

    private static Double incOf(Inc i) {
        return i == null ? null : i.inc();
    }

    private static void put(Map<String, List<double[]>> series, String key, TreeMap<Long, Double> points) {
        if (points == null || points.isEmpty()) {
            return;
        }
        List<double[]> list = new ArrayList<>(points.size());
        points.forEach((t, v) -> list.add(new double[] {t, v}));
        series.put(key, list);
    }
}
