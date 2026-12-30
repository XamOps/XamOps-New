package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PredefinedAlertCatalogTest {

    private final PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(new HealthScoreService());

    @Test
    void catalogIsExactlyTheInfrastructureAndResourceAllowlist() {
        assertEquals(Set.of("cpu_usage", "cpu_spike", "memory_usage", "memory_spike", "disk_pressure",
                        "disk_forecast", "host_unreachable", "container_down", "container_restarting",
                        "cpu_steal", "io_wait", "memory_forecast", "network_allowance", "conntrack_full", "resource_pressure",
                        "file_handles", "ec2_event", "load_per_core", "jvm_heap", "jvm_gc", "swap_usage", "swap_in",
                        "container_memory_limit", "container_cpu_limit", "cloudwatch_alarm"),
                catalog.definitions().stream().map(PredefinedAlertCatalog.Definition::key).collect(Collectors.toSet()));
        assertEquals(25, catalog.definitions().size());
        assertEquals(11, catalog.metricDefinitions().size(), "the others are read by PredefinedHostSignals or from container facts");
    }

    @Test
    void noLogApplicationApmOrErrorConditionCanEnterAutomaticEvaluation() {
        Set<String> types = catalog.metricDefinitions().stream().map(d -> d.condition().type()).collect(Collectors.toSet());
        assertEquals(Set.of("METRIC_THRESHOLD", "METRIC_ANOMALY", "FORECAST", "HEARTBEAT_MISSING"), types);
        assertTrue(catalog.metricDefinitions().stream().noneMatch(d -> d.condition().type().contains("APM")
                || "LOG_COUNT".equals(d.condition().type())));
        assertTrue(catalog.metricDefinitions().stream().map(d -> d.condition().metric()).filter(java.util.Objects::nonNull)
                .allMatch(m -> List.of("system.cpu.utilization", "system.memory.utilization",
                        "system.filesystem.utilization", "system.paging.utilization").contains(m)), "load, error and arbitrary application metrics stay excluded");
        assertTrue(catalog.definitions().stream().noneMatch(d -> d.key().toLowerCase().matches(".*(error|exception|log|oom|throttl).*")));
    }

    @Test
    void hostDefinitionsMirrorExistingThresholdsAndCriticalHealthCutoffs() {
        var cpu = catalog.definition(PredefinedAlertCatalog.CPU_USAGE).condition();
        assertEquals("5m", cpu.window());
        assertEquals("<", cpu.op());
        assertEquals(0.10, cpu.value());
        assertEquals("idle", cpu.filters().get(0).v());
        var memory = catalog.definition(PredefinedAlertCatalog.MEMORY_USAGE).condition();
        assertEquals(0.90, memory.value());
        assertEquals("used", memory.filters().get(0).v());
        assertEquals(0.85, catalog.definition(PredefinedAlertCatalog.DISK_PRESSURE).condition().value());
        assertEquals(7, catalog.definition(PredefinedAlertCatalog.DISK_FORECAST).condition().forecastDays());
        assertEquals("5m", catalog.definition(PredefinedAlertCatalog.HOST_UNREACHABLE).condition().window());
        assertEquals("15m", catalog.definition(PredefinedAlertCatalog.CPU_SPIKE).condition().window());

        var ordinary = catalog.classify(catalog.definition(PredefinedAlertCatalog.CPU_USAGE),
                new ConditionEvaluator.Observation("i-1", 0.08, true, null));
        assertEquals("HIGH", ordinary.severity());
        assertFalse(ordinary.immediate());
        assertCritical(PredefinedAlertCatalog.CPU_USAGE, 0.04);
        assertCritical(PredefinedAlertCatalog.MEMORY_USAGE, 0.96);
        assertCritical(PredefinedAlertCatalog.DISK_PRESSURE, 0.91);
        assertTrue(catalog.classify(catalog.definition(PredefinedAlertCatalog.HOST_UNREACHABLE),
                new ConditionEvaluator.Observation("i-1", null, true, "missing")).immediate());
    }

    private void assertCritical(String key, double value) {
        var classification = catalog.classify(catalog.definition(key),
                new ConditionEvaluator.Observation("i-1", value, true, null));
        assertEquals("CRITICAL", classification.severity());
        assertTrue(classification.immediate());
    }

    @Test
    void anAccountsThresholdBecomesTheCondition() {
        PredefinedAlertCatalog c = new PredefinedAlertCatalog(new com.xammer.cloud.xampulse.service.insight.HealthScoreService());
        assertEquals(0.2, c.condition(c.definition(PredefinedAlertCatalog.CPU_USAGE), 80.0).value(), 1e-9);
        assertEquals(0.95, c.condition(c.definition(PredefinedAlertCatalog.MEMORY_USAGE), 95.0).value(), 1e-9);
        assertEquals(0.7, c.condition(c.definition(PredefinedAlertCatalog.DISK_PRESSURE), 70.0).value(), 1e-9);
        assertEquals(14, c.condition(c.definition(PredefinedAlertCatalog.DISK_FORECAST), 14.0).forecastDays());
        assertEquals("10m", c.condition(c.definition(PredefinedAlertCatalog.HOST_UNREACHABLE), 10.0).window());
        assertEquals(0.85, c.condition(c.definition(PredefinedAlertCatalog.DISK_PRESSURE), 100.0).value(), 1e-9, "out of range: the default");
        assertEquals(c.definition(PredefinedAlertCatalog.CPU_SPIKE).condition(), c.condition(c.definition(PredefinedAlertCatalog.CPU_SPIKE), 80.0));
    }

    @Test
    void phaseOneHostSignalsReadTheRightSeriesWithTheirDefaults() {
        PredefinedAlertCatalog c = new PredefinedAlertCatalog(new com.xammer.cloud.xampulse.service.insight.HealthScoreService());
        var steal = c.definition(PredefinedAlertCatalog.CPU_STEAL).condition();
        assertEquals("10m", steal.window());
        assertEquals(0.10, steal.value(), 1e-9);
        assertEquals("steal", steal.filters().get(0).v());
        assertEquals(0.2, c.condition(c.definition(PredefinedAlertCatalog.CPU_STEAL), 20.0).value(), 1e-9);
        var wait = c.definition(PredefinedAlertCatalog.IO_WAIT).condition();
        assertEquals("wait", wait.filters().get(0).v(), "hostmetrics names I/O wait 'wait', not 'iowait'");
        assertEquals(0.30, wait.value(), 1e-9);
        var memory = c.definition(PredefinedAlertCatalog.MEMORY_FORECAST).condition();
        assertEquals("FORECAST", memory.type());
        assertEquals("system.memory.utilization", memory.metric());
        assertEquals("used", memory.filters().get(0).v());
        assertEquals(14, c.condition(c.definition(PredefinedAlertCatalog.MEMORY_FORECAST), 14.0).forecastDays());
        assertEquals(1.5, c.thresholdValue(PredefinedAlertCatalog.LOAD_PER_CORE, null));
        assertEquals(2.0, c.thresholdValue(PredefinedAlertCatalog.LOAD_PER_CORE, 2.0));
        assertEquals(1.5, c.thresholdValue(PredefinedAlertCatalog.LOAD_PER_CORE, 50.0), "out of range: the default");
        assertTrue(Double.isNaN(c.thresholdValue(PredefinedAlertCatalog.EC2_EVENT, null)), "an EC2 notice has no threshold");
        assertTrue(c.definition(PredefinedAlertCatalog.EC2_EVENT).immediate());
        assertEquals("1-minute load above 1.5 times the CPU cores for 10 minutes; opens an incident when seen 3 times in 15 minutes.",
                c.description(c.definition(PredefinedAlertCatalog.LOAD_PER_CORE), null));
    }
}
