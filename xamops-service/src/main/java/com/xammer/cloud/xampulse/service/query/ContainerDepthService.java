package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpContainerInside;
import com.xammer.cloud.xampulse.dto.XpHostJvms;
import com.xammer.cloud.xampulse.dto.XpHostLimits.Finding;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Inside one container (by name on one host): the processes running in it and where its memory goes at the end of the
 * page's range, what it keeps on disk, and the requests it served. Only what was measured is shown; a part that is not
 * reported is null, never 0.
 *
 * <p>Memory has three sources that overlap, so they are never added together: docker_stats' usage (what the limit
 * applies to: all memory charged to the container except file cache not touched lately), the agent's count of the
 * processes' own memory (RssAnon, part of that usage), and the container's file cache (active and inactive, so partly
 * inside the usage and partly outside it). The only figure worked out is usage minus own memory, which is what the usage
 * holds besides the processes' own memory; it is left out when own memory is the larger (forked workers count pages they
 * share once per process).
 */
@Service("xpContainerDepthService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ContainerDepthService {

    static final String USED = "container.memory.usage.total", LIMIT = "container.memory.usage.limit",
            FILE_V2 = "container.memory.file", FILE_V1 = "container.memory.total_cache", OWNER = HostUsageQueryService.MEMORY_OWNER,
            CPUS = "system.cpu.logical.count";
    /** "Now" is the newest value within this long before the range ends. */
    static final Duration RECENT = Duration.ofMinutes(15);
    /** The newest process scrape is looked for this far back from the range's end. */
    static final long PROCESS_LOOKBACK_SEC = 600;
    /** Process points stamped this close to the newest scrape belong to it (as on the Infrastructure page). */
    static final long SAME_SCRAPE_SEC = InfrastructureService.SAME_SCRAPE_SEC;
    static final int MAX_PROCESSES = 100;
    /** Java's maximum heap at this share of the container's limit leaves too little room for memory outside the heap. */
    static final double HEAP_NEAR_LIMIT = 0.90;
    static final double SWAP_WARN_BYTES = 64.0 * 1024 * 1024;

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final ContainerNameService names;
    private final JvmQueryService jvms;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public ContainerDepthService(QueryScopeFactory scopes, ClickHouseExecutor executor, ContainerNameService names, JvmQueryService jvms) {
        this.scopes = scopes;
        this.executor = executor;
        this.names = names;
        this.jvms = jvms;
    }

    private QueryScope hostScope(ClientUserDetails user, Long accountId, String instanceId, String name, Instant from, Instant to) {
        if (name == null || !ContainerDetailService.NAME.matcher(name).matches()) {
            throw XamPulseException.notFound();
        }
        QueryScope authorised = scopes.build(user, List.of(accountId), from, to);
        return new QueryScope(authorised.accountIds(), from, to, List.of(), List.of(instanceId), List.of(), List.of());
    }

    private static Instant end(Instant to) {
        Instant now = Instant.now();
        return to.isAfter(now) ? now : to;
    }

    // ------------------------------------------------------------------ processes

    public XpContainerInside.Processes processes(ClientUserDetails user, Long accountId, String instanceId, String name, Instant from, Instant to) {
        QueryScope range = hostScope(user, accountId, instanceId, name, from, to);
        long at = end(to).getEpochSecond();
        List<Map<String, Object>> rows = executor.query(builder.processAt(range, instanceId, at, PROCESS_LOOKBACK_SEC));
        Double hostBytes = HostMemory.totals(executor, builder, range, at - RECENT.toSeconds()).get(accountId + "/" + instanceId);
        return processesOf(instanceId, name, rows == null ? List.of() : rows, names.names(accountId), hostBytes, hostCpus(range, at));
    }

    /** The host's vCPUs (system.cpu.logical.count) in the 15 minutes before {@code at}; null when not reported. */
    private Integer hostCpus(QueryScope range, long at) {
        long since = at - RECENT.toSeconds();
        List<Map<String, Object>> rows = executor.query(builder.latestMetricsBetween(range.withRange(Instant.ofEpochSecond(since), Instant.ofEpochSecond(at)),
                since, at, List.of(CPUS)));
        return cpusOf(rows == null ? List.of() : rows);
    }

    /** Pure: the newest vCPU count among {@code rows} (latestMetricsBetween), or null. */
    static Integer cpusOf(List<Map<String, Object>> rows) {
        Double v = null;
        long newest = Long.MIN_VALUE;
        for (Map<String, Object> r : rows) {
            Double x = Rows.dOrNull(r, "v");
            long t = Rows.l(r, "last_ts");
            if (CPUS.equals(Rows.s(r, "metric")) && x != null && Double.isFinite(x) && x >= 1 && t >= newest) {
                v = x;
                newest = t;
            }
        }
        return v == null ? null : (int) Math.round(v);
    }

    /** Pure: the latest scrape's processes whose cgroup names a container called {@code name}. */
    static XpContainerInside.Processes processesOf(String instanceId, String name, List<Map<String, Object>> rows,
                                                   Map<String, String> containerNames, Double hostBytes, Integer hostCpus) {
        Map<String, Long> latest = new HashMap<>();
        for (Map<String, Object> r : rows) {
            latest.merge(Rows.s(r, "metric"), Rows.l(r, "last_t"), Math::max);
        }
        long newest = latest.values().stream().mapToLong(Long::longValue).max().orElse(0);
        Map<String, Agg> byPid = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String metric = Rows.s(r, "metric");
            String pid = Rows.s(r, "pid");
            if (pid.isEmpty() || Rows.l(r, "last_t") < latest.get(metric) - SAME_SCRAPE_SEC) {
                continue; // ended, or under the reporting threshold in the newest scrape
            }
            Cgroups.Where w = Cgroups.parse(Rows.s(r, "cgroup"));
            if (w.containerId() == null || !name.equals(containerNames.get(w.containerId()))) {
                continue;
            }
            Agg a = byPid.computeIfAbsent(pid, k -> new Agg());
            if (a.name == null && !Rows.s(r, "name").isEmpty()) {
                a.name = Rows.s(r, "name");
            }
            if (a.user == null && !Rows.s(r, "user").isEmpty()) {
                a.user = Rows.s(r, "user");
            }
            Double v = Rows.dOrNull(r, "v");
            if (v != null && Double.isFinite(v)) {
                // process.cpu.utilization is a fraction of the whole host's CPU; process.memory.utilization is already a
                // percentage of its RAM (see ProcessQueryService).
                if ("process.cpu.utilization".equals(metric)) {
                    a.cpu = Math.max(0, v) * 100.0;
                } else if ("process.memory.utilization".equals(metric)) {
                    a.mem = Math.max(0, v);
                }
            }
        }
        List<XpContainerInside.Process> out = new ArrayList<>();
        byPid.forEach((pid, a) -> {
            long p;
            try {
                p = Long.parseLong(pid.trim());
            } catch (NumberFormatException e) {
                return;
            }
            Double bytes = a.mem != null && hostBytes != null ? a.mem / 100.0 * hostBytes : null;
            out.add(new XpContainerInside.Process(p, a.name == null ? "pid " + p : a.name, a.user, a.cpu, a.mem, bytes));
        });
        out.sort(Comparator.comparing((XpContainerInside.Process x) -> -(x.cpuPct() == null ? -1 : x.cpuPct()))
                .thenComparing(x -> -(x.memPct() == null ? -1 : x.memPct())).thenComparing(XpContainerInside.Process::pid));
        return new XpContainerInside.Processes(instanceId, name, !rows.isEmpty(), newest > 0 ? Instant.ofEpochSecond(newest) : null,
                hostBytes, hostCpus, List.copyOf(out.subList(0, Math.min(MAX_PROCESSES, out.size()))));
    }

    private static final class Agg {
        String name;
        String user;
        Double cpu;
        Double mem;
    }

    // ------------------------------------------------------------------ memory

    public XpContainerInside.Memory memory(ClientUserDetails user, Long accountId, String instanceId, String name, Instant from, Instant to) {
        QueryScope range = hostScope(user, accountId, instanceId, name, from, to);
        Instant at = end(to);
        Instant recentFrom = at.minus(RECENT).isBefore(from) ? from : at.minus(RECENT);
        List<Map<String, Object>> latest = executor.query(builder.latestMetricsBetween(range.withRange(recentFrom, at),
                recentFrom.getEpochSecond(), at.getEpochSecond(), List.of(USED, LIMIT, FILE_V2, FILE_V1, OWNER)));
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);
        MetricSpec.LabelFilter byName = new MetricSpec.LabelFilter("container.name", "=", name);
        Map<String, List<Map<String, Object>>> series = new LinkedHashMap<>();
        series.put("used", seriesRows(range, plan, new MetricSpec(USED, "avg", List.of(), List.of(byName))));
        series.put("app", seriesRows(range, plan, new MetricSpec(OWNER, "avg", List.of(), List.of(
                new MetricSpec.LabelFilter("owner", "=", name), new MetricSpec.LabelFilter("owner.type", "=", "container"),
                new MetricSpec.LabelFilter("state", "=", "resident")))));
        List<Map<String, Object>> file = seriesRows(range, plan, new MetricSpec(FILE_V2, "avg", List.of(), List.of(byName)));
        series.put("file_cache", file.isEmpty() ? seriesRows(range, plan, new MetricSpec(FILE_V1, "avg", List.of(), List.of(byName))) : file);
        Double hostBytes = HostMemory.totals(executor, builder, range, recentFrom.getEpochSecond()).get(accountId + "/" + instanceId);
        List<XpHostJvms.Jvm> javas = new ArrayList<>();
        try {
            jvms.jvmsInScope(range, instanceId).jvms().stream().filter(j -> name.equals(j.container())).forEach(javas::add);
        } catch (RuntimeException e) {
            // Java is extra: the memory split still stands without it.
        }
        return memoryOf(instanceId, name, latest == null ? List.of() : latest, hostBytes, javas, plan.stepSec(), series);
    }

    private List<Map<String, Object>> seriesRows(QueryScope range, TenantScopedQueryBuilder.MetricPlan plan, MetricSpec spec) {
        List<Map<String, Object>> r = executor.query(builder.metricSeries(range, spec, plan));
        return r == null ? List.of() : r;
    }

    /** Pure. {@code latest}: latestMetricsBetween rows; {@code series}: metricSeries rows ({@code t, v}) by key. */
    static XpContainerInside.Memory memoryOf(String instanceId, String name, List<Map<String, Object>> latest, Double hostBytes,
                                             List<XpHostJvms.Jvm> javas, int stepSec, Map<String, List<Map<String, Object>>> series) {
        // The newest point of each metric for this container (a redeploy leaves the old id's last point behind, older).
        Map<String, double[]> newest = new HashMap<>(); // key -> {ts, value}
        for (Map<String, Object> r : latest) {
            Double v = Rows.dOrNull(r, "v");
            if (v == null || !Double.isFinite(v)) {
                continue;
            }
            Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
            String metric = Rows.s(r, "metric");
            String key;
            if (OWNER.equals(metric)) {
                if (!name.equals(l.get("owner")) || !"container".equals(l.get("owner.type"))) {
                    continue;
                }
                key = OWNER + "/" + l.getOrDefault("state", "");
            } else {
                if (!name.equals(l.get("container.name"))) {
                    continue;
                }
                key = metric;
            }
            long ts = Rows.l(r, "last_ts");
            double[] prev = newest.get(key);
            if (prev == null || ts >= prev[0]) {
                newest.put(key, new double[] {ts, Math.max(0, v)});
            }
        }
        Double used = value(newest, USED);
        Double limit = value(newest, LIMIT);
        Double app = value(newest, OWNER + "/resident");
        Double swap = value(newest, OWNER + "/swap");
        Double file = value(newest, FILE_V2) != null ? value(newest, FILE_V2) : value(newest, FILE_V1);
        boolean noLimit = Boolean.TRUE.equals(HostMemory.isHostLimit(limit, hostBytes)) || (limit != null && limit <= 0);
        Double other = used != null && app != null && app <= used ? used - app : null;
        long at = newest.values().stream().mapToLong(p -> (long) p[0]).max().orElse(0);

        List<XpContainerInside.Jvm> jvmList = javas.stream().map(j -> new XpContainerInside.Jvm(j.name(), j.heapUsedBytes(),
                j.heapCommittedBytes(), j.heapMaxBytes(), j.metaspaceBytes())).toList();
        List<Finding> findings = findings(name, noLimit ? null : limit, swap, jvmList);

        Map<String, List<double[]>> out = new LinkedHashMap<>();
        series.forEach((k, rows) -> {
            TreeMap<Long, Double> pts = new TreeMap<>();
            for (Map<String, Object> r : rows) {
                Double v = Rows.dOrNull(r, "v");
                if (v != null && Double.isFinite(v)) {
                    pts.put(Rows.l(r, "t") * 1000L, Math.max(0, v));
                }
            }
            if (!pts.isEmpty()) {
                List<double[]> list = new ArrayList<>();
                pts.forEach((t, v) -> list.add(new double[] {t, v}));
                out.put(k, list);
            }
        });
        return new XpContainerInside.Memory(instanceId, name, at > 0 ? Instant.ofEpochSecond(at) : null, used, noLimit ? null : limit,
                noLimit, app, other, swap, file, jvmList, findings, stepSec, out);
    }

    /** Pure: Java's maximum heap against the limit, and memory in swap. */
    static List<Finding> findings(String name, Double limit, Double swap, List<XpContainerInside.Jvm> javas) {
        List<Finding> out = new ArrayList<>();
        if (limit != null && limit > 0) {
            for (XpContainerInside.Jvm j : javas) {
                if (j.heapMaxBytes() == null || j.heapMaxBytes() < limit * HEAP_NEAR_LIMIT) {
                    continue;
                }
                double share = j.heapMaxBytes() / limit;
                boolean over = share >= 1.0;
                out.add(new Finding(over ? "CRITICAL" : "WARNING", "jvm_heap_vs_limit", "CONTAINER",
                        String.format(Locale.ROOT, "Java may grow its heap to %.0f%% of the container's memory limit", share * 100),
                        "Java also uses memory outside the heap (metaspace, thread stacks, buffers, compiled code), so as the heap grows the"
                                + " container can reach its limit and be killed by the kernel before Java reports OutOfMemoryError.",
                        "Set the maximum heap (-Xmx, or -XX:MaxRAMPercentage) to about 75% of the limit, or raise the limit.",
                        Map.of("heap_max_bytes", j.heapMaxBytes(), "limit_bytes", limit, "of_limit_pct", share * 100)));
            }
        }
        if (swap != null && swap >= SWAP_WARN_BYTES) {
            out.add(new Finding("WARNING", "container_swapping", "CONTAINER",
                    "Part of its memory is in swap",
                    "Memory in swap is read back from disk when it is needed: requests that touch it are slow.",
                    "Give the container or the host more memory, or find what grew (Memory over the range below).",
                    Map.of("swap_bytes", swap)));
        }
        out.sort(Comparator.comparing((Finding f) -> "CRITICAL".equals(f.severity()) ? 0 : 1));
        return out;
    }

    private static Double value(Map<String, double[]> newest, String key) {
        double[] p = newest.get(key);
        return p == null ? null : p[1];
    }

    // ------------------------------------------------------------------ disk

    static final String DOCKER_USAGE = HostUsageQueryService.DOCKER_USAGE, DOCKER_ITEM = HostUsageQueryService.DOCKER_ITEM;
    /** The agent reports this many of Docker's biggest items (image, writable layer, log folder, volume), biggest first. */
    static final int DOCKER_ITEMS = 25;

    public XpContainerInside.Disk disk(ClientUserDetails user, Long accountId, String instanceId, String name, Instant from, Instant to) {
        QueryScope range = hostScope(user, accountId, instanceId, name, from, to);
        Instant at = end(to);
        Instant scanFrom = at.minus(HostUsageQueryService.DISK_RECENT);
        List<Map<String, Object>> latest = executor.query(builder.latestMetricsBetween(range.withRange(scanFrom, at),
                scanFrom.getEpochSecond(), at.getEpochSecond(), List.of(DOCKER_USAGE, DOCKER_ITEM)));
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);
        List<Map<String, Object>> firsts = executor.query(builder.firstInWindow(range, DOCKER_ITEM, plan));
        List<Map<String, Object>> series = seriesRows(range, plan, new MetricSpec(DOCKER_ITEM, "max", List.of("kind"), List.of(
                new MetricSpec.LabelFilter("item", "=", name), new MetricSpec.LabelFilter("kind", "=~", "container|logs"))));
        return diskOf(instanceId, name, latest == null ? List.of() : latest, firsts == null ? List.of() : firsts, series, plan.stepSec());
    }

    /**
     * Pure. {@code latest}: latestMetricsBetween rows of the Docker scan; {@code firsts}: firstInWindow rows of its items;
     * {@code series}: metricSeries rows ({@code t, g0 = kind, v}). The scan is the newest Docker total. The agent leaves
     * out items of 0 bytes, so with fewer than 25 items a container whose log folder is listed and whose writable layer
     * is not wrote nothing; with 25, an item not listed is smaller than the smallest one listed.
     */
    static XpContainerInside.Disk diskOf(String instanceId, String name, List<Map<String, Object>> latest, List<Map<String, Object>> firsts,
                                         List<Map<String, Object>> series, int stepSec) {
        long scan = Long.MIN_VALUE;
        for (Map<String, Object> r : latest) {
            if (DOCKER_USAGE.equals(Rows.s(r, "metric"))) {
                scan = Math.max(scan, Rows.l(r, "last_ts"));
            }
        }
        if (scan == Long.MIN_VALUE) {
            return new XpContainerInside.Disk(instanceId, name, false, null, null, null, null, null, null, stepSec, Map.of());
        }
        int items = 0;
        double smallest = Double.POSITIVE_INFINITY;
        Double writable = null;
        Double logs = null;
        for (Map<String, Object> r : latest) {
            Double v = Rows.dOrNull(r, "v");
            if (!DOCKER_ITEM.equals(Rows.s(r, "metric")) || Rows.l(r, "last_ts") != scan || v == null || !Double.isFinite(v)) {
                continue;
            }
            items++;
            smallest = Math.min(smallest, Math.max(0, v));
            Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
            if (name.equals(l.get("item"))) {
                if ("container".equals(l.get("kind"))) {
                    writable = Math.max(0, v);
                } else if ("logs".equals(l.get("kind"))) {
                    logs = Math.max(0, v);
                }
            }
        }
        boolean full = items >= DOCKER_ITEMS;
        if (!full && writable == null && logs != null) {
            writable = 0.0; // listed with its log folder, so it was in the scan: its writable layer had 0 bytes
        }
        Double under = full && (writable == null || logs == null) ? smallest : null;

        // The first scan in the range, when it is an earlier one than the newest: what it was when the range began.
        Map<String, double[]> first = new HashMap<>(); // kind -> {ts, bytes}
        for (Map<String, Object> r : firsts) {
            Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
            Double v = Rows.dOrNull(r, "v");
            String kind = l.get("kind");
            if (!name.equals(l.get("item")) || v == null || !Double.isFinite(v) || !("container".equals(kind) || "logs".equals(kind))) {
                continue;
            }
            long ts = Rows.l(r, "first_ts");
            double[] prev = first.get(kind);
            if (prev == null || ts < prev[0]) {
                first.put(kind, new double[] {ts, Math.max(0, v)});
            }
        }
        final long newestScan = scan;
        java.util.function.Function<String, Double> atStart = kind -> {
            double[] f = first.get(kind);
            return f != null && f[0] < newestScan ? f[1] : null;
        };

        Map<String, List<double[]>> out = new LinkedHashMap<>();
        for (String kind : List.of("container", "logs")) {
            TreeMap<Long, Double> pts = new TreeMap<>();
            for (Map<String, Object> r : series) {
                Double v = Rows.dOrNull(r, "v");
                if (kind.equals(Rows.s(r, "g0")) && v != null && Double.isFinite(v)) {
                    pts.put(Rows.l(r, "t") * 1000L, Math.max(0, v));
                }
            }
            if (!pts.isEmpty()) {
                List<double[]> list = new ArrayList<>();
                pts.forEach((t, v) -> list.add(new double[] {t, v}));
                out.put("container".equals(kind) ? "writable" : "logs", list);
            }
        }
        return new XpContainerInside.Disk(instanceId, name, true, Instant.ofEpochSecond(scan), writable, logs,
                atStart.apply("container"), atStart.apply("logs"), under, stepSec, out);
    }

    // ------------------------------------------------------------------ requests

    /** Its versions looked for, newest kept: Docker gives each redeploy a new id. */
    static final int MAX_VERSIONS = 500;

    public XpContainerInside.Requests requests(ClientUserDetails user, Long accountId, String instanceId, String name, Instant from, Instant to) {
        QueryScope range = hostScope(user, accountId, instanceId, name, from, to);
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);
        // Its ids in the range, from its Docker metrics (as the summary finds its versions).
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> r : nonNull(executor.query(builder.seriesSpans(range, "container.cpu.utilization",
                List.of(new MetricSpec.LabelFilter("container.name", "=", name)))))) {
            String id = ContainerQueryService.labels(Rows.s(r, "labels_key")).get("container.id");
            if (id != null && id.matches("^[0-9a-f]{12,64}$") && !ids.contains(id)) {
                ids.add(id);
            }
        }
        if (ids.size() > MAX_VERSIONS) {
            ids = new ArrayList<>(ids.subList(ids.size() - MAX_VERSIONS, ids.size())); // seriesSpans is oldest first
        }
        List<Map<String, Object>> host = nonNull(executor.query(builder.hostRequestContainers(range, instanceId)));
        if (ids.isEmpty()) {
            return requestsOf(instanceId, name, host, List.of(), List.of(), List.of(), plan.stepSec());
        }
        return requestsOf(instanceId, name, host,
                nonNull(executor.query(builder.containerRequestSeries(range, instanceId, ids, plan.stepSec()))),
                nonNull(executor.query(builder.containerRequestServices(range, instanceId, ids))),
                nonNull(executor.query(builder.containerRequestOperations(range, instanceId, ids))), plan.stepSec());
    }

    private static List<Map<String, Object>> nonNull(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows;
    }

    /**
     * Pure. {@code host}: hostRequestContainers' one row; {@code series}: containerRequestSeries; {@code services}:
     * containerRequestServices (service '' is all of them); {@code operations}: containerRequestOperations.
     */
    static XpContainerInside.Requests requestsOf(String instanceId, String name, List<Map<String, Object>> host, List<Map<String, Object>> series,
                                                 List<Map<String, Object>> services, List<Map<String, Object>> operations, int stepSec) {
        long tagged = host.isEmpty() ? 0 : Rows.l(host.get(0), "tagged");
        long untagged = host.isEmpty() ? 0 : Rows.l(host.get(0), "untagged");
        long requests = 0;
        long errors = 0;
        Double p50 = null;
        Double p95 = null;
        Double p99 = null;
        List<XpContainerInside.Service> perService = new ArrayList<>();
        for (Map<String, Object> r : services) {
            long n = Rows.l(r, "n_calls");
            if (Rows.s(r, "service").isEmpty()) {
                requests = n;
                errors = Rows.l(r, "n_errors");
                p50 = finite(Rows.dOrNull(r, "p50"));
                p95 = finite(Rows.dOrNull(r, "p95"));
                p99 = finite(Rows.dOrNull(r, "p99"));
            } else if (n > 0) {
                perService.add(new XpContainerInside.Service(Rows.s(r, "service"), n, Rows.l(r, "n_errors"), finite(Rows.dOrNull(r, "p95"))));
            }
        }
        perService.sort(Comparator.comparingLong((XpContainerInside.Service x) -> -x.requests()).thenComparing(XpContainerInside.Service::name));
        List<XpContainerInside.Operation> ops = new ArrayList<>();
        for (Map<String, Object> r : operations) {
            long n = Rows.l(r, "n_calls");
            if (n > 0) {
                double t = Rows.d(r, "t_ms");
                ops.add(new XpContainerInside.Operation(Rows.s(r, "service"), Rows.s(r, "name"), n, Rows.l(r, "n_errors"),
                        Double.isFinite(t) ? Math.max(0, t) : 0, finite(Rows.dOrNull(r, "p95"))));
            }
        }
        Map<String, List<double[]>> out = new LinkedHashMap<>();
        List<double[]> rate = new ArrayList<>();
        List<double[]> errorPct = new ArrayList<>();
        List<double[]> p95s = new ArrayList<>();
        TreeMap<Long, Map<String, Object>> byT = new TreeMap<>();
        series.forEach(r -> byT.put(Rows.l(r, "t"), r));
        byT.forEach((t, r) -> {
            long n = Rows.l(r, "n_calls");
            if (n <= 0) {
                return;
            }
            double ms = t * 1000.0;
            rate.add(new double[] {ms, (double) n / stepSec});
            errorPct.add(new double[] {ms, Math.min(100, Rows.l(r, "n_errors") * 100.0 / n)});
            Double p = finite(Rows.dOrNull(r, "p95"));
            if (p != null) {
                p95s.add(new double[] {ms, p});
            }
        });
        if (!rate.isEmpty()) {
            out.put("rate", rate);
            out.put("error_pct", errorPct);
        }
        if (!p95s.isEmpty()) {
            out.put("p95_ms", p95s);
        }
        return new XpContainerInside.Requests(instanceId, name, requests > 0, tagged, untagged, requests, errors,
                requests > 0 ? p50 : null, requests > 0 ? p95 : null, requests > 0 ? p99 : null, List.copyOf(perService), List.copyOf(ops), stepSec, out);
    }

    private static Double finite(Double v) {
        return v == null || !Double.isFinite(v) ? null : Math.max(0, v);
    }
}
