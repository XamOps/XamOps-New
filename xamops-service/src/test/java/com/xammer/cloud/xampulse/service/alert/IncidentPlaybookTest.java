package com.xammer.cloud.xampulse.service.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IncidentPlaybookTest {

    @Test
    void everyBuiltInAlertHasGuidanceWithStepsAndACheck() {
        PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(null);
        List<String> keys = new java.util.ArrayList<>();
        catalog.everyDefinition().forEach(d -> keys.add(d.key()));
        assertFalse(keys.isEmpty());
        for (String key : keys) {
            IncidentPlaybook.Playbook p = IncidentPlaybook.forKey(key);
            assertNotNull(p, "no guidance for " + key);
            assertFalse(p.meaning().isBlank(), key);
            assertFalse(p.causes().isEmpty(), key);
            assertFalse(p.steps().isEmpty(), key);
            assertTrue(p.verify().size() >= 2, key + ": its own check plus the auto-resolve note");
        }
    }

    @Test
    void anIncidentGetsTheGuidanceOfEachOfItsConditionsInOrder() {
        Set<String> keys = new LinkedHashSet<>(List.of("memory_usage", "unknown_key", "swap_in"));
        List<IncidentPlaybook.Playbook> out = IncidentPlaybook.forIncident("PREDEFINED", keys);
        assertEquals(List.of("memory_usage", "swap_in"), out.stream().map(IncidentPlaybook.Playbook::key).toList());
    }

    @Test
    void aRuleIncidentGetsTheRuleGuidanceAndSecurityGetsNone() {
        assertEquals("rule", IncidentPlaybook.forIncident("RULE", Set.of()).get(0).key());
        assertTrue(IncidentPlaybook.forIncident("SECURITY", Set.of("disk_pressure")).isEmpty());
        assertTrue(IncidentPlaybook.forIncident(null, null).isEmpty());
    }

    @Test
    void conditionKeysAreReadFromTheStoredSummary() {
        ObjectMapper m = new ObjectMapper();
        assertEquals(Set.of("disk_pressure", "cpu_usage"),
                IncidentPlaybook.conditionKeys(m, "{\"conditionKeys\":[\"disk_pressure\",\"cpu_usage\"],\"text\":\"x\"}"));
        assertTrue(IncidentPlaybook.conditionKeys(m, "not json").isEmpty());
        assertTrue(IncidentPlaybook.conditionKeys(m, null).isEmpty());
    }

    @Test
    void theAgentServiceNameIsTheOneTheInstallerUses() {
        String text = String.join(" ", IncidentPlaybook.forKey("host_unreachable").steps());
        assertTrue(text.contains("xampulse-agent"), text);
    }
}
