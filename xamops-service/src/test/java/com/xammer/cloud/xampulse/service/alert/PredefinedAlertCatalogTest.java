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
                        "disk_forecast", "host_unreachable", "container_down", "container_restarting"),
                catalog.definitions().stream().map(PredefinedAlertCatalog.Definition::key).collect(Collectors.toSet()));
        assertEquals(9, catalog.definitions().size());
        assertEquals(7, catalog.metricDefinitions().size());
    }

    @Test
    void noLogApplicationApmOrErrorConditionCanEnterAutomaticEvaluation() {
        Set<String> types = catalog.metricDefinitions().stream().map(d -> d.condition().type()).collect(Collectors.toSet());
        assertEquals(Set.of("METRIC_THRESHOLD", "METRIC_ANOMALY", "FORECAST", "HEARTBEAT_MISSING"), types);
        assertTrue(catalog.metricDefinitions().stream().noneMatch(d -> d.condition().type().contains("APM")
                || "LOG_COUNT".equals(d.condition().type())));
        assertTrue(catalog.metricDefinitions().stream().map(d -> d.condition().metric()).filter(java.util.Objects::nonNull)
                .allMatch(m -> List.of("system.cpu.utilization", "system.memory.utilization",
                        "system.filesystem.utilization").contains(m)), "load, error and arbitrary application metrics stay excluded");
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
}
