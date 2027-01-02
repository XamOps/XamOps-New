package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.controller.AutoSpottingController;
import com.xammer.cloud.controller.CostController;
import com.xammer.cloud.controller.SecurityController;
import com.xammer.cloud.controller.azure.AzureCostInsightsController;
import com.xammer.cloud.controller.azure.AzureSecurityController;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.TicketDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.TicketService;
import com.xammer.cloud.xamai.sre.XamaiInvestigation;
import com.xammer.cloud.xamai.sre.XamaiInvestigationRepository;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.dto.XpPage;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TabToolsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private CostController cost;
    private AzureCostInsightsController azureCost;
    private SecurityController security;
    private AzureSecurityController azureSecurity;
    private AutoSpottingController autospotting;
    private IncidentService incidents;
    private XamaiInvestigationRepository investigations;
    private TicketService tickets;
    private TabTools tabs;
    private ClientUserDetails user;

    private final CloudAccount aws = account(11L, "AWS", "111111111111", null);
    private final CloudAccount azure = account(33L, "Azure", null, "904f8213-cabb-4591-b6e4-2cb80ac93158");

    private static CloudAccount account(Long dbId, String provider, String awsId, String subscription) {
        CloudAccount a = new CloudAccount();
        a.setId(dbId);
        a.setProvider(provider);
        a.setAwsAccountId(awsId);
        a.setAzureSubscriptionId(subscription);
        return a;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> op(T bean) {
        ObjectProvider<T> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(bean);
        return p;
    }

    @BeforeEach
    void setUp() {
        cost = mock(CostController.class);
        azureCost = mock(AzureCostInsightsController.class);
        security = mock(SecurityController.class);
        azureSecurity = mock(AzureSecurityController.class);
        autospotting = mock(AutoSpottingController.class);
        incidents = mock(IncidentService.class);
        investigations = mock(XamaiInvestigationRepository.class);
        tickets = mock(TicketService.class);
        user = mock(ClientUserDetails.class);
        when(user.getClientId()).thenReturn(7L);
        tabs = new TabTools(mapper, op(cost), op(azureCost), op(null), op(null), op(null), op(null), op(null), op(null),
                op(security), op(azureSecurity), op(null), op(null), op(null), op(null), op(null), op(null),
                op(autospotting), op(null), op(null), op(null), op(null), op(incidents), op(investigations), op(tickets));
    }

    /** Runs a tool with a gate that resolves to {@code account}. */
    private JsonNode run(String tool, CloudAccount account, Map<String, Object> args) throws Exception {
        AgentTool t = tabs.tools((u, a) -> account).stream().filter(x -> x.name().equals(tool)).findFirst().orElseThrow();
        return mapper.readTree(t.handler().run(user, args));
    }

    @Test
    void offersOneToolPerTab() {
        assertEquals(List.of("get_cost_breakdown", "get_rightsizing", "get_reservations", "get_security_findings",
                "list_resources", "get_performance_insights", "get_alerts", "get_autospotting", "get_schedules",
                "list_kubernetes_clusters", "get_compliance_report", "list_incidents", "list_tickets"),
                tabs.names((u, a) -> aws));
    }

    @Test
    void aRefusedAccountStopsBeforeAnyTabIsRead() {
        AgentTool t = tabs.tools((u, a) -> { throw new IllegalArgumentException("not available to this user"); })
                .stream().filter(x -> x.name().equals("get_security_findings")).findFirst().orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> t.handler().run(user, Map.of("accountId", "999")));
        verifyNoInteractions(security, azureSecurity);
    }

    @Test
    void securityUsesThePageOfTheAccountsCloud() throws Exception {
        when(security.getSecurityFindings("111111111111", false)).thenReturn(CompletableFuture.completedFuture(
                ResponseEntity.ok(List.of())));
        when(azureSecurity.getSecurityFindings(eq(azure.getAzureSubscriptionId()), eq(false), any()))
                .thenReturn(ResponseEntity.ok(List.of(Map.of("title", "Storage account allows public access", "severity", "HIGH"))));

        assertEquals("AWS", run("get_security_findings", aws, Map.of()).path("provider").asText());
        JsonNode az = run("get_security_findings", azure, Map.of());

        assertEquals("HIGH", az.path("findings").path(0).path("severity").asText());
        verify(security).getSecurityFindings("111111111111", false);
    }

    @Test
    void costBreakdownForTheCurrentMonthEndsToday() throws Exception {
        when(cost.getCostBreakdown(anyString(), anyString(), isNull(), anyBoolean(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(ResponseEntity.ok(List.of())));

        run("get_cost_breakdown", aws, Map.of());
        run("get_cost_breakdown", aws, Map.of("groupBy", "REGION", "month", "2026-11"));

        YearMonth now = YearMonth.now();
        verify(cost).getCostBreakdown("111111111111", "SERVICE", null, false, now.atDay(1).toString(), LocalDate.now().toString());
        verify(cost).getCostBreakdown("111111111111", "REGION", null, false, "2026-11-01", "2026-11-30");
    }

    @Test
    void azureCostIsByServiceOnly() throws Exception {
        when(azureCost.chargesByService(anyString(), anyString(), anyBoolean())).thenReturn((ResponseEntity) ResponseEntity.ok(List.of()));
        run("get_cost_breakdown", azure, Map.of("month", "2026-11"));
        verify(azureCost).chargesByService(azure.getAzureSubscriptionId(), "2026-11", false);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> run("get_cost_breakdown", azure, Map.of("groupBy", "REGION")));
        assertTrue(e.getMessage().contains("SERVICE"));
    }

    @Test
    void aTabSwitchedOffSaysSoAndAnErrorStatusIsRelayed() {
        IllegalArgumentException off = assertThrows(IllegalArgumentException.class, () -> run("get_reservations", aws, Map.of()));
        assertTrue(off.getMessage().contains("not available"));

        when(autospotting.getSavings(anyString(), any())).thenReturn((ResponseEntity) ResponseEntity.status(500)
                .body(Map.of("success", false, "error", "Failed to fetch savings: throttled")));
        ToolMessageException failed = assertThrows(ToolMessageException.class, () -> run("get_autospotting", aws, Map.of()));
        assertTrue(failed.getMessage().contains("throttled"));
    }

    @Test
    void autospottingAndKubernetesAreAwsOnly() {
        assertThrows(IllegalArgumentException.class, () -> run("get_autospotting", azure, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> run("list_kubernetes_clusters", azure, Map.of()));
        verifyNoInteractions(autospotting);
    }

    @Test
    void incidentsCarryTheirInvestigationOnlyFromTheSameAccount() throws Exception {
        XpIncident open = new XpIncident(16557L, 33L, "Disk storage pressure", "WARNING", "OPEN", null, null, null,
                List.of(), List.of("az-1"), "disk 100%", List.of());
        when(incidents.list(eq(user), eq(List.of(33L)), eq("OPEN"), anyInt(), anyInt()))
                .thenReturn(new XpPage<>(List.of(open), 0, 15, 1));
        XamaiInvestigation mine = new XamaiInvestigation();
        mine.setIncidentId(16557L);
        mine.setCloudAccountId(33L);
        mine.setStatus("DONE");
        mine.setProbableCause("Disk full");
        when(investigations.findByIncidentIdIn(List.of(16557L))).thenReturn(List.of(mine));

        JsonNode out = run("list_incidents", azure, Map.of("state", "open"));

        JsonNode row = out.path("incidents").path(0);
        assertEquals("Disk full", row.path("probableCause").asText());
        assertEquals("/sre/incidents/16557", row.path("link").asText());

        mine.setCloudAccountId(99L); // an investigation stored for another account is never attached
        assertFalse(run("list_incidents", azure, Map.of("state", "OPEN")).path("incidents").path(0).has("probableCause"));
    }

    @Test
    void ticketsAreLimitedToTheUsersClient() throws Exception {
        TicketDto mine = new TicketDto();
        mine.setId(1L);
        mine.setClientId(7L);
        mine.setSubject("Spot group stuck");
        mine.setStatus("OPEN");
        mine.setCreatedAt(LocalDateTime.now());
        TicketDto other = new TicketDto();
        other.setId(2L);
        other.setClientId(9L);
        other.setSubject("someone else's");
        other.setStatus("OPEN");
        when(tickets.getTicketsForClient(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(mine, other));

        AgentTool t = tabs.tools((u, a) -> aws).stream().filter(x -> x.name().equals("list_tickets")).findFirst().orElseThrow();
        JsonNode out = mapper.readTree(t.handler().run(user, Map.of()));

        assertEquals(1, out.path("tickets").size());
        assertEquals("Spot group stuck", out.path("tickets").path(0).path("subject").asText());
    }

    @Test
    void resultsAreBoundedAndStayValidJson() throws Exception {
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 400; i++) many.add(Map.of("id", "r-" + i, "note", "x".repeat(2_000)));
        String text = tabs.json(Map.of("items", many));

        JsonNode tree = mapper.readTree(text);
        assertTrue(text.length() <= TabTools.MAX_RESULT_CHARS);
        assertTrue(tree.path("items").size() <= TabTools.MAX_LIST + 1);
        assertTrue(tree.path("items").path(0).path("note").asText().length() <= TabTools.MAX_TEXT + 3);
        assertTrue(tree.path("items").get(tree.path("items").size() - 1).asText().contains("more of 400"));
    }
}
