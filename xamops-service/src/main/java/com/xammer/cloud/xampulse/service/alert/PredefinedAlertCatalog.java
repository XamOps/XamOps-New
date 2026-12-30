package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.dto.XpAlertRule;
import com.xammer.cloud.xampulse.dto.XpAlertScope;
import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.dto.XpMetricFilter;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.query.BaselineSignal;
import java.util.List;
import org.springframework.stereotype.Service;

/** Closed catalog of automatic infrastructure/resource conditions. Application and log errors are intentionally absent. */
@Service("xpPredefinedAlertCatalog")
public class PredefinedAlertCatalog {

    public static final String CPU_USAGE = "cpu_usage";
    public static final String CPU_SPIKE = "cpu_spike";
    public static final String MEMORY_USAGE = "memory_usage";
    public static final String MEMORY_SPIKE = "memory_spike";
    public static final String DISK_PRESSURE = "disk_pressure";
    public static final String DISK_FORECAST = "disk_forecast";
    public static final String HOST_UNREACHABLE = "host_unreachable";
    public static final String CONTAINER_DOWN = "container_down";
    public static final String CONTAINER_RESTARTING = "container_restarting";
    // Phase 1: more host signals the agent already sends (no agent release).
    public static final String CPU_STEAL = "cpu_steal";
    public static final String IO_WAIT = "io_wait";
    public static final String MEMORY_FORECAST = "memory_forecast";
    public static final String NETWORK_ALLOWANCE = "network_allowance";
    public static final String CONNTRACK_FULL = "conntrack_full";
    public static final String RESOURCE_PRESSURE = "resource_pressure";
    public static final String FILE_HANDLES = "file_handles";
    public static final String EC2_EVENT = "ec2_event";
    public static final String LOAD_PER_CORE = "load_per_core";
    // Java runtime, from each JVM's own performance counters (agents with the JVM reader): judged per JVM, not per host.
    public static final String JVM_HEAP = "jvm_heap";
    public static final String JVM_GC = "jvm_gc";
    // Memory pushed to swap and containers held at their own limits, from data the agent already sends.
    public static final String SWAP_USAGE = "swap_usage";
    public static final String SWAP_IN = "swap_in";
    public static final String CONTAINER_MEMORY_LIMIT = "container_memory_limit";
    public static final String CONTAINER_CPU_LIMIT = "container_cpu_limit";
    // The account's own CloudWatch alarms entering ALARM, forwarded by its account stack (CloudWatchAlarmIngestService).
    public static final String CLOUDWATCH_ALARM = "cloudwatch_alarm";
    // The application on a host that is still up: a port or service gone (HostAppSignals), and service request and
    // log jumps from their own last 24 hours. Kept apart from DEFINITIONS so the infrastructure catalog is unchanged.
    public static final String PORT_STOPPED = "port_stopped";
    public static final String SERVICE_DOWN = "service_down";
    public static final String APM_ERROR_SPIKE = "apm_error_spike";
    public static final String APM_LATENCY_SPIKE = "apm_latency_spike";
    public static final String APM_TRAFFIC_STOPPED = "apm_traffic_stopped";
    public static final String LOG_ERROR_BURST = "log_error_burst";
    // Signs that a server was taken over (CryptoMiningSignals): kept in their own list so the lists above are unchanged.
    public static final String CRYPTO_MINING = "crypto_mining";

    public record Definition(String key, String title, String severity, XpCondition condition, boolean immediate) {}
    public record Classification(String severity, boolean immediate) {}

