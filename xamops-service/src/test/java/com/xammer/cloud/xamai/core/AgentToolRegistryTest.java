package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.azure.AzureDashboardData;
import com.xammer.cloud.dto.azure.AzureWasteItem;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.service.DashboardDataService;
import com.xammer.cloud.service.FinOpsService;
import com.xammer.cloud.service.azure.AzureCostAnomalyService;
import com.xammer.cloud.service.azure.AzureDashboardService;
import com.xammer.cloud.service.azure.AzureWasteService;
import com.xammer.cloud.xamai.spi.GroundingPassage;
import com.xammer.cloud.xamai.spi.GroundingProvider;
import org.springframework.beans.factory.ObjectProvider;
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
import static org.mockito.ArgumentMatchers.any;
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
    private CloudAccountAccessService access;
    private FinOpsService finOps;
    private DashboardDataService awsDashboard;
    private ClientUserDetails client7;
    private ClientUserDetails client9;
    private long nextId = 1;
    private AzureDashboardService azureDashboard;
    private AzureCostAnomalyService azureAnomalies;
    private AzureWasteService azureWaste;
    private AgentToolRegistry registry;
    private GroundingProvider grounding;
    private LogTools logTools;
    private ObjectProvider<GroundingProvider> groundingOp;

    private CloudAccount aws(String id) {
        CloudAccount a = new CloudAccount();
        a.setId(nextId++);
        a.setProvider("AWS");
        a.setAccountName("aws-" + id);
        a.setAwsAccountId(id);
        return a;
    }

    private CloudAccount azure(String sub) {
        CloudAccount a = new CloudAccount();
        a.setId(nextId++);
        a.setProvider("Azure");
        a.setAccountName("azure-" + sub.substring(0, 4));
        a.setAzureSubscriptionId(sub);
        return a;
    }

    @BeforeEach
    void setUp() {
        accounts = mock(CloudAccountRepository.class);
        access = mock(CloudAccountAccessService.class);
        // Default: the user may open every account of their client (a primary user).
        when(access.canAccess(any(), any())).thenReturn(true);
        client7 = user(7L);
        client9 = user(9L);
        finOps = mock(FinOpsService.class);
        grounding = mock(GroundingProvider.class);
        logTools = mock(LogTools.class);
        groundingOp = groundingOf(grounding);
        awsDashboard = mock(DashboardDataService.class);
        azureDashboard = mock(AzureDashboardService.class);
        azureAnomalies = mock(AzureCostAnomalyService.class);
        azureWaste = mock(AzureWasteService.class);
        // Client 7 owns one AWS and one Azure account. Client 8 owns different ones.
        when(accounts.findByClientId(7L)).thenReturn(List.of(aws(AWS_ID), azure(AZ_SUB)));
        when(accounts.findByClientId(8L)).thenReturn(List.of(aws(OTHER_CLIENTS_AWS), azure(OTHER_CLIENTS_SUB)));
        registry = new AgentToolRegistry(accounts, access, finOps, awsDashboard, azureDashboard, azureAnomalies, azureWaste, groundingOp, logTools, null, mapper);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<GroundingProvider> groundingOf(GroundingProvider g) {
        ObjectProvider<GroundingProvider> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(g);
        return op;
    }

    private static ClientUserDetails user(Long clientId) {
        ClientUserDetails u = mock(ClientUserDetails.class);
        when(u.getClientId()).thenReturn(clientId);
        return u;
    }

    private String run(String tool, ClientUserDetails user, String accountId) throws Exception {
        return registry.find(tool).orElseThrow().handler().run(user, Map.of("accountId", accountId));
    }

    @Test
    void exposesOnlyCostAndInventoryTools() {
        assertEquals(List.of("list_cloud_accounts", "get_last_month_spend", "get_spend_summary",
                "get_cost_anomalies", "get_wasted_resources", "get_last_month_spend_all_accounts", "search_playbooks",
                "list_hosts", "search_logs", "get_log_patterns"), registry.tools().stream().map(AgentTool::name).toList());
    }

    @Test
    void listsAwsAndAzureAccountsWithTheirProviderIds() throws Exception {
        String out = registry.find("list_cloud_accounts").orElseThrow().handler().run(client7, Map.of());

        assertTrue(out.contains(AWS_ID));
        assertTrue(out.contains(AZ_SUB));
        assertFalse(out.contains(OTHER_CLIENTS_AWS));
        assertFalse(out.contains(OTHER_CLIENTS_SUB));
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_last_month_spend", "get_spend_summary", "get_cost_anomalies", "get_wasted_resources", "list_hosts", "search_logs", "get_log_patterns"})
    void everyToolRefusesAnotherClientsAwsAccountWithoutReadingData(String tool) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> run(tool, client7, OTHER_CLIENTS_AWS));
        assertTrue(ex.getMessage().contains("not connected to this client"));
        verifyNoInteractions(finOps, awsDashboard, azureDashboard, azureAnomalies, azureWaste, logTools);
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_last_month_spend", "get_spend_summary", "get_cost_anomalies", "get_wasted_resources", "list_hosts", "search_logs", "get_log_patterns"})
    void everyToolRefusesAnotherClientsAzureSubscriptionWithoutReadingData(String tool) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> run(tool, client7, OTHER_CLIENTS_SUB));
        assertTrue(ex.getMessage().contains("not connected to this client"));
        verifyNoInteractions(finOps, awsDashboard, azureDashboard, azureAnomalies, azureWaste, logTools);
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_last_month_spend", "get_spend_summary", "get_cost_anomalies", "get_wasted_resources", "list_hosts", "search_logs", "get_log_patterns"})
    void everyToolRequiresAnAccountId(String tool) {
        assertThrows(IllegalArgumentException.class,
                () -> registry.find(tool).orElseThrow().handler().run(client7, Map.of()));
        verifyNoInteractions(finOps, awsDashboard, azureDashboard, azureAnomalies, azureWaste, logTools);
    }

    @Test
    void azureSpendReadsTheAzureServiceAndReportsItsCurrency() throws Exception {
        AzureDashboardData data = new AzureDashboardData();
        data.setLastMonthSpend(8450.5);
        data.setCurrency("INR");
        when(azureDashboard.getDashboardData(AZ_SUB, false)).thenReturn(data);

        String out = run("get_last_month_spend", client7, AZ_SUB);

        assertTrue(out.contains("\"provider\":\"Azure\""));
        assertTrue(out.contains("8450.5"));
        assertTrue(out.contains("\"currency\":\"INR\""));
        verify(finOps, never()).getLastMonthSpendById(anyString(), anyBoolean());
    }

    @Test
    void awsSpendStillReadsTheAwsService() throws Exception {
        when(finOps.getLastMonthSpendById(AWS_ID, false)).thenReturn(CompletableFuture.completedFuture(120.0));

        String out = run("get_last_month_spend", client7, AWS_ID);

        assertTrue(out.contains("\"provider\":\"AWS\""));
        assertTrue(out.contains("120.0"));
        assertTrue(out.contains("\"currency\":\"USD\""));
        verifyNoInteractions(azureDashboard);
    }

    @Test
    void azureAnomaliesReportWhyDetectionWasUnavailable() throws Exception {
        when(azureAnomalies.getCostAnomalies(AZ_SUB, false)).thenReturn(CompletableFuture.completedFuture(
                new AzureCostAnomalyService.AnomalyOutcome(Collections.emptyList(), "not enough history")));

        String out = run("get_cost_anomalies", client7, AZ_SUB);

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

        String out = run("get_wasted_resources", client7, AZ_SUB);

        assertTrue(out.indexOf("big-vm") < out.indexOf("small-disk"));
        verifyNoInteractions(finOps);
    }

    @Test
    void describesOnlyAccountsTheClientOwns() {
        assertTrue(registry.describeOwnedAccount(client7, AZ_SUB).orElseThrow().contains("Azure account " + AZ_SUB));
        assertTrue(registry.describeOwnedAccount(client7, OTHER_CLIENTS_SUB).isEmpty());
        assertTrue(registry.describeOwnedAccount(client7, null).isEmpty());
        assertTrue(registry.describeOwnedAccount(client7, "  ").isEmpty());
    }

    @Test
    void refusesGcpAccountsClearlyInsteadOfReadingTheWrongService() {
        CloudAccount gcp = new CloudAccount();
        gcp.setProvider("GCP");
        gcp.setGcpProjectId("my-project");
        when(accounts.findByClientId(9L)).thenReturn(List.of(gcp));
        // A GCP project is found, then refused clearly: the cost tools do not read GCP yet.
        assertThrows(IllegalArgumentException.class, () -> run("get_last_month_spend", client9, "my-project"));
        verifyNoInteractions(finOps, azureDashboard);
    }

    // ─── Per-user access (same rules as the account dropdown) ─────

    @Test
    void listsOnlyTheAccountsThisUserMayOpen() throws Exception {
        CloudAccount hidden = accounts.findByClientId(7L).get(0);   // the AWS account
        when(access.canAccess(client7, hidden)).thenReturn(false);

        String out = registry.find("list_cloud_accounts").orElseThrow().handler().run(client7, Map.of());

        assertFalse(out.contains(AWS_ID));
        assertTrue(out.contains(AZ_SUB));
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_last_month_spend", "get_spend_summary", "get_cost_anomalies", "get_wasted_resources", "list_hosts", "search_logs", "get_log_patterns"})
    void everyToolRefusesAnAccountOfTheSameClientTheUserMayNotOpen(String tool) {
        CloudAccount hidden = accounts.findByClientId(7L).get(1);   // the Azure subscription
        when(access.canAccess(client7, hidden)).thenReturn(false);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> run(tool, client7, AZ_SUB));
        assertTrue(ex.getMessage().contains("not available to this user"));
        verifyNoInteractions(finOps, awsDashboard, azureDashboard, azureAnomalies, azureWaste, logTools);
    }

    @Test
    void aUserWithNoAccessSeesNoAccounts() throws Exception {
        when(access.canAccess(any(), any())).thenReturn(false);

        assertEquals("[]", registry.find("list_cloud_accounts").orElseThrow().handler().run(client7, Map.of()));
        assertTrue(registry.describeOwnedAccount(client7, AZ_SUB).isEmpty());
    }

    @Test
    void aMissingUserSeesNothingAndNeverReadsTheRepository() throws Exception {
        assertEquals("[]", registry.find("list_cloud_accounts").orElseThrow().handler().run(null, Map.of()));
        verifyNoInteractions(finOps, awsDashboard, azureDashboard, azureAnomalies, azureWaste, logTools);
    }

    // ─── Anomaly ordering ─────────────────────────────────────────

    /** The AWS service returns anomalies unsorted; the cap must not drop the one that explains the rise. */
    @Test
    void awsAnomaliesKeepTheLargestEvenWhenItArrivesLast() throws Exception {
        List<DashboardData.CostAnomaly> many = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            DashboardData.CostAnomaly small = new DashboardData.CostAnomaly();
            small.setService("small-" + i);
            small.setUnexpectedSpend(1 + i * 0.1);
            many.add(small);
        }
        DashboardData.CostAnomaly big = new DashboardData.CostAnomaly();
        big.setService("Amazon Elastic Compute Cloud - Compute");
        big.setUnexpectedSpend(325.91);
        many.add(big);
        when(finOps.getCostAnomaliesById(AWS_ID, false)).thenReturn(CompletableFuture.completedFuture(many));

        String out = run("get_cost_anomalies", client7, AWS_ID);

        assertTrue(out.contains("325.91"), "largest anomaly must survive the cap");
        assertTrue(out.indexOf("Amazon Elastic Compute Cloud") < out.indexOf("small-"), "largest first");
    }

    // ─── Spend summary (month to date, forecast, last month) ──────

    @Test
    void awsSpendSummaryUsesTheDashboardKpiFigures() throws Exception {
        DashboardData kpi = new DashboardData();
        DashboardData.Account a = new DashboardData.Account();
        a.setMonthToDateSpend(20.92);
        a.setForecastedSpend(28.20);
        a.setLastMonthSpend(1.56);
        kpi.setSelectedAccount(a);
        when(awsDashboard.getGranularKpi(AWS_ID, false, client7)).thenReturn(kpi);

        String out = run("get_spend_summary", client7, AWS_ID);

        assertTrue(out.contains("\"monthToDateSpend\":20.92"));
        assertTrue(out.contains("\"forecastedSpendForCurrentMonth\":28.2"));
        assertTrue(out.contains("\"lastMonthSpend\":1.56"));
        assertTrue(out.contains("\"currentMonth\":\"" + java.time.YearMonth.now() + "\""));
        assertTrue(out.contains("\"currency\":\"USD\""));
        verifyNoInteractions(azureDashboard);
    }

    @Test
    void azureSpendSummaryUsesTheAzureDashboardFigures() throws Exception {
        AzureDashboardData data = new AzureDashboardData();
        data.setMonthToDateSpend(310.0);
        data.setForecastedSpend(640.0);
        data.setLastMonthSpend(590.0);
        data.setCurrency("INR");
        when(azureDashboard.getDashboardData(AZ_SUB, false)).thenReturn(data);

        String out = run("get_spend_summary", client7, AZ_SUB);

        assertTrue(out.contains("\"monthToDateSpend\":310.0"));
        assertTrue(out.contains("\"forecastedSpendForCurrentMonth\":640.0"));
        assertTrue(out.contains("\"currency\":\"INR\""));
        verifyNoInteractions(awsDashboard);
    }

    // ─── Playbook search ──────────────────────────────────────────

    @Test
    void searchPlaybooksReturnsPassagesAndCitations() throws Exception {
        when(grounding.search("storage spike", 3)).thenReturn(List.of(new GroundingPassage(
                "Storage spend spike", "Recommended actions", "Add lifecycle rules.",
                "docs/xamai/playbooks/storage-spend-spike.md#recommended-actions")));

        String out = registry.find("search_playbooks").orElseThrow().handler().run(client7, Map.of("query", "storage spike"));

        assertTrue(out.contains("\"content\":\"Add lifecycle rules.\""));
        assertTrue(out.contains("\"citations\":[{\"title\":\"Storage spend spike\",\"section\":\"Recommended actions\""));
        verifyNoInteractions(finOps, awsDashboard, azureDashboard, azureAnomalies, azureWaste, logTools);
    }

    @Test
    void searchPlaybooksSaysSoWhenNothingMatches() throws Exception {
        when(grounding.search("quantum billing", 3)).thenReturn(List.of());

        String out = registry.find("search_playbooks").orElseThrow().handler().run(client7, Map.of("query", "quantum billing"));

        assertTrue(out.contains("no playbook matched"));
    }

    @Test
    void searchPlaybooksIsRefusedClearlyWhenNoGroundingIsConfigured() {
        AgentToolRegistry noGrounding = new AgentToolRegistry(accounts, access, finOps, awsDashboard, azureDashboard,
                azureAnomalies, azureWaste, groundingOf(null), logTools, null, mapper);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () ->
                noGrounding.find("search_playbooks").orElseThrow().handler().run(client7, Map.of("query", "x")));
        assertTrue(ex.getMessage().contains("not configured"));
    }

    @Test
    void searchPlaybooksRequiresAQuery() {
        assertThrows(IllegalArgumentException.class, () ->
                registry.find("search_playbooks").orElseThrow().handler().run(client7, Map.of()));
        verifyNoInteractions(grounding);
    }

    // ─── XamPulse log tools ───────────────────────────────────────

    @Test
    void searchLogsPassesTheOwnedAccountTheQueryAndTheWindow() throws Exception {
        CloudAccount azure = accounts.findByClientId(7L).get(1);
        when(logTools.searchLogs(client7, azure, "severity:>=ERROR", 30)).thenReturn(Map.of("query", "severity:>=ERROR", "rows", List.of()));

        String out = registry.find("search_logs").orElseThrow().handler()
                .run(client7, Map.of("accountId", AZ_SUB, "query", "severity:>=ERROR", "minutes", 30));

        assertTrue(out.contains("severity:>=ERROR"));
        verify(logTools).searchLogs(client7, azure, "severity:>=ERROR", 30);
    }

    @Test
    void logToolsWorkForAGcpAccountTooBecauseXamPulseDecidesWhatItMonitors() throws Exception {
        CloudAccount gcp = new CloudAccount();
        gcp.setId(99L);
        gcp.setProvider("GCP");
        gcp.setAwsAccountId("gcp-as-id");
        when(accounts.findByClientId(9L)).thenReturn(List.of(gcp));
        when(logTools.listHosts(client9, gcp)).thenReturn(List.of());

        registry.find("list_hosts").orElseThrow().handler().run(client9, Map.of("accountId", "gcp-as-id"));

        verify(logTools).listHosts(client9, gcp);
    }

    // ─── Totals on capped lists, all-accounts spend, GCP lookup ──

    @Test
    void wasteSendsTheFullCountAndTotalSavingsNotJustTheListedItems() throws Exception {
        List<DashboardData.WastedResource> many = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            DashboardData.WastedResource w = new DashboardData.WastedResource();
            w.setResourceName("disk-" + i);
            w.setMonthlySavings(10);
            many.add(w);
        }
        when(finOps.getWastedResourcesById(AWS_ID, false)).thenReturn(CompletableFuture.completedFuture(many));

        com.fasterxml.jackson.databind.JsonNode out = mapper.readTree(run("get_wasted_resources", client7, AWS_ID));

        assertEquals(20, out.path("totalCount").asInt());
        assertEquals(200.0, out.path("totalMonthlySavings").asDouble(), 0.001);
        assertEquals(15, out.path("items").size());
        assertTrue(out.path("note").asText().contains("15 largest of 20"));
    }

    @Test
    void anomaliesSendTheFullCountAndTotal() throws Exception {
        List<DashboardData.CostAnomaly> many = new java.util.ArrayList<>();
        for (int i = 0; i < 18; i++) {
            DashboardData.CostAnomaly a = new DashboardData.CostAnomaly();
            a.setService("svc-" + i);
            a.setUnexpectedSpend(2.5);
            many.add(a);
        }
        when(finOps.getCostAnomaliesById(AWS_ID, false)).thenReturn(CompletableFuture.completedFuture(many));

        com.fasterxml.jackson.databind.JsonNode out = mapper.readTree(run("get_cost_anomalies", client7, AWS_ID));

        assertEquals(18, out.path("totalCount").asInt());
        assertEquals(45.0, out.path("totalUnexpectedSpend").asDouble(), 0.001);
        assertEquals(15, out.path("anomalies").size());
    }

    @Test
    void lastMonthForAllAccountsReadsEveryAccountTheUserMayOpenInOneCall() throws Exception {
        when(finOps.getLastMonthSpendById(AWS_ID, false)).thenReturn(CompletableFuture.completedFuture(42.5));
        com.xammer.cloud.dto.azure.AzureDashboardData az = new com.xammer.cloud.dto.azure.AzureDashboardData();
        az.setLastMonthSpend(7.0);
        az.setCurrency("INR");
        when(azureDashboard.getDashboardData(AZ_SUB, false)).thenReturn(az);

        com.fasterxml.jackson.databind.JsonNode out = mapper.readTree(registry.find("get_last_month_spend_all_accounts")
                .orElseThrow().handler().run(client7, Map.of()));

        assertEquals(2, out.path("accountCount").asInt());
        assertEquals(42.5, out.path("accounts").path(0).path("lastMonthSpend").asDouble(), 0.001);
        assertEquals("INR", out.path("accounts").path(1).path("currency").asText());
        assertFalse(out.toString().contains(OTHER_CLIENTS_AWS));
    }

    @Test
    void oneAccountFailingDoesNotHideTheOthers() throws Exception {
        when(finOps.getLastMonthSpendById(AWS_ID, false)).thenReturn(CompletableFuture.failedFuture(new RuntimeException("boom")));
        com.xammer.cloud.dto.azure.AzureDashboardData az = new com.xammer.cloud.dto.azure.AzureDashboardData();
        az.setLastMonthSpend(7.0);
        when(azureDashboard.getDashboardData(AZ_SUB, false)).thenReturn(az);

        String out = registry.find("get_last_month_spend_all_accounts").orElseThrow().handler().run(client7, Map.of());

        assertTrue(out.contains("spend did not load for this account"));
        assertFalse(out.contains("boom"));
        assertTrue(out.contains("7.0"));
    }

    @Test
    void aGcpProjectIsFoundSoItsRefusalSaysWhy() {
        CloudAccount gcp = new CloudAccount();
        gcp.setProvider("GCP");
        gcp.setGcpProjectId("my-project");
        when(accounts.findByClientId(9L)).thenReturn(List.of(gcp));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> run("get_last_month_spend", client9, "my-project"));
        assertTrue(ex.getMessage().contains("not supported by the cost tools yet"));
    }

    @Test
    void spendSummaryUsesTheUsersTimeZoneForTheMonth() throws Exception {
        DashboardData kpi = new DashboardData();
        kpi.setSelectedAccount(new DashboardData.Account());
        when(awsDashboard.getGranularKpi(AWS_ID, false, client7)).thenReturn(kpi);

        String out = registry.find("get_spend_summary").orElseThrow().handler().run(client7,
                Map.of("accountId", AWS_ID, XamAiTime.ZONE_ARG, "Pacific/Kiritimati"));

        assertTrue(out.contains("\"asOf\":\"" + java.time.LocalDate.now(java.time.ZoneId.of("Pacific/Kiritimati")) + "\""));
    }
}
