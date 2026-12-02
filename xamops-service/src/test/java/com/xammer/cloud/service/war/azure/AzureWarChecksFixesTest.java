package com.xammer.cloud.service.war.azure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.war.WarStatus;
import com.xammer.cloud.service.azure.AzureClientProvider;
import com.xammer.cloud.service.war.WarScanContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** WAR-1, WAR-3, WAR-6, WAR-7, WAR-10, WAR-11. */
class AzureWarChecksFixesTest {

    private static final String SUB = "4d5d91d7-1399-4ba0-aab0-e727a408c1ee";
    private final ObjectMapper om = new ObjectMapper();
    private AzureWarRest rest;
    private AzureWarGovernanceChecks checks;
    private WarScanContext ctx;

    @BeforeEach
    void setUp() {
        rest = mock(AzureWarRest.class);
        when(rest.listValues(eq(SUB), anyString())).thenReturn(List.of());
        checks = new AzureWarGovernanceChecks(mock(AzureClientProvider.class), rest);
        CloudAccount a = new CloudAccount();
        a.setProvider("Azure");
        a.setAzureSubscriptionId(SUB);
        ctx = new WarScanContext(a, List.of());
    }

    private JsonNode json(String s) throws Exception {
        return om.readTree(s);
    }

    @Test
    void ownerRoleIsRecognisedByItsRealBuiltInId() {
        assertEquals("Owner", AzureWarGovernanceChecks.roleName(
                "/subscriptions/x/providers/Microsoft.Authorization/roleDefinitions/8e3af657-a8ff-443c-a75c-2fe8c4bcb635"));
        assertEquals("other", AzureWarGovernanceChecks.roleName(
                "/providers/Microsoft.Authorization/roleDefinitions/8e3af657-a8ff-443c-8e4d-0d1e4e2b0a5b"));
    }

    @Test
    void unrelatedPoliciesNoLongerSatisfyTheGuardrails() throws Exception {
        when(rest.listValues(eq(SUB), contains("policyAssignments"))).thenReturn(List.of(
                json("{\"name\":\"a\",\"properties\":{\"displayName\":\"Public IP addresses should have resource "
                        + "logs enabled\",\"policyDefinitionId\":\"/providers/x/policyDefinitions/1\"}}"),
                json("{\"name\":\"b\",\"properties\":{\"displayName\":\"Storage SKU audit\","
                        + "\"policyDefinitionId\":\"/providers/x/policyDefinitions/2\"}}")));
        checks.run(ctx);
        assertEquals(WarStatus.FAIL, ctx.results().get("AZURE-21").getStatus());
        assertEquals(WarStatus.FAIL, ctx.results().get("AZURE-83").getStatus());
        assertEquals(WarStatus.FAIL, ctx.results().get("AZURE-61").getStatus());
    }

    @Test
    void builtInGuardrailDefinitionsPassButNotInAuditMode() throws Exception {
        when(rest.listValues(eq(SUB), contains("policyAssignments"))).thenReturn(List.of(
                json("{\"properties\":{\"displayName\":\"x\",\"policyDefinitionId\":"
                        + "\"/providers/Microsoft.Authorization/policyDefinitions/83a86a26-fd1f-447c-b59d-e51f44264114\"}}"),
                json("{\"properties\":{\"displayName\":\"y\",\"enforcementMode\":\"DoNotEnforce\",\"policyDefinitionId\":"
                        + "\"/providers/Microsoft.Authorization/policyDefinitions/cccc23c7-8427-4f53-ad12-b6a63eb452b3\"}}")));
        checks.run(ctx);
        assertEquals(WarStatus.PASS, ctx.results().get("AZURE-21").getStatus());
        assertEquals(WarStatus.FAIL, ctx.results().get("AZURE-83").getStatus(), "audit-only does not restrict");
    }

    @Test
    void noMiningAlertsIsNotAPassWhenDefenderIsOff() {
        checks.run(ctx); // no pricings on Standard, no alerts
        assertEquals(WarStatus.FAIL, ctx.results().get("AZURE-42").getStatus());
        assertEquals(WarStatus.WARN, ctx.results().get("AZURE-79").getStatus());
    }

    @Test
    void activityLogAlertsUseTheirOwnApiVersion() {
        checks.run(ctx);
        org.mockito.Mockito.verify(rest).listValues(eq(SUB),
                eq("/providers/Microsoft.Insights/activityLogAlerts?api-version=2020-10-01"));
    }

    @Test
    void nsgHelpersReadPrefixListsAndCurrentEntraExtension() {
        assertTrue(AzureWarResourceChecks.prefixes(null, List.of("10.0.0.0/8", "Internet")).contains("internet"));
        assertTrue(AzureWarResourceChecks.ENTRA_LOGIN_EXTENSION.matcher("AADSSHLoginForLinux").find());
        assertTrue(AzureWarResourceChecks.ENTRA_LOGIN_EXTENSION.matcher("AADLoginForWindows").find());
        assertFalse(AzureWarResourceChecks.ENTRA_LOGIN_EXTENSION.matcher("CustomScript").find());
    }
}