    private static final List<Definition> DEFINITIONS = List.of(
            new Definition(CPU_USAGE, "High CPU usage", "HIGH", threshold(BaselineSignal.CPU, "avg", "<", 0.10,
                    List.of(new XpMetricFilter("state", "=", "idle"))), false),
            new Definition(CPU_SPIKE, "Unusual CPU spike", "MEDIUM", anomaly(BaselineSignal.CPU), false),
            new Definition(MEMORY_USAGE, "High memory usage", "HIGH", threshold(BaselineSignal.MEMORY, "avg", ">", 0.90,
                    List.of(new XpMetricFilter("state", "=", "used"))), false),
            new Definition(MEMORY_SPIKE, "Unusual memory spike", "MEDIUM", anomaly(BaselineSignal.MEMORY), false),
            new Definition(DISK_PRESSURE, "Disk storage pressure", "HIGH", threshold(BaselineSignal.DISK, "max", ">", 0.85,
                    List.of()), false),
            new Definition(DISK_FORECAST, "Disk forecast to fill", "MEDIUM",
                    new XpCondition("FORECAST", BaselineSignal.DISK.metric(), List.of(), null, null, "1h", null, null,
                            "0m", "KEEP", 7), false),
            new Definition(HOST_UNREACHABLE, "Host down or unreachable", "CRITICAL",
                    new XpCondition("HEARTBEAT_MISSING", null, null, null, null, "5m", null, null,
                            "0m", "ALERT", null), true),
            new Definition(CONTAINER_DOWN, "Container down", "CRITICAL", null, true),
            new Definition(CONTAINER_RESTARTING, "Container repeatedly restarting", "HIGH", null, false),
            // The hypervisor giving this server's CPU time to others (hostmetrics state "steal").
            new Definition(CPU_STEAL, "High CPU steal", "MEDIUM", threshold(BaselineSignal.CPU, "avg", ">", 0.10,
                    List.of(new XpMetricFilter("state", "=", "steal")), "10m"), false),
            // hostmetrics names I/O wait "wait" (states user, system, idle, interrupt, nice, softirq, steal, wait).
            new Definition(IO_WAIT, "High I/O wait", "MEDIUM", threshold(BaselineSignal.CPU, "avg", ">", 0.30,
                    List.of(new XpMetricFilter("state", "=", "wait")), "10m"), false),
            new Definition(MEMORY_FORECAST, "Memory forecast to run out", "MEDIUM",
                    new XpCondition("FORECAST", BaselineSignal.MEMORY.metric(), List.of(new XpMetricFilter("state", "=", "used")), null, null, "1h",
                            null, null, "0m", "KEEP", 7), false),
            // Read by PredefinedHostSignals: counters, ratios of two values and EC2 notices, which a threshold rule cannot express.
            new Definition(NETWORK_ALLOWANCE, "Network allowance exceeded", "HIGH", null, false),
            new Definition(CONNTRACK_FULL, "Connection tracking nearly full", "HIGH", null, false),
            new Definition(RESOURCE_PRESSURE, "Sustained resource pressure", "MEDIUM", null, false),
            new Definition(FILE_HANDLES, "File handles near limit", "MEDIUM", null, false),
            new Definition(EC2_EVENT, "Spot interruption or scheduled maintenance", "HIGH", null, true),
            new Definition(LOAD_PER_CORE, "Load above core count", "MEDIUM", null, false),
            new Definition(JVM_HEAP, "Java heap nearly full", "HIGH", null, false),
            new Definition(JVM_GC, "Java stuck in garbage collection", "HIGH", null, false),
            // hostmetrics paging utilization, state "used": the share of swap space in use, on hosts that have swap.
            new Definition(SWAP_USAGE, "High swap usage", "MEDIUM", new XpCondition("METRIC_THRESHOLD", "system.paging.utilization",
                    List.of(new XpMetricFilter("state", "=", "used")), null, "max", "5m", ">", 0.20, "0m", "KEEP", null), false),
            new Definition(SWAP_IN, "Memory read back from swap", "HIGH", null, false),
            new Definition(CONTAINER_MEMORY_LIMIT, "Container near its memory limit", "HIGH", null, false),
            new Definition(CONTAINER_CPU_LIMIT, "Container held back by its CPU limit", "MEDIUM", null, false),
            // Read by nothing each minute: CloudWatchAlarmIngestService opens it when an alarm's state change arrives.
            new Definition(CLOUDWATCH_ALARM, "CloudWatch alarm", "MEDIUM", null, true));

