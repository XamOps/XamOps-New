package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpDisk;
import com.xammer.cloud.xampulse.dto.XpHostDisk;
import com.xammer.cloud.xampulse.dto.XpHostMemory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Where a host's memory and disk space go, from what the agent reads (agent 1.8.0 and later): the RAM split and the
 * containers and programs that hold it, in RAM and in swap; and what fills each filesystem, folder by folder, with
 * Docker's own accounting of its images, containers, volumes, build cache and logs. A host with an older agent gets
 * empty lists, never zeros.
 */
@Service("xpHostUsageQueryService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class HostUsageQueryService {

    static final String MEMORY_USAGE = "xp.memory.usage";
    static final String MEMORY_SWAP = "xp.memory.swap";
    static final String MEMORY_OWNER = "xp.memory.owner.usage";
    static final String DISK_DIR = "xp.disk.dir.usage";
    static final String DISK_SCAN = "xp.disk.scan.duration";
    static final String DOCKER_USAGE = "xp.docker.disk.usage";
    static final String DOCKER_ITEM = "xp.docker.item.usage";
    static final String DOCKER_REPO_USAGE = "xp.docker.repository.usage";
    static final String DOCKER_REPO_IMAGES = "xp.docker.repository.images";
    static final List<String> KINDS = List.of("apps", "shared", "file_cache", "kernel_cache", "kernel", "other", "free");
    static final List<String> DOCKER_KINDS = List.of("images", "containers", "volumes", "build_cache", "logs");
    /** Memory is sent every scrape: "now" is the newest minute within this long before the range ends. */
    static final Duration MEMORY_RECENT = Duration.ofMinutes(15);
    /** The disk is measured every 15 minutes: "now" is the newest scan within this long before the range ends. */
    static final Duration DISK_RECENT = Duration.ofMinutes(45);
    /** Owners drawn over the range: the biggest now. */
    static final int HISTORY_OWNERS = 8;

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public HostUsageQueryService(QueryScopeFactory scopes, ClickHouseExecutor executor) {
        this.scopes = scopes;
        this.executor = executor;
    }

    public XpHostMemory memory(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        return memoryInScope(hostScope(user, accountId, instanceId, from, to), instanceId);
    }

    public XpHostDisk disk(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        return diskInScope(hostScope(user, accountId, instanceId, from, to), instanceId);
    }

    private QueryScope hostScope(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        QueryScope authorised = scopes.build(user, List.of(accountId), from, to);
        return new QueryScope(authorised.accountIds(), from, to, List.of(), List.of(instanceId), List.of(), List.of());
    }

    // ------------------------------------------------------------------ memory

    /** One host's memory in an already authorised scope (the scope's instance filter names that host). */
    XpHostMemory memoryInScope(QueryScope range, String instanceId) {
        Instant to = range.to();
        Instant recentFrom = to.minus(MEMORY_RECENT);
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);
        List<Map<String, Object>> rows = executor.query(builder.latestMetricsBetween(range.withRange(recentFrom, to),
                recentFrom.getEpochSecond(), to.getEpochSecond(), List.of(MEMORY_USAGE, MEMORY_SWAP, MEMORY_OWNER)));
        // Only the newest scrape of each metric: a container that stopped a few minutes ago is not in memory now.
        Map<String, Long> newest = newestPerMetric(rows);
        Map<String, Double> kinds = new HashMap<>();
        Double swapUsed = null;
        Double swapFree = null;
        Map<String, XpHostMemory.Owner> owners = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String metric = Rows.s(r, "metric");
            Double v = Rows.dOrNull(r, "v");
            if (v == null || !Double.isFinite(v) || Rows.l(r, "last_ts") != newest.get(metric)) {
                continue;
            }
            Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
            switch (metric) {
                case MEMORY_USAGE -> kinds.put(l.getOrDefault("kind", ""), Math.max(0, v));
                case MEMORY_SWAP -> {
                    if ("used".equals(l.get("state"))) {
                        swapUsed = Math.max(0, v);
                    } else if ("free".equals(l.get("state"))) {
                        swapFree = Math.max(0, v);
                    }
                }
                case MEMORY_OWNER -> {
                    String name = l.get("owner");
                    String type = l.getOrDefault("owner.type", "process");
                    if (name == null || name.isEmpty()) {
                        continue;
                    }
                    String key = type + "\u0000" + name;
                    XpHostMemory.Owner o = owners.getOrDefault(key, new XpHostMemory.Owner(name, type, 0, 0));
                    if ("resident".equals(l.get("state"))) {
                        o = new XpHostMemory.Owner(name, type, Math.max(0, v), o.swapBytes());
                    } else if ("swap".equals(l.get("state"))) {
                        o = new XpHostMemory.Owner(name, type, o.residentBytes(), Math.max(0, v));
                    }
                    owners.put(key, o);
                }
                default -> { }
            }
        }
        List<XpHostMemory.Kind> kindList = new ArrayList<>();
        double total = 0;
        for (String k : KINDS) {
            Double v = kinds.get(k);
            if (v != null) {
                kindList.add(new XpHostMemory.Kind(k, v));
                total += v;
            }
        }
        List<XpHostMemory.Owner> ownerList = new ArrayList<>(owners.values());
        ownerList.sort(Comparator.comparing((XpHostMemory.Owner o) -> "other".equals(o.type()))
                .thenComparing(o -> -(o.residentBytes() + o.swapBytes()))
                .thenComparing(XpHostMemory.Owner::name));
        List<XpHostMemory.OwnerSeries> history = ownerList.isEmpty() ? List.of() : ownerHistory(range, plan, ownerList);
        Long at = newest.get(MEMORY_USAGE);
        Double swapTotal = swapUsed != null && swapFree != null ? swapUsed + swapFree : null;
        return new XpHostMemory(instanceId, range.from(), to, plan.stepSec(), at == null ? null : Instant.ofEpochSecond(at),
                kindList.isEmpty() ? null : total, kindList, swapTotal == null ? null : swapUsed, swapTotal, ownerList, history);
    }

    /** The biggest owners' memory in RAM and in swap over the range. */
    private List<XpHostMemory.OwnerSeries> ownerHistory(QueryScope range, TenantScopedQueryBuilder.MetricPlan plan,
                                                        List<XpHostMemory.Owner> owners) {
        Map<String, TreeMap<Long, double[]>> byOwner = new LinkedHashMap<>();
        Map<String, XpHostMemory.Owner> keep = new LinkedHashMap<>();
        for (XpHostMemory.Owner o : owners) {
            if (keep.size() < HISTORY_OWNERS) {
                keep.put(o.type() + "\u0000" + o.name(), o);
                byOwner.put(o.type() + "\u0000" + o.name(), new TreeMap<>());
            }
        }
        for (Map<String, Object> r : executor.query(builder.metricSeries(range,
                new MetricSpec(MEMORY_OWNER, "avg", List.of("owner", "owner.type", "state"), List.of()), plan))) {
            TreeMap<Long, double[]> points = byOwner.get(Rows.s(r, "g1") + "\u0000" + Rows.s(r, "g0"));
            Double v = Rows.dOrNull(r, "v");
            if (points == null || v == null || !Double.isFinite(v)) {
                continue;
            }
            double[] p = points.computeIfAbsent(Rows.l(r, "t"), k -> new double[] {Double.NaN, Double.NaN});
            if ("resident".equals(Rows.s(r, "g2"))) {
                p[0] = Math.max(0, v);
            } else if ("swap".equals(Rows.s(r, "g2"))) {
                p[1] = Math.max(0, v);
            }
        }
        List<XpHostMemory.OwnerSeries> out = new ArrayList<>();
        keep.forEach((key, o) -> {
            List<XpHostMemory.Point> points = new ArrayList<>();
            byOwner.get(key).forEach((t, p) -> points.add(new XpHostMemory.Point(t, nanToNull(p[0]), nanToNull(p[1]))));
            out.add(new XpHostMemory.OwnerSeries(o.name(), o.type(), points));
        });
        return out;
    }

    // ------------------------------------------------------------------ disk

    /** One host's disk usage in an already authorised scope (the scope's instance filter names that host). */
    XpHostDisk diskInScope(QueryScope range, String instanceId) {
        Instant to = range.to();
        Instant fsFrom = to.minus(MEMORY_RECENT);
        DiskSpace space = new DiskSpace();
        for (Map<String, Object> r : executor.query(builder.latestMetricsBetween(range.withRange(fsFrom, to), fsFrom.getEpochSecond(), to.getEpochSecond(),
                List.of("system.filesystem.usage")))) {
            space.add(Rows.s(r, "labels_key"), Rows.dOrNull(r, "v"));
        }
        Map<String, XpDisk> df = new HashMap<>();
        for (XpDisk d : space.mounts()) {
            df.put(d.mountpoint(), d);
        }

        Instant scanFrom = to.minus(DISK_RECENT);
        List<Map<String, Object>> rows = executor.query(builder.latestMetricsBetween(range.withRange(scanFrom, to), scanFrom.getEpochSecond(), to.getEpochSecond(),
                List.of(DISK_DIR, DISK_SCAN, DOCKER_USAGE, DOCKER_ITEM, DOCKER_REPO_USAGE, DOCKER_REPO_IMAGES)));
        // A filesystem's newest scan is when its root (path = mount point) was last reported; a folder deleted since an
        // earlier scan is left out because its last report is older.
        Map<String, Long> scanTs = new HashMap<>();
        for (Map<String, Object> r : rows) {
            Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
            String mount = l.get("mountpoint");
            if (DISK_DIR.equals(Rows.s(r, "metric")) && mount != null && mount.equals(l.get("path"))) {
                scanTs.merge(mount, Rows.l(r, "last_ts"), Math::max);
            }
        }
        Map<String, Fs> fss = new TreeMap<>(Comparator.comparing((String m) -> !"/".equals(m)).thenComparing(m -> m));
        long dockerTs = Long.MIN_VALUE;
        for (Map<String, Object> r : rows) {
            if (DOCKER_USAGE.equals(Rows.s(r, "metric"))) {
                dockerTs = Math.max(dockerTs, Rows.l(r, "last_ts"));
            }
        }
        Map<String, double[]> dockerKinds = new HashMap<>();
        List<XpHostDisk.Item> items = new ArrayList<>();
        // repository -> {images in use, unused images, bytes in use, unused bytes}
        Map<String, double[]> repos = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Double v = Rows.dOrNull(r, "v");
            if (v == null || !Double.isFinite(v)) {
                continue;
            }
            long ts = Rows.l(r, "last_ts");
            Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
            String mount = l.get("mountpoint");
            switch (Rows.s(r, "metric")) {
                case DISK_DIR -> {
                    if (mount == null || !Long.valueOf(ts).equals(scanTs.get(mount))) {
                        continue;
                    }
                    Fs fs = fss.computeIfAbsent(mount, k -> new Fs(ts));
                    String path = l.getOrDefault("path", "");
                    if (path.equals(mount)) {
                        fs.measured = Math.max(0, v);
                    } else if (!path.isEmpty()) {
                        fs.entries.put(path, new double[] {Math.max(0, v)});
                        fs.types.put(path, l.getOrDefault("type", "dir"));
                    }
                }
                case DISK_SCAN -> {
                    if (mount != null && Long.valueOf(ts).equals(scanTs.get(mount))) {
                        Fs fs = fss.computeIfAbsent(mount, k -> new Fs(ts));
                        fs.complete = "true".equals(l.get("complete"));
                        fs.seconds = v;
                    }
                }
                case DOCKER_USAGE -> {
                    if (ts == dockerTs) {
                        double[] t = dockerKinds.computeIfAbsent(l.getOrDefault("kind", ""), k -> new double[2]);
                        t["reclaimable".equals(l.get("state")) ? 1 : 0] = Math.max(0, v);
                    }
                }
                case DOCKER_ITEM -> {
                    if (ts == dockerTs && l.get("item") != null) {
                        items.add(new XpHostDisk.Item(l.get("item"), l.getOrDefault("kind", ""), "true".equals(l.get("in_use")), Math.max(0, v)));
                    }
                }
                case DOCKER_REPO_USAGE, DOCKER_REPO_IMAGES -> {
                    String repo = l.get("repository");
                    if (ts == dockerTs && repo != null && !repo.isEmpty()) {
                        int slot = ("true".equals(l.get("in_use")) ? 0 : 1) + (DOCKER_REPO_USAGE.equals(Rows.s(r, "metric")) ? 2 : 0);
                        repos.computeIfAbsent(repo, k -> new double[4])[slot] = Math.max(0, v);
                    }
                }
                default -> { }
            }
        }

        // What each was when the range began, from the first scan in it (an earlier one than the newest).
        Map<String, Double> atStart = new HashMap<>();
        if (!fss.isEmpty()) {
            TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(range, null);
            for (Map<String, Object> r : executor.query(builder.firstInWindow(range, DISK_DIR, plan))) {
                Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
                Long newestScan = scanTs.get(l.get("mountpoint"));
                Double v = Rows.dOrNull(r, "v");
                if (newestScan != null && v != null && newestScan - Rows.l(r, "first_ts") >= plan.tableStepSec()) {
                    atStart.put(l.get("mountpoint") + "\u0000" + l.get("path"), Math.max(0, v));
                }
            }
        }

        List<XpHostDisk.Filesystem> out = new ArrayList<>();
        fss.forEach((mount, fs) -> {
            if (fs.measured == null) {
                return;
            }
            List<XpHostDisk.Entry> entries = new ArrayList<>();
            fs.entries.forEach((path, v) -> entries.add(new XpHostDisk.Entry(path, fs.types.get(path), v[0], atStart.get(mount + "\u0000" + path))));
            entries.sort(Comparator.comparingDouble((XpHostDisk.Entry e) -> -e.bytes()).thenComparing(XpHostDisk.Entry::path));
            XpDisk d = df.get(mount);
            Double used = d == null ? null : (double) d.usedBytes();
            Double notMeasured = used == null ? null : Math.max(0, used - fs.measured);
            out.add(new XpHostDisk.Filesystem(mount, d == null ? null : (double) d.sizeBytes(), used, fs.measured,
                    atStart.get(mount + "\u0000" + mount), notMeasured, Instant.ofEpochSecond(fs.ts), fs.complete, fs.seconds, entries));
        });

        XpHostDisk.Docker docker = null;
        if (dockerTs != Long.MIN_VALUE) {
            List<XpHostDisk.Kind> kinds = new ArrayList<>();
            for (String k : DOCKER_KINDS) {
                double[] t = dockerKinds.get(k);
                if (t != null) {
                    kinds.add(new XpHostDisk.Kind(k, t[0], Math.min(t[0], t[1])));
                }
            }
            items.sort(Comparator.comparingDouble((XpHostDisk.Item i) -> -i.bytes()).thenComparing(XpHostDisk.Item::name));
            List<XpHostDisk.Repository> repositories = new ArrayList<>();
            repos.forEach((name, t) -> repositories.add(new XpHostDisk.Repository(name, (int) Math.round(t[0]), (int) Math.round(t[1]), t[2], t[3])));
            // The ones with the most to delete first, "other" last.
            repositories.sort(Comparator.comparing((XpHostDisk.Repository r) -> "other".equals(r.name()))
                    .thenComparingDouble(r -> -r.unusedBytes())
                    .thenComparingDouble(r -> -r.inUseBytes())
                    .thenComparing(XpHostDisk.Repository::name));
            docker = new XpHostDisk.Docker(Instant.ofEpochSecond(dockerTs), kinds, items, repositories);
        }
        return new XpHostDisk(instanceId, range.from(), to, out, docker);
    }

    private static Map<String, Long> newestPerMetric(List<Map<String, Object>> rows) {
        Map<String, Long> newest = new HashMap<>();
        for (Map<String, Object> r : rows) {
            newest.merge(Rows.s(r, "metric"), Rows.l(r, "last_ts"), Math::max);
        }
        return newest;
    }

    private static Double nanToNull(double v) {
        return Double.isNaN(v) ? null : v;
    }

    private static final class Fs {
        final long ts;
        Double measured;
        Boolean complete;
        Double seconds;
        final Map<String, double[]> entries = new LinkedHashMap<>();
        final Map<String, String> types = new HashMap<>();

        Fs(long ts) {
            this.ts = ts;
        }
    }
}
