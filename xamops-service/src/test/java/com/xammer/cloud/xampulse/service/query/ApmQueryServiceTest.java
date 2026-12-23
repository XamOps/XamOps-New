package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.dto.XpApm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApmQueryServiceTest {

    private static final long ACCOUNT = 7L;
    private static final Instant TO = Instant.parse("2026-11-26T10:00:00Z");

    private ClientUserDetails user;
    private QueryScopeFactory scopes;

    @BeforeEach
    void setUp() {
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        CloudAccount mine = new CloudAccount();
        mine.setId(ACCOUNT);
        when(access.requireAccess(any(), any())).thenReturn(mine);
        scopes = new QueryScopeFactory(new XamPulseAccessGuard(access, mock(CloudAccountRepository.class)), new XamPulseProperties());
        user = new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");
    }

    /** An executor that answers each statement by what it reads, and records every statement it was given. */
    private static ClickHouseExecutor executor(Function<String, List<Map<String, Object>>> bySql, List<ScopedSql> seen) {
        ClickHouseExecutor ex = mock(ClickHouseExecutor.class);
        when(ex.queryEach(any(), any())).thenAnswer(inv -> {
            QueryScope scope = inv.getArgument(0);
            @SuppressWarnings("unchecked")
            Function<QueryScope, ScopedSql> fn = (Function<QueryScope, ScopedSql>) inv.getArgument(1);
            List<ClickHouseExecutor.TenantRows> out = new ArrayList<>();
            for (Long id : scope.accountIds()) {
                ScopedSql q = fn.apply(scope.forTenant(id));
                seen.add(q);
                out.add(new ClickHouseExecutor.TenantRows(id, bySql.apply(q.sql())));
            }
            return out;
        });
        when(ex.query(any())).thenAnswer(inv -> {
            ScopedSql q = inv.getArgument(0);
            seen.add(q);
            return bySql.apply(q.sql());
        });
        return ex;
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> r = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            r.put((String) kv[i], kv[i + 1]);
        }
        return r;
    }

    private static List<Map<String, Object>> services() {
        return List.of(
                row("service", "web", "n_calls", 1200L, "n_errors", 6L, "t_ms", 9000.0, "mx_ms", 900.0, "p50", 40.0, "p95", 210.0, "p99", 600.0, "n_hosts", 2L, "last_min", 1_800_000_000L),
                row("service", "api", "n_calls", 1000L, "n_errors", 0L, "t_ms", 5000.0, "mx_ms", 400.0, "p50", 20.0, "p95", 90.0, "p99", 150.0, "n_hosts", 1L, "last_min", 1_800_000_000L));
    }

    private static Function<String, List<Map<String, Object>>> mapData() {
        return sql -> {
            if (sql.contains("c.service AS caller")) {
                return List.of(row("caller", "web", "callee", "api", "via", "api", "n_calls", 1000L, "n_errors", 3L, "p95", 95.0));
            }
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                return List.of(
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "api", "n_calls", 1000L, "n_errors", 3L, "p95", 97.0),
                        row("service", "api", "kind", "CLIENT", "db_system", "postgresql", "peer", "db.internal", "n_calls", 3000L, "n_errors", 1L, "p95", 12.0),
                        row("service", "api", "kind", "PRODUCER", "db_system", "", "peer", "kafka", "n_calls", 50L, "n_errors", 0L, "p95", 3.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "api.stripe.com", "n_calls", 20L, "n_errors", 2L, "p95", 300.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "", "n_calls", 5L, "n_errors", 0L, "p95", 1.0));
            }
            if (sql.contains("FROM xp_span_stats_1m") && sql.contains("GROUP BY service ORDER BY")) {
                return services();
            }
            return List.of();
        };
    }

    @Test
    void theMapJoinsCallsToTheServicesThatAnsweredThemAndDrawsWhatIsNotInstrumented() {
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(mapData(), seen));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);

        assertEquals(List.of("web", "api"), o.services().stream().map(XpApm.Service::service).toList());
        XpApm.Service web = o.services().get(0);
        assertEquals(0.5, web.errorPct());
        assertEquals(20.0, web.perMinute(), "1,200 requests in 60 minutes");
        assertEquals(210.0, web.p95Ms());

        Map<String, String> kinds = o.nodes().stream().collect(Collectors.toMap(XpApm.MapNode::id, XpApm.MapNode::kind));
        assertEquals(Map.of("svc:7:web", "SERVICE", "svc:7:api", "SERVICE", "db:7:postgresql:db.internal", "DATABASE",
                "queue:7:kafka", "QUEUE", "ext:7:api.stripe.com", "EXTERNAL"), kinds);
        Map<String, Long> edges = o.edges().stream().collect(Collectors.toMap(e -> e.from() + ">" + e.to(), XpApm.MapEdge::calls));
        assertEquals(Map.of("svc:7:web>svc:7:api", 1000L, "svc:7:api>db:7:postgresql:db.internal", 3000L,
                "svc:7:api>queue:7:kafka", 50L, "svc:7:web>ext:7:api.stripe.com", 20L), edges,
                "web's calls to api are counted once (from the join), and a call out with no target is not drawn");
        assertFalse(o.mapSampled());
        assertTrue(o.notes().isEmpty(), String.valueOf(o.notes()));
        seen.forEach(q -> assertEquals(List.of(ACCOUNT), q.tenantIds()));
    }

    @Test
    void awsApisAreOneNodeLoopbackIsNotDrawnTheLongTailFoldsAndSystemProcessesComeLast() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                List<Map<String, Object>> out = new ArrayList<>(List.of(
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "ec2.ap-south-1.amazonaws.com", "n_calls", 100L, "n_errors", 1L, "p95", 80.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "ec2.us-east-1.amazonaws.com", "n_calls", 50L, "n_errors", 0L, "p95", 210.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "sts.amazonaws.com", "n_calls", 30L, "n_errors", 0L, "p95", 40.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "logs-bucket.s3.amazonaws.com", "n_calls", 5L, "n_errors", 0L, "p95", 20.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "127.0.0.1", "n_calls", 999L, "n_errors", 0L, "p95", 1.0)));
                for (int i = 1; i <= 10; i++) {
                    out.add(row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "h" + i + ".example.com", "n_calls", (long) (20 - i), "n_errors", 0L, "p95", 5.0));
                }
                return out;
            }
            if (sql.contains("GROUP BY service ORDER BY")) {
                return List.of(
                        row("service", "dockerd", "n_calls", 5000L, "n_errors", 0L, "t_ms", 9.0, "mx_ms", 1.0, "p50", 1.0, "p95", 1.0, "p99", 1.0, "n_hosts", 1L, "last_min", 1_800_000_000L),
                        row("service", "web", "n_calls", 100L, "n_errors", 0L, "t_ms", 9.0, "mx_ms", 1.0, "p50", 1.0, "p95", 1.0, "p99", 1.0, "n_hosts", 1L, "last_min", 1_800_000_000L));
            }
            if (sql.contains("telemetry.sdk.name")) {
                return List.of(row("service", "web", "sdk", "beyla", "lang", "java"));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);

        assertEquals(List.of("web", "dockerd"), o.services().stream().map(XpApm.Service::service).toList(), "apps first, busiest daemon after");
        XpApm.Service web = o.services().get(0);
        assertEquals("beyla", web.sdk());
        assertEquals("java", web.language());
        assertTrue(o.services().get(1).system());
        assertTrue(o.nodes().stream().filter(n -> n.id().equals("svc:7:dockerd")).findFirst().orElseThrow().system());

        XpApm.MapNode aws = o.nodes().stream().filter(n -> n.id().equals("aws:7")).findFirst().orElseThrow();
        assertEquals("AWS APIs (3 services)", aws.label());
        assertEquals(List.of("ec2 · 2 regions:150:1", "sts · global:30:0", "s3 · global:5:0"),
                aws.members().stream().map(m -> m.label() + ":" + m.calls() + ":" + m.errors()).toList());
        assertEquals(210.0, aws.members().get(0).p95Ms(), "the worst region's p95");
        assertEquals(185L, o.edges().stream().filter(e -> e.to().equals("aws:7")).findFirst().orElseThrow().calls());

        assertTrue(o.nodes().stream().noneMatch(n -> n.label().contains("127.0.0.1")), "a call to itself is not drawn");
        List<String> hosts = o.nodes().stream().filter(n -> n.id().startsWith("ext:")).map(XpApm.MapNode::label).toList();
        assertEquals(8, hosts.size(), "the 8 busiest remote hosts: " + hosts);
        XpApm.MapNode more = o.nodes().stream().filter(n -> n.id().equals("ext-more:7:INTERNET")).findFirst().orElseThrow();
        assertEquals("2 other hosts", more.label());
        assertEquals("INTERNET", more.place());
        assertEquals(List.of("h9.example.com:11", "h10.example.com:10"), more.members().stream().map(m -> m.label() + ":" + m.calls()).toList());
        assertEquals(21L, o.edges().stream().filter(e -> e.to().equals("ext-more:7:INTERNET")).findFirst().orElseThrow().calls());
        assertEquals("AWS", aws.place());
        assertTrue(o.nodes().stream().filter(n -> n.id().startsWith("ext:")).allMatch(n -> "INTERNET".equals(n.place())), String.valueOf(o.nodes()));
    }

    @Test
    void databaseCallsRecordedTheWrongWayRoundJoinTheCallersRealDatabase() {
        // As on UAT: xamops-service's SQL to 10.30.21.26 is answered by the postgres service; 3,754 calls on pooled
        // connections came with their ends reversed (an empty peer at ingest) and must not become a second database.
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("c.service AS caller")) {
                return List.of(row("caller", "xamops-service", "callee", "postgres", "via", "10.30.21.26", "n_calls", 161_360L, "n_errors", 0L, "p95", 2.0));
            }
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                return List.of(
                        row("service", "xamops-service", "kind", "CLIENT", "db_system", "postgresql", "peer", "10.30.21.26", "n_calls", 161_508L, "n_errors", 0L, "p95", 2.0),
                        row("service", "xamops-service", "kind", "CLIENT", "db_system", "postgresql", "peer", "", "n_calls", 3754L, "n_errors", 0L, "p95", 1.0),
                        row("service", "media-ops-service", "kind", "CLIENT", "db_system", "postgresql", "peer", "", "n_calls", 23L, "n_errors", 0L, "p95", 1.0),
                        row("service", "media-ops-service", "kind", "CLIENT", "db_system", "postgresql", "peer", "10.0.0.9", "n_calls", 134L, "n_errors", 0L, "p95", 1.0),
                        row("service", "billops-service", "kind", "CLIENT", "db_system", "mysql", "peer", "", "n_calls", 7L, "n_errors", 0L, "p95", 1.0));
            }
            if (sql.contains("GROUP BY service ORDER BY")) {
                return List.of(row("service", "xamops-service", "n_calls", 470L, "n_errors", 0L, "t_ms", 9.0, "mx_ms", 1.0, "p50", 1.0, "p95", 1.0, "p99", 1.0, "n_hosts", 1L, "last_min", 1_800_000_000L));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);
        Map<String, Long> edges = o.edges().stream().collect(Collectors.toMap(e -> e.from() + ">" + e.to(), XpApm.MapEdge::calls));
        assertEquals(165_114L, edges.get("svc:7:xamops-service>svc:7:postgres"), "the joined calls plus the reversed ones");
        assertEquals(157L, edges.get("svc:7:media-ops-service>db:7:postgresql:10.0.0.9"), "media-ops' reversed calls join its own database");
        assertEquals(List.of("db:7:mysql:", "db:7:postgresql:10.0.0.9"),
                o.nodes().stream().filter(n -> "DATABASE".equals(n.kind())).map(XpApm.MapNode::id).sorted().toList(), "no database invented from a caller's own address");
        assertEquals("mysql (address not seen)", o.nodes().stream().filter(n -> n.id().equals("db:7:mysql:")).findFirst().orElseThrow().label(),
                "with nothing to join, it says the address was not seen");
    }

    @Test
    void refusedConnectionsToAServicesBareAddressAreThatServicesFailures() {
        // As on UAT during a redeploy: api-gateway reaches xamops-service as uat.xamops.com:8080; while it restarted,
        // 103 connection attempts to its container address 192.168.176.5:8080 failed with nothing answering them.
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("c.service AS caller")) {
                return List.of(
                        row("caller", "api-gateway", "callee", "xamops-service", "via", "uat.xamops.com", "via_port", "8080", "n_calls", 4628L, "n_errors", 2L, "p95", 140.0),
                        row("caller", "api-gateway", "callee", "frontend-app", "via", "uat.xamops.com", "via_port", "80", "n_calls", 191L, "n_errors", 0L, "p95", 1.0));
            }
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                return List.of(
                        row("service", "api-gateway", "kind", "CLIENT", "db_system", "", "peer", "uat.xamops.com", "n_calls", 4819L, "n_errors", 2L, "p95", 140.0),
                        row("service", "api-gateway", "kind", "CLIENT", "db_system", "", "peer", "192.168.176.5", "n_calls", 103L, "n_errors", 103L, "p95", 1.0),
                        row("service", "api-gateway", "kind", "CLIENT", "db_system", "", "peer", "203.0.113.9", "n_calls", 4L, "n_errors", 0L, "p95", 9.0));
            }
            if (sql.contains("any(attrs['server.port']) AS port")) {
                return List.of(row("service", "api-gateway", "peer", "192.168.176.5", "port", "8080"), row("service", "api-gateway", "peer", "203.0.113.9", "port", "443"));
            }
            if (sql.contains("GROUP BY service ORDER BY")) {
                return List.of(row("service", "api-gateway", "n_calls", 4900L, "n_errors", 105L, "t_ms", 9.0, "mx_ms", 1.0, "p50", 1.0, "p95", 1.0, "p99", 1.0, "n_hosts", 1L, "last_min", 1_800_000_000L));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);
        XpApm.MapEdge toXamops = o.edges().stream().filter(e -> e.to().equals("svc:7:xamops-service")).findFirst().orElseThrow();
        assertEquals(4731L, toXamops.calls());
        assertEquals(105L, toXamops.errors(), "the refused connections are xamops-service's failures");
        assertTrue(o.nodes().stream().noneMatch(n -> n.label().equals("192.168.176.5")), "not an outside host");
        assertTrue(o.nodes().stream().anyMatch(n -> n.label().equals("203.0.113.9")), "an address on a port no service answers stays an outside host");
    }

    @Test
    void longRangesSampleTheJoinByTraceAndSaySo() {
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(mapData(), seen));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(24 * 3600), TO);
        XpApm.MapEdge webApi = o.edges().stream().filter(e -> e.to().equals("svc:7:api")).findFirst().orElseThrow();
        assertEquals(4000L, webApi.calls(), "24 h: one trace in 4, scaled back up");
        assertFalse(webApi.measured());
        assertTrue(o.edges().stream().filter(e -> e.to().startsWith("db:")).allMatch(XpApm.MapEdge::measured), "calls out are exact");
        assertTrue(o.mapSampled());
        assertTrue(o.notes().get(0).contains("one trace in 4"), o.notes().get(0));
        ScopedSql join = seen.stream().filter(q -> q.sql().contains("c.service AS caller")).findFirst().orElseThrow();
        assertEquals(2, join.sql().split("cityHash64\\(trace_id\\) % \\? = 0", -1).length - 1, "both sides keep the same traces");
    }

    @Test
    void noSpansSaysHowToSendThem() {
        ApmQueryService svc = new ApmQueryService(scopes, executor(sql -> List.of(), new ArrayList<>()));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);
        assertTrue(o.services().isEmpty());
        assertTrue(o.notes().get(0).startsWith("No spans in this range."), o.notes().get(0));
    }

    @Test
    void aServicePageSplitsEndpointsFromCallsOutAndSharesTimeAcrossItsRequests() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("GROUP BY entry, held, kind, name, db_system, peer")) {
                return List.of(
                        row("entry", 1L, "kind", "SERVER", "name", "GET /api/dashboard", "db_system", "", "peer", "", "n_calls", 100L, "n_errors", 5L, "t_ms", 6000.0, "mx_ms", 900.0, "p50", 40.0, "p95", 200.0, "p99", 500.0),
                        row("entry", 1L, "kind", "INTERNAL", "name", "CostSync.run", "db_system", "", "peer", "", "n_calls", 2L, "n_errors", 0L, "t_ms", 2000.0, "mx_ms", 1100.0, "p50", 1000.0, "p95", 1100.0, "p99", 1100.0),
                        row("entry", 0L, "kind", "CLIENT", "name", "SELECT xamops.cost_data", "db_system", "postgresql", "peer", "db", "n_calls", 300L, "n_errors", 0L, "t_ms", 4000.0, "mx_ms", 300.0, "p50", 10.0, "p95", 40.0, "p99", 90.0),
                        row("entry", 0L, "kind", "INTERNAL", "name", "DashboardController.get", "db_system", "", "peer", "", "n_calls", 100L, "n_errors", 0L, "t_ms", 5000.0, "mx_ms", 800.0, "p50", 30.0, "p95", 180.0, "p99", 400.0),
                        // A SockJS poll: held open by design, so it is listed last and takes no share of the service's time.
                        row("entry", 1L, "held", 1L, "kind", "SERVER", "name", "POST /xamops-ws/{id}/{id}/xhr", "db_system", "", "peer", "", "n_calls", 40L, "n_errors", 0L, "t_ms", 1_000_000.0, "mx_ms", 25000.0, "p50", 25000.0, "p95", 25000.0, "p99", 25000.0),
                        // Its own health check over loopback: listed, but not one of its requests.
                        row("entry", 1L, "held", 2L, "kind", "SERVER", "name", "GET /health", "db_system", "", "peer", "", "n_calls", 120L, "n_errors", 0L, "t_ms", 60.0, "mx_ms", 2.0, "p50", 0.5, "p95", 1.0, "p99", 2.0));
            }
            if (sql.contains("AS t, sum(calls)")) {
                return List.of(row("t", 1_800_000_000L, "n_calls", 30L, "n_errors", 3L, "p50", 40.0, "p95", 200.0, "p99", 500.0));
            }
            if (sql.contains("GROUP BY instance_id")) {
                return List.of(row("instance_id", "i-1", "n_calls", 102L, "n_errors", 5L));
            }
            if (sql.contains("GROUP BY service ORDER BY")) {
                return List.of(row("service", "web", "n_calls", 102L, "n_errors", 5L, "t_ms", 8000.0, "mx_ms", 1100.0, "p50", 40.0, "p95", 200.0, "p99", 900.0, "n_hosts", 1L, "last_min", 1_800_000_000L));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.ServiceDetail d = svc.service(user, ACCOUNT, "web", TO.minusSeconds(3600), TO, List.of());
        assertEquals(List.of("GET /api/dashboard", "CostSync.run", "POST /xamops-ws/{id}/{id}/xhr", "GET /health"), d.endpoints().stream().map(XpApm.Operation::name).toList(),
                "requests and jobs, then what is held open or from itself");
        assertTrue(d.endpoints().get(2).held());
        assertFalse(d.endpoints().get(2).fromItself());
        assertTrue(d.endpoints().get(3).held());
        assertTrue(d.endpoints().get(3).fromItself());
        assertEquals(0.0, d.endpoints().get(2).timeSharePct(), "waiting held open is not work");
        assertEquals(75.0, d.endpoints().get(0).timeSharePct(), "6 of the 8 s spent in requests and jobs");
        assertEquals(List.of("SELECT xamops.cost_data"), d.callsOut().stream().map(XpApm.Operation::name).toList(), "inner work is not a call out");
        assertEquals(50.0, d.callsOut().get(0).timeSharePct());
        assertEquals(60, d.stepSec());
        assertEquals(30.0, d.series().get(0).perMinute());
        assertEquals(1_800_000_000_000L, d.series().get(0).t());
        assertEquals("i-1", d.hosts().get(0).instanceId());
    }

    @Test
    void aSelectedServiceConnectionListsTheCalleeEndpointsItActuallyReached() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("s.name AS request")) {
                return List.of(
                        row("request", "GET /api/orders/{id}", "n_calls", 18L, "n_errors", 1L, "codes", List.of(200, 500),
                                "p50", 12.0, "p95", 81.0, "last_ms", 1_795_700_000_000L,
                                "ex_trace", "35963a666f85cb82c71da27937809818", "ex_ms", 1_795_700_000_000L, "ex_failed", 1L),
                        row("request", "POST /api/orders", "n_calls", 7L, "n_errors", 0L, "codes", List.of(201),
                                "p50", 21.0, "p95", 55.0, "last_ms", 1_795_699_000_000L,
                                "ex_trace", "45963a666f85cb82c71da27937809818", "ex_ms", 1_795_699_000_000L, "ex_failed", 0L));
            }
            return List.of();
        };
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        XpApm.ServiceCalls detail = svc.serviceCalls(user, ACCOUNT, "api-gateway", "orders-api", TO.minusSeconds(3600), TO);

        assertEquals("api-gateway", detail.caller());
        assertEquals("orders-api", detail.callee());
        assertEquals(List.of("GET /api/orders/{id}", "POST /api/orders"), detail.calls().stream().map(XpApm.ServiceCall::request).toList());
        assertEquals(List.of(200, 500), detail.calls().get(0).statusCodes());
        assertTrue(detail.calls().get(0).exampleFailed());
        assertEquals(81.0, detail.calls().get(0).p95Ms());
        ScopedSql query = seen.stream().filter(q -> q.sql().contains("s.name AS request")).findFirst().orElseThrow();
        assertTrue(query.params().containsAll(List.of("api-gateway", "orders-api")), String.valueOf(query.params()));
        assertEquals(List.of(ACCOUNT), query.tenantIds());
    }

    @Test
    void aTraceIsAssembledInStartOrderWithItsOrphansAndContainerNames() {
        String cid = "ab".repeat(32);
        Function<String, List<Map<String, Object>>> data = sql -> sql.contains("AND trace_id = ?") ? List.of(
                span("aaaaaaaaaaaaaaa1", "", "web", "GET /api/dashboard", "SERVER", 1_800_000_000_000_000L, 412_000_000L, "ERROR", cid),
                span("aaaaaaaaaaaaaaa2", "aaaaaaaaaaaaaaa1", "web", "SELECT x", "CLIENT", 1_800_000_000_010_000L, 360_000_000L, "UNSET", cid),
                span("bbbbbbbbbbbbbbb1", "fffffffffffffff9", "api", "GET /x", "SERVER", 1_800_000_000_100_000L, 50_000_000L, "OK", "")) : List.of();
        ContainerNameService names = mock(ContainerNameService.class);
        when(names.names(anyLong())).thenReturn(Map.of(cid, "xamops-service"));
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        svc.setContainerNames(names);
        XpApm.Trace t = svc.trace(user, ACCOUNT, "0123456789abcdef0123456789abcdef", TO);
        assertEquals(3, t.spans().size());
        assertEquals(2, t.services());
        assertEquals(1, t.errors());
        assertEquals(412.0, t.durationMs());
        assertEquals(10.0, t.spans().get(1).startMs(), 1e-9);
        assertEquals("xamops-service", t.spans().get(0).containerName());
        assertNull(t.spans().get(0).parentSpanId());
        assertNull(t.spans().get(2).containerId());
        assertTrue(t.notes().get(0).startsWith("1 span's parent was not received"), t.notes().get(0));
        assertFalse(t.truncated());
    }

    @Test
    void anUnknownLatencyNeverBreaksTheMap() {
        // A line whose calls were all held open has no latency; merging it with one that has must not throw (it did on 24 h).
        assertNull(ApmQueryService.max(null, null));
        assertEquals(5.0, ApmQueryService.max(null, 5.0));
        assertEquals(5.0, ApmQueryService.max(5.0, null));
        assertEquals(7.0, ApmQueryService.max(5.0, 7.0));
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("c.service AS caller")) {
                Map<String, Object> held = row("caller", "web", "callee", "api", "via", "api", "via_port", "8080", "n_calls", 10L, "n_errors", 0L);
                held.put("p95", Double.NaN); // every call held open: no latency
                return List.of(held, row("caller", "web", "callee", "api", "via", "api", "via_port", "8081", "n_calls", 5L, "n_errors", 0L, "p95", 12.0),
                        row("caller", "web", "callee", "api", "via", "api", "via_port", "8082", "n_calls", 5L, "n_errors", 0L, "p95", 0.0));
            }
            return sql.contains("GROUP BY service ORDER BY") ? services() : List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.MapEdge e = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO).edges().get(0);
        assertEquals(20L, e.calls());
        assertEquals(12.0, e.p95Ms());
    }

    @Test
    void anOutsideAddressSaysWhatWasCalledAndNamesAnAzureIp() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("AS ex_trace")) {
                return List.of(row("service", "xamops-service", "request", "GET /subscriptions/{id}/providers/Microsoft.Security/assessments",
                        "n_calls", 4L, "n_failed", 0L, "n_noresp", 4L, "codes", List.of(0), "p50", 12100.0, "p95", 17300.0, "last_ms", 1_795_700_000_000L,
                        "ex_trace", "35963a666f85cb82c71da27937809818", "ex_ms", 1_795_700_000_000L, "ex_failed", 0L),
                        row("service", "xamops-service", "request", "GET /subscriptions/{id}/providers/Microsoft.Web/sites", "n_calls", 2L, "n_failed", 2L,
                        "n_noresp", 0L, "codes", List.of(499), "p50", 65600.0, "p95", 66200.0, "last_ms", 1_795_700_001_000L,
                        "ex_trace", "45963a666f85cb82c71da27937809818", "ex_ms", 1_795_700_001_000L, "ex_failed", 1L));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.PeerCalls p = svc.peerCalls(user, ACCOUNT, TO.minusSeconds(86_400), TO, List.of("4.150.240.10"));
        assertEquals("Azure Resource Manager", p.recognized());
        assertEquals(2, p.calls().size());
        assertEquals(4L, p.calls().get(0).noResponse());
        assertEquals(List.of(), p.calls().get(0).statusCodes(), "status 0 is no status");
        assertEquals(List.of(499), p.calls().get(1).statusCodes());
        assertTrue(p.calls().get(1).exampleFailed());
        assertEquals(Instant.ofEpochMilli(1_795_700_001_000L), p.calls().get(1).lastSeen());

        Function<String, List<Map<String, Object>>> map = sql -> {
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                return List.of(row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "4.150.240.10", "n_calls", 34L, "n_errors", 6L, "p95", 66000.0));
            }
            if (sql.contains("groupUniqArray(5)")) {
                return List.of(row("peer", "4.150.240.10", "paths", List.of("/subscriptions/904f8213-cabb-4591-b6e4-2cb80ac93158/providers/Microsoft.Web/sites")));
            }
            return sql.contains("GROUP BY service ORDER BY") ? services() : List.of();
        };
        ApmQueryService svc2 = new ApmQueryService(scopes, executor(map, new ArrayList<>()));
        assertEquals("Azure Resource Manager · 4.150.240.10", svc2.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO).nodes().stream()
                .filter(n -> n.id().equals("ext:7:4.150.240.10")).findFirst().orElseThrow().label());
    }

    /** DNS answers the agents saw: which name each address was looked up as, newest first per address. */
    private static List<Map<String, Object>> dnsRows(String sql) {
        if (sql.contains("FROM xp_dns_names") && sql.contains("GROUP BY ip, name")) {
            return List.of(
                    row("ip", "10.30.1.5", "name", "xamops.cluster-c1.ap-south-1.rds.amazonaws.com", "seen_ms", 2L, "n_hosts", 1L),
                    row("ip", "10.30.21.26", "name", "ip-10-30-21-26.ap-south-1.compute.internal", "seen_ms", 2L, "n_hosts", 1L),
                    row("ip", "100.48.178.241", "name", "api.upwind.io", "seen_ms", 2L, "n_hosts", 1L),
                    row("ip", "104.18.1.1", "name", "api.stripe.com", "seen_ms", 3L, "n_hosts", 1L),
                    row("ip", "104.18.1.1", "name", "files.stripe.com", "seen_ms", 1L, "n_hosts", 1L),
                    row("ip", "3.213.224.246", "name", "api.upwind.io", "seen_ms", 2L, "n_hosts", 2L),
                    row("ip", "52.94.0.10", "name", "sts.ap-south-1.amazonaws.com", "seen_ms", 2L, "n_hosts", 1L));
        }
        if (sql.contains("FROM xp_dns_names") && sql.contains("GROUP BY name, ip")) {
            return List.of(row("name", "api.upwind.io", "ip", "3.213.224.246", "seen_ms", 2L),
                    row("name", "api.upwind.io", "ip", "100.48.178.241", "seen_ms", 1L));
        }
        return null;
    }

    @Test
    void bareIpsAreDrawnAsTheNamesTheirHostsLookedThemUpAs() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            List<Map<String, Object>> dns = dnsRows(sql);
            if (dns != null) {
                return dns;
            }
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                return List.of(
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "3.213.224.246", "n_calls", 120L, "n_errors", 120L, "p95", 50.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "100.48.178.241", "n_calls", 80L, "n_errors", 80L, "p95", 60.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "api.upwind.io", "n_calls", 5L, "n_errors", 0L, "p95", 40.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "52.94.0.10", "n_calls", 6L, "n_errors", 6L, "p95", 30.0),
                        row("service", "api", "kind", "CLIENT", "db_system", "postgresql", "peer", "10.30.1.5", "n_calls", 300L, "n_errors", 0L, "p95", 4.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "104.18.1.1", "n_calls", 10L, "n_errors", 0L, "p95", 90.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "8.8.4.4", "n_calls", 1L, "n_errors", 0L, "p95", 9.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "10.30.21.26", "n_calls", 4L, "n_errors", 0L, "p95", 2.0));
            }
            return sql.contains("GROUP BY service ORDER BY") ? services() : List.of();
        };
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);
        Map<String, XpApm.MapNode> nodes = o.nodes().stream().collect(Collectors.toMap(XpApm.MapNode::id, n -> n));

        // One card for the API, whichever address it answered at, with the addresses listed (busiest first).
        XpApm.MapNode upwind = nodes.get("ext:7:api.upwind.io");
        assertEquals("api.upwind.io", upwind.label());
        assertEquals(List.of("3.213.224.246", "100.48.178.241", "api.upwind.io"), upwind.members().stream().map(XpApm.Member::label).toList());
        assertFalse(nodes.containsKey("ext:7:3.213.224.246"));
        XpApm.MapEdge toUpwind = o.edges().stream().filter(e -> e.to().equals("ext:7:api.upwind.io")).findFirst().orElseThrow();
        assertEquals(205L, toUpwind.calls());
        assertEquals(200L, toUpwind.errors());
        // An AWS endpoint reached by IP is an AWS API like the others.
        assertTrue(nodes.get("aws:7").members().stream().anyMatch(m -> m.label().startsWith("sts")), String.valueOf(nodes.get("aws:7").members()));
        assertFalse(nodes.containsKey("ext:7:52.94.0.10"));
        // A database reached by IP keeps its node (other calls join it by address) but shows its host name.
        assertEquals("postgresql on xamops.cluster-c1.ap-south-1.rds.amazonaws.com", nodes.get("db:7:postgresql:10.30.1.5").label());
        // A shared address that answered to two names says so.
        assertEquals("api.stripe.com (or files.stripe.com)", nodes.get("ext:7:api.stripe.com").label());
        // No answer seen: the address, as before.
        assertEquals("8.8.4.4", nodes.get("ext:7:8.8.4.4").label());
        // EC2's own host name only restates the address: the address it stays.
        assertEquals("10.30.21.26", nodes.get("ext:7:10.30.21.26").label());
        ScopedSql lookup = seen.stream().filter(q -> q.sql().contains("FROM xp_dns_names")).findFirst().orElseThrow();
        assertEquals(ACCOUNT, lookup.params().get(0), "the lookup is the tenant's own");
        assertFalse(lookup.params().contains("api.upwind.io"), "only addresses are looked up");

        // The calls panel of a named API reads the calls made by name and at each address it was looked up to.
        seen.clear();
        svc.peerCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, List.of("api.upwind.io"));
        ScopedSql calls = seen.stream().filter(q -> q.sql().contains("AS ex_trace")).findFirst().orElseThrow();
        assertTrue(calls.params().containsAll(List.of("api.upwind.io", "3.213.224.246", "100.48.178.241")), String.valueOf(calls.params()));
    }

    @Test
    void aServicesCallsOutAndATracesSpansNameTheAddressesTheyReached() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            List<Map<String, Object>> dns = dnsRows(sql);
            if (dns != null) {
                return dns;
            }
            if (sql.contains("GROUP BY entry, held, kind, name, db_system, peer")) {
                return List.of(row("entry", 0L, "kind", "CLIENT", "name", "POST /oauth/token", "db_system", "", "peer", "3.213.224.246", "n_calls", 10L,
                        "n_errors", 10L, "t_ms", 100.0, "mx_ms", 20.0, "p50", 10.0, "p95", 15.0, "p99", 20.0));
            }
            if (sql.contains("AND trace_id = ?")) {
                Map<String, Object> s1 = span("aaaaaaaaaaaaaaa1", "", "upwind-agent", "POST /oauth/token", "CLIENT", 1_800_000_000_000_000L, 1_000_000L, "ERROR", "");
                s1.put("peer", "3.213.224.246");
                return List.of(s1);
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        assertEquals("api.upwind.io (3.213.224.246)", svc.service(user, ACCOUNT, "web", TO.minusSeconds(3600), TO, List.of()).callsOut().get(0).peer());
        assertEquals("api.upwind.io (3.213.224.246)", svc.trace(user, ACCOUNT, "0123456789abcdef0123456789abcdef", TO).spans().get(0).peer());
    }

    @Test
    void aServicePageComparesWithYesterdayAndLastWeekAndListsTheLongTailAsOneRow() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("GROUP BY entry, held, kind, f_name")) {
                return List.of(
                        row("entry", 1L, "held", 0L, "kind", "SERVER", "name", "GET /api/reports", "db_system", "", "peer", "", "other", 0L, "n_folded", 1L,
                                "n_calls", 100L, "n_errors", 1L, "t_ms", 9000.0, "mx_ms", 900.0, "p50", 40.0, "p95", 246.0, "p99", 500.0),
                        row("entry", 1L, "held", 0L, "kind", "SERVER", "name", "", "db_system", "", "peer", "", "other", 1L, "n_folded", 37L,
                                "n_calls", 50L, "n_errors", 0L, "t_ms", 1000.0, "mx_ms", 90.0, "p50", 10.0, "p95", 30.0, "p99", 60.0),
                        row("entry", 0L, "held", 0L, "kind", "CLIENT", "name", "", "db_system", "", "peer", "", "other", 1L, "n_folded", 12L,
                                "n_calls", 20L, "n_errors", 2L, "t_ms", 100.0, "mx_ms", 9.0, "p50", 2.0, "p95", 5.0, "p99", 9.0));
            }
            if (sql.contains("AND entry = 1 AND held = 0 AND service = ?") && sql.contains("GROUP BY service")) {
                return List.of(row("service", "web", "n_calls", 150L, "n_errors", 1L, "t_ms", 10000.0, "mx_ms", 900.0, "p50", 30.0, "p95", 200.0, "p99", 450.0,
                        "n_hosts", 1L, "last_min", 1_800_000_000L));
            }
            return List.of();
        };
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        Instant from = TO.minusSeconds(3600);
        XpApm.ServiceDetail d = svc.service(user, ACCOUNT, "web", from, TO, List.of());

        assertEquals(List.of("GET /api/reports", "37 more endpoints (fewest by time, together)"), d.endpoints().stream().map(XpApm.Operation::name).toList());
        assertEquals(37, d.endpoints().get(1).folded());
        assertEquals(0, d.endpoints().get(0).folded());
        assertEquals(90.0, d.endpoints().get(0).timeSharePct(), "the folded endpoints' time still counts: 9 of 10 s");
        assertEquals("12 more calls (fewest by time, together)", d.callsOut().get(0).name());
        assertEquals(150L, d.summary().calls());

        assertEquals(List.of("yesterday", "last week"), d.comparisons().stream().map(XpApm.Comparison::label).toList());
        XpApm.Comparison y = d.comparisons().get(0);
        assertEquals(86_400L, y.offsetSec());
        assertEquals(from.minusSeconds(86_400), y.from());
        assertEquals(TO.minusSeconds(86_400), y.to());
        assertEquals(150L, y.summary().calls());
        assertEquals(2, y.endpoints().size(), "endpoints only, not calls out");
        assertEquals(from.minusSeconds(7 * 86_400), d.comparisons().get(1).from());
        assertTrue(seen.stream().anyMatch(q -> q.params().contains(from.minusSeconds(7 * 86_400).getEpochSecond())), "last week's window was read");

        assertEquals(List.of("last week"), svc.service(user, ACCOUNT, "web", TO.minusSeconds(2 * 86_400), TO, List.of()).comparisons().stream()
                .map(XpApm.Comparison::label).toList(), "two days compare only with last week");
        assertTrue(svc.service(user, ACCOUNT, "web", TO.minusSeconds(8 * 86_400), TO, List.of()).comparisons().isEmpty(), "longer ranges compare with nothing");
    }

    @Test
    void aStoppedServerOfTheAccountIsAnOutsideServiceByItsNameAndTheLongTailIsSaid() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("GROUP BY service, f_kind")) {
                return List.of(
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "10.1.11.163", "other", 0L, "n_calls", 26L, "n_errors", 26L, "p95", 3.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "postgresql", "peer", "10.1.10.124", "other", 0L, "n_calls", 900L, "n_errors", 0L, "p95", 2.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "10.1.12.5", "other", 0L, "n_calls", 4L, "n_errors", 4L, "p95", 1.0),
                        row("service", "web", "kind", "", "db_system", "", "peer", "", "other", 1L, "n_folded", 51L, "n_calls", 99L, "n_errors", 0L, "p95", 1.0));
            }
            return sql.contains("GROUP BY service ORDER BY") ? services() : List.of();
        };
        PrivateAddressNames owners = mock(PrivateAddressNames.class);
        when(owners.owners(org.mockito.ArgumentMatchers.eq(ACCOUNT), org.mockito.ArgumentMatchers.anyCollection())).thenReturn(Map.of(
                "10.1.11.163", new PrivateAddressNames.Owner("XamOps-Prod-OpenObserve", "stopped", "i-008a7bafc0d8cb464", false),
                "10.1.10.124", new PrivateAddressNames.Owner("xamops-prod-app", "running", "i-0app", true),
                "10.1.12.5", new PrivateAddressNames.Owner("xamops-prod-worker", "running", "i-0wrk", true)));
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        svc.setAddressNames(owners);
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);

        XpApm.MapNode stopped = o.nodes().stream().filter(n -> n.id().equals("ext:7:XamOps-Prod-OpenObserve")).findFirst().orElseThrow();
        assertEquals("XamOps-Prod-OpenObserve (stopped)", stopped.label());
        assertEquals("EXTERNAL", stopped.kind());
        assertTrue(stopped.note().contains("i-008a7bafc0d8cb464") && stopped.note().contains("stopped"), stopped.note());
        assertEquals(List.of("10.1.11.163"), stopped.members().stream().map(XpApm.Member::label).toList(), "reached at its address");
        assertEquals(26L, o.edges().stream().filter(e -> e.to().equals(stopped.id())).findFirst().orElseThrow().errors());
        assertTrue(o.nodes().stream().anyMatch(n -> n.kind().equals("DATABASE") && n.label().equals("postgresql on xamops-prod-app")),
                "a database is named after the server it runs on: " + o.nodes());
        assertTrue(o.nodes().stream().anyMatch(n -> n.id().equals("ext:7:10.1.12.5")), "a reporting server stays an address there, as in the alerts");
        assertTrue(o.notes().stream().anyMatch(n -> n.contains("web also called 51 more destinations (99 calls)")), String.valueOf(o.notes()));
    }

    /** Callers the way xp_span_callers_1m returns them, for web and api (and for a service the map does not list). */
    private static Function<String, List<Map<String, Object>>> withCallers(List<Map<String, Object>> callers, long firstMin) {
        Function<String, List<Map<String, Object>>> base = mapData();
        return sql -> {
            if (sql.contains("FROM xp_span_callers_1m") && sql.contains("GROUP BY service, caller")) {
                return callers;
            }
            if (sql.contains("FROM xp_span_callers_1m") && sql.contains("min(minute)")) {
                return List.of(row("first_min", firstMin, "n_rows", firstMin > 0 ? 10L : 0L));
            }
            return base.apply(sql);
        };
    }

    @Test
    void entryPointsAreWhatSentTheRequestsNamedFromTheAccountsNetworkOneCardPerOwner() {
        List<Map<String, Object>> callers = List.of(
                row("service", "web", "caller", "10.1.1.10", "n_calls", 700L, "n_errors", 7L, "p95", 210.0),
                row("service", "web", "caller", "10.1.2.10", "n_calls", 300L, "n_errors", 0L, "p95", 250.0), // the same load balancer, another zone
                row("service", "web", "caller", "internet", "n_calls", 150L, "n_errors", 0L, "p95", 90.0),
                row("service", "api", "caller", "10.1.10.136", "n_calls", 40L, "n_errors", 0L, "p95", 9.0),
                row("service", "api", "caller", "172.17.0.1", "n_calls", 30L, "n_errors", 3L, "p95", 4.0),
                row("service", "api", "caller", "job", "n_calls", 12L, "n_errors", 0L, "p95", 1500.0),
                row("service", "api", "caller", "queue:kafka", "n_calls", 9L, "n_errors", 0L, "p95", 3.0),
                row("service", "api", "caller", "", "n_calls", 5L, "n_errors", 0L, "p95", 2.0),
                row("service", "gone", "caller", "internet", "n_calls", 99L, "n_errors", 0L, "p95", 1.0));
        PrivateAddressNames owners = mock(PrivateAddressNames.class);
        when(owners.owners(org.mockito.ArgumentMatchers.eq(ACCOUNT), org.mockito.ArgumentMatchers.anyCollection())).thenReturn(Map.of(
                "10.1.1.10", new PrivateAddressNames.Owner("xamops-prod-alb", null, null, false, true),
                "10.1.2.10", new PrivateAddressNames.Owner("xamops-prod-alb", null, null, false, true),
                "10.1.10.136", new PrivateAddressNames.Owner("xamops-prod-app-10jun", "running", "i-0876d62ee4951df93", true)));
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(withCallers(callers, TO.minusSeconds(7200).getEpochSecond()), seen));
        svc.setAddressNames(owners);
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);

        Map<String, XpApm.MapNode> in = o.nodes().stream().filter(n -> n.kind().equals("ENTRY")).collect(Collectors.toMap(XpApm.MapNode::id, n -> n));
        assertEquals(Set.of("in:7:own:xamops-prod-alb", "in:7:internet", "in:7:own:xamops-prod-app-10jun", "in:7:addr:172.17.0.1", "in:7:job",
                "in:7:queue:kafka", "in:7:unrecorded"), in.keySet(), "nothing for a service the map does not list");
        XpApm.MapNode alb = in.get("in:7:own:xamops-prod-alb");
        assertEquals("xamops-prod-alb", alb.label());
        assertEquals("LOAD_BALANCER", alb.place());
        assertTrue(alb.note().startsWith("Load balancer"), alb.note());
        assertEquals(List.of("10.1.1.10:700", "10.1.2.10:300"), alb.members().stream().map(m -> m.label() + ":" + m.calls()).toList(), "the addresses it sent from");
        XpApm.MapEdge albToWeb = o.edges().stream().filter(e -> e.from().equals(alb.id())).findFirst().orElseThrow();
        assertEquals("svc:7:web", albToWeb.to());
        assertEquals(1000L, albToWeb.calls(), "one line per owner and service: its addresses' requests added");
        assertEquals(7L, albToWeb.errors());
        assertEquals(250.0, albToWeb.p95Ms(), "the worst p95 of its addresses");
        assertTrue(albToWeb.measured());
        assertEquals("NETWORK", in.get("in:7:own:xamops-prod-app-10jun").place());
        assertTrue(in.get("in:7:own:xamops-prod-app-10jun").note().contains("i-0876d62ee4951df93"));
        assertEquals("172.17.0.1", in.get("in:7:addr:172.17.0.1").label(), "an address nothing names stays as it is");
        assertEquals("NETWORK", in.get("in:7:addr:172.17.0.1").place());
        assertEquals(Map.of("in:7:internet", "INTERNET", "in:7:job", "JOB", "in:7:queue:kafka", "QUEUE", "in:7:unrecorded", "UNRECORDED"),
                Map.of("in:7:internet", in.get("in:7:internet").place(), "in:7:job", in.get("in:7:job").place(),
                        "in:7:queue:kafka", in.get("in:7:queue:kafka").place(), "in:7:unrecorded", in.get("in:7:unrecorded").place()));
        assertEquals(List.of("Internet", "Jobs and timers", "Messages from kafka", "Caller not recorded"),
                List.of(in.get("in:7:internet").label(), in.get("in:7:job").label(), in.get("in:7:queue:kafka").label(), in.get("in:7:unrecorded").label()));
        assertTrue(o.notes().isEmpty(), "callers were recorded from before the range: " + o.notes());
        // The remote hosts say where they are.
        assertEquals("INTERNET", o.nodes().stream().filter(n -> n.id().equals("ext:7:api.stripe.com")).findFirst().orElseThrow().place());
        assertNull(o.nodes().stream().filter(n -> n.id().equals("svc:7:web")).findFirst().orElseThrow().place());
        seen.forEach(q -> assertEquals(List.of(ACCOUNT), q.tenantIds()));
    }

    @Test
    void theQuietestEntryAddressesFoldAndARangeBeforeTheCallersWereRecordedSaysSo() {
        List<Map<String, Object>> callers = new ArrayList<>(List.of(row("service", "web", "caller", "internet", "n_calls", 5L, "n_errors", 0L, "p95", 1.0)));
        for (int i = 1; i <= ApmQueryService.MAX_ENTRY_POINTS + 3; i++) {
            callers.add(row("service", "web", "caller", "10.0.0." + i, "n_calls", 100L - i, "n_errors", 0L, "p95", 1.0));
        }
        long first = TO.minusSeconds(600).getEpochSecond();
        ApmQueryService svc = new ApmQueryService(scopes, executor(withCallers(callers, first), new ArrayList<>()));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);
        List<XpApm.MapNode> in = o.nodes().stream().filter(n -> n.kind().equals("ENTRY")).toList();
        XpApm.MapNode more = in.stream().filter(n -> n.id().equals("in-more:7")).findFirst().orElseThrow();
        assertEquals("3 other addresses", more.label(), "the quietest addresses beyond the busiest fold");
        assertEquals(List.of("10.0.0.9", "10.0.0.10", "10.0.0.11"), more.members().stream().map(XpApm.Member::label).toList());
        assertEquals(91L + 90 + 89, o.edges().stream().filter(e -> e.from().equals("in-more:7")).findFirst().orElseThrow().calls());
        assertTrue(in.stream().anyMatch(n -> n.id().equals("in:7:internet")), "the internet is never folded into addresses, however quiet");
        assertEquals(ApmQueryService.MAX_ENTRY_POINTS + 2, in.size(), "the busiest one by one, the internet, and the rest on one card");
        assertTrue(o.notes().stream().anyMatch(n -> n.startsWith("Entry points are counted from 26 Nov 2026, 09:50 UTC")), String.valueOf(o.notes()));
    }

    @Test
    void aStoreWithoutTheCallersTableDrawsNoEntryPointsAndSaysNothing() {
        Function<String, List<Map<String, Object>>> base = mapData();
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("xp_span_callers_1m")) {
                throw new IllegalStateException("Table xampulse.xp_span_callers_1m does not exist");
            }
            return base.apply(sql);
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);
        assertTrue(o.nodes().stream().noneMatch(n -> n.kind().equals("ENTRY")));
        assertTrue(o.notes().isEmpty(), String.valueOf(o.notes()));
        assertEquals(4, o.edges().size(), "the rest of the map as before");
    }

    @Test
    void aServicesChangesAreItsHostsChangesAndItsOwnContainers() {
        Function<String, List<Map<String, Object>>> data = sql -> sql.contains("SELECT instance_id, container_id, count() AS n FROM xp_spans")
                ? List.of(row("instance_id", "i-1", "container_id", "c-api", "n", 90L), row("instance_id", "i-2", "container_id", "", "n", 5L),
                        row("instance_id", "i-1", "container_id", "c-unnamed", "n", 1L))
                : List.of();
        ContainerNameService containers = mock(ContainerNameService.class);
        when(containers.names(ACCOUNT)).thenReturn(Map.of("c-api", "api", "c-db", "postgres"));
        com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService changes = mock(com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService.class);
        com.xammer.cloud.xampulse.dto.XpChange restart = new com.xammer.cloud.xampulse.dto.XpChange(TO.minusSeconds(600), "i-1", "RESTART", "Container api restarted",
                "", "AGENT", "api", null, false, List.of());
        when(changes.changesForService(org.mockito.ArgumentMatchers.eq(ACCOUNT), org.mockito.ArgumentMatchers.eq(List.of("i-1", "i-2")),
                org.mockito.ArgumentMatchers.eq(java.util.Set.of("api")), any(), any())).thenReturn(List.of(restart));
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        assertTrue(svc.serviceChanges(user, ACCOUNT, "api", TO.minusSeconds(3600), TO, List.of()).isEmpty(), "no change detection: no markers");
        svc.setContainerNames(containers);
        svc.setChanges(changes);
        assertEquals(List.of(restart), svc.serviceChanges(user, ACCOUNT, "api", TO.minusSeconds(3600), TO, List.of()));
    }

    /** An AWS service on the map opens like any outside host: what was asked of it, region by region, and why it failed. */
    @Test
    void anAwsServiceIsReadEndpointByEndpointForOneCallerOrAll() {
        List<ScopedSql> seen = new ArrayList<>(); // the fake executor records each statement before answering it
        Function<String, List<Map<String, Object>>> data = sql -> {
            List<Map<String, Object>> dns = dnsRows(sql);
            if (dns != null) {
                return dns;
            }
            if (sql.contains("GROUP BY service, f_kind")) {
                return List.of(
                        row("service", "xamops-service", "kind", "CLIENT", "db_system", "", "peer", "resource-explorer-2.eu-north-1.amazonaws.com", "other", 0L, "n_calls", 100L, "n_errors", 100L),
                        row("service", "xamops-service", "kind", "CLIENT", "db_system", "", "peer", "ec2.ap-south-1.amazonaws.com", "other", 0L, "n_calls", 50L, "n_errors", 0L),
                        row("service", "xamops-service", "kind", "CLIENT", "db_system", "", "peer", "resource-explorer-2.ap-south-1.amazonaws.com", "other", 0L, "n_calls", 40L, "n_errors", 0L),
                        row("service", "xamops-service", "kind", "CLIENT", "db_system", "", "peer", "52.94.0.10", "other", 0L, "n_calls", 30L, "n_errors", 30L),
                        row("service", "billops-service", "kind", "CLIENT", "db_system", "", "peer", "resource-explorer-2.us-east-1.amazonaws.com", "other", 0L, "n_calls", 5L, "n_errors", 0L),
                        row("service", "xamops-service", "kind", "", "db_system", "", "peer", "", "other", 1L, "n_folded", 3L, "n_calls", 3L, "n_errors", 0L));
            }
            if (sql.contains("GROUP BY service, peer, request")) {
                boolean sts = seen.get(seen.size() - 1).params().contains("52.94.0.10");
                return List.of(row("service", "xamops-service", "peer", sts ? "52.94.0.10" : "resource-explorer-2.eu-north-1.amazonaws.com",
                        "request", "POST /", "n_calls", 100L, "n_failed", 100L, "n_noresp", 0L, "codes", List.of(403L), "p50", 300.0, "p95", 900.0,
                        "last_ms", 1_800_000_000_000L, "ex_trace", "0123456789abcdef0123456789abcdef", "ex_ms", 1_800_000_000_000L, "ex_failed", 1L,
                        "ex_msg", "User is not authorized to perform: resource-explorer-2:Search"));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        XpApm.PeerCalls rx = svc.awsCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, "resource-explorer-2", "xamops-service");
        assertEquals(List.of("resource-explorer-2.eu-north-1.amazonaws.com", "resource-explorer-2.ap-south-1.amazonaws.com"), rx.peers(),
                "its endpoints, busiest first; not another caller's");
        assertEquals("AWS resource-explorer-2", rx.recognized());
        XpApm.PeerCall c = rx.calls().get(0);
        assertEquals("resource-explorer-2.eu-north-1.amazonaws.com", c.peer());
        assertEquals(List.of(403), c.statusCodes());
        assertEquals("User is not authorized to perform: resource-explorer-2:Search", c.errorMessage());
        assertEquals("0123456789abcdef0123456789abcdef", c.exampleTraceId());
        ScopedSql q = seen.stream().filter(x -> x.sql().contains("GROUP BY service, peer, request")).reduce((a, b) -> b).orElseThrow();
        assertTrue(q.params().contains("xamops-service") && q.params().contains("resource-explorer-2.ap-south-1.amazonaws.com"));

        assertEquals(3, svc.awsCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, "resource-explorer-2", null).peers().size(), "every caller's");
        XpApm.PeerCalls sts = svc.awsCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, "sts", "xamops-service");
        assertEquals(List.of("52.94.0.10"), sts.peers(), "an address its host looked up as an STS endpoint");
        assertEquals("sts.ap-south-1.amazonaws.com (52.94.0.10)", sts.calls().get(0).peer());
        assertTrue(svc.awsCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, "lambda", null).calls().isEmpty());
    }

    @Test
    void noDnsAnswersOrAFailedLookupLeavesTheAddresses() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("FROM xp_dns_names")) {
                throw new IllegalStateException("table missing");
            }
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                return List.of(row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "3.213.224.246", "n_calls", 3L, "n_errors", 0L, "p95", 5.0));
            }
            return sql.contains("GROUP BY service ORDER BY") ? services() : List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        assertTrue(svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO).nodes().stream().anyMatch(n -> n.id().equals("ext:7:3.213.224.246")));
        assertEquals(List.of("api.upwind.io"), svc.peerCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, List.of("api.upwind.io")).peers());
    }

    @Test
    void theLongTailFoldsByAddressWhateverTheCardSays() {
        Map<String, XpApm.MapNode> nodes = new LinkedHashMap<>();
        Map<String, XpApm.MapEdge> edges = new LinkedHashMap<>();
        for (int i = 0; i < ApmQueryService.MAX_REMOTE_HOSTS + 3; i++) {
            String id = "ext:7:h" + i + ".example.com";
            nodes.put(id, new XpApm.MapNode(id, "h" + i + ".example.com (or other.example.com)", "EXTERNAL", 7L, null, null, null, null));
            edges.put("svc:7:web>" + id, new XpApm.MapEdge("svc:7:web", id, 100L - i, 0L, 1.0, true));
        }
        nodes.put("ext:7:2603:1030:7::1", new XpApm.MapNode("ext:7:2603:1030:7::1", "2603:1030:7::1", "EXTERNAL", 7L, null, null, null, null));
        edges.put("svc:7:web>ext:7:2603:1030:7::1", new XpApm.MapEdge("svc:7:web", "ext:7:2603:1030:7::1", 1L, 0L, 1.0, true));
        Map<String, Map<String, ApmQueryService.Agg>> members = new LinkedHashMap<>();
        Map<String, String> places = new HashMap<>();
        nodes.keySet().forEach(id -> places.put(id, ApmPeers.placeOf(ApmQueryService.peerOfId(id))));
        ApmQueryService.foldLongTail(nodes, edges, members, places);
        assertTrue(members.get("ext-more:7:INTERNET").keySet().containsAll(List.of("h10.example.com", "2603:1030:7::1")), String.valueOf(members.get("ext-more:7:INTERNET").keySet()));
        assertEquals("2603:1030:7::1", ApmQueryService.peerOfId("ext:7:2603:1030:7::1"));
    }

    @Test
    void hostsOnlySystemProcessesCallTakeNoneOfTheApplicationsPlaces() {
        Map<String, XpApm.MapNode> nodes = new LinkedHashMap<>();
        Map<String, XpApm.MapEdge> edges = new LinkedHashMap<>();
        nodes.put("svc:7:web", new XpApm.MapNode("svc:7:web", "web", "SERVICE", 7L, "web", 1L, 0L, null, false, List.of()));
        nodes.put("svc:7:xampulse-agent", new XpApm.MapNode("svc:7:xampulse-agent", "xampulse-agent", "SERVICE", 7L, "xampulse-agent", 1L, 0L, null, true, List.of()));
        for (int i = 0; i < 5; i++) { // busy, but only the agent calls them
            String id = "ext:7:localhost:" + (13133 + i);
            nodes.put(id, new XpApm.MapNode(id, "localhost:" + (13133 + i), "EXTERNAL", 7L, null, null, null, null));
            edges.put("svc:7:xampulse-agent>" + id, new XpApm.MapEdge("svc:7:xampulse-agent", id, 1000L, 0L, 1.0, true));
        }
        for (int i = 0; i < ApmQueryService.MAX_REMOTE_HOSTS; i++) {
            String id = "ext:7:api" + i + ".example.com";
            nodes.put(id, new XpApm.MapNode(id, "api" + i + ".example.com", "EXTERNAL", 7L, null, null, null, null));
            edges.put("svc:7:web>" + id, new XpApm.MapEdge("svc:7:web", id, 10L - i, 0L, 1.0, true));
        }
        ApmQueryService.foldLongTail(nodes, edges, new LinkedHashMap<>(), new HashMap<>());
        assertTrue(nodes.keySet().stream().noneMatch(id -> id.startsWith("ext-more:")), "the app's 8 APIs each keep a card");
        assertTrue(nodes.containsKey("ext:7:localhost:13133"), "the agent's own endpoints stay, hidden with it by default");
    }

    @Test
    void anEndpointListsItsFailuresGroupedWhereItRanAndExampleRequests() {
        String cid = "ab".repeat(32);
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("FROM xp_span_stats_1m") && sql.contains("n_hosts")) {
                return List.of(row("n_calls", 200L, "n_errors", 8L, "t_ms", 9000.0, "mx_ms", 3100.0, "p50", 40.0, "p95", 690.0, "p99", 3050.0,
                        "n_hosts", 2L, "last_min", 1_799_999_940L));
            }
            if (sql.contains("FROM xp_span_stats_1m") && sql.contains(" AS t,")) {
                return List.of(row("t", 1_799_996_400L, "n_calls", 120L, "n_errors", 6L, "p50", 41.0, "p95", 700.0, "p99", 3000.0));
            }
            if (sql.contains("AS template")) {
                return List.of(row("ex_type", "com.stripe.exception.ApiConnectionException", "template", "Read timed out after # ms", "http_status", 502L,
                        "n", 6L, "n_hosts", 1L, "top_instance", "i-1", "top_container", cid, "first_ms", 1_799_996_500_000L, "last_ms", 1_799_999_000_000L,
                        "ex_trace", "0123456789abcdef0123456789abcdef", "sample", "Read timed out after 3000 ms"),
                        row("ex_type", "", "template", "", "http_status", 0L, "n", 2L, "n_hosts", 1L, "top_instance", "i-2", "top_container", "",
                                "first_ms", 1_799_997_000_000L, "last_ms", 1_799_998_000_000L, "ex_trace", "", "sample", ""));
            }
            if (sql.contains("quantile(0.95)(duration_ns / 1e6) AS p95")) {
                return List.of(row("instance_id", "i-1", "container_id", cid, "n_calls", 120L, "n_errors", 6L, "p95", 720.0),
                        row("instance_id", "i-2", "container_id", "", "n_calls", 80L, "n_errors", 2L, "p95", 650.0));
            }
            return List.of();
        };
        ContainerNameService names = mock(ContainerNameService.class);
        when(names.names(anyLong())).thenReturn(Map.of(cid, "payments"));
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        svc.setContainerNames(names);
        XpApm.OperationDetail d = svc.operation(user, ACCOUNT, "payments", new TenantScopedQueryBuilder.OperationKey("SERVER", "POST /charge", 0),
                TO.minusSeconds(3600), TO, List.of());

        assertEquals("POST /charge", d.summary().name());
        assertEquals(200, d.summary().calls());
        assertEquals(4.0, d.summary().errorPct());
        assertEquals(690.0, d.summary().p95Ms());
        assertFalse(d.summary().held());
        assertEquals(60, d.stepSec());
        assertEquals(6.0, d.series().get(0).errorsPerMinute());
        XpApm.ErrorGroup timeout = d.errors().get(0);
        assertEquals("Read timed out after # ms", timeout.message());
        assertEquals("Read timed out after 3000 ms", timeout.sample());
        assertEquals(502, timeout.httpStatus());
        assertEquals("payments", timeout.containerName());
        assertEquals(Instant.ofEpochMilli(1_799_999_000_000L), timeout.lastSeen());
        XpApm.ErrorGroup bare = d.errors().get(1);
        assertNull(bare.exceptionType(), "an empty exception type is no type");
        assertNull(bare.message());
        assertNull(bare.httpStatus());
        assertNull(bare.exampleTraceId());
        assertEquals(java.util.Arrays.asList("payments", null), d.places().stream().map(XpApm.Place::containerName).toList());
        assertNull(d.places().get(1).containerId());
        assertTrue(seen.stream().filter(q -> q.sql().contains("FROM xp_spans") && q.sql().contains("AND entry = 1 AND service = ?"))
                .allMatch(q -> q.params().containsAll(List.of("payments", "SERVER", "POST /charge", 0))));
        assertTrue(seen.stream().anyMatch(q -> q.sql().contains("status = 'ERROR' ORDER BY ts DESC")), "the latest failed requests");
    }

    @Test
    void aCallOutSaysWhatItSentWhichEndpointsMadeItAndWhatGotNoResponse() {
        java.util.concurrent.atomic.AtomicInteger samples = new java.util.concurrent.atomic.AtomicInteger();
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("n_hosts")) {
                return List.of(row("n_calls", 4000L, "n_errors", 40L, "t_ms", 9000.0, "mx_ms", 3100.0, "p50", 180.0, "p95", 3000.0, "p99", 3050.0,
                        "n_hosts", 1L, "last_min", 1_799_999_940L));
            }
            if (sql.contains("ASOF LEFT JOIN")) {
                return List.of(row("e_kind", "SERVER", "e_name", "POST /charge", "e_held", 0L, "n_calls", 900L, "n_errors", 9L, "p95", 2900.0),
                        row("e_kind", "", "e_name", "", "e_held", 0L, "n_calls", 100L, "n_errors", 1L, "p95", 40.0));
            }
            if (sql.contains("AS statement")) {
                // Nothing in the last hour of the range: the whole range is read next.
                return samples.getAndIncrement() == 0 ? List.of() : List.of(row("statement", "", "path", "/v1/charges", "db_name", "", "messaging_system", ""));
            }
            if (sql.contains("attrs['xp.outcome']")) {
                return List.of(row("n", 12L));
            }
            if (sql.contains("AND entry = 0") && sql.contains("LIMIT 1 BY trace_id")) {
                return List.of(row("trace_id", "0123456789abcdef0123456789abcdef", "span_id", "aaaaaaaaaaaaaaa2", "ts_us", 1_799_999_000_000_000L,
                        "service", "payments", "name", "POST", "duration_ns", 3_000_000_000L, "status", "ERROR", "http_status", 0L,
                        "instance_id", "i-1", "container_id", "", "exception_type", ""));
            }
            return List.of();
        };
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        XpApm.OperationDetail d = svc.operation(user, ACCOUNT, "payments", new TenantScopedQueryBuilder.OperationKey("CLIENT", "POST", 0, null, "192.0.2.10"),
                TO.minusSeconds(24 * 3600), TO, List.of());

        assertFalse(d.summary().entry(), "a call out is not one of the service's requests");
        assertEquals("192.0.2.10", d.peer());
        assertEquals("", d.dbSystem(), "no database recorded");
        assertEquals(4, d.callersSample(), "24 hours: one trace in 4, as the map reads them");
        assertEquals(3600, d.callers().get(0).calls(), "scaled back up");
        assertEquals("POST /charge", d.callers().get(0).name());
        assertNull(d.callers().get(1).name(), "calls with no request around them");
        assertEquals(12, d.call().noResponse());
        assertEquals("/v1/charges", d.call().path());
        assertNull(d.call().statement());
        assertEquals(2, samples.get(), "the latest hour first, then the whole range");
        assertEquals("POST", d.failed().get(0).name());
        assertEquals(3000.0, d.failed().get(0).durationMs());
        assertTrue(seen.stream().noneMatch(q -> q.sql().contains("AND entry = 1 AND service = ? AND kind")), "no request search for a call");
        ScopedSql callers = seen.stream().filter(q -> q.sql().contains("ASOF LEFT JOIN")).findFirst().orElseThrow();
        assertTrue(callers.params().containsAll(List.of("payments", "CLIENT", "POST", "", "192.0.2.10", 4)), String.valueOf(callers.params()));

        // A producer cannot go unanswered the way an HTTP call can: its no-response count is not read.
        seen.clear();
        svc.operation(user, ACCOUNT, "orders-api", new TenantScopedQueryBuilder.OperationKey("PRODUCER", "orders.created publish", 0, null, "kafka"),
                TO.minusSeconds(3600), TO, List.of());
        assertTrue(seen.stream().noneMatch(q -> q.sql().contains("attrs['xp.outcome']")));
    }

    @Test
    void aCallOutShownByItsLookedUpNameKeepsTheAddressItWasRecordedAt() {
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("f_name AS name")) {
                return List.of(row("entry", 0L, "held", 0L, "kind", "CLIENT", "name", "GET", "db_system", "", "peer", "3.213.224.246", "other", 0L,
                        "n_calls", 10L, "n_errors", 0L, "t_ms", 50.0, "mx_ms", 9.0, "n_folded", 1L, "p50", 4.0, "p95", 8.0, "p99", 9.0));
            }
            if (sql.contains("FROM xp_dns_names")) {
                return List.of(row("ip", "3.213.224.246", "name", "api.upwind.io", "seen_ms", 1_799_999_000_000L, "n_hosts", 1L));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, new ArrayList<>()));
        XpApm.Operation call = svc.service(user, ACCOUNT, "web", TO.minusSeconds(3600), TO, List.of()).callsOut().get(0);
        assertEquals("api.upwind.io (3.213.224.246)", call.peer());
        assertEquals("3.213.224.246", call.address(), "the drawer asks for the call by the address it was recorded at");
    }

    @Test
    void anEndpointWithoutFailuresSkipsTheFailureQueriesAndOneWithoutRequestsIsNotFound() {
        Function<String, List<Map<String, Object>>> data = sql -> sql.contains("n_hosts")
                ? List.of(row("n_calls", 50L, "n_errors", 0L, "t_ms", 100.0, "mx_ms", 9.0, "p50", 1.0, "p95", 4.0, "p99", 8.0, "n_hosts", 1L, "last_min", 1L))
                : List.of();
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        XpApm.OperationDetail d = svc.operation(user, ACCOUNT, "web", new TenantScopedQueryBuilder.OperationKey("SERVER", "GET /health", 2),
                TO.minusSeconds(3600), TO, List.of());
        assertTrue(d.errors().isEmpty() && d.failed().isEmpty());
        assertTrue(d.summary().fromItself());
        assertTrue(seen.stream().noneMatch(q -> q.sql().contains("AS template") || q.sql().contains("status = 'ERROR' ORDER BY")), "no failures to read");

        ApmQueryService empty = new ApmQueryService(scopes, executor(sql -> sql.contains("n_hosts")
                ? List.of(row("n_calls", 0L, "n_errors", 0L, "t_ms", 0.0, "mx_ms", 0.0, "n_hosts", 0L, "last_min", 0L)) : List.of(), new ArrayList<>()));
        org.junit.jupiter.api.Assertions.assertThrows(com.xammer.cloud.xampulse.exception.XamPulseException.class, () -> empty.operation(user, ACCOUNT, "web",
                new TenantScopedQueryBuilder.OperationKey("SERVER", "GET /gone", 0), TO.minusSeconds(3600), TO, List.of()));
    }

    @Test
    void stepsKeepAboutAHundredAndTwentyPoints() {
        assertEquals(60, ApmQueryService.stepFor(3600));
        assertEquals(300, ApmQueryService.stepFor(6 * 3600));
        assertEquals(900, ApmQueryService.stepFor(24 * 3600));
        assertEquals(21600, ApmQueryService.stepFor(30L * 24 * 3600), "30 days in 120 points of 6 h");
    }

    private static Map<String, Object> span(String id, String parent, String service, String name, String kind, long tsUs, long durNs, String status, String cid) {
        return row("trace_id", "0123456789abcdef0123456789abcdef", "span_id", id, "parent_span_id", parent, "service", service, "name", name,
                "kind", kind, "ts_us", tsUs, "duration_ns", durNs, "status", status, "status_message", "", "instance_id", "i-1",
                "container_id", cid, "http_method", "GET", "http_route", "/api/dashboard", "http_status", 500L, "url_path", "",
                "peer", "", "db_system", "", "db_name", "", "db_statement", "", "messaging_system", "", "exception_type", "",
                "exception_message", "", "exception_stack", "", "attrs", Map.of("k", "v"), "resource", Map.of());
    }

    /**
     * Narrowed to one host: its services only, with their numbers from it; a service on another host that answered a
     * call out of it is drawn as that host (named as the Hosts page names it), in the account's network, and one that
     * called into it is an entry point named after its host. When counting entry points began is still the account's.
     */
    @Test
    void narrowedToOneHostServicesElsewhereAreDrawnAsTheirHosts() {
        List<ScopedSql> seen = new ArrayList<>();
        Function<String, List<Map<String, Object>>> data = sql -> {
            if (sql.contains("c.service AS caller")) {
                return List.of(
                        row("caller", "web", "callee", "api", "via", "api", "via_port", "", "caller_host", "i-a", "callee_host", "i-a", "n_calls", 1000L, "n_errors", 3L, "p95", 95.0),
                        row("caller", "web", "callee", "billing", "via", "10.0.0.9", "via_port", "8080", "caller_host", "i-a", "callee_host", "i-b", "n_calls", 40L, "n_errors", 1L, "p95", 50.0),
                        row("caller", "cron", "callee", "api", "via", "10.0.0.5", "via_port", "8080", "caller_host", "i-b", "callee_host", "i-a", "n_calls", 30L, "n_errors", 0L, "p95", 20.0));
            }
            if (sql.contains("GROUP BY service, kind, db_system, peer")) {
                return List.of(
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "api", "n_calls", 1000L, "n_errors", 3L, "p95", 97.0),
                        row("service", "web", "kind", "CLIENT", "db_system", "", "peer", "10.0.0.9", "n_calls", 40L, "n_errors", 1L, "p95", 51.0));
            }
            if (sql.contains("FROM xp_span_stats_1m") && sql.contains("GROUP BY service ORDER BY")) {
                return services();
            }
            if (sql.contains("first_min")) {
                return List.of(row("first_min", TO.minusSeconds(86_400).getEpochSecond(), "n_rows", 10L));
            }
            return List.of();
        };
        ApmQueryService svc = new ApmQueryService(scopes, executor(data, seen));
        com.xammer.cloud.xampulse.service.insight.TopologyService topology = mock(com.xammer.cloud.xampulse.service.insight.TopologyService.class);
        when(topology.keys(anyLong(), any())).thenReturn(Map.of("i-b", new com.xammer.cloud.xampulse.service.aws.Ec2FactsService.PeerKey("i-b", "t3.small", null, "billing-box")));
        svc.setTopology(topology);

        XpApm.Overview o = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO, List.of("i-a"));

        Map<String, XpApm.MapNode> nodes = o.nodes().stream().collect(Collectors.toMap(XpApm.MapNode::id, n -> n));
        assertEquals(Set.of("svc:7:web", "svc:7:api", "host:7:i-b", "in:7:host:i-b"), nodes.keySet(),
                "no card for billing or cron, which did not run on the host in view, and none for the address billing was reached at");
        XpApm.MapNode out = nodes.get("host:7:i-b");
        assertEquals("EXTERNAL", out.kind());
        assertEquals("billing-box", out.label(), "named as the Hosts page names it");
        assertEquals("NETWORK", out.place());
        assertEquals(List.of(new XpApm.Member("billing", 40L, 1L, 50.0)), out.members(), "what it answered, by service");
        XpApm.MapNode in = nodes.get("in:7:host:i-b");
        assertEquals("ENTRY", in.kind());
        assertEquals("billing-box", in.label());
        assertEquals("NETWORK", in.place());
        assertEquals(List.of("cron"), in.members().stream().map(XpApm.Member::label).toList());
        Map<String, XpApm.MapEdge> edges = o.edges().stream().collect(Collectors.toMap(e -> e.from() + ">" + e.to(), e -> e));
        assertEquals(Set.of("svc:7:web>svc:7:api", "svc:7:web>host:7:i-b", "in:7:host:i-b>svc:7:api"), edges.keySet());
        assertEquals(40L, edges.get("svc:7:web>host:7:i-b").calls(), "counted once: the call out is the one the join saw");
        assertEquals(1L, edges.get("svc:7:web>host:7:i-b").errors());

        for (ScopedSql q : seen) {
            boolean narrowed = q.sql().contains("instance_id IN (?)") && q.params().contains("i-a");
            if (q.sql().contains("first_min")) {
                assertFalse(q.sql().contains("instance_id"), "when counting began is the account's, whatever the view: " + q.sql());
            } else if (q.sql().contains("FROM xp_span_stats_1m") || q.sql().contains("FROM xp_span_callers_1m") || q.sql().contains("c.service AS caller")) {
                assertTrue(narrowed, "every read of the map is narrowed to the host: " + q.sql());
            }
        }
    }

    @Test
    void theWholeAccountIsDrawnAsBeforeWhenNoHostIsPicked() {
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(mapData(), seen));
        XpApm.Overview all = svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO, List.of());
        assertTrue(all.nodes().stream().noneMatch(n -> n.id().startsWith("host:") || n.id().contains(":host:")));
        assertTrue(seen.stream().noneMatch(q -> q.sql().contains("instance_id IN")), "nothing narrowed");
        assertEquals(svc.overview(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO).nodes(), all.nodes());
    }

    @Test
    void theHostsListCountsEachHostsRequestsAndServicesButNotSystemProcesses() {
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(sql -> sql.contains("GROUP BY instance_id") ? List.of(
                row("instance_id", "i-a", "svcs", List.of("web", "api", "sshd"), "n_calls", 900L),
                row("instance_id", "i-b", "svcs", new String[] {"billing"}, "n_calls", 1200L),
                row("instance_id", "i-c", "svcs", List.of(), "n_calls", 0L)) : List.of(), seen));
        List<XpApm.TracedHost> hosts = svc.tracedHosts(user, List.of(ACCOUNT), TO.minusSeconds(3600), TO);
        assertEquals(List.of("i-b", "i-a", "i-c"), hosts.stream().map(XpApm.TracedHost::instanceId).toList(), "busiest first");
        assertEquals(new XpApm.TracedHost(ACCOUNT, "i-a", 2, 900L), hosts.get(1), "sshd is a system process");
        assertEquals(0, hosts.get(2).services(), "a host whose spans are all calls out");
        assertFalse(seen.get(0).sql().contains("instance_id IN"), "every host, whatever the page is narrowed to");
    }

    @Test
    void theServiceReadsAndDrawersAreNarrowedToTheHostsPicked() {
        List<ScopedSql> seen = new ArrayList<>();
        ApmQueryService svc = new ApmQueryService(scopes, executor(sql -> sql.contains("GROUP BY service") ? services() : List.of(), seen));
        List<String> two = List.of("i-a", "i-b");
        svc.service(user, ACCOUNT, "web", TO.minusSeconds(3600), TO, two);
        svc.peerCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, List.of("10.0.0.9"), "web", two);
        svc.awsCalls(user, ACCOUNT, TO.minusSeconds(3600), TO, "S3", null, two);
        svc.serviceCalls(user, ACCOUNT, "web", "api", TO.minusSeconds(3600), TO, two);
        svc.traces(user, ACCOUNT, TO.minusSeconds(3600), TO, new TenantScopedQueryBuilder.TraceFilter("web", null, false, null, null),
                TenantScopedQueryBuilder.TraceSort.SLOWEST, 20, two);
        List<ScopedSql> hostReads = seen.stream().filter(q -> q.sql().contains("FROM xp_span")).toList();
        assertFalse(hostReads.isEmpty());
        for (ScopedSql q : hostReads) {
            if (q.sql().contains("trace_id IN") || q.sql().contains("dns")) {
                continue; // a whole trace, and what an address was looked up as, are read wherever they were
            }
            assertTrue(q.sql().contains("instance_id IN (?, ?)") && q.params().containsAll(two), q.sql());
        }
    }
}