    /**
     * The application alerts. Port stopped and service down wait 5 minutes inside their detector, so they open an
     * incident at once; the jumps need 3 sightings in 15 minutes.
     */
    private static final List<Definition> APPLICATION = List.of(
            new Definition(PORT_STOPPED, "Port stopped listening", "CRITICAL", null, true),
            new Definition(SERVICE_DOWN, "Service crashed or crash-looping", "CRITICAL", null, true),
            new Definition(APM_ERROR_SPIKE, "Service error rate jump", "HIGH", null, false),
            new Definition(APM_LATENCY_SPIKE, "Service response time jump", "MEDIUM", null, false),
            new Definition(APM_TRAFFIC_STOPPED, "Service stopped receiving requests", "HIGH", null, false),
            new Definition(LOG_ERROR_BURST, "Error burst in logs", "HIGH", null, false));
    private static final List<Definition> ALL = java.util.stream.Stream.concat(DEFINITIONS.stream(), APPLICATION.stream()).toList();
    /** The security alerts. Crypto mining waits for its own persistence inside the detector, so it opens an incident at once. */
    private static final List<Definition> SECURITY = List.of(
            new Definition(CRYPTO_MINING, "Possible crypto mining", "CRITICAL", null, true));
    private static final List<Definition> EVERY = java.util.stream.Stream.concat(ALL.stream(), SECURITY.stream()).toList();
    /** Alerts that are off until an account switches them on; every other one runs by default. */
    public static final java.util.Set<String> DEFAULT_OFF = java.util.Set.of(APM_ERROR_SPIKE, APM_LATENCY_SPIKE,
            APM_TRAFFIC_STOPPED, LOG_ERROR_BURST, SWAP_USAGE, SWAP_IN, CONTAINER_MEMORY_LIMIT, CONTAINER_CPU_LIMIT, CLOUDWATCH_ALARM);
    public static boolean defaultEnabled(String key) {
        return !DEFAULT_OFF.contains(key);
    }
    private final HealthScoreService health;

    public PredefinedAlertCatalog(HealthScoreService health) {
        this.health = health;
    }

    public List<Definition> definitions() {
        return DEFINITIONS;
    }

    public List<Definition> metricDefinitions() {
        return DEFINITIONS.stream().filter(d -> d.condition() != null).toList();
    }

    /** The application alerts (port, service, requests, logs), in the order the Rules tab shows them. */
    public List<Definition> applicationDefinitions() {
        return APPLICATION;
    }
    /** The infrastructure catalog followed by the application alerts. */
    public List<Definition> allDefinitions() {
        return ALL;
    }
    /** The security alerts (crypto mining), in the order the Rules tab shows them. */
    public List<Definition> securityDefinitions() {
        return SECURITY;
    }
    /** Every predefined alert: {@link #allDefinitions()} followed by the security alerts. */
    public List<Definition> everyDefinition() {
        return EVERY;
    }
    public Definition definition(String key) {
        return EVERY.stream().filter(d -> d.key().equals(key)).findFirst().orElseThrow();
    }

    /** A transient rule-shaped value lets the established ConditionEvaluator execute the catalog definition. */
    public XpAlertRule rule(Long accountId, Definition definition) {
        return rule(accountId, definition, null);
    }

    /** As {@link #rule(Long, Definition)}, with the account's own threshold (null: the default). */
    public XpAlertRule rule(Long accountId, Definition definition, Double threshold) {
        return new XpAlertRule(null, null, definition.title(), true, definition.severity(),
                new XpAlertScope(List.of(accountId), null, null), condition(definition, threshold), null, null);
    }

