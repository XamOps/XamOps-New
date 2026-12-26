package com.xammer.cloud.xampulse.service.query;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;
/** The port and process reads of the app-down alerts: tenant first, every value bound. */
class AppDownQueriesTest {
    private static final List<Long> TENANTS = List.of(7L, 9L);
    private static final Instant TO = Instant.parse("2026-02-01T10:00:00Z");
    /** Constant expressions the builder writes itself (label keys, separators, the time zone); nothing else is quoted. */
    private static final Set<String> CONSTANTS = Set.of("','", "'UTC'", "'port='", "'bind='", "'process='", "'process.pid'",
            "'process.cgroup'", "'process.executable.name'", "''");
    private final TenantScopedQueryBuilder b = new TenantScopedQueryBuilder();
    private QueryScope scope(List<Long> tenants) {
        return new QueryScope(tenants, TO.minusSeconds(7200), TO, List.of(), List.of("i-1", "i-2"), List.of(), List.of());
    }
    private List<ScopedSql> statements(List<Long> tenants) {
        QueryScope s = scope(tenants);
        return List.of(b.listeningCoverage(s), b.listeningHostCoverage(s), b.listeningRecent(s), b.listeningHostMinutes(s),
                b.processCoverage(s), b.processHostCoverage(s), b.processScrapes(s));
    }
    @Test
    void everyStatementStartsItsWhereWithTheTenantPredicateAndBindsTheTenantsFirst() {
        for (ScopedSql q : statements(TENANTS)) {
            String sql = q.sql();
            int where = sql.indexOf("WHERE ");
            assertTrue(where > 0, sql);
            assertTrue(sql.startsWith("tenant_id IN (?, ?)", where + "WHERE ".length()), "tenant predicate must come first: " + sql);
            assertEquals(1, sql.split("WHERE ", -1).length - 1, "one WHERE: " + sql);
            assertFalse(sql.substring(0, where).contains("?"), "no placeholder before the tenant predicate: " + sql);
            assertEquals(TENANTS, q.params().subList(0, 2), sql);
            assertEquals(TENANTS, q.tenantIds());
        }
    }
    @Test
    void eachSingleTenantStatementPassesTheExecutorsChecks() {
        for (ScopedSql q : statements(List.of(7L))) {
            ClickHouseExecutor.validate(q);
        }
    }
    @Test
    void valuesAreBoundAndOnlyBuilderConstantsAreQuoted() {
        for (ScopedSql q : statements(TENANTS)) {
            String sql = q.sql();
            Matcher m = Pattern.compile("'[^']*'").matcher(sql);
            while (m.find()) {
                assertTrue(CONSTANTS.contains(m.group()), "unexpected literal " + m.group() + " in " + sql);
            }
            assertTrue(sql.contains("instance_id IN (?, ?)"), sql);
            assertTrue(q.params().containsAll(List.of("i-1", "i-2")), String.valueOf(q.params()));
            assertFalse(sql.contains("i-1"), sql);
            assertTrue(sql.contains("metric = ?"), sql);
            assertFalse(sql.contains("xp.net.listening") || sql.contains("process.memory.utilization"), "metric name is bound: " + sql);
        }
    }
    @Test
    void portReadsAreTcpOnlyAndReadTheRightTables() {
        QueryScope s = scope(List.of(7L));
        for (ScopedSql q : List.of(b.listeningCoverage(s), b.listeningRecent(s))) {
            assertTrue(q.params().contains("protocol=tcp"), String.valueOf(q.params()));
            assertTrue(q.params().contains(TenantScopedQueryBuilder.LISTENING_METRIC));
            assertTrue(q.sql().contains("GROUP BY instance_id, port, bind"), q.sql());
        }
        assertTrue(b.listeningCoverage(s).sql().contains("FROM xp_metrics_5m"));
        assertTrue(b.listeningHostCoverage(s).sql().contains("FROM xp_metrics_5m"));
        assertFalse(b.listeningHostCoverage(s).params().contains("protocol=tcp"), "any listening socket counts for the host");
        assertTrue(b.listeningRecent(s).sql().contains("FROM xp_metrics_1m"));
        assertTrue(b.listeningRecent(s).sql().contains("toUnixTimestamp(max(ts)) AS last_ts"));
        assertTrue(b.listeningHostMinutes(s).sql().contains("FROM xp_metrics_1m"));
        assertTrue(b.listeningHostMinutes(s).params().containsAll(List.of(TO.minusSeconds(7200).getEpochSecond(), TO.getEpochSecond())));
    }
    @Test
    void processReadsUseTheRawPointsWithTheCgroupAndPids() {
        QueryScope s = scope(List.of(7L));
        for (ScopedSql q : List.of(b.processCoverage(s), b.processHostCoverage(s), b.processScrapes(s))) {
            assertTrue(q.sql().contains("FROM xp_metric_points"), q.sql());
            assertTrue(q.params().contains(TenantScopedQueryBuilder.PROCESS_PRESENCE_METRIC));
            assertTrue(q.params().containsAll(List.of(TO.minusSeconds(7200).toEpochMilli(), TO.toEpochMilli())), String.valueOf(q.params()));
            assertTrue(q.sql().contains("labels['process.pid'] != ''"), q.sql());
        }
        assertTrue(b.processCoverage(s).sql().contains("max(life) AS longest_life"));
        assertTrue(b.processCoverage(s).sql().contains("labels['process.cgroup'] AS cg"));
        assertTrue(b.processScrapes(s).sql().endsWith("ORDER BY instance_id, t LIMIT ?"));
        assertEquals(TenantScopedQueryBuilder.PROCESS_SCRAPES_LIMIT, b.processScrapes(s).params().get(b.processScrapes(s).params().size() - 1));
    }
    /** The request and log-error reads: the same tenant rules; only the pattern template and the severity names are written in. */
    @Test
    void requestAndLogErrorReadsKeepTheTenantFirstAndBindTheirValues() {
        Set<String> constants = Set.of("'UTC'", "','", "'[0-9a-fA-F-]{8,}|[0-9]+'", "'#'", "'ERROR'", "'FATAL'");
        for (List<Long> tenants : List.of(TENANTS, List.of(7L))) {
            QueryScope s = scope(tenants);
            List<ScopedSql> all = List.of(b.apmServiceWindow(s), b.errorLinesByHostService(s), b.errorPatternsByHostService(s, 5, 50));
            for (ScopedSql q : all) {
                String sql = q.sql();
                int where = sql.indexOf("WHERE ");
                assertTrue(sql.startsWith("tenant_id IN (" + (tenants.size() == 2 ? "?, ?" : "?") + ")", where + "WHERE ".length()), sql);
                assertEquals(1, sql.split("WHERE ", -1).length - 1, "one WHERE: " + sql);
                assertFalse(sql.substring(0, where).contains("?"), "no placeholder before the tenant predicate: " + sql);
                assertEquals(tenants, q.params().subList(0, tenants.size()), sql);
                assertEquals(tenants, q.tenantIds());
                assertTrue(sql.contains("instance_id IN (?, ?)"), sql);
                assertFalse(sql.contains("i-1"), sql);
                Matcher m = Pattern.compile("'[^']*'").matcher(sql);
                while (m.find()) {
                    assertTrue(constants.contains(m.group()), "unexpected literal " + m.group() + " in " + sql);
                }
                if (tenants.size() == 1) {
                    ClickHouseExecutor.validate(q);
                }
            }
        }
        QueryScope s = scope(List.of(7L));
        ScopedSql apm = b.apmServiceWindow(s);
        assertTrue(apm.sql().contains("FROM xp_span_stats_1m WHERE"), apm.sql());
        assertTrue(apm.sql().contains("AND entry = 1 AND held = 0"), apm.sql());
        assertTrue(apm.sql().contains("GROUP BY service, minute, instance_id) GROUP BY service"), apm.sql());
        assertTrue(apm.sql().contains("argMax(instance_id, cn) AS top_instance"), apm.sql());
        assertTrue(apm.params().containsAll(List.of(TO.minusSeconds(7200).getEpochSecond(), TO.getEpochSecond())), String.valueOf(apm.params()));
        ScopedSql lines = b.errorLinesByHostService(s);
        assertTrue(lines.sql().contains("FROM xp_log_volume_1m"), lines.sql());
        assertTrue(lines.sql().endsWith("GROUP BY instance_id, service"), lines.sql());
        ScopedSql patterns = b.errorPatternsByHostService(s, 5, 50);
        assertTrue(patterns.sql().contains("FROM xp_logs"), patterns.sql());
        assertTrue(patterns.sql().contains("AND severity IN (?, ?)"), patterns.sql());
        assertTrue(patterns.sql().endsWith("GROUP BY instance_id, service, tpl HAVING c >= ? ORDER BY c DESC LIMIT ?"), patterns.sql());
        List<Object> p = patterns.params();
        assertEquals(List.of("ERROR", "FATAL", 5, 50), p.subList(p.size() - 4, p.size()));
        assertTrue(p.containsAll(List.of(TO.minusSeconds(7200).toEpochMilli(), TO.toEpochMilli())), String.valueOf(p));
    }
}
