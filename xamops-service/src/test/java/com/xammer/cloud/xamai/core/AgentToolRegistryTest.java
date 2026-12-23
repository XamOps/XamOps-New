package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.azure.AzureDashboardData;
import com.xammer.cloud.dto.azure.AzureWasteItem;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.FinOpsService;
import com.xammer.cloud.service.azure.AzureCostAnomalyService;
import com.xammer.cloud.service.azure.AzureDashboardService;
import com.xammer.cloud.service.azure.AzureWasteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AgentToolRegistryTest {

    private static final String AWS_ID = "111111111111";
    private static final String AZ_SUB = "4d5d91d7-1399-4ba0-aab0-e727a408c1ee";
    private static final String OTHER_CLIENTS_AWS = "222222222222";
    private static final String OTHER_CLIENTS_SUB = "99999999-9999-9999-9999-999999999999";

    private final ObjectMapper mapper = new ObjectMapper();
    private CloudAccountRepository accounts;
    private FinOpsService finOps;
    private AzureDashboardService azureDashboard;
    private AzureCostAnomalyService azureAnomalies;
    private AzureWasteService azureWaste;
    private AgentToolRegistry registry;

    private static CloudAccount aws(String id) {
        CloudAccount a = new CloudAccount();
        a.setProvider("AWS");
        a.setAccountName("aws-" + id);
        a.setAwsAccountId(id);
        return a;
    }

    private static CloudAccount azure(String sub) {
        CloudAccount a = new CloudAccount();
        a.setProvider("Azure");
        a.setAccountName("azure-" + sub.substring(0, 4));
        a.setAzureSubscriptionId(sub);
        return a;
    }

    @BeforeEach
    void setUp() {
        accounts = mock(CloudAccountRepository.class);
        finOps = mock(FinOpsService.class);
        azureDashboard = mock(AzureDashboardService.class);
        azureAnomalies = mock(AzureCostAnomalyService.class);
        azureWaste = mock(AzureWasteService.class);
        // Client 7 owns one AWS and one Azure account. Client 8 owns different ones.
        when(accounts.findByClientId(7L)).thenReturn(List.of(aws(AWS_ID), azure(AZ_SUB)));
        when(accounts.findByClientId(8L)).thenReturn(List.of(aws(OTHER_CLIENTS_AWS), azure(OTHER_CLIENTS_SUB)));
        registry = new AgentToolRegistry(accounts, finOps, azureDashboard, azureAnomalies, azureWaste, mapper);
    }

    private String run(String tool, Long clientId, String accountId) throws Exception {
        return registry.find(tool).orElseThrow().handler().run(clientId, Map.of("accountId", accountId));
    }

    @Test
    void exposesOnlyCostAndInventoryTools() {
        assertEquals(List.of("list_cloud_accounts", "get_last_month_spend", "get_cost_anomalies",
                "get_wasted_resources"), registry.tools().stream().map(AgentTool::name).toList());
    }

    @Test
    void listsAwsAndAzureAccountsWithTheirProviderIds() throws Exception {
        String out = registry.find("list_cloud_accounts").orElseThrow().handler().run(7L, Map.of());

        assertTrue(out.contains(AWS_ID));
        assertTrue(out.contains(AZ_SUB));
        assertFalse(out.contains(OTHER_CLIENTS_AWS));
        assertFalse(out.contains(OTHER_CLIENTS_SUB));
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_last_month_spend", "get_cost_anomalies", "get_wasted_resources"})
    void everyToolRefusesAnotherClientsAwsAccountWithoutReadingData(String tool) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> run(tool, 7L, OTHER_CLIENTS_AWS));
        assertTrue(ex.getMessage().contains("not connected to this client"));
        verifyNoInteractions(finOps, azureDashboard, azureAnomalies, azureWaste);
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_last_month_spend", "get_cost_anomalies", "get_wasted_resources"})
    void everyToolRefusesAnotherClientsAzureSubscriptionWithoutReadingData(String tool) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> run(tool, 7L, OTHER_CLIENTS_SUB));
        assertTrue(ex.getMessage().contains("not connected to this client"));
        verifyNoInteractions(finOps, azureDashboard, azureAnomalies, azureWaste);
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_last_month_spend", "get_cost_anomalies", "get_wasted_resources"})
    void everyToolRequiresAnAccountId(String tool) {
        assertThrows(IllegalArgumentException.class,
                () -> registry.find(tool).orElseThrow().handler().run(7L, Map.of()));
        verifyNoInteractions(finOps, azureDashboard, azureAnomalies, azureWaste);
    }

    @Test
    void azureSpendReadsTheAzureServiceAndReportsItsCurrency() throws Exception {
        AzureDashboardData data = new AzureDashboardData();
        data.setLastMonthSpend(8450.5);
        data.setCurrency("INR");
        when(azureDashboard.getDashboardData(AZ_SUB, false)).thenReturn(data);

        String out = run("get_last_month_spend", 7L, AZ_SUB);

        assertTrue(out.contains("\"provider\":\"Azure\""));
        assertTrue(out.contains("8450.5"));
        assertTrue(out.contains("\"currency\":\"INR\""));
        verify(finOps, never()).getLastMonthSpendById(anyString(), anyBoolean());
    }

    @Test
    void awsSpendStillReadsTheAwsService() throws Exception {
        when(finOps.getLastMonthSpendById(AWS_ID, false)).thenReturn(CompletableFuture.completedFuture(120.0));

        String out = run("get_last_month_spend", 7L, AWS_ID);

        assertTrue(out.contains("\"provider\":\"AWS\""));
        assertTrue(out.contains("120.0"));
        assertTrue(out.contains("\"currency\":\"USD\""));
        verifyNoInteractions(azureDashboard);
    }

    @Test
    void azureAnomaliesReportWhyDetectionWasUnavailable() throws Exception {
        when(azureAnomalies.getCostAnomalies(AZ_SUB, false)).thenReturn(CompletableFuture.completedFuture(
                new AzureCostAnomalyService.AnomalyOutcome(Collections.emptyList(), "not enough history")));

        String out = run("get_cost_anomalies", 7L, AZ_SUB);

        assertTrue(out.contains("\"unavailableReason\":\"not enough history\""));
        verifyNoInteractions(finOps);
    }

    @Test
    void azureWasteIsSortedLargestSavingFirst() throws Exception {
        AzureWasteItem small = new AzureWasteItem();
        small.setResourceName("small-disk");
        small.setMonthlySavings(5);
        AzureWasteItem big = new AzureWasteItem();
        big.setResourceName("big-vm");
        big.setMonthlySavings(300);
        when(azureWaste.getWasteItems(AZ_SUB, false)).thenReturn(List.of(small, big));

        String out = run("get_wasted_resources", 7L, AZ_SUB);

        assertTrue(out.indexOf("big-vm") < out.indexOf("small-disk"));
        verifyNoInteractions(finOps);
    }

    @Test
    void describesOnlyAccountsTheClientOwns() {
        assertTrue(registry.describeOwnedAccount(7L, AZ_SUB).orElseThrow().contains("Azure account " + AZ_SUB));
        assertTrue(registry.describeOwnedAccount(7L, OTHER_CLIENTS_SUB).isEmpty());
        assertTrue(registry.describeOwnedAccount(7L, null).isEmpty());
        assertTrue(registry.describeOwnedAccount(7L, "  ").isEmpty());
    }

    @Test
    void refusesGcpAccountsClearlyInsteadOfReadingTheWrongService() {
        CloudAccount gcp = new CloudAccount();
        gcp.setProvider("GCP");
        gcp.setGcpProjectId("my-project");
        when(accounts.findByClientId(9L)).thenReturn(List.of(gcp));
        // A GCP project id is not matched as an AWS or Azure id, so it is simply not connected for these tools.
        assertThrows(IllegalArgumentException.class, () -> run("get_last_month_spend", 9L, "my-project"));
        verifyNoInteractions(finOps, azureDashboard);
    }
}