    /**
     * What an account can change in a predefined alert besides on/off and email: its threshold, in the unit a person
     * reads (percent, days, minutes), with the catalog's default and the range allowed. Absent for an alert without
     * one (a spike from the learned normal range, a container stopping or restarting).
     */
    public record Threshold(String unit, double defaultValue, double min, double max) {}

    private static final java.util.Map<String, Threshold> THRESHOLDS = java.util.Map.ofEntries(
            java.util.Map.entry(CPU_USAGE, new Threshold("%", 90, 50, 99)),
            java.util.Map.entry(MEMORY_USAGE, new Threshold("%", 90, 50, 99)),
            java.util.Map.entry(DISK_PRESSURE, new Threshold("%", 85, 50, 99)),
            java.util.Map.entry(DISK_FORECAST, new Threshold("days", 7, 1, 90)),
            java.util.Map.entry(HOST_UNREACHABLE, new Threshold("minutes", 5, 2, 60)),
            java.util.Map.entry(CPU_STEAL, new Threshold("%", 10, 2, 50)),
            java.util.Map.entry(IO_WAIT, new Threshold("%", 30, 5, 90)),
            java.util.Map.entry(MEMORY_FORECAST, new Threshold("days", 7, 1, 90)),
            java.util.Map.entry(CONNTRACK_FULL, new Threshold("%", 90, 50, 99)),
            java.util.Map.entry(FILE_HANDLES, new Threshold("%", 90, 50, 99)),
            java.util.Map.entry(LOAD_PER_CORE, new Threshold("x cores", 1.5, 1, 10)),
            java.util.Map.entry(JVM_HEAP, new Threshold("%", 90, 50, 99)),
            java.util.Map.entry(JVM_GC, new Threshold("%", 20, 5, 90)),
            java.util.Map.entry(SWAP_USAGE, new Threshold("%", 20, 5, 90)),
            java.util.Map.entry(SWAP_IN, new Threshold("MB/s", 1, 0.1, 100)),
            java.util.Map.entry(CONTAINER_MEMORY_LIMIT, new Threshold("%", 90, 50, 99)),
            java.util.Map.entry(CONTAINER_CPU_LIMIT, new Threshold("%", 25, 5, 90)));

    public java.util.Optional<Threshold> threshold(String key) {
        return java.util.Optional.ofNullable(THRESHOLDS.get(key));
    }

    /** The definition's condition with a threshold in force; the catalog's own when the value is null or not allowed. */
    public XpCondition condition(Definition definition, Double value) {
        Threshold t = THRESHOLDS.get(definition.key());
        XpCondition c = definition.condition();
        if (c == null || t == null || value == null || value < t.min() || value > t.max()) {
            return c;
        }
        return switch (definition.key()) {
            // CPU busy is read as idle (BaselineSignal.CPU): busy above 90% is idle below 0.10.
            case CPU_USAGE -> withValue(c, round4(1.0 - value / 100.0));
            case MEMORY_USAGE, DISK_PRESSURE, CPU_STEAL, IO_WAIT, SWAP_USAGE -> withValue(c, round4(value / 100.0));
            case DISK_FORECAST, MEMORY_FORECAST -> new XpCondition(c.type(), c.metric(), c.filters(), c.query(), c.agg(), c.window(), c.op(), c.value(),
                    c.forDuration(), c.noData(), (int) Math.round(value));
            case HOST_UNREACHABLE -> new XpCondition(c.type(), c.metric(), c.filters(), c.query(), c.agg(), Math.round(value) + "m", c.op(), c.value(),
                    c.forDuration(), c.noData(), c.forecastDays());
            default -> c;
        };
    }

