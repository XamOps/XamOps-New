package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.dto.XpAlertRule;
import com.xammer.cloud.xampulse.dto.XpAlertScope;
import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.dto.XpMetricFilter;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.query.BaselineSignal;
import java.util.List;
import java.util.Locale;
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
            new Definition(CONTAINER_RESTARTING, "Container repeatedly restarting", "HIGH", null, false));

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

    public Definition definition(String key) {
        return DEFINITIONS.stream().filter(d -> d.key().equals(key)).findFirst().orElseThrow();
    }

    /** A transient rule-shaped value lets the established ConditionEvaluator execute the catalog definition. */
    public XpAlertRule rule(Long accountId, Definition definition) {
        return new XpAlertRule(null, null, definition.title(), true, definition.severity(),
                new XpAlertScope(List.of(accountId), null, null), definition.condition(), null, null);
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
        if (observation.value() == null) {
            return definition.title() + " on " + observation.group();
        }
        return definition.title() + " on " + observation.group() + " (value "
                + String.format(Locale.ROOT, "%.2f", observation.value()) + ")";
    }

    private boolean critical(Double cpuPct, Double memoryPct, Double diskPct) {
        return health.evaluate(new HealthScoreService.Signals(cpuPct, memoryPct, diskPct, null, null)).health()
                == com.xammer.cloud.xampulse.dto.XpHealth.CRIT;
    }

    private static XpCondition threshold(BaselineSignal signal, String agg, String op, double value, List<XpMetricFilter> filters) {
        return new XpCondition("METRIC_THRESHOLD", signal.metric(), filters, null, agg, "5m", op, value,
                "0m", "KEEP", null);
    }

    private static XpCondition anomaly(BaselineSignal signal) {
        return new XpCondition("METRIC_ANOMALY", signal.metric(), List.of(), null, null, "15m", null, null,
                "0m", "KEEP", null);
    }
}
