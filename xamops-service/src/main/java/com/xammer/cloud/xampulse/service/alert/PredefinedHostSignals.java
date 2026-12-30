package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.MetricSpec;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * The predefined alerts a threshold rule cannot express, read across an account's hosts each minute from data the
 * agent already sends: a counter's increase (EC2 network allowance), a stall rate (PSI), a value against its limit
 * (connection tracking, file handles, load against the CPU cores) and EC2's own notices (Spot, maintenance). Each hit
 * names the host and the numbers it was judged on; PredefinedAlertEvaluator qualifies and opens the incident.
 *
 * <p>The thresholds match Throttle Radar's on the host page (PSI) or are the account's own from Rules (the others).
 */
@Service("xpPredefinedHostSignals")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class PredefinedHostSignals {

    private static final Logger log = LoggerFactory.getLogger(PredefinedHostSignals.class);

    /** PSI shares of time (ThrottleRadarService's critical levels): memory and I/O with every task stalled, CPU with some. */
    static final double PSI_MEMORY_FULL = 0.10, PSI_IO_FULL = 0.30, PSI_CPU_SOME = 0.50;
    static final Duration SHORT = Duration.ofMinutes(5);
    static final Duration SUSTAINED = Duration.ofMinutes(10);
    static final Duration LATEST = Duration.ofMinutes(15);
    static final List<String> ALLOWANCES = List.of("bw_in", "bw_out", "pps", "conntrack", "linklocal");
    /**
     * Memory read back from swap, in bytes per second: the collector sends the kernel's swap-in pages (pswpin) as bytes
     * under type=major (HostQueryService reads the same series for the host page). type=minor is file I/O, not swap.
     */
    static final MetricSpec SWAP_IN_SPEC = new MetricSpec("system.paging.operations", "rate", List.of(),
            List.of(new MetricSpec.LabelFilter("direction", "=", "page_in"), new MetricSpec.LabelFilter("type", "=", "major")));
    static final double MB = 1024.0 * 1024.0;
    /** Share of the host's memory at or above which a container's reported limit means "no limit" (HostMemory's cutoff). */
    static final double NO_LIMIT_SHARE = 0.97;
    /** Scheduling periods a container needs in the window before its throttling is judged (Throttle Radar's minimum). */
    static final double MIN_PERIODS = 100;
    static final String CONTAINER = "container.name";
    /** Minutes of data a JVM needs in the window before it is judged: one that just started is not "stuck". */
    static final int JVM_MIN_MINUTES = 4;

    /** One host that breached one predefined alert, and why in numbers. */
    public record Hit(String key, String instanceId, String text) {}

    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public PredefinedHostSignals(ClickHouseExecutor executor) {
        this.executor = executor;
    }

    /**
     * Every hit in the account now. {@code on} says whether an alert is switched on; {@code threshold} gives the one in
     * force (the account's, else the default) for those that have one. A check that cannot be read is skipped.
     */
    public List<Hit> read(Long accountId, Instant now, Function<String, Boolean> on, Function<String, Double> threshold) {
        return read(accountId, now, on, threshold, new HashSet<>());
    }
    /** As {@link #read(Long, Instant, Function, Function)}, adding to {@code readKeys} each key whose own check completed. */
    public List<Hit> read(Long accountId, Instant now, Function<String, Boolean> on, Function<String, Double> threshold,
                          Set<String> readKeys) {
        List<Hit> out = new ArrayList<>();
        run(out, readKeys, accountId, PredefinedAlertCatalog.NETWORK_ALLOWANCE, on, () -> network(accountId, now));
        run(out, readKeys, accountId, PredefinedAlertCatalog.RESOURCE_PRESSURE, on, () -> pressure(accountId, now));
        run(out, readKeys, accountId, PredefinedAlertCatalog.LOAD_PER_CORE, on,
                () -> loadPerCore(rate(accountId, now, SUSTAINED, new MetricSpec("system.cpu.load_average.1m", "avg", List.of(), List.of())),
                        latest(accountId, now, List.of("xp.cpu.core.utilization")), threshold.apply(PredefinedAlertCatalog.LOAD_PER_CORE)));
        run(out, readKeys, accountId, PredefinedAlertCatalog.JVM_HEAP, on, () -> jvmHeap(accountId, now, threshold.apply(PredefinedAlertCatalog.JVM_HEAP)));
        run(out, readKeys, accountId, PredefinedAlertCatalog.JVM_GC, on, () -> jvmGc(accountId, now, threshold.apply(PredefinedAlertCatalog.JVM_GC)));
        run(out, readKeys, accountId, PredefinedAlertCatalog.SWAP_IN, on, () -> swapIn(rate(accountId, now, SUSTAINED, SWAP_IN_SPEC),
                threshold.apply(PredefinedAlertCatalog.SWAP_IN)));
        run(out, readKeys, accountId, PredefinedAlertCatalog.CONTAINER_MEMORY_LIMIT, on,
                () -> containerMemory(accountId, now, threshold.apply(PredefinedAlertCatalog.CONTAINER_MEMORY_LIMIT)));
        run(out, readKeys, accountId, PredefinedAlertCatalog.CONTAINER_CPU_LIMIT, on,
                () -> containerCpu(accountId, now, threshold.apply(PredefinedAlertCatalog.CONTAINER_CPU_LIMIT)));
        boolean conntrack = Boolean.TRUE.equals(on.apply(PredefinedAlertCatalog.CONNTRACK_FULL));
        boolean files = Boolean.TRUE.equals(on.apply(PredefinedAlertCatalog.FILE_HANDLES));
        boolean ec2 = Boolean.TRUE.equals(on.apply(PredefinedAlertCatalog.EC2_EVENT));
        if (conntrack || files || ec2) {
            try {
                List<Map<String, Object>> rows = latest(accountId, now, List.of("system.network.conntrack.count", "system.network.conntrack.max",
                        "xp.fs.file_handles", "xp.ec2.spot.interruption", "xp.ec2.rebalance_recommendation", "xp.ec2.maintenance.scheduled"));
                if (conntrack) {
                    out.addAll(conntrack(rows, threshold.apply(PredefinedAlertCatalog.CONNTRACK_FULL)));
                }
                if (files) {
                    out.addAll(fileHandles(rows, threshold.apply(PredefinedAlertCatalog.FILE_HANDLES)));
                }
                if (ec2) {
                    out.addAll(ec2Events(rows));
                }
                if (conntrack) {
                    readKeys.add(PredefinedAlertCatalog.CONNTRACK_FULL);
                }
                if (files) {
                    readKeys.add(PredefinedAlertCatalog.FILE_HANDLES);
                }
                if (ec2) {
                    readKeys.add(PredefinedAlertCatalog.EC2_EVENT);
                }
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined host limits failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        return out;
    }

    private interface Check {
        List<Hit> get();
    }

    private static void run(List<Hit> out, Set<String> readKeys, Long accountId, String key, Function<String, Boolean> on, Check check) {
        if (!Boolean.TRUE.equals(on.apply(key))) {
            return;
        }
        try {
            out.addAll(check.get());
            readKeys.add(key);
        } catch (RuntimeException e) {
            log.warn("XamPulse predefined {} failed for account {}: {}", key, accountId, e.getClass().getSimpleName());
        }
    }

    // ---- reads ----

    /** Per host: the metric's average (or per-second rate for a counter) over the window. */
    Map<String, Double> rate(Long accountId, Instant now, Duration window, MetricSpec spec) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map<String, Object> r : executor.query(builder.alertMetric(QueryScope.of(List.of(accountId), now.minus(window), now), spec))) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null && Double.isFinite(v)) {
                out.put(Rows.s(r, "g0"), v);
            }
        }
        return out;
    }

    /** The latest point of every series of the metrics over the last 15 minutes (instance_id, metric, labels_key, v). */
    List<Map<String, Object>> latest(Long accountId, Instant now, List<String> metrics) {
        return executor.query(builder.latestMetrics(QueryScope.of(List.of(accountId), now.minus(LATEST), now), now.minus(LATEST).getEpochSecond(), metrics));
    }

    /** Packets over any of the instance's ENA allowances in the last 5 minutes, named by allowance. */
    List<Hit> network(Long accountId, Instant now) {
        Map<String, Map<String, Double>> byHost = new TreeMap<>();
        for (String allowance : ALLOWANCES) {
            rate(accountId, now, SHORT, new MetricSpec("xp.ena.allowance_exceeded", "rate", List.of(),
                    List.of(new MetricSpec.LabelFilter("allowance", "=", allowance))))
                    .forEach((host, perSec) -> byHost.computeIfAbsent(host, k -> new LinkedHashMap<>()).put(allowance, perSec));
        }
        return network(byHost, SHORT.toSeconds());
    }

    static List<Hit> network(Map<String, Map<String, Double>> perSecondByHost, long windowSec) {
        List<Hit> out = new ArrayList<>();
        perSecondByHost.forEach((host, by) -> {
            List<String> over = new ArrayList<>();
            by.forEach((allowance, perSec) -> {
                long packets = Math.round(perSec * windowSec);
                if (packets > 0) {
                    over.add(allowanceName(allowance) + " (" + packets + " packets)");
                }
            });
            if (!over.isEmpty()) {
                out.add(new Hit(PredefinedAlertCatalog.NETWORK_ALLOWANCE, host, "Over the EC2 network allowance in the last 5 minutes: "
                        + String.join(", ", over) + ". Packets over it are queued or dropped: a larger instance type raises it."));
            }
        });
        return out;
    }

    static String allowanceName(String a) {
        return switch (a) {
            case "bw_in" -> "inbound bandwidth";
            case "bw_out" -> "outbound bandwidth";
            case "pps" -> "packets per second";
            case "conntrack" -> "tracked connections";
            case "linklocal" -> "link-local traffic (DNS, instance metadata, time)";
            default -> a;
        };
    }

    /** PSI stall shares over the last 10 minutes: memory and I/O with every task stalled, CPU with some. */
    List<Hit> pressure(Long accountId, Instant now) {
        Map<String, Double> memory = rate(accountId, now, SUSTAINED, psi("memory", "full"));
        Map<String, Double> io = rate(accountId, now, SUSTAINED, psi("io", "full"));
        Map<String, Double> cpu = rate(accountId, now, SUSTAINED, psi("cpu", "some"));
        return pressure(memory, io, cpu);
    }

    private static MetricSpec psi(String resource, String level) {
        return new MetricSpec("xp.pressure.stall_time", "rate", List.of(),
                List.of(new MetricSpec.LabelFilter("resource", "=", resource), new MetricSpec.LabelFilter("level", "=", level)));
    }

    static List<Hit> pressure(Map<String, Double> memoryFull, Map<String, Double> ioFull, Map<String, Double> cpuSome) {
        Set<String> hosts = new java.util.TreeSet<>();
        hosts.addAll(memoryFull.keySet());
        hosts.addAll(ioFull.keySet());
        hosts.addAll(cpuSome.keySet());
        List<Hit> out = new ArrayList<>();
        for (String host : hosts) {
            List<String> stalled = new ArrayList<>();
            share(stalled, "memory (all tasks)", memoryFull.get(host), PSI_MEMORY_FULL);
            share(stalled, "I/O (all tasks)", ioFull.get(host), PSI_IO_FULL);
            share(stalled, "CPU (some tasks)", cpuSome.get(host), PSI_CPU_SOME);
            if (!stalled.isEmpty()) {
                out.add(new Hit(PredefinedAlertCatalog.RESOURCE_PRESSURE, host, "Tasks stalled over the last 10 minutes: " + String.join(", ", stalled) + "."));
            }
        }
        return out;
    }

    private static void share(List<String> out, String what, Double share, double limit) {
        if (share != null && share >= limit) {
            out.add(what + " " + pct(share) + " of the time");
        }
    }

    /** The 10-minute average of the 1-minute load against the host's CPU cores (counted from its per-core series). */
    static List<Hit> loadPerCore(Map<String, Double> load, List<Map<String, Object>> coreRows, double times) {
        Map<String, Set<String>> cores = new HashMap<>();
        for (Map<String, Object> r : coreRows) {
            String cpu = labels(Rows.s(r, "labels_key")).get("cpu");
            if (cpu != null && !cpu.isEmpty()) {
                cores.computeIfAbsent(Rows.s(r, "instance_id"), k -> new HashSet<>()).add(cpu);
            }
        }
        List<Hit> out = new ArrayList<>();
        new TreeMap<>(load).forEach((host, avg) -> {
            int n = cores.getOrDefault(host, Set.of()).size();
            if (n > 0 && avg > times * n) {
                out.add(new Hit(PredefinedAlertCatalog.LOAD_PER_CORE, host, String.format(Locale.ROOT,
                        "Load averaged %.1f over 10 minutes on %d CPU cores: %.1f per core (alert above %s).", avg, n, avg / n, fmt(times))));
            }
        });
        return out;
    }

    /**
     * Each JVM whose heap never went below the limit over the last 5 minutes. The lowest point is the one right after a
     * garbage collection, so a high floor means collecting no longer frees memory: OutOfMemoryError follows.
     */
    List<Hit> jvmHeap(Long accountId, Instant now, double pctLimit) {
        QueryScope scope = QueryScope.of(List.of(accountId), now.minus(SHORT), now);
        return jvmHeap(executor.query(builder.labelWindowAgg(scope, "xp.jvm.heap.utilization", "min", "jvm")),
                latest(accountId, now, List.of("xp.jvm.heap.max")), pctLimit);
    }

    static List<Hit> jvmHeap(List<Map<String, Object>> floors, List<Map<String, Object>> maxRows, double pctLimit) {
        Map<String, Double> max = new HashMap<>();
        for (Map<String, Object> r : maxRows) {
            String jvm = labels(Rows.s(r, "labels_key")).get("jvm");
            Double v = Rows.dOrNull(r, "v");
            if (jvm != null && v != null) {
                max.put(Rows.s(r, "instance_id") + "\u0000" + jvm, v);
            }
        }
        Map<String, List<String>> byHost = new TreeMap<>();
        for (Map<String, Object> r : floors) {
            String host = Rows.s(r, "g0");
            String jvm = Rows.s(r, "g1");
            Double floor = Rows.dOrNull(r, "v");
            if (jvm.isEmpty() || floor == null || !Double.isFinite(floor) || Rows.l(r, "minutes") < JVM_MIN_MINUTES || floor * 100 < pctLimit) {
                continue;
            }
            Double m = max.get(host + "\u0000" + jvm);
            byHost.computeIfAbsent(host, k -> new ArrayList<>()).add(jvm + " never below " + pct(floor)
                    + (m != null && m > 0 ? " of its " + bytes(m) + " maximum" : " of its maximum"));
        }
        List<Hit> out = new ArrayList<>();
        byHost.forEach((host, jvms) -> out.add(new Hit(PredefinedAlertCatalog.JVM_HEAP, host,
                "Java heap nearly full for 5 minutes, even right after garbage collection: " + String.join("; ", jvms)
                        + ". The JVM fails with OutOfMemoryError when it runs out: find what holds the memory, or give it a larger -Xmx.")));
        return out;
    }

    /** Each JVM that spent at least the limit's share of the last 5 minutes collecting garbage, all collectors together. */
    List<Hit> jvmGc(Long accountId, Instant now, double pctLimit) {
        QueryScope scope = QueryScope.of(List.of(accountId), now.minus(SHORT), now);
        return jvmGc(executor.query(builder.counterIncreaseByLabel(scope, "xp.jvm.gc.time", "jvm")), pctLimit);
    }

    static List<Hit> jvmGc(List<Map<String, Object>> rows, double pctLimit) {
        Map<String, List<String>> byHost = new TreeMap<>();
        for (Map<String, Object> r : rows) {
            String jvm = Rows.s(r, "g1");
            Double inc = Rows.dOrNull(r, "inc");
            Double secs = Rows.dOrNull(r, "secs");
            if (jvm.isEmpty() || inc == null || secs == null || secs < (JVM_MIN_MINUTES - 1) * 60.0) {
                continue;
            }
            double share = Math.min(1.0, inc / secs);
            if (share * 100 >= pctLimit) {
                byHost.computeIfAbsent(Rows.s(r, "g0"), k -> new ArrayList<>()).add(String.format(Locale.ROOT, "%s %s of the time (%.0f s in %.0f s)",
                        jvm, pct(share), inc, secs));
            }
        }
        List<Hit> out = new ArrayList<>();
        byHost.forEach((host, jvms) -> out.add(new Hit(PredefinedAlertCatalog.JVM_GC, host,
                "Java spent the last 5 minutes collecting garbage: " + String.join("; ", jvms)
                        + ". Requests stall while it collects; this usually comes just before OutOfMemoryError.")));
        return out;
    }

    /** Hosts reading memory back from swap at the limit (MB/s) or faster on average over the last 10 minutes. */
    static List<Hit> swapIn(Map<String, Double> bytesPerSecByHost, double mbPerSecLimit) {
        List<Hit> out = new ArrayList<>();
        new TreeMap<>(bytesPerSecByHost).forEach((host, bps) -> {
            if (bps == null || !Double.isFinite(bps) || bps / MB < mbPerSecLimit) {
                return;
            }
            out.add(new Hit(PredefinedAlertCatalog.SWAP_IN, host, String.format(Locale.ROOT,
                    "Memory read back from swap at %.1f MB/s on average for 10 minutes (threshold %s MB/s). The server is short of"
                            + " memory now: processes stall while their pages come back from disk, and Java garbage collection slows"
                            + " from milliseconds to seconds. Find the biggest memory user (Containers or the host's Memory tab), then"
                            + " lower its memory limit or heap, or move to an instance with more memory.", bps / MB, fmt(mbPerSecLimit))));
        });
        return out;
    }

    /**
     * Containers whose memory never went below the limit's share of their own limit over the last 5 minutes. A container
     * with no limit is left out: Docker then reports the whole host's memory as its limit.
     */
    List<Hit> containerMemory(Long accountId, Instant now, double pctLimit) {
        QueryScope scope = QueryScope.of(List.of(accountId), now.minus(SHORT), now);
        return containerMemory(executor.query(builder.labelWindowAgg(scope, "container.memory.usage.total", "min", CONTAINER)),
                latest(accountId, now, List.of("container.memory.usage.limit", "system.memory.usage", "system.memory.utilization")),
                pctLimit);
    }

    static List<Hit> containerMemory(List<Map<String, Object>> floors, List<Map<String, Object>> latestRows, double pctLimit) {
        Map<String, Double> limit = new HashMap<>();
        Map<String, Double> hostUsed = new HashMap<>();
        Map<String, Double> hostShare = new HashMap<>();
        for (Map<String, Object> r : latestRows) {
            String host = Rows.s(r, "instance_id");
            Double v = Rows.dOrNull(r, "v");
            if (v == null || !Double.isFinite(v)) {
                continue;
            }
            Map<String, String> l = labels(Rows.s(r, "labels_key"));
            switch (Rows.s(r, "metric")) {
                case "container.memory.usage.limit" -> {
                    String name = l.get(CONTAINER);
                    if (name != null && !name.isEmpty()) {
                        limit.put(host + "\u0000" + name, v);
                    }
                }
                case "system.memory.usage" -> {
                    if ("used".equals(l.get("state"))) {
                        hostUsed.put(host, v);
                    }
                }
                case "system.memory.utilization" -> {
                    if ("used".equals(l.get("state"))) {
                        hostShare.put(host, v);
                    }
                }
                default -> { }
            }
        }
        Map<String, List<String>> byHost = new TreeMap<>();
        for (Map<String, Object> r : floors) {
            String host = Rows.s(r, "g0");
            String name = Rows.s(r, "g1");
            Double floor = Rows.dOrNull(r, "v");
            Double lim = limit.get(host + "\u0000" + name);
            Double used = hostUsed.get(host);
            Double share = hostShare.get(host);
            if (name.isEmpty() || floor == null || !Double.isFinite(floor) || lim == null || lim <= 0
                    || Rows.l(r, "minutes") < JVM_MIN_MINUTES || used == null || share == null || share <= 0.001) {
                continue; // without the host's total memory a missing limit cannot be told from a real one
            }
            if (lim >= used / share * NO_LIMIT_SHARE || floor / lim * 100 < pctLimit) {
                continue;
            }
            byHost.computeIfAbsent(host, k -> new ArrayList<>()).add(name + " never below " + pct(floor / lim) + " of its "
                    + bytes(lim) + " limit");
        }
        List<Hit> out = new ArrayList<>();
        byHost.forEach((host, list) -> out.add(new Hit(PredefinedAlertCatalog.CONTAINER_MEMORY_LIMIT, host,
                "Containers near their memory limit for 5 minutes: " + String.join("; ", list)
                        + ". The kernel kills a container's processes when it reaches its limit (out of memory): raise its memory"
                        + " limit, or find what holds the memory.")));
        return out;
    }

    /** Containers held back by their CPU limit in at least the limit's share of their scheduling periods over 10 minutes. */
    List<Hit> containerCpu(Long accountId, Instant now, double pctLimit) {
        QueryScope scope = QueryScope.of(List.of(accountId), now.minus(SUSTAINED), now);
        return containerCpu(executor.query(builder.counterIncreaseByLabel(scope, "container.cpu.throttling_data.periods", CONTAINER)),
                executor.query(builder.counterIncreaseByLabel(scope, "container.cpu.throttling_data.throttled_periods", CONTAINER)),
                pctLimit);
    }

    static List<Hit> containerCpu(List<Map<String, Object>> periodRows, List<Map<String, Object>> throttledRows, double pctLimit) {
        Map<String, Double> throttled = new HashMap<>();
        for (Map<String, Object> r : throttledRows) {
            Double inc = Rows.dOrNull(r, "inc");
            if (inc != null && Double.isFinite(inc)) {
                throttled.put(Rows.s(r, "g0") + "\u0000" + Rows.s(r, "g1"), inc);
            }
        }
        Map<String, List<String>> byHost = new TreeMap<>();
        for (Map<String, Object> r : periodRows) {
            String host = Rows.s(r, "g0");
            String name = Rows.s(r, "g1");
            Double periods = Rows.dOrNull(r, "inc");
            Double held = throttled.get(host + "\u0000" + name);
            if (name.isEmpty() || periods == null || !Double.isFinite(periods) || periods < MIN_PERIODS || held == null) {
                continue; // a container with no CPU limit has no scheduling periods
            }
            double share = Math.min(1.0, held / periods);
            if (share * 100 >= pctLimit) {
                byHost.computeIfAbsent(host, k -> new ArrayList<>()).add(name + " in " + pct(share) + " of its periods");
            }
        }
        List<Hit> out = new ArrayList<>();
        byHost.forEach((host, list) -> out.add(new Hit(PredefinedAlertCatalog.CONTAINER_CPU_LIMIT, host,
                "Containers held back by their CPU limit in the last 10 minutes: " + String.join("; ", list)
                        + ". Their requests wait for CPU even when the server has idle CPU, and the host's CPU chart does not show it:"
                        + " raise the container's CPU limit (--cpus), or reduce its CPU use.")));
        return out;
    }

    /** Bytes as a person reads them (1024-based, as the JVM's -Xmx counts). */
    static String bytes(double b) {
        if (b >= 1L << 30) {
            return String.format(Locale.ROOT, "%.1f GB", b / (1L << 30));
        }
        return String.format(Locale.ROOT, "%.0f MB", b / (1L << 20));
    }

    /** The kernel's connection tracking table against its size (new connections fail once it is full). */
    static List<Hit> conntrack(List<Map<String, Object>> rows, double pctLimit) {
        Map<String, double[]> byHost = pairs(rows, "system.network.conntrack.count", "system.network.conntrack.max", null);
        List<Hit> out = new ArrayList<>();
        byHost.forEach((host, cm) -> {
            if (cm[1] > 0 && cm[0] / cm[1] * 100 >= pctLimit) {
                out.add(new Hit(PredefinedAlertCatalog.CONNTRACK_FULL, host, String.format(Locale.ROOT,
                        "%,.0f of %,.0f tracked connections (%s full). New connections fail when the table is full: raise nf_conntrack_max.",
                        cm[0], cm[1], pct(cm[0] / cm[1]))));
            }
        });
        return out;
    }

    /** Open file handles (allocated) against the system limit (max), from /proc/sys/fs/file-nr. */
    static List<Hit> fileHandles(List<Map<String, Object>> rows, double pctLimit) {
        Map<String, double[]> byHost = pairs(rows, "xp.fs.file_handles", "xp.fs.file_handles", "state");
        List<Hit> out = new ArrayList<>();
        byHost.forEach((host, am) -> {
            if (am[1] > 0 && am[0] / am[1] * 100 >= pctLimit) {
                out.add(new Hit(PredefinedAlertCatalog.FILE_HANDLES, host, String.format(Locale.ROOT,
                        "%,.0f of %,.0f file handles open (%s of the limit). Opening files and sockets fails at the limit: raise fs.file-max.",
                        am[0], am[1], pct(am[0] / am[1]))));
            }
        });
        return out;
    }

    /**
     * EC2's notices from instance metadata: a Spot interruption, a rebalance recommendation, scheduled maintenance. On an
     * Azure VM the agent reports Azure Scheduled Events as the same series: Preempt as the Spot notice (action
     * {@code evict}), Freeze, Reboot, Redeploy and Terminate as scheduled maintenance.
     */
    static List<Hit> ec2Events(List<Map<String, Object>> rows) {
        Map<String, List<String>> byHost = new TreeMap<>();
        for (Map<String, Object> r : rows) {
            Double v = Rows.dOrNull(r, "v");
            if (v == null || v <= 0) {
                continue;
            }
            Map<String, String> l = labels(Rows.s(r, "labels_key"));
            boolean azure = com.xammer.cloud.xampulse.service.platform.HostIds.isAzure(Rows.s(r, "instance_id"));
            String what = switch (Rows.s(r, "metric")) {
                case "xp.ec2.spot.interruption" -> azure
                        ? "Spot eviction notice" + (l.containsKey("time") ? " (evicted at " + l.get("time") + ")" : "")
                        : "Spot interruption notice" + (l.containsKey("action") ? " (" + l.get("action")
                        + (l.containsKey("time") ? " at " + l.get("time") : "") + ")" : "");
                case "xp.ec2.rebalance_recommendation" -> "rebalance recommendation (elevated Spot interruption risk)";
                case "xp.ec2.maintenance.scheduled" -> Math.round(v) + " scheduled maintenance event" + (Math.round(v) == 1 ? "" : "s");
                default -> null;
            };
            if (what != null) {
                byHost.computeIfAbsent(Rows.s(r, "instance_id"), k -> new ArrayList<>()).add(what);
            }
        }
        List<Hit> out = new ArrayList<>();
        byHost.forEach((host, what) -> out.add(new Hit(PredefinedAlertCatalog.EC2_EVENT, host,
                (com.xammer.cloud.xampulse.service.platform.HostIds.isAzure(host) ? "Azure notice: " : "EC2 notice: ")
                        + String.join("; ", what) + ".")));
        return out;
    }

    /**
     * Per host, {value, limit} from the latest points: two metrics, or one metric split by a state label (allocated and
     * max for file handles).
     */
    private static Map<String, double[]> pairs(List<Map<String, Object>> rows, String valueMetric, String limitMetric, String stateLabel) {
        Map<String, double[]> out = new TreeMap<>();
        for (Map<String, Object> r : rows) {
            String metric = Rows.s(r, "metric");
            Double v = Rows.dOrNull(r, "v");
            if (v == null) {
                continue;
            }
            int slot;
            if (stateLabel == null) {
                slot = metric.equals(valueMetric) ? 0 : metric.equals(limitMetric) ? 1 : -1;
            } else if (metric.equals(valueMetric)) {
                String state = labels(Rows.s(r, "labels_key")).getOrDefault(stateLabel, "");
                slot = "allocated".equals(state) ? 0 : "max".equals(state) ? 1 : -1;
            } else {
                slot = -1;
            }
            if (slot >= 0) {
                out.computeIfAbsent(Rows.s(r, "instance_id"), k -> new double[] {Double.NaN, Double.NaN})[slot] = v;
            }
        }
        out.values().removeIf(p -> Double.isNaN(p[0]) || Double.isNaN(p[1]));
        return out;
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

    private static String pct(double share) {
        return String.format(Locale.ROOT, "%.0f%%", share * 100);
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
