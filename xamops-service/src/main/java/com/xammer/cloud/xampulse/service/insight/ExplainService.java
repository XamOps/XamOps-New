package com.xammer.cloud.xampulse.service.insight;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpExplain;
import com.xammer.cloud.xampulse.dto.XpExplain.Contributor;
import com.xammer.cloud.xampulse.dto.XpInvestigation;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.query.Cgroups;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ContainerCpu;
import com.xammer.cloud.xampulse.service.query.ContainerNameService;
import com.xammer.cloud.xampulse.service.query.MetricSpec;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Explain this spike: finds the worst minute of a host's CPU or memory in a range, then compares the minutes around it
 * with the hour before. Processes (by name, in their container or service) and containers are ranked by how much more
 * they used than their own median of that hour; Investigate's supported explanations for the same minutes are added.
 * Every figure is measured; a process absent from a minute of the hour before (under the T1 filter) counts as using
 * nothing then, and a minute with no data at all (a collection gap) is left out, never read as "normal".
 */
@Service("xpExplainService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ExplainService {

    private static final Logger log = LoggerFactory.getLogger(ExplainService.class);

    public enum Signal { CPU, MEMORY }

    static final Duration NORMAL = Duration.ofMinutes(60);
    /** The spike minutes: two before the worst minute to two after it. */
    static final Duration SPIKE_BEFORE = Duration.ofMinutes(2);
    static final Duration SPIKE_AFTER = Duration.ofMinutes(3);
    static final int TOP = 5;
    /** Below these a change is noise: points of the host for processes, percent of one CPU or MB for containers. */
    static final double MIN_PROCESS_CHANGE = 1.0;
    static final double MIN_CONTAINER_CPU_CHANGE = 5.0;
    static final double MIN_CONTAINER_MEMORY_CHANGE_MB = 50.0;
    /** A request or job (APM) must start at least this many more times a minute to be named. */
    static final double MIN_OPERATION_CHANGE = 2.0;
    /** Fewer minutes of data than this in the hour before makes "usual" uncertain, which the answer says. */
    static final int THIN_NORMAL_MINUTES = 30;

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final InvestigationService investigations;
    private final ContainerNameService containerNames;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public ExplainService(QueryScopeFactory scopes, ClickHouseExecutor executor, InvestigationService investigations,
                          ContainerNameService containerNames) {
        this.scopes = scopes;
        this.executor = executor;
        this.investigations = investigations;
        this.containerNames = containerNames;
    }

    /** One place's values per minute, for ranking. */
    record Series(String name, String where, TreeMap<Long, Double> perMinute, int processes) {}

    public XpExplain explain(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to, Signal signal, Instant at) {
        if (!to.isAfter(from)) {
            throw XamPulseException.invalid("The range must end after it starts.");
        }
        scopes.build(user, List.of(accountId), from, to); // authorises the account like every other read
        QueryScope range = scope(accountId, instanceId, from, to);

        // 1. The worst minute: at the range's own resolution first, then to the minute around it.
        TenantScopedQueryBuilder.MetricPlan coarse = TenantScopedQueryBuilder.planMetric(range, null);
        TreeMap<Long, Double> overview = host(range, signal, coarse);
        if (overview.isEmpty()) {
            return new XpExplain(instanceId, signal.name(), null, null, null, null, null, null, null,
                    "Nothing to explain: there is no " + label(signal) + " data for this host in the range.", List.of(), List.of(), List.of());
        }
        long peakBucket = at != null ? at.getEpochSecond() : argMax(overview);
        Instant near = Instant.ofEpochSecond(Math.max(from.getEpochSecond(), peakBucket - coarse.stepSec()));
        Instant upTo = Instant.ofEpochSecond(Math.min(to.getEpochSecond(), peakBucket + 2L * coarse.stepSec()));
        QueryScope fine = scope(accountId, instanceId, near, upTo.isAfter(near) ? upTo : near.plusSeconds(60));
        TreeMap<Long, Double> minutes = host(fine, signal, TenantScopedQueryBuilder.planMetric(fine, 60));
        long peak = at != null ? nearest(minutes, at.getEpochSecond() / 60 * 60) : (minutes.isEmpty() ? peakBucket : argMax(minutes));

        // 2. The spike minutes and the hour before them.
        Instant peakAt = Instant.ofEpochSecond(peak);
        Instant spikeFrom = peakAt.minus(SPIKE_BEFORE);
        Instant spikeTo = peakAt.plus(SPIKE_AFTER);
        Instant normalFrom = spikeFrom.minus(NORMAL);
        QueryScope around = scope(accountId, instanceId, normalFrom, spikeTo);
        TreeMap<Long, Double> hostMinutes = host(around, signal, TenantScopedQueryBuilder.planMetric(around, 60));
        Double peakValue = hostMinutes.getOrDefault(peak, minutes.get(peak));
        List<Double> normalValues = new ArrayList<>(hostMinutes.headMap(spikeFrom.getEpochSecond()).values());
        Double normalValue = normalValues.isEmpty() ? null : round1(median(normalValues));
        List<String> notes = new ArrayList<>();
        if (normalValues.size() < THIN_NORMAL_MINUTES) {
            notes.add("Only " + normalValues.size() + " of the 60 minutes before the spike have data (a collection gap):"
                    + " the usual values are less certain.");
        }

        // 3. Processes, by name in their container or service.
        List<Series> processes = processes(around, accountId, instanceId, signal, normalFrom, spikeTo);
        NavigableSet<Long> processCoverage = new TreeSet<>();
        processes.forEach(p -> processCoverage.addAll(p.perMinute().keySet()));
        List<Contributor> processRank = rank("PROCESS", processes, processCoverage, true, spikeFrom, spikeTo, normalFrom,
                "% of host", MIN_PROCESS_CHANGE);
        // 4. Containers.
        List<Series> containers = containers(around, signal);
        if (processes.isEmpty()) {
            notes.add("No process data for these minutes: processes are collected at levels T1 (the busiest) and T2.");
        } else if (!containers.isEmpty() && processes.stream().allMatch(p -> p.where() == null)) {
            notes.add("Processes are linked to their containers from agent 1.4.3; until then the containers below show which one grew.");
        }
        NavigableSet<Long> hostCoverage = new TreeSet<>(hostMinutes.keySet());
        List<Contributor> containerRank = rank("CONTAINER", containers, hostCoverage, false, spikeFrom, spikeTo, normalFrom,
                signal == Signal.CPU ? "% of one CPU" : "MB", signal == Signal.CPU ? MIN_CONTAINER_CPU_CHANGE : MIN_CONTAINER_MEMORY_CHANGE_MB);
        // 4b. Requests and jobs that started on this host (APM, when its apps send traces): a minute the host reported
        // without one counts as none of it.
        List<Contributor> operationRank = rank("OPERATION", operations(around, instanceId, normalFrom, spikeTo), hostCoverage, true,
                spikeFrom, spikeTo, normalFrom, "calls/min", MIN_OPERATION_CHANGE);

        // 5. What else Investigate supports in the spike minutes (changes, limits, errors, new patterns...).
        List<XpInvestigation.Hypothesis> also = new ArrayList<>();
        try {
            investigations.investigate(user, accountId, instanceId, spikeFrom, spikeTo).hypotheses().stream()
                    .filter(h -> "SUPPORTED".equals(h.status())).forEach(also::add);
        } catch (RuntimeException e) {
            log.warn("XamPulse explain: investigate unavailable ({})", e.getClass().getSimpleName());
            notes.add("The other explanations (changes, limits, errors) could not be checked just now.");
        }

        List<Contributor> contributors = new ArrayList<>(processRank);
        contributors.addAll(containerRank);
        contributors.addAll(operationRank);
        return new XpExplain(instanceId, signal.name(), peakAt, peakValue == null ? null : round1(peakValue), normalValue, spikeFrom, spikeTo,
                normalFrom, spikeFrom, verdict(signal, peakValue, normalValue, processRank, containerRank, operationRank, also), contributors, also, notes);
    }

    /** Calls per minute of each request and job that started on the host, by operation in its service (APM, V013). */
    private List<Series> operations(QueryScope around, String instanceId, Instant from, Instant to) {
        Map<String, Series> byKey = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : executor.query(builder.apmHostOperations(around, instanceId, from.getEpochSecond(), to.getEpochSecond()))) {
                String service = Rows.s(r, "service");
                String name = Rows.s(r, "name");
                byKey.computeIfAbsent(service + "\u0000" + name, k -> new Series(name, service, new TreeMap<>(), 0))
                        .perMinute().merge(Rows.l(r, "m"), (double) Rows.l(r, "n_calls"), Double::sum);
            }
        } catch (RuntimeException e) {
            log.debug("XamPulse explain: no span data ({})", e.getClass().getSimpleName());
            return List.of();
        }
        return new ArrayList<>(byKey.values());
    }

    private List<Series> processes(QueryScope around, Long accountId, String instanceId, Signal signal, Instant from, Instant to) {
        String metric = signal == Signal.CPU ? "process.cpu.utilization" : "process.memory.utilization";
        double factor = signal == Signal.CPU ? 100.0 : 1.0; // CPU arrives as a fraction of the host, memory as a percent
        Map<String, String> names = containerNames.names(accountId);
        Map<String, Series> byKey = new LinkedHashMap<>();
        for (Map<String, Object> r : executor.query(builder.processMinutes(around, instanceId, metric, from.getEpochSecond(), to.getEpochSecond()))) {
            Cgroups.Where w = Cgroups.parse(Rows.s(r, "cgroup"));
            String where = w.containerId() != null ? names.getOrDefault(w.containerId(), w.containerId().substring(0, 12))
                    : w.unit();
            String name = Rows.s(r, "name").isEmpty() ? "unnamed" : Rows.s(r, "name");
            Series s = byKey.computeIfAbsent(name + "\u0000" + where, k -> new Series(name, where, new TreeMap<>(), 0));
            s.perMinute().merge(Rows.l(r, "m"), Rows.d(r, "v") * factor, Double::sum);
            int pids = (int) Rows.l(r, "pids");
            if (pids > s.processes()) {
                byKey.put(name + "\u0000" + where, new Series(s.name(), s.where(), s.perMinute(), pids));
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private List<Series> containers(QueryScope around, Signal signal) {
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(around, 60);
        MetricSpec spec = signal == Signal.CPU
                ? new MetricSpec(ContainerCpu.COUNTER, "rate", List.of("container.name"), List.of())
                : new MetricSpec("container.memory.usage.total", "avg", List.of("container.name"), List.of());
        Map<String, Series> byName = new LinkedHashMap<>();
        for (Map<String, Object> r : executor.query(builder.metricSeries(around, spec, plan))) {
            String name = Rows.s(r, "g0");
            Double v = Rows.dOrNull(r, "v");
            if (name.isEmpty() || v == null) {
                continue;
            }
            double value = signal == Signal.CPU ? ContainerCpu.fromRate(v) : v / (1024.0 * 1024.0);
            byName.computeIfAbsent(name, k -> new Series(name, null, new TreeMap<>(), 0)).perMinute().merge(Rows.l(r, "t"), value, Double::sum);
        }
        return new ArrayList<>(byName.values());
    }

    // ------------------------------------------------------------------ rules (pure)

    /**
     * Each place's highest value in the spike minutes against its median over the covered minutes before them, ranked
     * by the increase; at most {@link #TOP}, each up by at least {@code min}. With {@code absentIsZero}, a covered minute
     * in which a place did not appear counts as 0 (a process under the T1 filter); otherwise it is left out.
     */
    static List<Contributor> rank(String kind, List<Series> series, NavigableSet<Long> coverage, boolean absentIsZero,
                                  Instant spikeFrom, Instant spikeTo, Instant normalFrom, String unit, double min) {
        long sf = spikeFrom.getEpochSecond();
        long st = spikeTo.getEpochSecond();
        long nf = normalFrom.getEpochSecond();
        List<Contributor> out = new ArrayList<>();
        for (Series s : series) {
            Double during = s.perMinute().subMap(sf, true, st, false).values().stream().max(Double::compare).orElse(null);
            if (during == null) {
                continue;
            }
            List<Double> before = new ArrayList<>();
            for (Long m : coverage.subSet(nf, true, sf, false)) {
                Double v = s.perMinute().get(m);
                if (v != null) {
                    before.add(v);
                } else if (absentIsZero) {
                    before.add(0.0);
                }
            }
            Double usual = before.isEmpty() ? null : median(before);
            double change = during - (usual == null ? 0 : usual);
            if (change < min) {
                continue;
            }
            out.add(new Contributor(kind, s.name(), s.where(), usual == null ? null : round1(usual), round1(during), round1(change), unit,
                    s.processes(), null));
        }
        out.sort(Comparator.comparing(Contributor::change).reversed().thenComparing(Contributor::name));
        return out.size() > TOP ? new ArrayList<>(out.subList(0, TOP)) : out;
    }

    static String verdict(Signal signal, Double peak, Double normal, List<Contributor> processes, List<Contributor> containers,
                          List<XpInvestigation.Hypothesis> also) {
        return verdict(signal, peak, normal, processes, containers, List.of(), also);
    }

    /** One plain sentence: how high, what is usual, and the largest change found (or that none was); then the request that grew most. */
    static String verdict(Signal signal, Double peak, Double normal, List<Contributor> processes, List<Contributor> containers,
                          List<Contributor> operations, List<XpInvestigation.Hypothesis> also) {
        StringBuilder s = new StringBuilder(signal == Signal.CPU ? "CPU" : "Memory");
        s.append(" reached ").append(fmt(peak)).append('%');
        if (normal != null) {
            s.append(" (usually ").append(fmt(normal)).append("%)");
        }
        s.append('.');
        if (!processes.isEmpty()) {
            Contributor c = processes.get(0);
            s.append(" The biggest change: ").append(c.name()).append(c.where() != null ? " in " + c.where() : "")
                    .append(" went from ").append(fmt(c.usual())).append("% to ").append(fmt(c.during())).append("% of the host (+")
                    .append(fmt(c.change())).append(" points)");
            Contributor k = containers.isEmpty() ? null : containers.get(0);
            if (k != null && (c.where() == null || !c.where().equals(k.name()))) {
                s.append("; the container that grew most was ").append(k.name()).append(" (").append(fmt(k.usual())).append(" to ")
                        .append(fmt(k.during())).append(' ').append(k.unit()).append(')');
            }
            s.append('.');
        } else if (!containers.isEmpty()) {
            Contributor k = containers.get(0);
            s.append(" The biggest change: container ").append(k.name()).append(" went from ").append(fmt(k.usual())).append(" to ")
                    .append(fmt(k.during())).append(' ').append(k.unit()).append('.');
        } else if (!also.isEmpty()) {
            s.append(" No process or container used more than usual; what the data does show: ")
                    .append(also.get(0).title().toLowerCase(Locale.ROOT)).append('.');
        } else if (operations.isEmpty()) {
            s.append(" No process or container used more than usual in these minutes, and nothing else stood out.");
        }
        if (!operations.isEmpty()) {
            Contributor o = operations.get(0);
            s.append(" Requests: ").append(o.name()).append(" in ").append(o.where()).append(" went from ").append(fmt(o.usual()))
                    .append(" to ").append(fmt(o.during())).append(" calls a minute.");
        }
        return s.toString();
    }

    // ------------------------------------------------------------------ helpers

    private TreeMap<Long, Double> host(QueryScope s, Signal signal, TenantScopedQueryBuilder.MetricPlan plan) {
        MetricSpec spec = signal == Signal.CPU
                ? new MetricSpec("system.cpu.utilization", "avg", List.of(), List.of(new MetricSpec.LabelFilter("state", "=", "idle")))
                : new MetricSpec("system.memory.utilization", "avg", List.of(), List.of(new MetricSpec.LabelFilter("state", "=", "used")));
        TreeMap<Long, Double> out = new TreeMap<>();
        for (Map<String, Object> r : executor.query(builder.metricSeries(s, spec, plan))) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null) {
                out.put(Rows.l(r, "t"), signal == Signal.CPU ? (1 - v) * 100 : v * 100);
            }
        }
        return out;
    }

    private static QueryScope scope(Long accountId, String instanceId, Instant from, Instant to) {
        return new QueryScope(List.of(accountId), from, to, List.of(), List.of(instanceId), List.of(), List.of());
    }

    static long argMax(TreeMap<Long, Double> s) {
        return s.entrySet().stream().max(Map.Entry.<Long, Double>comparingByValue().thenComparing(Map.Entry.comparingByKey())).orElseThrow().getKey();
    }

    static long nearest(TreeMap<Long, Double> s, long t) {
        if (s.isEmpty()) {
            return t;
        }
        Long lo = s.floorKey(t);
        Long hi = s.ceilingKey(t);
        if (lo == null) {
            return hi;
        }
        if (hi == null) {
            return lo;
        }
        return t - lo <= hi - t ? lo : hi;
    }

    static double median(List<Double> values) {
        List<Double> v = new ArrayList<>(values);
        v.sort(Double::compare);
        int n = v.size();
        return n % 2 == 1 ? v.get(n / 2) : (v.get(n / 2 - 1) + v.get(n / 2)) / 2;
    }

    private static String label(Signal s) {
        return s == Signal.CPU ? "CPU" : "memory";
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static String fmt(Double v) {
        if (v == null) {
            return "?";
        }
        double r = round1(v);
        return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
    }
}
