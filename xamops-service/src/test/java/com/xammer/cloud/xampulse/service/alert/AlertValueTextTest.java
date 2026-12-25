package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.dto.XpMetricFilter;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AlertValueTextTest {

    private final PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(new HealthScoreService());

    private static XpCondition threshold(String metric, List<XpMetricFilter> filters, String op, double value) {
        return new XpCondition("METRIC_THRESHOLD", metric, filters, null, "avg", "5m", op, value, "0m", "KEEP", null);
    }

    private String predefined(String key, Double value, Double threshold) {
        return catalog.describe(catalog.definition(key), new ConditionEvaluator.Observation("i-1", value, true, null), threshold);
    }

    @Test
    void cpuIsReadAsIdleAndShownAsBusyWithTheBusyThreshold() {
        assertEquals("High CPU usage on i-1: CPU 99% busy (threshold 90%)", predefined(PredefinedAlertCatalog.CPU_USAGE, 0.01, null));
        assertEquals("High CPU usage on i-1: CPU 85% busy (threshold 80%)", predefined(PredefinedAlertCatalog.CPU_USAGE, 0.15, 80.0));
    }

    @Test
    void predefinedValuesCarryTheirUnitAndThreshold() {
        assertEquals("High memory usage on i-1: Memory 93% used (threshold 90%)", predefined(PredefinedAlertCatalog.MEMORY_USAGE, 0.93, null));
        assertEquals("Disk storage pressure on i-1: Disk 91% full (threshold 85%)", predefined(PredefinedAlertCatalog.DISK_PRESSURE, 0.912, null));
        assertEquals("High CPU steal on i-1: CPU steal 15% (threshold 10%)", predefined(PredefinedAlertCatalog.CPU_STEAL, 0.15, null));
        assertEquals("High I/O wait on i-1: CPU I/O wait 35% (threshold 30%)", predefined(PredefinedAlertCatalog.IO_WAIT, 0.35, null));
        assertEquals("Host down or unreachable on i-1: No data for 7 min (threshold 5 min)", predefined(PredefinedAlertCatalog.HOST_UNREACHABLE, 420.0, null));
        assertEquals("Host down or unreachable on i-1: No data for 12 min (threshold 10 min)", predefined(PredefinedAlertCatalog.HOST_UNREACHABLE, 720.0, 10.0));
        assertEquals("Disk forecast to fill on i-1: Disk full in 3.5 days (threshold 7 days)", predefined(PredefinedAlertCatalog.DISK_FORECAST, 3.5, null));
        assertEquals("Unusual CPU spike on i-1: CPU 97% busy (outside its normal range)", predefined(PredefinedAlertCatalog.CPU_SPIKE, 0.97, null));
        assertEquals("Unusual memory spike on i-1: Memory 80% used (outside its normal range)", predefined(PredefinedAlertCatalog.MEMORY_SPIKE, 0.8, null));
    }

    @Test
    void anObservationWithoutAValueKeepsItsDetail() {
        assertEquals("Host down or unreachable on i-1 (no heartbeat in the last 24h)",
                catalog.describe(catalog.definition(PredefinedAlertCatalog.HOST_UNREACHABLE),
                        new ConditionEvaluator.Observation("i-1", null, true, "no heartbeat in the last 24h")));
    }

    @Test
    void userRuleValues() {
        List<XpMetricFilter> idle = List.of(new XpMetricFilter("state", "=", "idle"));
        assertEquals("CPU 95% busy (threshold 90%)", AlertValueText.of(threshold("system.cpu.utilization", idle, "<", 0.10), 0.05));
        assertEquals("CPU 5% busy (threshold below 10%)", AlertValueText.of(threshold("system.cpu.utilization", idle, ">", 0.90), 0.95));
        assertEquals("CPU 95% (threshold 90%)", AlertValueText.of(threshold("system.cpu.utilization", null, ">", 0.9), 0.95));
        assertEquals("CPU 0.4% busy (threshold 90%)", AlertValueText.of(threshold("system.cpu.utilization", idle, "<", 0.10), 0.996));
        assertEquals("value 4.25 (threshold > 2)", AlertValueText.of(threshold("system.cpu.load_average.1m", null, ">", 2), 4.25));
        assertEquals("value 1234 (threshold > 100)",
                AlertValueText.of(new XpCondition("LOG_COUNT", null, null, "level:error", "count", "5m", ">", 100.0, "0m", "KEEP", null), 1234.0));
        assertNull(AlertValueText.of(threshold("system.cpu.utilization", idle, "<", 0.10), null));
    }
}
