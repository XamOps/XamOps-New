package com.xammer.cloud.xampulse.service.insight;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.PricingService;
import com.xammer.cloud.xampulse.dto.XpContainerCosts;
import com.xammer.cloud.xampulse.dto.XpCostPerf;
import com.xammer.cloud.xampulse.dto.XpEc2Facts;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ContainerCpu;
import com.xammer.cloud.xampulse.service.query.MetricSpec;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Cost x performance for one instance: its price (AWS Price List, free and cached; or the current Spot price) next to
 * how much of its CPU and memory it used in the range. States what was measured; resizing is for the user, who knows
 * the peaks this range may not contain.
 */
@Service("xpCostPerformanceService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class CostPerformanceService {

    static final double HOURS_PER_MONTH = 730.0;

    private final XamPulseAccessGuard guard;
    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final Ec2FactsService ec2;
    /** Optional: the platform's price service. Without it, use is still shown and no price is stated. */
    private final org.springframework.beans.factory.ObjectProvider<PricingService> pricing;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public CostPerformanceService(XamPulseAccessGuard guard, QueryScopeFactory scopes, ClickHouseExecutor executor,
                                  Ec2FactsService ec2, org.springframework.beans.factory.ObjectProvider<PricingService> pricing) {
        this.guard = guard;
        this.scopes = scopes;
        this.executor = executor;
        this.ec2 = ec2;
        this.pricing = pricing;
    }

    public XpCostPerf view(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        CloudAccount account = awsAccount(user, accountId);
        scopes.build(user, List.of(accountId), from, to);
        XpEc2Facts f = ec2.facts(account, instanceId, null);
        Price price = price(account, f);
        Double hourly = price.hourly();
        String basis = price.basis();
        List<String> notes = new ArrayList<>(price.notes());

        QueryScope host = new QueryScope(List.of(accountId), from, to, List.of(), List.of(instanceId), List.of(), List.of());
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(host, null);
        double[] cpu = values(host, plan, new MetricSpec("system.cpu.utilization", "avg", List.of(), List.of(new MetricSpec.LabelFilter("state", "=", "idle"))), true);
        double[] mem = values(host, plan, new MetricSpec("system.memory.utilization", "avg", List.of(), List.of(new MetricSpec.LabelFilter("state", "=", "used"))), false);
        Duration range = Duration.between(from, to);
        return assemble(instanceId, f, hourly, basis, cpu, mem, range, plan.stepSec(), notes);
    }

    /** The instance's hourly price and what it is (null when none can be stated), with what the reader should know. */
    record Price(Double hourly, String basis, List<String> notes) {}

    private Price price(CloudAccount account, XpEc2Facts f) {
        Double hourly = null;
        String basis = null;
        List<String> notes = new ArrayList<>();
        PricingService prices = pricing.getIfAvailable();
        if (prices == null) {
            notes.add("No price shown: pricing is not available in this deployment.");
        } else if ("spot".equalsIgnoreCase(f.lifecycle())) {
            double p = prices.getSpotInstancePrice(f.instanceType(), f.region(), account);
            if (PricingService.isPriceAvailable(p)) {
                hourly = p;
                basis = "SPOT_CURRENT";
            }
        } else if ("Linux/UNIX".equals(f.platform())) {
            double monthly = prices.getEc2InstanceMonthlyPrice(f.instanceType(), f.region());
            if (PricingService.isPriceAvailable(monthly)) {
                hourly = monthly / HOURS_PER_MONTH;
                basis = "ON_DEMAND_LIST";
            }
        } else {
            notes.add("No price shown: list prices are looked up for Linux/UNIX only, and this instance runs "
                    + (f.platform() == null ? "an unknown platform" : f.platform()) + " (licence costs differ).");
        }
        if (hourly == null && notes.isEmpty()) {
            notes.add("No price shown: the AWS price list could not be read for " + f.instanceType() + " in " + f.region() + ".");
        }
        if ("ON_DEMAND_LIST".equals(basis)) {
            notes.add("AWS on-demand list price; Savings Plans, Reserved Instances, EBS and data transfer are not included.");
        }
        return new Price(hourly, basis, List.copyOf(notes));
    }

    private CloudAccount awsAccount(ClientUserDetails user, Long accountId) {
        CloudAccount account = guard.require(user, accountId);
        if (account.getAwsAccountId() == null || (account.getProvider() != null && !"AWS".equalsIgnoreCase(account.getProvider()))) {
            throw XamPulseException.notFound();
        }
        return account;
    }

    // ------------------------------------------------------------------ per container

    /**
     * OpenCost's default rates in USD per vCPU-hour and per GiB-hour. Only their ratio is used: it splits an instance's
     * price between its vCPUs and its memory (one vCPU costs as much as about 7.5 GiB).
     */
    static final double CPU_RATE = 0.031611, RAM_RATE = 0.004237;
    /** Containers listed one by one; the rest are added up in one row. */
    static final int SHOWN_CONTAINERS = 12;

    /** The instance's price split over its containers by their average CPU and memory in the range. */
    public XpContainerCosts containers(ClientUserDetails user, Long accountId, String instanceId, Instant from, Instant to) {
        CloudAccount account = awsAccount(user, accountId);
        scopes.build(user, List.of(accountId), from, to);
        XpEc2Facts f = ec2.facts(account, instanceId, null);
        Price price = price(account, f);
        QueryScope host = new QueryScope(List.of(accountId), from, to, List.of(), List.of(instanceId), List.of(), List.of());
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(host, null);
        java.util.Set<Long> covered = new java.util.TreeSet<>();
        for (Map<String, Object> r : executor.query(builder.metricSeries(host,
                new MetricSpec("system.cpu.utilization", "avg", List.of(), List.of(new MetricSpec.LabelFilter("state", "=", "idle"))), plan))) {
            if (Rows.dOrNull(r, "v") != null) {
                covered.add(Rows.l(r, "t"));
            }
        }
        Map<String, Map<Long, Double>> cores = byName(host, plan, new MetricSpec(ContainerCpu.COUNTER, "rate", List.of("container.name"), List.of()), 1e-9);
        Map<String, Map<Long, Double>> memory = byName(host, plan, new MetricSpec("container.memory.usage.total", "avg", List.of("container.name"), List.of()), 1);
        long expected = Math.max(1, (long) Math.ceil(Duration.between(from, to).getSeconds() / (double) plan.stepSec()));
        return split(instanceId, f, price, covered, cores, memory, expected);
    }

    private Map<String, Map<Long, Double>> byName(QueryScope host, TenantScopedQueryBuilder.MetricPlan plan, MetricSpec spec, double scale) {
        Map<String, Map<Long, Double>> out = new java.util.HashMap<>();
        for (Map<String, Object> r : executor.query(builder.metricSeries(host, spec, plan))) {
            String name = Rows.s(r, "g0");
            Double v = Rows.dOrNull(r, "v");
            if (!name.isEmpty() && v != null && Double.isFinite(v)) {
                out.computeIfAbsent(name, k -> new java.util.HashMap<>()).merge(Rows.l(r, "t"), Math.max(0, v * scale), Double::sum);
            }
        }
        return out;
    }

    /**
     * Pure. {@code covered}: the steps in which the host reported its CPU; {@code cores} (vCPUs) and {@code memory}
     * (bytes): per container name, per step. A container's average is over the covered steps, a step it did not run in
     * counting as 0, so a container that ran half the range gets half the share. The instance's size comes from EC2
     * (the size the price is for).
     */
    static XpContainerCosts split(String instanceId, XpEc2Facts f, Price price, java.util.Set<Long> covered,
                                  Map<String, Map<Long, Double>> cores, Map<String, Map<Long, Double>> memory, long expectedSteps) {
        List<String> notes = new ArrayList<>();
        Integer vcpus = f.vcpus();
        Double memGiB = f.memoryMiB() == null ? null : f.memoryMiB() / 1024.0;
        Double weight = vcpus != null && vcpus > 0 && memGiB != null && memGiB > 0
                ? vcpus * CPU_RATE / (vcpus * CPU_RATE + memGiB * RAM_RATE) : null;
        Double hourly = price.hourly();
        Double monthly = hourly == null ? null : hourly * HOURS_PER_MONTH;
        int n = covered.size();
        Double coverage = n == 0 ? null : Math.min(1.0, n / (double) expectedSteps);
        List<XpContainerCosts.Row> rows = new ArrayList<>();
        if (n > 0) {
            java.util.Set<String> names = new java.util.TreeSet<>(cores.keySet());
            names.addAll(memory.keySet());
            for (String name : names) {
                double c = 0;
                double m = 0;
                for (Long t : covered) {
                    c += cores.getOrDefault(name, Map.of()).getOrDefault(t, 0.0);
                    m += memory.getOrDefault(name, Map.of()).getOrDefault(t, 0.0);
                }
                rows.add(row(name, c / n, m / n, vcpus, memGiB, weight, monthly));
            }
        }
        rows.sort(java.util.Comparator.comparing((XpContainerCosts.Row r) -> -(r.sharePct() != null ? r.sharePct()
                : (r.cpuPct() == null ? 0 : r.cpuPct()) + (r.memPct() == null ? 0 : r.memPct()))).thenComparing(XpContainerCosts.Row::name));
        List<XpContainerCosts.Row> shown = rows.subList(0, Math.min(SHOWN_CONTAINERS, rows.size()));
        List<XpContainerCosts.Row> folded = rows.subList(shown.size(), rows.size());
        XpContainerCosts.Row others = folded.isEmpty() ? null : sum(folded.size() + " more containers", folded, monthly);
        XpContainerCosts.Row rest = null;
        if (!rows.isEmpty()) {
            XpContainerCosts.Row all = sum("", rows, monthly);
            rest = new XpContainerCosts.Row("Host programs and unused capacity", null, null,
                    all.cpuPct() == null ? null : r1(Math.max(0, 100 - all.cpuPct())),
                    all.memPct() == null ? null : r1(Math.max(0, 100 - all.memPct())),
                    all.sharePct() == null ? null : r1(Math.max(0, 100 - all.sharePct())),
                    all.sharePct() == null || monthly == null ? null : r2(Math.max(0, monthly * (100 - all.sharePct()) / 100)));
        }

        if (n == 0) {
            notes.add("The host reported no CPU in this range, so no share can be worked out.");
        } else if (rows.isEmpty()) {
            notes.add("No container reported on this host in this range.");
        }
        if (weight != null && !rows.isEmpty()) {
            notes.add(String.format(java.util.Locale.ROOT, "Each container's share is its average use of the instance's %d vCPUs and %s GiB in this range."
                    + " The price is split %.0f%% for CPU and %.0f%% for memory at OpenCost's default rates (one vCPU costs as much as about 7.5 GiB).",
                    vcpus, trim(memGiB), weight * 100, (1 - weight) * 100));
        } else if (weight == null) {
            notes.add("The instance's vCPUs and memory are not known, so its price cannot be split.");
        }
        if (coverage != null && coverage < 0.9) {
            notes.add(String.format(java.util.Locale.ROOT, "The host reported for %.0f%% of the range; averages are over that time.", coverage * 100));
        }
        if (!rows.isEmpty()) {
            notes.add("Memory is what docker stats counts as in use. Host programs and unused capacity is the rest of the price: the agent, the"
                    + " kernel, programs outside containers, and what nothing used.");
        }
        notes.addAll(price.notes());
        return new XpContainerCosts(instanceId, f.instanceType(), vcpus, memGiB == null ? null : r1(memGiB),
                hourly == null ? null : Math.round(hourly * 10000) / 10000.0, monthly == null ? null : r2(monthly), price.basis(),
                weight == null ? null : Math.round(weight * 1000) / 1000.0, coverage == null ? null : Math.round(coverage * 1000) / 1000.0,
                List.copyOf(shown), others, folded.size(), rest, List.copyOf(notes));
    }

    private static XpContainerCosts.Row row(String name, double cores, double bytes, Integer vcpus, Double memGiB, Double weight, Double monthly) {
        Double cpuPct = vcpus == null || vcpus <= 0 ? null : cores / vcpus * 100;
        Double memPct = memGiB == null || memGiB <= 0 ? null : bytes / (memGiB * 1024 * 1024 * 1024) * 100;
        Double share = weight == null || cpuPct == null || memPct == null ? null : weight * cpuPct + (1 - weight) * memPct;
        return new XpContainerCosts.Row(name, Math.round(cores * 1000) / 1000.0, (double) Math.round(bytes),
                cpuPct == null ? null : r1(cpuPct), memPct == null ? null : r1(memPct), share == null ? null : r1(share),
                share == null || monthly == null ? null : r2(monthly * share / 100));
    }

    /** Several rows added up (percentages from their unrounded parts would differ by rounding only). */
    private static XpContainerCosts.Row sum(String name, List<XpContainerCosts.Row> rows, Double monthly) {
        double cores = 0;
        double bytes = 0;
        Double cpu = 0.0;
        Double mem = 0.0;
        Double share = 0.0;
        for (XpContainerCosts.Row r : rows) {
            cores += r.cores() == null ? 0 : r.cores();
            bytes += r.memoryBytes() == null ? 0 : r.memoryBytes();
            cpu = cpu == null || r.cpuPct() == null ? null : cpu + r.cpuPct();
            mem = mem == null || r.memPct() == null ? null : mem + r.memPct();
            share = share == null || r.sharePct() == null ? null : share + r.sharePct();
        }
        return new XpContainerCosts.Row(name, Math.round(cores * 1000) / 1000.0, bytes, cpu == null ? null : r1(cpu), mem == null ? null : r1(mem),
                share == null ? null : r1(share), share == null || monthly == null ? null : r2(monthly * share / 100));
    }

    private static double r1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static double r2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    private double[] values(QueryScope scope, TenantScopedQueryBuilder.MetricPlan plan, MetricSpec spec, boolean idle) {
        List<Double> out = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.metricSeries(scope, spec, plan))) {
            Double v = Rows.dOrNull(r, "v");
            if (v != null && Double.isFinite(v)) {
                out.add(Math.max(0, Math.min(100, (idle ? 1 - v : v) * 100)));
            }
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    static double avg(double[] v) {
        return Arrays.stream(v).average().orElse(Double.NaN);
    }

    /** Nearest-rank p95. */
    static double p95(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        return s[Math.max(0, (int) Math.ceil(0.95 * s.length) - 1)];
    }

    static XpCostPerf assemble(String instanceId, XpEc2Facts f, Double hourly, String basis, double[] cpu, double[] mem,
                               Duration range, int stepSec, List<String> notes) {
        Double cpuAvg = cpu.length == 0 ? null : round(avg(cpu));
        Double cpuP95 = cpu.length == 0 ? null : round(p95(cpu));
        Double memAvg = mem.length == 0 ? null : round(avg(mem));
        Double memP95 = mem.length == 0 ? null : round(p95(mem));
        Double used = cpuAvg == null || f.vcpus() == null ? null : round(f.vcpus() * cpuAvg / 100.0);
        Double perVcpu = hourly == null || used == null || used < 0.01 ? null : Math.round(hourly / used * 10000) / 10000.0;
        String verdict;
        String text;
        String step = stepSec >= 3600 ? (stepSec / 3600) + "-hour" : stepSec >= 60 ? (stepSec / 60) + "-minute" : stepSec + "-second";
        if (cpuP95 == null || memP95 == null || cpu.length < 12) {
            verdict = "NOT_ENOUGH_DATA";
            text = "Not enough CPU and memory data in this range to compare with the instance size.";
        } else if (cpuP95 >= 90 || memP95 >= 90) {
            verdict = "UNDERSIZED";
            text = String.format(Locale.ROOT, "Busy: 95%% of the time CPU was at or below %.0f%% and memory at or below %.0f%%; it runs near its limits.", cpuP95, memP95);
        } else if (f.burstable() && cpuP95 < 40 && memP95 < 50) {
            verdict = "BURSTABLE";
            text = String.format(Locale.ROOT, "Low use (CPU p95 %.0f%%, memory p95 %.0f%%), as expected for a burstable class: check its CPU credits before going smaller.", cpuP95, memP95);
        } else if (cpuP95 < 40 && memP95 < 50) {
            verdict = "OVERSIZED";
            text = String.format(Locale.ROOT, "Mostly idle: 95%% of the time CPU was at or below %.0f%% and memory at or below %.0f%%; a smaller size would likely fit this range.", cpuP95, memP95);
        } else {
            verdict = "FITS";
            text = String.format(Locale.ROOT, "Sized for its load: CPU p95 %.0f%%, memory p95 %.0f%%.", cpuP95, memP95);
        }
        List<String> all = new ArrayList<>(notes);
        all.add("p95 is of " + step + " averages; short spikes inside a step are not in it.");
        if (range.compareTo(Duration.ofDays(7)) < 0 && !"NOT_ENOUGH_DATA".equals(verdict)) {
            all.add("Based on " + human(range) + ". Before resizing, look at at least a week that includes the busiest days.");
        }
        Double memGiB = f.memoryMiB() == null ? null : Math.round(f.memoryMiB() / 1024.0 * 10) / 10.0;
        return new XpCostPerf(instanceId, f.instanceType(), f.vcpus(), memGiB, f.lifecycle(), f.platform(),
                hourly == null ? null : Math.round(hourly * 10000) / 10000.0, hourly == null ? null : Math.round(hourly * HOURS_PER_MONTH * 100) / 100.0, basis,
                cpuAvg, cpuP95, memAvg, memP95, used, perVcpu, verdict, text, all);
    }

    private static Double round(double v) {
        return Double.isFinite(v) ? Math.round(v * 10) / 10.0 : null;
    }

    private static String human(Duration d) {
        long h = d.toHours();
        return h >= 48 ? (h / 24) + " days" : h >= 1 ? h + (h == 1 ? " hour" : " hours") : d.toMinutes() + " minutes";
    }
}
