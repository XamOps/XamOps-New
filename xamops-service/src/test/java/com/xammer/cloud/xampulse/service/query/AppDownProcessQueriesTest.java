package com.xammer.cloud.xampulse.service.query;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;
/** The process reads of service down: gaps counted in ClickHouse, the live read narrowed by name, the host's own scrape times. */
class AppDownProcessQueriesTest {
    private static final List<Long> TENANTS = List.of(7L, 9L);
    private static final Instant TO = Instant.parse("2026-02-01T10:00:00Z");
    private static final Set<String> CONSTANTS = Set.of("','", "'process.pid'", "'process.cgroup'", "'process.executable.name'", "''");
    private final TenantScopedQueryBuilder b = new TenantScopedQueryBuilder();
    private QueryScope scope(List<Long> tenants) {
        return new QueryScope(tenants, TO.minusSeconds(1800), TO, List.of(), List.of("i-1", "i-2"), List.of(), List.of());
    }
    private List<ScopedSql> statements(List<Long> tenants) {
        QueryScope s = scope(tenants);
        return List.of(b.processCoverage(s), b.processHostCoverage(s), b.processScrapes(s, List.of("java", "nginx")), b.processHostScrapes(s));
    }
    @Test
    void theTenantComesFirstAndEveryValueIsBound() {
        for (List<Long> tenants : List.of(TENANTS, List.of(7L))) {
            for (ScopedSql q : statements(tenants)) {
                String sql = q.sql();
                int where = sql.indexOf("WHERE ");
                assertTrue(sql.startsWith("tenant_id IN (" + (tenants.size() == 2 ? "?, ?" : "?") + ")", where + "WHERE ".length()), sql);
                assertEquals(1, sql.split("WHERE ", -1).length - 1, "one WHERE: " + sql);
                assertFalse(sql.substring(0, where).contains("?"), "no placeholder before the tenant predicate: " + sql);
                assertEquals(tenants, q.params().subList(0, tenants.size()), sql);
                assertTrue(sql.contains("instance_id IN (?, ?)"), sql);
                assertTrue(q.params().contains(TenantScopedQueryBuilder.PROCESS_PRESENCE_METRIC));
                assertFalse(sql.contains("i-1") || sql.contains("java"), sql);
                Matcher m = Pattern.compile("'[^']*'").matcher(sql);
                while (m.find()) {
                    assertTrue(CONSTANTS.contains(m.group()), "unexpected literal " + m.group() + " in " + sql);
                }
                if (tenants.size() == 1) {
                    ClickHouseExecutor.validate(q);
                }
            }
        }
    }
    @Test
    void coverageCountsGapsOfFiveMinutesForTheProcessAndTheHost() {
        QueryScope s = scope(List.of(7L));
        String gaps = "length(arrayFilter(d -> d >= 300, arrayDifference(arraySort(";
        assertTrue(b.processCoverage(s).sql().contains(gaps + "groupUniqArrayArray(tss))))) AS gaps"), b.processCoverage(s).sql());
        assertTrue(b.processCoverage(s).sql().contains("groupUniqArray(toUnixTimestamp(ts)) AS tss"), b.processCoverage(s).sql());
        assertTrue(b.processHostCoverage(s).sql().contains(gaps + "groupUniqArray(toUnixTimestamp(ts)))))) AS gaps"), b.processHostCoverage(s).sql());
    }
    @Test
    void theLiveReadIsNarrowedByNameAndTheHostsScrapeTimesComeApart() {
        QueryScope s = scope(List.of(7L));
        ScopedSql named = b.processScrapes(s, List.of("java", "nginx"));
        assertTrue(named.sql().contains("AND labels['process.executable.name'] IN (?, ?)"), named.sql());
        assertTrue(named.params().containsAll(List.of("java", "nginx")));
        assertTrue(named.sql().endsWith("ORDER BY instance_id, t LIMIT ?"), named.sql());
        assertEquals(b.processScrapes(s).sql(), b.processScrapes(s, List.of()).sql(), "no names: every executable");
        ScopedSql host = b.processHostScrapes(s);
        assertTrue(host.sql().contains("FROM xp_metric_points"), host.sql());
        assertTrue(host.sql().contains(" AS scrapes"), host.sql());
        assertTrue(host.sql().endsWith("GROUP BY instance_id"), host.sql());
    }
}
