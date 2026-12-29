package com.xammer.cloud.xamai.sre;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.core.AgentTool;
import com.xammer.cloud.xamai.core.ToolBox;
import com.xammer.cloud.xamai.spi.GroundingPassage;
import com.xammer.cloud.xamai.spi.GroundingProvider;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.dto.XpLogPatternsResponse;
import com.xammer.cloud.xampulse.dto.XpLogRow;
import com.xammer.cloud.xampulse.dto.XpLogSearchRequest;
import com.xammer.cloud.xampulse.dto.XpLogSearchResponse;
import com.xammer.cloud.xampulse.dto.XpMetricQueryResponse;
import com.xammer.cloud.xampulse.dto.XpMetricSeries;
import com.xammer.cloud.xampulse.dto.XpSeverity;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.query.LogPatternService;
import com.xammer.cloud.xampulse.service.query.LogQueryService;
import com.xammer.cloud.xampulse.service.query.MetricQueryService;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.domain.PageImpl;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SreToolsTest {

    private static final Long ACCOUNT = 42L;
    private static final Instant OPENED = Instant.parse("2026-12-24T10:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final ObjectMapper mapper = new ObjectMapper();
    private QueryScopeFactory scopes;
    private MetricQueryService metrics;
    private LogQueryService logs;
    private LogPatternService patterns;
    private XpIncidentRepository incidents;
    private XpIncidentEventRepository events;
    private GroundingProvider grounding;
    private SreTools tools;
    private XpIncident incident;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        scopes = mock(QueryScopeFactory.class);
        metrics = mock(MetricQueryService.class);
        logs = mock(LogQueryService.class);
        patterns = mock(LogPatternService.class);
        incidents = mock(XpIncidentRepository.class);
        events = mock(XpIncidentEventRepository.class);
        grounding = mock(GroundingProvider.class);
        ObjectProvider<GroundingProvider> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(grounding);
        when(scopes.forStoredIncident(any(), any(), any(), anyList()))
                .thenAnswer(a -> QueryScope.of(List.of((Long) a.getArgument(0)), a.getArgument(1), a.getArgument(2)));
        tools = new SreTools(scopes, metrics, logs, patterns, incidents, events, op, mapper);

        incident = new XpIncident();
        incident.setId(7L);
        incident.setCloudAccountId(ACCOUNT);
        incident.setTitle("CPU usage above 90%");
        incident.setSeverity("CRITICAL");
        incident.setState("OPEN");
        incident.setOpenedAt(OPENED);
        incident.setSummaryJson("{\"instanceIds\":[\"i-web-1\"]}");
    }

    private String run(ToolBox box, String name, Map<String, Object> args) throws Exception {
        return box.find(name).orElseThrow().handler().run(null, args);
    }

    @Test
    void noToolTakesAnAccountArgument() {
        ToolBox box = tools.forIncident(incident, NOW);
        for (var spec : box.specs()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> props = (Map<String, Object>) spec.parametersSchema().get("properties");
            assertFalse(props.keySet().stream().anyMatch(k -> k.toLowerCase().contains("account")),
                    spec.name() + " must not accept an account");
        }
        assertEquals(List.of("get_incident", "get_host_metrics", "search_logs", "get_log_patterns",
                "get_similar_incidents", "search_runbooks"), box.specs().stream().map(s -> s.name()).toList());
    }

    @Test
    void everyDataToolReadsOnlyTheIncidentsStoredAccountAndHosts() throws Exception {
        when(metrics.queryInScope(any(), any())).thenReturn(new XpMetricQueryResponse(60, List.of(), 1));
        when(logs.searchInScope(any(), any())).thenReturn(new XpLogSearchResponse(List.of(), null, null, 1, false, null));
        when(patterns.patternsInScope(any(), any())).thenReturn(new XpLogPatternsResponse(List.of()));
        ToolBox box = tools.forIncident(incident, NOW);

        // Even if the model passes an account, it is ignored.
        run(box, "get_host_metrics", Map.of("accountId", 999L));
        run(box, "search_logs", Map.of("accountId", 999L));
        run(box, "get_log_patterns", Map.of());

        ArgumentCaptor<Long> account = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<List<String>> hosts = ArgumentCaptor.forClass(List.class);
        verify(scopes, atLeastOnce()).forStoredIncident(account.capture(), any(), any(), hosts.capture());
        assertTrue(account.getAllValues().stream().allMatch(ACCOUNT::equals));
        assertTrue(hosts.getAllValues().stream().allMatch(h -> h.equals(List.of("i-web-1"))));
    }

    @Test
    void theWindowIsAnHourBeforeToHalfAnHourAfterOpening() throws Exception {
        when(metrics.queryInScope(any(), any())).thenReturn(new XpMetricQueryResponse(60, List.of(), 1));
        run(tools.forIncident(incident, NOW), "get_host_metrics", Map.of());
        verify(scopes).forStoredIncident(eq(ACCOUNT), eq(OPENED.minusSeconds(3600)), eq(OPENED.plusSeconds(1800)), anyList());
    }

    @Test
    void aFreshIncidentsWindowEndsNow() throws Exception {
        when(metrics.queryInScope(any(), any())).thenReturn(new XpMetricQueryResponse(60, List.of(), 1));
        Instant justNow = OPENED.plusSeconds(120);
        run(tools.forIncident(incident, justNow), "get_host_metrics", Map.of());
        verify(scopes).forStoredIncident(eq(ACCOUNT), eq(OPENED.minusSeconds(3600)), eq(justNow), anyList());
    }

    @Test
    void logSearchAlwaysKeepsTheWarningFloorAndAddsTheModelsFilter() throws Exception {
        XpLogRow row = new XpLogRow("id", OPENED, ACCOUNT, "us-east-1", "i-web-1", "nginx", "file",
                XpSeverity.ERROR, "upstream timed out", Map.of(), null, null);
        when(logs.searchInScope(any(), any())).thenReturn(new XpLogSearchResponse(List.of(row), null, null, 1, false, null));

        String out = run(tools.forIncident(incident, NOW), "search_logs", Map.of("filter", "service:nginx"));

        ArgumentCaptor<XpLogSearchRequest> req = ArgumentCaptor.forClass(XpLogSearchRequest.class);
        verify(logs).searchInScope(any(), req.capture());
        assertEquals("severity:>=WARN AND (service:nginx)", req.getValue().query());
        // The floor must parse as a severity filter, not a free-text word.
        assertEquals("severity:>=WARN", com.xammer.cloud.xampulse.service.query.FilterDslParser.normalise(
                com.xammer.cloud.xampulse.service.query.FilterDslParser.parse(SreTools.DEFAULT_LOG_FILTER)));
        assertTrue(req.getValue().limit() <= SreTools.MAX_LOG_ROWS);
        assertTrue(out.contains("upstream timed out"));
    }

    @Test
    void metricsAreSummarisedNotSentAsRawPoints() {
        List<Object[]> points = new ArrayList<>();
        points.add(new Object[] {OPENED.minusSeconds(120).toEpochMilli(), 0.40});
        points.add(new Object[] {OPENED.toEpochMilli(), 0.925});
        points.add(new Object[] {OPENED.plusSeconds(60).toEpochMilli(), 0.98});
        points.add(new Object[] {OPENED.plusSeconds(120).toEpochMilli(), null});
        Map<String, Object> s = SreTools.summarise(
                new XpMetricSeries("system.cpu.utilization", Map.of("instance_id", "i-web-1"), points, null, null), OPENED);

        assertEquals(3, s.get("points"));
        assertEquals("percent", s.get("unit"), "utilisation is a 0-1 fraction in XamPulse; the model gets percent");
        assertEquals(40.0, s.get("min"));
        assertEquals(98.0, s.get("max"));
        assertEquals(92.5, s.get("atIncidentOpen"));
        assertEquals(OPENED.plusSeconds(60).toString(), s.get("peakAt"));
        assertEquals("i-web-1", s.get("host"));
    }

    @Test
    void nonUtilisationMetricsKeepTheirRawValues() {
        List<Object[]> points = new ArrayList<>();
        points.add(new Object[] {OPENED.toEpochMilli(), 3.5});
        Map<String, Object> s = SreTools.summarise(
                new XpMetricSeries("system.cpu.load_average.1m", Map.of("instance_id", "i-web-1"), points, null, null), OPENED);
        assertEquals("raw", s.get("unit"));
        assertEquals(3.5, s.get("max"));
    }

    @Test
    void runbookSearchPrefersSreRunbooksOverFinOpsPlaybooks() throws Exception {
        when(grounding.search("SRE runbook disk storage pressure how to check common causes", 5)).thenReturn(List.of(
                new GroundingPassage("Storage spend spike", "How to check", "FinOps", "a"),
                new GroundingPassage("SRE runbook - Disk filling up", "How to check", "du -xh", "b"),
                new GroundingPassage("Storage spend spike", "Common causes", "FinOps", "c"),
                new GroundingPassage("SRE runbook - Disk filling up", "Common causes", "logs", "d")));

        String out = run(tools.forIncident(incident, NOW), "search_runbooks", Map.of("query", "disk storage pressure"));

        int sre = out.indexOf("SRE runbook - Disk filling up");
        int finops = out.indexOf("Storage spend spike");
        assertTrue(sre >= 0 && sre < finops, "SRE runbooks come first");
        assertEquals(3, SreTools.preferRunbooks(List.of(
                new GroundingPassage("a", "", "", ""), new GroundingPassage("SRE runbook - x", "", "", ""),
                new GroundingPassage("b", "", "", ""), new GroundingPassage("c", "", "", "")), 3).size());
    }

    @Test
    void howToCheckAndCommonCausesComeBeforeOtherRunbookSections() {
        List<GroundingPassage> ordered = SreTools.preferRunbooks(List.of(
                new GroundingPassage("Storage spend spike", "How to check", "", "1"),
                new GroundingPassage("SRE runbook - Disk filling up", "When to use this runbook", "", "2"),
                new GroundingPassage("SRE runbook - Disk filling up", "Common causes", "", "3"),
                new GroundingPassage("SRE runbook - Disk filling up", "How to check", "", "4")), 3);

        assertEquals(List.of("3", "4", "2"), ordered.stream().map(GroundingPassage::source).toList());
    }

    @Test
    void similarIncidentsComeFromTheSameAccountOnly() {
        XpIncident other = new XpIncident();
        other.setId(3L);
        other.setCloudAccountId(ACCOUNT);
        other.setTitle("CPU usage above 90%");
        other.setState("RESOLVED");
        other.setOpenedAt(OPENED.minusSeconds(86_400));
        other.setSummaryJson("{\"instanceIds\":[\"i-db-1\"]}");
        when(incidents.findByCloudAccountIdIn(eq(List.of(ACCOUNT)), any())).thenReturn(new PageImpl<>(List.of(incident, other)));

        List<Map<String, Object>> out = tools.similar(incident, NOW);

        verify(incidents).findByCloudAccountIdIn(eq(List.of(ACCOUNT)), any());
        assertEquals(1, out.size());
        assertEquals("same title", out.get(0).get("match"));
    }

    @Test
    void runbookSearchReturnsCitations() throws Exception {
        when(grounding.search("SRE runbook high cpu how to check common causes", 5)).thenReturn(List.of(new GroundingPassage("High CPU on a host",
                "How to check", "Run top.", "docs/xamai/playbooks/sre-high-cpu.md#how-to-check")));

        String out = run(tools.forIncident(incident, NOW), "search_runbooks", Map.of("query", "high cpu"));

        assertTrue(out.contains("\"citations\""));
        assertTrue(out.contains("High CPU on a host"));
    }

    @Test
    void isNotCreatedWhenXamPulseIsOff() {
        new ApplicationContextRunner().withUserConfiguration(SreTools.class, SreInvestigationService.class, SreController.class)
                .run(ctx -> assertThat(ctx).hasNotFailed()
                        .doesNotHaveBean(SreTools.class)
                        .doesNotHaveBean(SreInvestigationService.class)
                        .doesNotHaveBean(SreController.class));
    }

    @Test
    void ec2StatusReadsOnlyTheIncidentsOwnHostsUnderItsAccount() throws Exception {
        var ec2 = mock(com.xammer.cloud.xampulse.service.aws.Ec2HostContextService.class);
        when(ec2.statusFor(ACCOUNT, "i-web-1")).thenReturn(new com.xammer.cloud.xampulse.service.aws.Ec2HostContext(
                "i-web-1", "CHECKS_OK", "running", null, "ok", "ok", null, List.of(), null, NOW));
        tools.setEc2Status(ec2);
        ToolBox box = tools.forIncident(incident, NOW);
        String out = run(box, "get_ec2_status", Map.of("accountId", 999L));
        assertTrue(out.contains("\"outcome\":\"CHECKS_OK\""), out);
        assertTrue(out.contains("EC2 says: running, both status checks ok"), out);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> run(box, "get_ec2_status", Map.of("instanceId", "i-someone-else")));
        verify(ec2).statusFor(ACCOUNT, "i-web-1");
        org.mockito.Mockito.verifyNoMoreInteractions(ec2);
    }

    private static com.xammer.cloud.xamai.knowledge.KnowledgeEntry approved(long id, Long account, String cause) {
        var e = new com.xammer.cloud.xamai.knowledge.KnowledgeEntry();
        e.setId(id);
        e.setClientId(7L);
        e.setCloudAccountId(account);
        e.setSourceType("INCIDENT");
        e.setSourceId(1000 + id);
        e.setStatus("APPROVED");
        e.setTitleNorm("cpu usage above #%");
        e.setHosts("i-web-1");
        e.setCause(cause);
        e.setFix("fix " + id);
        e.setResolvedAt(Instant.parse("2026-12-01T00:00:00Z"));
        return e;
    }

    @Test
    void seenBeforeIsListedWhenTheKnowledgeBaseIsWiredAndReadsOnlyTheIncidentsAccount() throws Exception {
        var accounts = mock(com.xammer.cloud.repository.CloudAccountRepository.class);
        var entries = mock(com.xammer.cloud.xamai.knowledge.KnowledgeEntryRepository.class);
        var client = new com.xammer.cloud.domain.Client();
        client.setId(7L);
        var account = new com.xammer.cloud.domain.CloudAccount();
        account.setId(ACCOUNT);
        account.setClient(client);
        when(accounts.findById(ACCOUNT)).thenReturn(java.util.Optional.of(account));
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(7L, "INCIDENT", "APPROVED"))
                .thenReturn(List.of(approved(1, ACCOUNT, "same account cause"), approved(2, 99L, "other account cause")));
        tools.setKnowledge(new com.xammer.cloud.xamai.knowledge.IncidentKnowledgeSource(incidents, events,
                mock(XamaiInvestigationRepository.class), accounts, entries, mapper, 30));

        ToolBox box = tools.forIncident(incident, NOW);
        assertTrue(box.specs().stream().anyMatch(s -> s.name().equals("get_seen_before")));
        String out = run(box, "get_seen_before", Map.of("accountId", 99L));
        assertTrue(out.contains("same account cause"), out);
        assertFalse(out.contains("other account cause"), out);
        assertTrue(out.contains("Same incident title on this account"), out);
    }

    private static com.xammer.cloud.security.ClientUserDetails viewer(Long clientId, String role) {
        return new com.xammer.cloud.security.ClientUserDetails("u", "pw",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role)), clientId, 5L, null);
    }

    @Test
    void seenBeforeGivesNonStaffAdminRolesOfAnotherClientNothing() throws Exception {
        var accounts = mock(com.xammer.cloud.repository.CloudAccountRepository.class);
        var entries = mock(com.xammer.cloud.xamai.knowledge.KnowledgeEntryRepository.class);
        var client = new com.xammer.cloud.domain.Client();
        client.setId(7L);
        var account = new com.xammer.cloud.domain.CloudAccount();
        account.setId(ACCOUNT);
        account.setClient(client);
        when(accounts.findById(ACCOUNT)).thenReturn(java.util.Optional.of(account));
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(7L, "INCIDENT", "APPROVED"))
                .thenReturn(List.of(approved(1, ACCOUNT, "client seven cause")));
        tools.setKnowledge(new com.xammer.cloud.xamai.knowledge.IncidentKnowledgeSource(incidents, events,
                mock(XamaiInvestigationRepository.class), accounts, entries, mapper, 30));
        var handler = tools.forIncident(incident, NOW).find("get_seen_before").orElseThrow().handler();

        for (String role : List.of("ROLE_XAMOPS_ADMIN", "ROLE_BILLOPS_ADMIN_SUB", "ROLE_XAMOPS")) {
            String other = handler.run(viewer(8L, role), Map.of());
            assertFalse(other.contains("client seven cause"), role + ": " + other);
            assertTrue(handler.run(viewer(7L, role), Map.of()).contains("client seven cause"), role);
        }
        assertFalse(handler.run(viewer(null, "ROLE_XAMOPS_ADMIN"), Map.of()).contains("client seven cause"));
        for (String staff : List.of("ROLE_SUPER_ADMIN", "ROLE_BILLOPS_ADMIN")) {
            assertTrue(handler.run(viewer(99L, staff), Map.of()).contains("client seven cause"), staff);
        }
    }
    // ─── get_recent_changes ───────────────────────────────────────
    private static com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange ranked(int i, String title) {
        var c = new com.xammer.cloud.xampulse.dto.ChangeEvent("chg-" + i, ACCOUNT, OPENED.minusSeconds(600L + i),
                "DEPLOY_API", "DEPLOY", "SUCCEEDED", title, "checkout-api", "prod", "v1.4" + i,
                "3f9c2ab0123456789abcdef", "acme/shop", "alice@example.com", "eu-west-1", List.of("i-web-1"),
                "https://github.com/acme/shop/actions/runs/" + i, "{\"pipeline\":\"main\"}");
        return new com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange(c, 0.82345, 0.9, 1.0, 0.85,
                0.0, "SERVICE", false, false, 10, "Deployed 10 min before the first alert, on the same service");
    }
    private com.xammer.cloud.xampulse.service.change.ChangeRankingService changesReturning(int n, String title) {
        var svc = mock(com.xammer.cloud.xampulse.service.change.ChangeRankingService.class);
        when(svc.lookback()).thenReturn(Duration.ofMinutes(120));
        List<com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) rows.add(ranked(i, title));
        when(svc.rankForAccount(any(), anyList(), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new com.xammer.cloud.xampulse.service.change.ChangeRankingService.IncidentChanges(
                        OPENED, OPENED.minusSeconds(7200), OPENED.plusSeconds(300), n, rows));
        return svc;
    }
    @Test
    void recentChangesIsListedOnlyWhenChangeRankingIsWired() {
        assertFalse(tools.forIncident(incident, NOW).find("get_recent_changes").isPresent());
        tools.setChanges(changesReturning(0, "t"));
        assertTrue(tools.forIncident(incident, NOW).find("get_recent_changes").isPresent());
    }
    @Test
    void recentChangesDescriptionStatesTheConfiguredLookback() {
        var svc = changesReturning(0, "t");
        tools.setChanges(svc);
        assertTrue(description("get_recent_changes").contains("in the 2 hours before it opened"));
        when(svc.lookback()).thenReturn(Duration.ofMinutes(90));
        assertTrue(description("get_recent_changes").contains("in the 90 minutes before it opened"));
        when(svc.lookback()).thenReturn(Duration.ofMinutes(60));
        assertTrue(description("get_recent_changes").contains("in the 1 hour before it opened"));
    }
    private String description(String tool) {
        return tools.forIncident(incident, NOW).specs().stream().filter(s -> s.name().equals(tool)).findFirst().orElseThrow()
                .description();
    }
    @Test
    @SuppressWarnings("unchecked")
    void recentChangesTakesNoArguments() {
        tools.setChanges(changesReturning(0, "t"));
        var spec = tools.forIncident(incident, NOW).specs().stream()
                .filter(s -> s.name().equals("get_recent_changes")).findFirst().orElseThrow();
        assertTrue(((Map<String, Object>) spec.parametersSchema().get("properties")).isEmpty());
    }
    @Test
    @SuppressWarnings("unchecked")
    void recentChangesReadsOnlyTheIncidentsStoredAccountHostsAndOpenedTime() throws Exception {
        var svc = changesReturning(1, "Deploy checkout-api v1.42");
        tools.setChanges(svc);
        run(tools.forIncident(incident, NOW), "get_recent_changes", Map.of("accountId", 999L));
        ArgumentCaptor<Long> account = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<List<String>> hosts = ArgumentCaptor.forClass(List.class);
        verify(svc).rankForAccount(account.capture(), hosts.capture(), eq(OPENED), eq(NOW), eq(7L), eq(SreTools.MAX_CHANGES));
        assertEquals(List.of(ACCOUNT), account.getAllValues());
        assertEquals(List.of("i-web-1"), hosts.getValue());
    }
    @Test
    void recentChangesIsCappedAndNeverCarriesActorUrlOrDetail() throws Exception {
        tools.setChanges(changesReturning(8, "x".repeat(500)));
        String out = run(tools.forIncident(incident, NOW), "get_recent_changes", Map.of());
        var node = mapper.readTree(out);
        assertEquals(SreTools.MAX_CHANGES, node.path("changes").size());
        assertEquals(8, node.path("considered").asInt());
        var first = node.path("changes").get(0);
        for (String banned : List.of("actor", "url", "detail", "repo", "resources")) {
            assertFalse(first.has(banned), banned);
        }
        assertFalse(out.contains("alice@example.com"), out);
        assertFalse(out.contains("github.com"), out);
        assertFalse(out.contains("pipeline"), out);
        assertEquals(203, first.path("title").asText().length());
        assertEquals("3f9c2ab01234", first.path("commitSha").asText());
        assertEquals(0.82, first.path("score").asDouble());
        assertEquals("chg-0", first.path("changeId").asText());
        assertEquals("Deployed 10 min before the first alert, on the same service", first.path("reason").asText());
    }
    @Test
    void recentChangesExplainsAnEmptyWindow() throws Exception {
        tools.setChanges(changesReturning(0, "t"));
        String out = run(tools.forIncident(incident, NOW), "get_recent_changes", Map.of());
        assertThat(out).contains("no recorded changes in this window");
    }
}