    /** What the predefined alert watches, in words, with the threshold in force. */
    public String description(Definition definition, Double value) {
        Threshold t = THRESHOLDS.get(definition.key());
        String v = t == null ? "" : fmt(value == null || value < t.min() || value > t.max() ? t.defaultValue() : value);
        String when = switch (definition.key()) {
            case CPU_USAGE -> "CPU busy above " + v + "% (5-minute average)";
            case CPU_SPIKE -> "CPU far outside its learned normal range";
            case MEMORY_USAGE -> "Memory used above " + v + "% (5-minute average)";
            case MEMORY_SPIKE -> "Memory far outside its learned normal range";
            case DISK_PRESSURE -> "A filesystem more than " + v + "% full";
            case DISK_FORECAST -> "A filesystem forecast to fill within " + v + " days";
            case HOST_UNREACHABLE -> "No data from a host for " + v + " minutes";
            case CONTAINER_DOWN -> "A container stopped";
            case CONTAINER_RESTARTING -> "A container restarting again and again";
            case CPU_STEAL -> "CPU steal above " + v + "% for 10 minutes (the hypervisor gave this server's CPU time to others)";
            case IO_WAIT -> "CPU waiting on disk I/O above " + v + "% for 10 minutes";
            case MEMORY_FORECAST -> "Memory use forecast to reach 100% within " + v + " days (a steady rise, as from a leak)";
            case NETWORK_ALLOWANCE -> "EC2 dropped or queued packets over the instance's network allowance (bandwidth, packets per second, "
                    + "connections or link-local) in the last 5 minutes";
            case CONNTRACK_FULL -> "The connection tracking table more than " + v + "% full (new connections start failing when it is full)";
            case RESOURCE_PRESSURE -> "Tasks stalled for 10 minutes: memory (all tasks) 10% or more, I/O (all tasks) 30% or more, "
                    + "or CPU (some tasks) 50% or more of the time";
            case FILE_HANDLES -> "Open file handles above " + v + "% of the system limit";
            case EC2_EVENT -> "A Spot interruption notice, a rebalance recommendation or scheduled maintenance for the instance";
            case LOAD_PER_CORE -> "1-minute load above " + v + " times the CPU cores for 10 minutes";
            case JVM_HEAP -> "A Java process's heap stayed above " + v + "% of its maximum for 5 minutes, even right after garbage collection"
                    + " (it is about to fail with OutOfMemoryError)";
            case JVM_GC -> "A Java process spent more than " + v + "% of the last 5 minutes in garbage collection (its requests stall"
                    + " while it collects; usually the step before OutOfMemoryError)";
            case PORT_STOPPED -> "A TCP port that was listening for the last 24 hours stops listening for 5 minutes while the server still reports";
            case SERVICE_DOWN -> "A service or long-running process that ran for the last 24 hours has no process for 5 minutes, or crashes and"
                    + " restarts 3 times in 15 minutes, while the server still reports";
            case APM_ERROR_SPIKE -> "A service's requests failing at 5% or more in 10 minutes and 3 times its rate over the last 24 hours"
                    + " (at least 20 requests)";
            case APM_LATENCY_SPIKE -> "A service's 95th percentile response time in 10 minutes at twice its level over the last 24 hours"
                    + " and 100 ms or more above it (at least 20 requests)";
            case APM_TRAFFIC_STOPPED -> "A service that gets requests nearly every minute receives none for 10 minutes while its servers still report";
            case LOG_ERROR_BURST -> "50 or more error lines in 10 minutes (5 times the usual rate) or a new error message seen 5 times in 10 minutes";
            case SWAP_USAGE -> "Swap space more than " + v + "% in use (highest in 5 minutes); memory pushed to disk makes every"
                    + " process that needs it back wait, and Java garbage collection slows from milliseconds to seconds";
            case SWAP_IN -> "Memory read back from swap at " + v + " MB/s or more on average for 10 minutes (the server is short"
                    + " of memory now, not only once)";
            case CONTAINER_MEMORY_LIMIT -> "A container's memory never below " + v + "% of its own limit for 5 minutes (the kernel"
                    + " kills its processes when it reaches the limit); containers without a limit are left out";
            case CONTAINER_CPU_LIMIT -> "A container held back by its CPU limit in " + v + "% or more of its scheduling periods over"
                    + " 10 minutes (its requests wait even when the server has idle CPU)";
            case CLOUDWATCH_ALARM -> "One of your CloudWatch alarms enters ALARM; it recovers when the alarm returns to OK."
                    + " Needs the XamOps account stack updated, so it forwards alarm changes";
            case CRYPTO_MINING -> "A process on the miner list using 80% of a CPU core or more for 13 of 15 minutes, or a process using that much"
                    + " CPU while the server connects to a mining pool port or looked up a mining pool, for 10 of 15 minutes";
            default -> definition.title();
        };
        return when + (definition.immediate() ? "; opens an incident at once." : "; opens an incident when seen 3 times in 15 minutes.");
    }

