package com.xammer.cloud.xampulse.service.query;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TenantScopedQueryBuilderTest {

    private static final String SENTINEL = "SNTL_7f3a91";
    private static final List<Long> TENANTS = List.of(11L, 22L);
    private final TenantScopedQueryBuilder b = new TenantScopedQueryBuilder();
    private final Instant from = Instant.parse("2026-01-01T00:00:00Z");
    private final Instant to = Instant.parse("2026-01-01T06:00:00Z");

    private QueryScope scope(List<Long> tenants) {
        return new QueryScope(tenants, from, to, List.of("us-east-1" + SENTINEL), List.of("i-" + SENTINEL),
                List.of("svc" + SENTINEL), List.of("c" + SENTINEL));
    }

    private List<ScopedSql> everyStatement(List<Long> tenants) {
        QueryScope s = scope(tenants);
        FilterAst f = FilterDslParser.parse("service:a" + SENTINEL + " severity:>=warn attr.k:v" + SENTINEL + " text" + SENTINEL);
        MetricSpec m = new MetricSpec("system.cpu.utilization", "avg", List.of("instance_id", "state"),
                List.of(new MetricSpec.LabelFilter("state", "=", "idle" + SENTINEL), new MetricSpec.LabelFilter("mountpoint", "=~", "/v.*" + SENTINEL)));
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(s, null);
        List<ScopedSql> out = new ArrayList<>();
        out.add(b.search(s, f, true, 50, new TenantScopedQueryBuilder.LogCursor(1000, 11, "i-1", "12345")));
        out.add(b.search(s, f, false, 50, null));
        out.add(b.histogram(s, f, 60));
        out.add(b.facet(s, f, LogField.SERVICE, null, 10));
        out.add(b.facet(s, f, LogField.SEVERITY, null, 10));
        out.add(b.facet(s, f, LogField.ATTR, "http.status", 10));
        out.add(b.patterns(s, f, 20));
        out.add(b.patternCounts(s, f, List.of("123", "456")));
        out.add(b.patternTrend(s, f, List.of("123"), 300));
        out.add(b.tailPoll(s, f, 5000, 100));
        out.add(b.metricSeries(s, m, plan));
        out.add(b.latestMetrics(s, 1000, List.of("system.cpu.utilization", "x" + SENTINEL)));
        out.add(b.processLatest(s, "i-" + SENTINEL, 1_700_000_000L));
        out.add(b.processAt(s, "i-" + SENTINEL, 1_700_000_000L, 600));
        out.add(b.latestMetricsBetween(s, 1000, 2000, List.of("system.network.conntrack.count", "x" + SENTINEL)));
        out.add(b.baseline(s, "system.cpu.utilization", List.of("i-" + SENTINEL)));
        out.add(b.baselineSamples(s, "system.cpu.utilization", 14));
        out.add(b.metricNames(s));
        out.add(b.events(s, List.of("DEPLOY"), 100));
        out.add(b.changes(s, 100));
        out.add(b.changeHistory(s, List.of("DEPLOY", "CONFIG" + SENTINEL), 2000));
        out.add(b.usageByDay(s));
        out.add(b.usageBySource(s));
        out.add(b.usageDailyBySource(s));
        out.add(b.errorVolume(s));
        out.add(b.lastDataAt(s));
        out.add(b.alertMetric(s, m));
        MetricSpec rate = new MetricSpec("system.network.io", "rate", List.of("instance_id", "direction"),
                List.of(new MetricSpec.LabelFilter("direction", "=", "receive" + SENTINEL), new MetricSpec.LabelFilter("device", "=~", "ens[0-9]+" + SENTINEL)));
        out.add(b.metricSeries(s, rate, plan));
        out.add(b.alertMetric(s, rate));
        out.add(b.counterIncrease(s, "xp.ena.allowance_exceeded", List.of(new MetricSpec.LabelFilter("device", "=", "ens5" + SENTINEL)), "allowance"));
        out.add(b.counterIncrease(s, "xp.pressure.stall_time", List.of(), "instance_id"));
        out.add(b.counterIncreaseByLabel(s, "xp.jvm.gc.time", "jvm"));
        out.add(b.labelWindowAgg(s, "xp.jvm.heap.utilization", "min", "jvm"));
        out.add(b.firstInWindow(s, "xp.disk.dir.usage", TenantScopedQueryBuilder.planMetric(s, null)));
        out.add(b.alertLogCount(s, f));
        out.add(b.lastHeartbeat(s));
        FilterAst containers = FilterDslParser.parse("container:api" + SENTINEL + " -container:abcdef012345");
        out.add(b.search(s, containers, true, 50, null));
        out.add(b.facet(s, f, LogField.CONTAINER, null, 10));
        out.add(b.facetAll(s, f, LogField.CONTAINER));
        out.add(b.facetAll(s, f, LogField.SERVICE));
        out.add(b.noise(s, f, 100, false));
        out.add(b.noise(s, f, 50, true));
        out.add(b.noiseTotals(s, f));
        out.add(b.noiseCoverage(s));
        out.add(b.containerNames(s));
        out.add(b.containerCpuCounters(s, 1_700_000_000L));
        out.add(b.processMinutes(s, "i-" + SENTINEL, "process.cpu.utilization", 1_700_000_000L, 1_700_003_600L));
        out.add(b.apmServices(s));
        out.add(b.apmServiceSdks(s));
        out.add(b.apmServiceHosts(s, "svc" + SENTINEL));
        out.add(b.apmOperations(s, "svc" + SENTINEL));
        TenantScopedQueryBuilder.OperationKey op = new TenantScopedQueryBuilder.OperationKey("SERVER", "GET /x" + SENTINEL, 0);
        out.add(b.apmOperationSummary(s, "svc" + SENTINEL, op));
        out.add(b.apmOperationSeries(s, "svc" + SENTINEL, op, 300));
        out.add(b.apmOperationErrors(s, "svc" + SENTINEL, op, 20));
        out.add(b.apmOperationPlaces(s, "svc" + SENTINEL, op));
        TenantScopedQueryBuilder.OperationKey call = new TenantScopedQueryBuilder.OperationKey("CLIENT", "SELECT x" + SENTINEL, 0, "pg" + SENTINEL, "db" + SENTINEL);
        out.add(b.apmOperationSummary(s, "svc" + SENTINEL, call));
        out.add(b.apmOperationErrors(s, "svc" + SENTINEL, call, 20));
        out.add(b.apmCallSearch(s, "svc" + SENTINEL, call, true, TenantScopedQueryBuilder.TraceSort.RECENT, 10));
        out.add(b.apmCallSample(s, "svc" + SENTINEL, call));
        out.add(b.apmCallNoResponse(s, "svc" + SENTINEL, call));
        out.add(b.apmCallCallers(s, "svc" + SENTINEL, call, 1));
        out.add(b.apmCallCallers(s, "svc" + SENTINEL, call, 4));
        out.add(b.apmSeries(s, "svc" + SENTINEL, "GET /x" + SENTINEL, 300));
        out.add(b.apmCallsOut(s));
        out.add(b.apmServiceSummary(s, "svc" + SENTINEL));
        out.add(b.apmServicePlaces(s, "svc" + SENTINEL));
        out.add(b.apmPeerPorts(s, List.of("192.168.176.5" + SENTINEL, "10.0.0.1")));
        out.add(b.apmPeerCalls(s, List.of("4.150.240.10" + SENTINEL)));
        out.add(b.apmPeerCalls(s, List.of("4.150.240.10" + SENTINEL), "caller" + SENTINEL));
        out.add(b.apmPeerCalls(s, List.of("4.150.240.10" + SENTINEL), "caller" + SENTINEL, true));
        out.add(b.apmServiceCalls(s, "caller" + SENTINEL, "callee" + SENTINEL));
        out.add(b.apmPeerSamples(s, List.of("4.150.240.10" + SENTINEL)));
        out.add(b.apmDnsNames(s, List.of("4.150.240.10" + SENTINEL, "2603:1030:7::1")));
        out.add(b.apmDnsAddresses(s, List.of("management.azure.com" + SENTINEL)));
        out.add(b.apmEdges(s, 1));
        out.add(b.apmEdges(s, 4));
        out.add(b.apmEdges(s.onEveryHost(), 4));
        out.add(b.apmTracedHosts(s));
        out.add(b.traceSearch(s, new TenantScopedQueryBuilder.TraceFilter("svc" + SENTINEL, "op" + SENTINEL, true, 250L, "i-1"),
                TenantScopedQueryBuilder.TraceSort.SLOWEST, 50));
        out.add(b.traceSearch(s, null, TenantScopedQueryBuilder.TraceSort.RECENT, 20));
        out.add(b.traceSummaries(s, List.of("0123456789abcdef0123456789abcdef")));
        out.add(b.trace(s, "0123456789abcdef0123456789abcdef"));
        out.add(b.apmHostOperations(s, "i-1", 1_700_000_000L, 1_700_003_600L));
        out.add(b.containerRequestSeries(s, "i-1", List.of("a".repeat(64), "b".repeat(12)), 300));
        out.add(b.containerRequestServices(s, "i-1", List.of("a".repeat(64))));
        out.add(b.containerRequestOperations(s, "i-1", List.of("a".repeat(64))));
        out.add(b.hostRequestContainers(s, "i-1"));
        out.add(b.hostSshFailures(s, 10_000));
        out.add(b.hostAuthEvents(s, 2_000));
        out.add(b.hostAuthPresence(s));
        return out;
    }

    @Test
    void everyMultiTenantStatementStartsItsWhereWithTheTenantPredicate() {
        for (ScopedSql q : everyStatement(TENANTS)) {
            String sql = q.sql();
            int where = sql.indexOf("WHERE ");
            assertTrue(where > 0, sql);
            assertTrue(sql.startsWith("tenant_id IN (?, ?)", where + "WHERE ".length()), "tenant predicate must come first: " + sql);
            // A lookup of another table inside the statement (the container names) is scoped to the same tenants.
            for (int at = sql.indexOf("FROM xp_metrics_1h WHERE "); at >= 0; at = sql.indexOf("FROM xp_metrics_1h WHERE ", at + 1)) {
                assertTrue(sql.startsWith("tenant_id IN (?, ?)", at + "FROM xp_metrics_1h WHERE ".length()), "lookup without tenant predicate: " + sql);
            }
            assertEquals(TENANTS, q.params().subList(0, 2), sql);
            assertEquals(TENANTS, q.tenantIds());
        }
    }

    @Test
    void aContainerIsFilteredByItsNameThroughTheContainerMetricsOrByItsId() {
        ScopedSql byName = b.search(scope(List.of(7L)), FilterDslParser.parse("container:billops-service"), true, 10, null);
        assertTrue(byName.sql().contains("container_id IN (SELECT substring(arrayFirst(x -> startsWith(x, ?), splitByChar(?, labels_key)), ?) "
                + "FROM xp_metrics_1h WHERE tenant_id IN (?) AND metric = ?"), byName.sql());
        assertTrue(byName.params().contains("container.name=billops-service"), "the name travels as a parameter");
        assertFalse(byName.sql().contains("'"), "no literal in log SQL: " + byName.sql());
        ClickHouseExecutor.validate(byName);
        ScopedSql wild = b.search(scope(List.of(7L)), FilterDslParser.parse("container:billops*"), true, 10, null);
        assertTrue(wild.params().contains("container.name=billops%"), String.valueOf(wild.params()));
        ScopedSql byId = b.search(scope(List.of(7L)), FilterDslParser.parse("container:bbbfbd3ba3e4"), true, 10, null);
        assertTrue(byId.sql().contains("startsWith(container_id, ?)"), byId.sql());
        assertTrue(byId.params().contains("bbbfbd3ba3e4"));
    }

    /**
     * Narrowed to some hosts, a call between services counts when either end ran on one of them, and says where each
     * end ran; the reads of calls to an address keep to the hosts too. The whole account reads exactly as before.
     */
    @Test
    void theMapsCallsAreNarrowedToTheHostsPickedAtEitherEnd() {
        QueryScope two = new QueryScope(List.of(7L), from, to, List.of(), List.of("i-a", "i-b"), List.of(), List.of());
        ScopedSql edges = b.apmEdges(two, 1);
        assertTrue(edges.sql().contains("WHERE (c.instance_id IN (?, ?) OR s.instance_id IN (?, ?)) AND c.service != s.service"), edges.sql());
        assertTrue(edges.sql().contains("c.instance_id AS caller_host, s.instance_id AS callee_host"), edges.sql());
        assertTrue(edges.sql().contains("GROUP BY caller, callee, via, via_port, caller_host, callee_host"), edges.sql());
        assertEquals(List.of("i-a", "i-b", "i-a", "i-b"), edges.params().subList(edges.params().size() - 4, edges.params().size()));
        assertFalse(edges.sql().substring(0, edges.sql().indexOf(") AS c")).contains("instance_id IN"),
                "every caller is read: one elsewhere may have called into the hosts in view");

        ScopedSql whole = b.apmEdges(two.onEveryHost(), 1);
        assertFalse(whole.sql().contains("instance_id"), whole.sql());
        assertTrue(whole.sql().endsWith("WHERE c.service != s.service GROUP BY caller, callee, via, via_port ORDER BY n_calls DESC LIMIT 500"), whole.sql());

        for (ScopedSql q : List.of(b.apmPeerCalls(two, List.of("10.0.0.9")), b.apmPeerCalls(two, List.of("10.0.0.9"), "web", true),
                b.apmPeerPorts(two, List.of("10.0.0.9")), b.apmPeerSamples(two, List.of("10.0.0.9")))) {
            assertTrue(q.sql().contains("instance_id IN (?, ?)") && q.params().containsAll(List.of("i-a", "i-b")), q.sql());
        }
        ScopedSql calls = b.apmServiceCalls(two, "cron", "api");
        assertTrue(calls.sql().contains("WHERE (c.instance_id IN (?, ?) OR s.instance_id IN (?, ?)) GROUP BY request"), calls.sql());
        assertFalse(calls.sql().substring(0, calls.sql().indexOf(") AS c")).contains("instance_id IN"), "a caller elsewhere is read too");
        assertFalse(b.apmServiceCalls(two.onEveryHost(), "cron", "api").sql().contains("instance_id"));
        ScopedSql hosts = b.apmTracedHosts(two.onEveryHost());
        assertTrue(hosts.sql().contains("FROM xp_span_stats_1m") && hosts.sql().contains("GROUP BY instance_id"), hosts.sql());
        assertTrue(hosts.sql().endsWith("LIMIT " + TenantScopedQueryBuilder.APM_MAX_HOSTS), hosts.sql());
    }

    @Test
    void changesReadOneRowPerChangeForTheTenantAndWindowOnly() {
        QueryScope one = new QueryScope(List.of(7L), from, to, List.of("eu-west-1"), List.of(), List.of(), List.of());
        ScopedSql q = b.changes(one, 50);
        String sql = q.sql();
        assertTrue(sql.startsWith("SELECT change_id, toUnixTimestamp64Milli(ts) AS ts_ms, source, category, status, title, "), sql);
        assertTrue(sql.contains("arrayStringConcat(resources, '\\n') AS resources_txt"), sql);
        assertTrue(sql.contains("FROM xp_changes FINAL WHERE tenant_id IN (?) AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)"), sql);
        assertTrue(sql.contains(" AND region IN (?)"), sql);
        assertTrue(sql.endsWith(" ORDER BY ts DESC LIMIT 1 BY change_id LIMIT ?"), sql);
        assertEquals(List.of(7L, from.toEpochMilli(), to.toEpochMilli(), "eu-west-1", 50), q.params());
        assertEquals(List.of(7L), q.tenantIds());
        ClickHouseExecutor.validate(q);
        assertEquals(500, b.changes(one, 10_000).params().getLast());
        assertEquals(1, b.changes(one, 0).params().getLast());
        assertFalse(b.changes(QueryScope.of(List.of(7L), from, to), 5).sql().contains("region IN"), "no region filter unless asked");
    }

    @Test
    void changeHistoryReadsTheCategoriesAskedForInTheWindow() {
        ScopedSql q = b.changeHistory(QueryScope.of(List.of(7L), from, to), List.of("DEPLOY", "CONFIG"), 2000);
        String sql = q.sql();
        assertTrue(sql.startsWith("SELECT change_id, toUnixTimestamp64Milli(ts) AS ts_ms, category, service, "
                + "arrayStringConcat(resources, '\\n') AS resources_txt FROM xp_changes FINAL WHERE tenant_id IN (?) AND ts >= "), sql);
        assertTrue(sql.contains(" AND category IN (?, ?)"), sql);
        assertTrue(sql.endsWith(" ORDER BY ts DESC LIMIT 1 BY change_id LIMIT ?"), sql);
        assertEquals(List.of(7L, from.toEpochMilli(), to.toEpochMilli(), "DEPLOY", "CONFIG", 2000), q.params());
        ClickHouseExecutor.validate(q);
        assertEquals(2000, b.changeHistory(QueryScope.of(List.of(7L), from, to), List.of("DEPLOY"), 9_999).params().getLast());
        assertEquals(1, b.changeHistory(QueryScope.of(List.of(7L), from, to), List.of("DEPLOY"), -3).params().getLast());
    }

    @Test
    void placeholderCountMatchesParameterCountAndNoUserTextIsInTheSql() {
        for (ScopedSql q : everyStatement(TENANTS)) {
            long placeholders = q.sql().chars().filter(c -> c == '?').count();
            assertEquals(placeholders, q.params().size(), q.sql());
            assertFalse(q.sql().contains(SENTINEL), "user text leaked into SQL: " + q.sql());
        }
    }

    @Test
    void sentinelValuesTravelOnlyAsParameters() {
        ScopedSql search = b.search(scope(List.of(7L)), FilterDslParser.parse("service:a" + SENTINEL), true, 10, null);
        assertTrue(search.params().stream().anyMatch(p -> String.valueOf(p).contains(SENTINEL)));
        assertFalse(search.sql().contains(SENTINEL));
    }

    @Test
    void singleTenantStatementsPassTheExecutorValidation() {
        for (ScopedSql q : everyStatement(List.of(11L))) {
            ClickHouseExecutor.validate(q);
        }
    }

    @Test
    void generatedDslInputsNeverProduceUnsafeSqlText() {
        String[] frags = {"error", "service:api", "-service:db", "(", ")", " OR ", " AND ", "NOT ", "severity:>=warn", "attr.k:v*", "\"quoted text\"",
                "'; DROP TABLE x;--", "tenant_id:1", "%_\\", "*", "service:(a OR b)", "container:c1", "trace_id:abc", "host:i-1", "\"", "'", ";", "--", "/*"};
        Random rnd = new Random(20261030L);
        QueryScope s = QueryScope.of(List.of(5L), from, to);
        int parsed = 0;
        for (int i = 0; i < 500; i++) {
            StringBuilder q = new StringBuilder();
            int n = 1 + rnd.nextInt(7);
            for (int k = 0; k < n; k++) {
                q.append(frags[rnd.nextInt(frags.length)]).append(rnd.nextBoolean() ? " " : "");
            }
            FilterAst ast;
            try {
                ast = FilterDslParser.parse(q.toString());
            } catch (com.xammer.cloud.xampulse.exception.XamPulseException e) {
                continue;
            }
            parsed++;
            ScopedSql sql = b.search(s, ast, true, 10, null);
            assertFalse(sql.sql().contains("'"), sql.sql());
            assertFalse(sql.sql().contains(";"), sql.sql());
            assertFalse(sql.sql().contains("--"), sql.sql());
            assertFalse(sql.sql().contains("/*"), sql.sql());
            assertTrue(sql.sql().contains("tenant_id IN (?)"));
            ClickHouseExecutor.validate(sql);
        }
        assertTrue(parsed > 50, "generator should produce a healthy share of valid inputs, got " + parsed);
    }

    @Test
    void likePatternsAreEscaped() {
        assertEquals("a\\%b\\_c\\\\d%", TenantScopedQueryBuilder.likePattern("a%b_c\\d*"));
    }

    @Test
    void attributeFacetKeyIsWhitelisted() {
        QueryScope s = QueryScope.of(List.of(1L), from, to);
        assertThrows(RuntimeException.class, () -> b.facet(s, null, LogField.ATTR, "k'] OR 1=1 --", 5));
        assertThrows(RuntimeException.class, () -> b.facet(s, null, LogField.ATTR, null, 5));
    }

    @Test
    void facetAllListsEveryValueOfTheBoundedFieldsOnly() {
        QueryScope s = scope(List.of(11L));
        for (LogField field : List.of(LogField.SERVICE, LogField.INSTANCE, LogField.SEVERITY, LogField.SOURCE, LogField.REGION, LogField.CONTAINER)) {
            ScopedSql all = b.facetAll(s, null, field);
            assertFalse(all.sql().contains("LIMIT"), field + ": " + all.sql());
            assertTrue(all.sql().endsWith("GROUP BY v ORDER BY c DESC"), field + ": " + all.sql());
        }
        ScopedSql capped = b.facet(s, null, LogField.SERVICE, null, 500);
        assertTrue(capped.sql().endsWith("LIMIT ?"), capped.sql());
        assertEquals(50, capped.params().get(capped.params().size() - 1));
        assertThrows(RuntimeException.class, () -> b.facetAll(s, null, LogField.TRACE_ID));
        assertThrows(RuntimeException.class, () -> b.facetAll(s, null, LogField.ATTR));
    }

    @Test
    void anEndpointIsReadByItsServiceKindNameAndHeldAndOnlyEntrySpans() {
        QueryScope s = scope(List.of(11L));
        TenantScopedQueryBuilder.OperationKey op = new TenantScopedQueryBuilder.OperationKey("SERVER", "POST /charge", 2);
        for (ScopedSql q : List.of(b.apmOperationSummary(s, "payments", op), b.apmOperationSeries(s, "payments", op, 60),
                b.apmOperationErrors(s, "payments", op, 20), b.apmOperationPlaces(s, "payments", op))) {
            assertTrue(q.sql().contains("AND entry = 1 AND service = ? AND kind = ? AND name = ? AND held = ?"), q.sql());
            assertTrue(q.params().containsAll(List.of("payments", "SERVER", "POST /charge", 2)), String.valueOf(q.params()));
        }
        ScopedSql errors = b.apmOperationErrors(s, "payments", op, 500);
        assertTrue(errors.sql().contains("status = 'ERROR'") && errors.sql().contains("GROUP BY ex_type, template, http_status"), errors.sql());
        assertEquals(50, errors.params().get(errors.params().size() - 1), "at most 50 groups");
        assertThrows(IllegalArgumentException.class, () -> b.apmOperationSeries(s, "payments", op, 7));
        // Bad kinds, names and held values never reach SQL; an endpoint has no destination.
        assertThrows(RuntimeException.class, () -> new TenantScopedQueryBuilder.OperationKey("server' OR 1=1", "x", 0));
        assertThrows(RuntimeException.class, () -> new TenantScopedQueryBuilder.OperationKey("SERVER", "", 0));
        assertThrows(RuntimeException.class, () -> new TenantScopedQueryBuilder.OperationKey("SERVER", "x", 3));
        assertThrows(RuntimeException.class, () -> new TenantScopedQueryBuilder.OperationKey("SERVER", "x", 0, "postgresql", null));
        assertThrows(IllegalArgumentException.class, () -> b.apmCallSearch(s, "payments", op, false, TenantScopedQueryBuilder.TraceSort.SLOWEST, 10),
                "a call search is for calls out only");
    }

    @Test
    void aCallOutIsReadByItsDestinationTooAndOnlyFromClientAndProducerSpans() {
        QueryScope s = scope(List.of(11L));
        TenantScopedQueryBuilder.OperationKey call = new TenantScopedQueryBuilder.OperationKey("CLIENT", "SELECT xamops.orders", 0, "postgresql", "demo-orders-db");
        assertTrue(call.callOut());
        for (ScopedSql q : List.of(b.apmOperationSummary(s, "orders-api", call), b.apmOperationErrors(s, "orders-api", call, 20),
                b.apmOperationPlaces(s, "orders-api", call), b.apmCallSearch(s, "orders-api", call, true, TenantScopedQueryBuilder.TraceSort.RECENT, 10),
                b.apmCallSample(s, "orders-api", call), b.apmCallNoResponse(s, "orders-api", call), b.apmCallCallers(s, "orders-api", call, 1))) {
            assertTrue(q.sql().contains("AND entry = 0 AND service = ? AND kind = ? AND name = ? AND held = ? AND db_system = ? AND peer = ?"), q.sql());
            assertTrue(q.params().containsAll(List.of("orders-api", "CLIENT", "SELECT xamops.orders", 0, "postgresql", "demo-orders-db")), String.valueOf(q.params()));
            ClickHouseExecutor.validate(q);
        }
        // No destination recorded is a destination too: the empty one, never "any".
        TenantScopedQueryBuilder.OperationKey bare = new TenantScopedQueryBuilder.OperationKey("CLIENT", "POST", 0, null, null);
        assertEquals("", bare.peer());
        assertTrue(b.apmOperationSummary(s, "web", bare).params().containsAll(List.of("POST", "")));
        ScopedSql callers = b.apmCallCallers(s, "orders-api", call, 4);
        assertTrue(callers.sql().contains("ASOF LEFT JOIN") && callers.sql().contains("c.ts >= s.ts"), callers.sql());
        assertEquals(2, callers.sql().split("cityHash64\\(trace_id\\) % \\? = 0", -1).length - 1, "both sides sampled alike");
        assertTrue(b.apmCallNoResponse(s, "web", bare).sql().contains("attrs['xp.outcome'] != ''"));
        assertThrows(IllegalArgumentException.class, () -> b.apmCallCallers(s, "orders-api", call, 0));
        assertThrows(RuntimeException.class, () -> new TenantScopedQueryBuilder.OperationKey("CLIENT", "x", 0, "pg\u0000", "db"));
        assertThrows(RuntimeException.class, () -> new TenantScopedQueryBuilder.OperationKey("PRODUCER", "x", 0, null, "q".repeat(300)));
    }

    @Test
    void metricSpecRejectsUnsafeIdentifiers() {
        assertThrows(IllegalArgumentException.class, () -> new MetricSpec("a'b", "avg", List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MetricSpec("a.b", "avg); DROP", List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MetricSpec("a.b", "avg", List.of("x'"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MetricSpec("a.b", "avg", List.of("region"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MetricSpec.LabelFilter("k k", "=", "v"));
        assertThrows(IllegalArgumentException.class, () -> new MetricSpec.LabelFilter("k", "LIKE", "v"));
    }

    @Test
    void rollupChoiceFollowsTheRangeAndKeepsPointsUnder4000() {
        assertEquals("xp_metrics_1m", TenantScopedQueryBuilder.planMetric(QueryScope.of(List.of(1L), to.minusSeconds(3600), to), null).table());
        assertEquals("xp_metrics_5m", TenantScopedQueryBuilder.planMetric(QueryScope.of(List.of(1L), to.minusSeconds(86_400), to), null).table());
        var longPlan = TenantScopedQueryBuilder.planMetric(QueryScope.of(List.of(1L), to.minusSeconds(30L * 86_400), to), null);
        assertEquals("xp_metrics_1h", longPlan.table());
        assertTrue(30L * 86_400 / longPlan.stepSec() <= 4000);
        assertEquals(0, longPlan.stepSec() % longPlan.tableStepSec());
        assertEquals(120, TenantScopedQueryBuilder.planMetric(QueryScope.of(List.of(1L), to.minusSeconds(3600), to), 100).stepSec());
    }

    @Test
    void counterRateIsPerSeriesHandlesRestartsAndReadsOneBucketBeforeTheRange() {
        QueryScope s = QueryScope.of(List.of(5L), from.plusSeconds(30), to);
        MetricSpec rate = new MetricSpec("system.disk.io", "rate", List.of("direction"), List.of());
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(s, null);
        ScopedSql q = b.metricSeries(s, rate, plan);
        String sql = q.sql();
        assertFalse(sql.contains("maxMerge(max_state) - minMerge(min_state)"), "the cross-series max-min formula must be gone: " + sql);
        assertTrue(sql.contains("argMaxMerge(last_state) AS lv"), sql);
        assertTrue(sql.contains("PARTITION BY instance_id, labels_key ORDER BY t ASC"), "rate is per series: " + sql);
        assertTrue(sql.contains("lv < prev_lv AS restarted"), "a drop is a restart, not a negative rate: " + sql);
        assertTrue(sql.contains("HAVING max(restarted) = 0"), "a bucket with a restart (unknown increase) is left out: " + sql);
        assertTrue(sql.contains("WHERE prev_t > 0"), "a series' first bucket has no predecessor and is left out: " + sql);
        long step = plan.stepSec();
        long firstBucket = Math.floorDiv(s.from().getEpochSecond(), step) * step;
        assertEquals(5L, q.params().get(0));
        assertEquals("system.disk.io", q.params().get(1));
        assertEquals(firstBucket - step, q.params().get(2), "one bucket before the range is read");
        assertEquals(firstBucket, q.params().get(q.params().size() - 1), "output starts at the range's first bucket");
        ClickHouseExecutor.validate(q);

        ScopedSql alert = b.alertMetric(s, rate);
        assertTrue(alert.sql().contains("sum(toInt64(t) - toInt64(prev_t))"), "divide by the covered time: " + alert.sql());
        assertTrue(alert.sql().contains("AND lv >= prev_lv"), "restart intervals are left out of both sums: " + alert.sql());
        ClickHouseExecutor.validate(alert);
    }

    @Test
    void heartbeatRulesReadAnyMetricBecauseNoHeartbeatMetricExists() {
        ScopedSql q = b.lastHeartbeat(QueryScope.of(List.of(5L), from, to));
        assertFalse(q.sql().contains("xp.agent.heartbeat"), q.sql());
        assertTrue(q.sql().contains("GROUP BY g0"), q.sql());
        ClickHouseExecutor.validate(q);
    }

    @Test
    void invalidCursorIsRejected() {
        assertThrows(RuntimeException.class, () -> new TenantScopedQueryBuilder.LogCursor(1, 1, "i-1", "1; DROP"));
        assertThrows(RuntimeException.class, () -> b.anchor(1, 1, "i-1", "abc"));
    }

    @Test
    void baselineSamplesIsTenantScopedBindsMetricAndWindowAndRejectsBadWindows() {
        QueryScope s = QueryScope.of(List.of(5L), from, to);
        ScopedSql q = b.baselineSamples(s, "system.cpu.utilization", 14);
        assertTrue(q.sql().contains("FROM xp_metrics_1h"), q.sql());
        assertTrue(q.sql().contains("avgMerge(avg_state)"), q.sql());
        // CPU busy is 1 - idle, read from the idle series only (never the average of the eight state series).
        assertTrue(q.sql().startsWith("SELECT instance_id, t, 1 - avg(v) AS v FROM (SELECT instance_id, toUnixTimestamp(ts) AS t"), q.sql());
        assertTrue(q.sql().contains("GROUP BY instance_id, ts, labels_key) GROUP BY instance_id, t ORDER BY instance_id, t"), q.sql());
        // tenant first, then the bound metric, the window start epoch and the state=idle filter.
        assertEquals(5L, q.params().get(0));
        assertEquals("system.cpu.utilization", q.params().get(1));
        assertEquals(to.getEpochSecond() - 14L * 86_400L, q.params().get(2));
        assertEquals("state=idle", q.params().get(3));
        assertFalse(q.sql().contains("system.cpu.utilization"), "metric travels only as a parameter");
        ClickHouseExecutor.validate(q);
        ScopedSql disk = b.baselineSamples(s, "system.filesystem.utilization", 14);
        assertTrue(disk.sql().startsWith("SELECT instance_id, t, max(v) AS v"), "disk is the fullest mount: " + disk.sql());
        assertEquals(3, disk.params().size(), "no label filter for disk");
        assertThrows(IllegalArgumentException.class, () -> b.baselineSamples(s, "m", 0));
        assertThrows(IllegalArgumentException.class, () -> b.baselineSamples(s, "m", 401));
    }

    @Test
    void usageDailyBySourceIsTenantScopedBindsWindowAndGroupsByDayAndSource() {
        QueryScope s = QueryScope.of(List.of(5L), from, to);
        ScopedSql q = b.usageDailyBySource(s);
        assertTrue(q.sql().contains("FROM xp_log_volume_1m"), q.sql());
        assertTrue(q.sql().startsWith("SELECT toString(toDate(minute)) AS d, service AS s, sum(bytes) AS b, sum(rows) AS r"), q.sql());
        assertTrue(q.sql().contains("GROUP BY d, s"), q.sql());
        int where = q.sql().indexOf("WHERE ");
        assertTrue(q.sql().startsWith("tenant_id IN (?)", where + "WHERE ".length()), q.sql());
        // tenant first, then the two bound window epochs.
        assertEquals(5L, q.params().get(0));
        assertEquals(from.getEpochSecond(), q.params().get(1));
        assertEquals(to.getEpochSecond(), q.params().get(2));
        ClickHouseExecutor.validate(q);
    }

    @Test
    void processLatestIsTenantScopedBindsInstanceAndTimestampAndReadsBothProcessMetrics() {
        QueryScope s = QueryScope.of(List.of(5L), from, to);
        long at = 1_700_000_000L;
        ScopedSql q = b.processLatest(s, "i-9", at);
        assertTrue(q.sql().contains("FROM xp_metric_points"), q.sql());
        assertTrue(q.sql().contains("labels['process.pid']"), q.sql());
        assertTrue(q.sql().contains("process.cpu.utilization") && q.sql().contains("process.memory.utilization"), q.sql());
        assertTrue(q.sql().contains("GROUP BY metric, pid ORDER BY v DESC"), q.sql());
        // tenant first, then the bound instance id, then the two window epochs (ms).
        assertEquals(5L, q.params().get(0));
        assertEquals("i-9", q.params().get(1));
        assertEquals(at * 1000L, q.params().get(2));
        assertFalse(q.sql().contains("i-9"), "instance id travels only as a parameter");
        ClickHouseExecutor.validate(q);
    }

    @Test
    void processAtBindsTheMomentAndALookbackAndReturnsEachScrapesTime() {
        QueryScope s = QueryScope.of(List.of(5L), from, to);
        long at = 1_700_000_000L;
        ScopedSql q = b.processAt(s, "i-9", at, 600);
        assertTrue(q.sql().contains("max(t) AS last_t"), q.sql());
        assertTrue(q.sql().contains("argMax(cg, t) AS cgroup"), q.sql());
        assertEquals(5L, q.params().get(0));
        assertEquals("i-9", q.params().get(1));
        assertEquals(at * 1000L, q.params().get(2), "nothing after the moment");
        assertEquals((at - 600) * 1000L, q.params().get(3), "nothing older than the lookback");
        assertEquals((at - 60) * 1000L, b.processAt(s, "i-9", at, 5).params().get(3), "at least a minute back");
        assertFalse(q.sql().contains("i-9"));
        ClickHouseExecutor.validate(q);
    }

    @Test
    void latestMetricsBetweenIsBoundedAtBothEnds() {
        QueryScope s = QueryScope.of(List.of(5L), from, to);
        ScopedSql q = b.latestMetricsBetween(s, 1000, 2000, List.of("system.network.conntrack.count"));
        assertTrue(q.sql().contains("ts >= toDateTime(?, 'UTC') AND ts <= toDateTime(?, 'UTC')"), q.sql());
        assertTrue(q.params().containsAll(List.of(1000L, 2000L, "system.network.conntrack.count")), String.valueOf(q.params()));
        ClickHouseExecutor.validate(q);
    }

    @Test
    void aContainersRequestsMatchItsShortOrFullIdAndBindEveryValue() {
        QueryScope s = QueryScope.of(List.of(5L), from, to);
        String full = "0123456789ab" + "c".repeat(52);
        ScopedSql q = b.containerRequestSeries(s, "i-9", List.of(full, "0123456789ab", "fedcba987654"), 300);
        assertTrue(q.sql().contains("entry = 1 AND held = 0"), "requests as the APM pages count them");
        assertTrue(q.sql().contains("substring(container_id, 1, 12) IN (?, ?)"), "the short id, once: " + q.sql());
        assertTrue(q.params().containsAll(List.of("i-9", "0123456789ab", "fedcba987654")), String.valueOf(q.params()));
        assertFalse(q.sql().contains("0123456789ab") || q.sql().contains("i-9"));
        assertTrue(q.sql().contains("intDiv(toUnixTimestamp(ts), 300) * 300 AS t"));
        ClickHouseExecutor.validate(q);

        assertTrue(b.containerRequestServices(s, "i-9", List.of(full)).sql().contains("GROUP BY service WITH ROLLUP"));
        assertThrows(RuntimeException.class, () -> b.containerRequestSeries(s, "i-9", List.of("abc' OR 1=1"), 300));
        assertThrows(RuntimeException.class, () -> b.containerRequestSeries(s, "i-9", List.of(), 300));
        assertThrows(RuntimeException.class, () -> b.containerRequestSeries(s, "i-9", List.of(full), 0));
        assertThrows(RuntimeException.class, () -> b.hostRequestContainers(s, ""));
    }
    // ---- host security rules ----
    private QueryScope hostScope() {
        return new QueryScope(List.of(7L), from, to, List.of(), List.of("i-aaa", "i-bbb"), List.of(), List.of());
    }
    private static final List<Object> PATHS = List.of("/var/log/auth.log", "/var/log/secure", "/var/log/syslog", "/var/log/messages");
    private void assertHostHead(ScopedSql q) {
        assertEquals(List.of(7L), q.tenantIds());
        assertTrue(q.sql().contains("WHERE tenant_id IN (?) AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)"
                + " AND instance_id IN (?, ?)"), q.sql());
        assertEquals(List.of(7L, from.toEpochMilli(), to.toEpochMilli(), "i-aaa", "i-bbb"), q.params().subList(0, 5));
        ClickHouseExecutor.validate(q);
    }
    @Test
    void hostSshFailuresCountsConnectionsPerHostSourceIpAndMinuteWithEveryRegexBound() {
        ScopedSql q = b.hostSshFailures(hostScope(), 10_000);
        assertHostHead(q);
        String sql = q.sql();
        assertTrue(sql.startsWith("SELECT instance_id, source, ip, toUnixTimestamp(toStartOfMinute(ts)) * 1000 AS minute_ms, "
                + "uniqExactIf(port, port != '') + countIf(port = '') AS c FROM (SELECT instance_id, source, ts, arr[1] AS ip, arr[2] AS port"
                + " FROM xp_logs WHERE tenant_id IN (?)"), sql);
        assertTrue(sql.contains(" AND service IN ('', 'sshd', 'sshd-session') AND source IN ('file', 'journald')"), sql);
        assertTrue(sql.contains("multiIf(source = 'journald' AND service IN (?, ?), extractGroups(body, ?), source = 'file' AND service = ''"
                + " AND container_id = '' AND attrs['log.file.path'] IN (?, ?, ?, ?), extractGroups(body, ?), []) AS arr"), sql);
        assertTrue(sql.endsWith(") WHERE ip != '' GROUP BY instance_id, source, ip, minute_ms ORDER BY minute_ms DESC, c DESC LIMIT ?"), sql);
        List<Object> rest = new ArrayList<>(List.of("sshd", "sshd-session", com.xammer.cloud.xampulse.service.alert.HostAuthPatterns.FAILURE_JOURNALD));
        rest.addAll(PATHS);
        rest.add(com.xammer.cloud.xampulse.service.alert.HostAuthPatterns.FAILURE_FILE);
        rest.add(10_000);
        assertEquals(rest, q.params().subList(5, q.params().size()));
        assertEquals(10_000, b.hostSshFailures(hostScope(), 50_000).params().getLast());
        assertEquals(1, b.hostSshFailures(hostScope(), 0).params().getLast());
    }
    @Test
    void hostAuthEventsReadsOnlyAuthProgramLinesThroughTheBoundPrefilter() {
        ScopedSql q = b.hostAuthEvents(hostScope(), 2_000);
        assertHostHead(q);
        String sql = q.sql();
        assertTrue(sql.startsWith("SELECT instance_id, source, service, toUnixTimestamp64Milli(ts) AS ts_ms, body, container_id,"
                + " attrs['log.file.path'] AS log_path FROM xp_logs WHERE tenant_id IN (?)"), sql);
        assertTrue(sql.contains(" AND ((source = 'journald' AND service IN (?, ?, ?, ?, ?, ?)) OR (source = 'file' AND service = ''"
                + " AND container_id = '' AND attrs['log.file.path'] IN (?, ?, ?, ?))) AND match(body, ?) ORDER BY ts DESC LIMIT ?"), sql);
        List<Object> rest = new ArrayList<>(com.xammer.cloud.xampulse.service.alert.HostAuthPatterns.EVENT_PROGRAMS);
        rest.addAll(PATHS);
        rest.add(com.xammer.cloud.xampulse.service.alert.HostAuthPatterns.EVENT_PREFILTER);
        rest.add(2_000);
        assertEquals(rest, q.params().subList(5, q.params().size()));
        assertEquals(2_000, b.hostAuthEvents(hostScope(), 9_999).params().getLast());
        assertEquals(1, b.hostAuthEvents(hostScope(), -1).params().getLast());
    }
    @Test
    void hostAuthPresenceCountsAuthLinesPerHostCappedAtAThousandHosts() {
        ScopedSql q = b.hostAuthPresence(hostScope());
        assertHostHead(q);
        String sql = q.sql();
        assertTrue(sql.startsWith("SELECT instance_id, count() AS c FROM xp_logs WHERE tenant_id IN (?)"), sql);
        assertTrue(sql.endsWith(" AND ((source = 'journald' AND service IN (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)) OR (source = 'file' AND service = ''"
                + " AND container_id = '' AND attrs['log.file.path'] IN (?, ?, ?, ?) AND match(body, ?))) GROUP BY instance_id LIMIT ?"), sql);
        List<Object> rest = new ArrayList<>(com.xammer.cloud.xampulse.service.alert.HostAuthPatterns.PRESENCE_PROGRAMS);
        rest.addAll(PATHS);
        rest.add(com.xammer.cloud.xampulse.service.alert.HostAuthPatterns.PRESENCE_FILE);
        rest.add(1000);
        assertEquals(rest, q.params().subList(5, q.params().size()));
    }
    @Test
    void hostQueriesHaveBalancedParenthesesOutsideTheirParameters() {
        for (ScopedSql q : List.of(b.hostSshFailures(hostScope(), 10), b.hostAuthEvents(hostScope(), 10), b.hostAuthPresence(hostScope()))) {
            int depth = 0;
            for (char c : q.sql().toCharArray()) {
                depth += c == '(' ? 1 : c == ')' ? -1 : 0;
                assertTrue(depth >= 0, q.sql());
            }
            assertEquals(0, depth, q.sql());
        }
    }
}
