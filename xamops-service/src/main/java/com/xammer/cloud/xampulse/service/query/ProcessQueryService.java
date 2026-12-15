package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpProcessRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Top processes for one host (Resource 360). Process metrics ({@code process.cpu.utilization},
 * {@code process.memory.utilization}) exist only at collection level T2, so when a host runs below T2 this returns
 * an empty list rather than zeros. The two metrics are joined per pid, ordered by CPU descending and capped so the
 * drawer never renders an unbounded table.
 */
@Service("xpProcessQueryService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ProcessQueryService {

    /** Hard cap on rows returned; the drawer shows the top 10 of these. */
    static final int MAX_ROWS = 50;
    /** How far back from the moment the newest process scrape is looked for. */
    static final long LOOKBACK_SEC = 3600;

    /** "Usually": the median over this long before the moment, ending a little before it. */
    static final java.time.Duration USUAL = java.time.Duration.ofMinutes(60);
    static final java.time.Duration USUAL_GAP = java.time.Duration.ofMinutes(2);

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private ContainerNameService containerNames;

    public ProcessQueryService(QueryScopeFactory scopes, ClickHouseExecutor executor) {
        this.scopes = scopes;
        this.executor = executor;
    }

    /** Optional: names the container a process runs in (from its cgroup and the container metrics). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setContainerNames(ContainerNameService containerNames) {
        this.containerNames = containerNames;
    }

    /**
     * @param at the moment to look at; {@code null} means "now" (latest sample).
     */
    public List<XpProcessRow> topProcesses(ClientUserDetails user, Long accountId, String instanceId, Instant at) {
        Instant moment = at == null ? Instant.now() : at;
        // Authorise the account through the same gate as every other read. A one-minute window keeps the scope valid.
        scopes.build(user, List.of(accountId), moment.minusSeconds(60), moment.plusSeconds(60));
        QueryScope scope = new QueryScope(List.of(accountId), moment.minusSeconds(60), moment.plusSeconds(60),
                List.of(), List.of(instanceId), List.of(), List.of());
        long atEpochSec = moment.getEpochSecond();

        List<Map<String, Object>> found = new ArrayList<>();
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope, s -> builder.processAt(s, instanceId, atEpochSec, LOOKBACK_SEC))) {
            found.addAll(tr.rows());
        }
        Map<String, Agg> byPid = new LinkedHashMap<>();
        for (Map<String, Object> r : newestScrape(found)) {
            String pid = Rows.s(r, "pid");
            if (pid.isEmpty()) {
                continue;
            }
            Agg a = byPid.computeIfAbsent(pid, k -> new Agg());
            a.accept(Rows.s(r, "metric"), r);
        }

        Map<String, String> names = containerNames == null ? Map.of() : containerNames.names(accountId);
        Map<String, double[]> usual = usual(scope, instanceId, moment);
        List<XpProcessRow> rows = new ArrayList<>();
        for (Map.Entry<String, Agg> e : byPid.entrySet()) {
            Long pid = parseLong(e.getKey());
            if (pid == null) {
                continue;
            }
            Agg a = e.getValue();
            Cgroups.Where w = Cgroups.parse(a.cgroup);
            String container = w.containerId() == null ? null : names.getOrDefault(w.containerId(), w.containerId().substring(0, 12));
            String name = a.name == null || a.name.isEmpty() ? e.getKey() : a.name;
            double[] u = usual.get(name + "\u0000" + (a.cgroup == null ? "" : a.cgroup));
            rows.add(new XpProcessRow(pid, name, a.user == null || a.user.isEmpty() ? null : a.user,
                    a.cpuPct == null ? 0.0 : a.cpuPct, a.memPct == null ? 0.0 : a.memPct, null, a.threads, container, w.unit(),
                    u == null || Double.isNaN(u[0]) ? null : u[0], u == null || Double.isNaN(u[1]) ? null : u[1]));
        }
        rows.sort(Comparator.comparingDouble(XpProcessRow::cpuPct).reversed());
        return rows.size() > MAX_ROWS ? new ArrayList<>(rows.subList(0, MAX_ROWS)) : rows;
    }

    /**
     * Per process name and cgroup, the median CPU and memory (percent of the host) over the hour before the moment.
     * A minute with process data in which the process was absent (under the T1 filter) counts as 0. Empty when that
     * hour has no process data.
     */
    private Map<String, double[]> usual(QueryScope scope, String instanceId, Instant moment) {
        long to = moment.minus(USUAL_GAP).getEpochSecond();
        long from = moment.minus(USUAL_GAP).minus(USUAL).getEpochSecond();
        Map<String, double[]> out = new java.util.HashMap<>();
        String[] metrics = {"process.cpu.utilization", "process.memory.utilization"};
        for (int i = 0; i < metrics.length; i++) {
            Map<String, java.util.TreeMap<Long, Double>> byGroup = new java.util.HashMap<>();
            java.util.TreeSet<Long> covered = new java.util.TreeSet<>();
            List<Map<String, Object>> found;
            try {
                found = executor.query(builder.processMinutes(scope, instanceId, metrics[i], from, to));
            } catch (RuntimeException ex) {
                return Map.of(); // "usually" is extra: the table still shows the processes
            }
            if (found == null) {
                return Map.of();
            }
            for (Map<String, Object> r : found) {
                long m = Rows.l(r, "m");
                covered.add(m);
                byGroup.computeIfAbsent(Rows.s(r, "name") + "\u0000" + Rows.s(r, "cgroup"), k -> new java.util.TreeMap<>())
                        .merge(m, Rows.d(r, "v") * (i == 0 ? 100.0 : 1.0), Double::sum);
            }
            final int idx = i;
            byGroup.forEach((k, series) -> {
                List<Double> values = new ArrayList<>();
                covered.forEach(m -> values.add(series.getOrDefault(m, 0.0)));
                values.sort(Double::compare);
                int n = values.size();
                double med = n == 0 ? Double.NaN : n % 2 == 1 ? values.get(n / 2) : (values.get(n / 2 - 1) + values.get(n / 2)) / 2;
                out.computeIfAbsent(k, x -> new double[] {Double.NaN, Double.NaN})[idx] = Math.round(med * 10) / 10.0;
            });
        }
        return out;
    }

    /**
     * Pure: the rows of each metric's newest scrape. A process that ended, or fell under the agent's reporting threshold
     * (T1), keeps the time of its last report; it is left out rather than shown with what it used then.
     */
    static List<Map<String, Object>> newestScrape(List<Map<String, Object>> rows) {
        Map<String, Long> newest = new java.util.HashMap<>();
        for (Map<String, Object> r : rows) {
            newest.merge(Rows.s(r, "metric"), Rows.l(r, "last_t"), Math::max);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (Rows.l(r, "last_t") >= newest.get(Rows.s(r, "metric")) - InfrastructureService.SAME_SCRAPE_SEC) {
                out.add(r);
            }
        }
        return out;
    }

    private static Long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Accumulates the two metric rows that share a pid into a single process row. */
    private static final class Agg {
        String name;
        String user;
        String cgroup;
        Integer threads;
        Double cpuPct;
        Double memPct;

        void accept(String metric, Map<String, Object> r) {
            if (name == null) {
                String n = Rows.s(r, "name");
                name = n.isEmpty() ? null : n;
            }
            if (user == null) {
                String u = Rows.s(r, "user");
                user = u.isEmpty() ? null : u;
            }
            if (cgroup == null) {
                String c = Rows.s(r, "cgroup");
                cgroup = c.isEmpty() ? null : c;
            }
            if (threads == null) {
                String t = Rows.s(r, "threads");
                if (!t.isEmpty()) {
                    try {
                        threads = (int) Double.parseDouble(t);
                    } catch (NumberFormatException ignored) {
                        // leave null
                    }
                }
            }
            Double v = Rows.dOrNull(r, "v");
            if (v == null) {
                return;
            }
            // process.cpu.utilization is a fraction in [0,1] of the host's CPU (user + system + wait, summed per process
            // in the query); process.memory.utilization is already a percentage (gopsutil MemoryPercent, 0..100), so it
            // must not be multiplied again (it was: 3% showed as 300%).
            if ("process.cpu.utilization".equals(metric)) {
                cpuPct = v * 100.0;
            } else if ("process.memory.utilization".equals(metric)) {
                memPct = v;
            }
        }
    }
}