    private static XpCondition withValue(XpCondition c, double v) {
        return new XpCondition(c.type(), c.metric(), c.filters(), c.query(), c.agg(), c.window(), c.op(), v,
                c.forDuration(), c.noData(), c.forecastDays());
    }

    private static double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    /** Existing health-lane cutoffs make CPU/memory at 95% and disk at 90% immediately critical. */
    public Classification classify(Definition definition, ConditionEvaluator.Observation observation) {
        boolean critical = switch (definition.key()) {
            case CPU_USAGE -> critical((1.0 - observation.value()) * 100.0, null, null);
            case CPU_SPIKE -> critical(observation.value() * 100.0, null, null);
            case MEMORY_USAGE, MEMORY_SPIKE -> critical(null, observation.value() * 100.0, null);
            case DISK_PRESSURE -> critical(null, null, observation.value() * 100.0);
            default -> false;
        };
        return new Classification(critical ? "CRITICAL" : definition.severity(), definition.immediate() || critical);
    }

    public String describe(Definition definition, ConditionEvaluator.Observation observation) {
        return describe(definition, observation, null);
    }

    /**
     * The incident text for an observation: the value in its unit with the threshold in force beside it, e.g.
     * "High CPU usage on i-1: CPU 99% busy (threshold 90%)". Display only; the condition is unchanged.
     */
    public String describe(Definition definition, ConditionEvaluator.Observation observation, Double threshold) {
        String head = definition.title() + " on " + observation.group();
        if (observation.value() == null) {
            return observation.detail() == null ? head : head + " (" + observation.detail() + ")";
        }
        String value = AlertValueText.of(condition(definition, threshold), observation.value());
        return value == null ? head : head + ": " + value;
    }

    private boolean critical(Double cpuPct, Double memoryPct, Double diskPct) {
        return health.evaluate(new HealthScoreService.Signals(cpuPct, memoryPct, diskPct, null, null)).health()
                == com.xammer.cloud.xampulse.dto.XpHealth.CRIT;
    }

    private static XpCondition threshold(BaselineSignal signal, String agg, String op, double value, List<XpMetricFilter> filters) {
        return threshold(signal, agg, op, value, filters, "5m");
    }

    private static XpCondition threshold(BaselineSignal signal, String agg, String op, double value, List<XpMetricFilter> filters, String window) {
        return new XpCondition("METRIC_THRESHOLD", signal.metric(), filters, null, agg, window, op, value,
                "0m", "KEEP", null);
    }

    /** The threshold in force for an alert without a condition (read by PredefinedHostSignals): the account's, else the default. */
    public double thresholdValue(String key, Double accountValue) {
        Threshold t = THRESHOLDS.get(key);
        if (t == null) {
            return Double.NaN;
        }
        return accountValue == null || accountValue < t.min() || accountValue > t.max() ? t.defaultValue() : accountValue;
    }

    private static XpCondition anomaly(BaselineSignal signal) {
        return new XpCondition("METRIC_ANOMALY", signal.metric(), List.of(), null, null, "15m", null, null,
                "0m", "KEEP", null);
    }
}
