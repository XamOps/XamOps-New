package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;
/** The application alerts: a second list beside the infrastructure catalog, two of them on by default. */
class AppAlertCatalogTest {
    private final PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(new HealthScoreService());
    @Test
    void theSixApplicationAlertsHaveTheirSeverityTimingAndDefault() {
        Map<String, PredefinedAlertCatalog.Definition> byKey = catalog.applicationDefinitions().stream()
                .collect(Collectors.toMap(PredefinedAlertCatalog.Definition::key, d -> d));
        assertEquals(List.of("port_stopped", "service_down", "apm_error_spike", "apm_latency_spike", "apm_traffic_stopped", "log_error_burst"),
                catalog.applicationDefinitions().stream().map(PredefinedAlertCatalog.Definition::key).toList());
        assertEquals("CRITICAL", byKey.get("port_stopped").severity());
        assertEquals("CRITICAL", byKey.get("service_down").severity());
        assertEquals("HIGH", byKey.get("apm_error_spike").severity());
        assertEquals("MEDIUM", byKey.get("apm_latency_spike").severity());
        assertEquals("HIGH", byKey.get("apm_traffic_stopped").severity());
        assertEquals("HIGH", byKey.get("log_error_burst").severity());
        assertTrue(byKey.get("port_stopped").immediate());
        assertTrue(byKey.get("service_down").immediate());
        assertFalse(byKey.get("apm_error_spike").immediate());
        assertFalse(byKey.get("log_error_burst").immediate());
        byKey.values().forEach(d -> assertNull(d.condition(), d.key()));
        assertTrue(PredefinedAlertCatalog.defaultEnabled("port_stopped"));
        assertTrue(PredefinedAlertCatalog.defaultEnabled("service_down"));
        for (String off : List.of("apm_error_spike", "apm_latency_spike", "apm_traffic_stopped", "log_error_burst")) {
            assertFalse(PredefinedAlertCatalog.defaultEnabled(off), off);
        }
        assertTrue(PredefinedAlertCatalog.defaultEnabled("cpu_usage"));
        assertTrue(PredefinedAlertCatalog.defaultEnabled("container_down"));
    }
    @Test
    void theInfrastructureCatalogIsUnchangedAndDefinitionFindsBoth() {
        assertEquals(20, catalog.definitions().size());
        assertEquals(10, catalog.metricDefinitions().size());
        assertEquals(26, catalog.allDefinitions().size());
        assertEquals("Port stopped listening", catalog.definition("port_stopped").title());
        assertEquals("High CPU usage", catalog.definition("cpu_usage").title());
        assertTrue(catalog.threshold("port_stopped").isEmpty(), "no editable threshold");
        assertTrue(catalog.applicationDefinitions().stream().noneMatch(d -> catalog.definitions().contains(d)));
    }
    @Test
    void eachApplicationAlertDescribesWhatItWatches() {
        assertEquals("A TCP port that was listening for the last 24 hours stops listening for 5 minutes while the server still reports;"
                + " opens an incident at once.", catalog.description(catalog.definition("port_stopped"), null));
        assertTrue(catalog.description(catalog.definition("service_down"), null).contains("restarts 3 times in 15 minutes"));
        assertTrue(catalog.description(catalog.definition("log_error_burst"), null).startsWith(
                "50 or more error lines in 10 minutes (5 times the usual rate) or a new error message seen 5 times in 10 minutes"));
        assertTrue(catalog.description(catalog.definition("apm_error_spike"), null).endsWith("when seen 3 times in 15 minutes."));
        for (PredefinedAlertCatalog.Definition d : catalog.applicationDefinitions()) {
            assertNotEquals(d.title(), catalog.description(d, null).replaceAll(";.*", ""), d.key());
        }
    }
}
