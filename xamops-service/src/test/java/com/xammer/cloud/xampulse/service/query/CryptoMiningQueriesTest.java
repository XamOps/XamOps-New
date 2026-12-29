package com.xammer.cloud.xampulse.service.query;
import com.xammer.cloud.xampulse.service.alert.CryptoMiningCatalog;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;
/** The crypto-mining reads: tenant first, every value bound, only builder constants written into the SQL. */
class CryptoMiningQueriesTest {
    private static final List<Long> TENANTS = List.of(7L, 9L);
    private static final Instant TO = Instant.parse("2026-02-01T10:00:00Z");
    private static final Set<String> CONSTANTS = Set.of("','", "'UTC'", "'process.pid'", "'process.cgroup'", "'process.executable.name'", "''");
    private final TenantScopedQueryBuilder b = new TenantScopedQueryBuilder();
    private QueryScope scope(List<Long> tenants) {
        return new QueryScope(tenants, TO.minusSeconds(3600), TO, List.of(), List.of("i-1", "i-2"), List.of(), List.of());
    }
    private List<ScopedSql> statements(List<Long> tenants) {
        QueryScope s = scope(tenants);
        return List.of(b.processCpuMinutes(s, Map.of("i-1", 0.2, "i-2", 0.0125), 20_000), b.processNamesMatching(s, CryptoMiningCatalog.MINER_REGEX),
                b.processHistoryHours(s, List.of("xmrig", "java")), b.poolConnectionMinutes(s, CryptoMiningCatalog.POOL_PORTS),
                b.poolDnsLookups(s, CryptoMiningCatalog.POOL_DOMAIN_SUFFIXES), b.apmHostRequests(s));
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
            for (String word : List.of("i-1", "xmrig", "public", "3333", "nanopool", "process.cpu.utilization", "process.memory.utilization",
                    "xp.net.connections", "supportxmr")) {
                assertFalse(sql.contains(word), word + " is bound: " + sql);
            }
        }
    }
    @Test
    void processCpuMinutesSumsTheStatesOfAScrapeAndBindsEachHostsFloorAndTheLimit() {
        ScopedSql q = b.processCpuMinutes(scope(List.of(7L)), Map.of("i-2", 0.0125, "i-1", 0.2), 50_000);
        assertTrue(q.sql().contains("FROM xp_metric_points"), q.sql());
        assertTrue(q.sql().contains("sum(value) AS sv"), q.sql());
        assertTrue(q.sql().contains("GROUP BY instance_id, cg, name, m, st) GROUP BY instance_id, cg, name, m"
                + " HAVING v >= multiIf(instance_id = ?, ?, instance_id = ?, ?, ?)"), q.sql());
        assertTrue(q.sql().endsWith("ORDER BY instance_id, cg, name, m LIMIT ?"), q.sql());
        List<Object> p = q.params();
        assertEquals(List.of("i-1", 0.2, "i-2", 0.0125, 0.2, TenantScopedQueryBuilder.PROCESS_CPU_MINUTES_LIMIT), p.subList(p.size() - 6, p.size()),
                "each host its own floor, the highest for any other, limit clamped");
        assertEquals(1, b.processCpuMinutes(scope(List.of(7L)), Map.of("i-1", 0.2, "i-2", 0.2), 0).params().get(p.size() - 1));
        assertThrows(IllegalArgumentException.class, () -> b.processCpuMinutes(scope(List.of(7L)), Map.of(), 10));
        assertThrows(IllegalArgumentException.class, () -> b.processCpuMinutes(scope(List.of(7L)), Map.of("i-1", Double.NaN), 10));
        Map<String, Double> many = new java.util.HashMap<>();
        for (int i = 0; i <= TenantScopedQueryBuilder.PROCESS_CPU_MINUTES_HOSTS; i++) {
            many.put("i-" + i, 0.2);
        }
        assertThrows(IllegalArgumentException.class, () -> b.processCpuMinutes(scope(List.of(7L)), many, 10), "at most 50 hosts a statement");
        assertTrue(p.contains(TenantScopedQueryBuilder.PROCESS_CPU_METRIC));
        assertTrue(p.containsAll(List.of(TO.minusSeconds(3600).toEpochMilli(), TO.toEpochMilli())), String.valueOf(p));
        assertTrue(q.sql().contains("labels['process.pid'] != ''"), q.sql());
    }
    @Test
    void theOtherReadsBindTheirListsAndWindows() {
        QueryScope s = scope(List.of(7L));
        ScopedSql names = b.processNamesMatching(s, CryptoMiningCatalog.MINER_REGEX);
        assertTrue(names.sql().contains("AND metric IN (?, ?)"), names.sql());
        assertTrue(names.sql().contains("match(lower(labels['process.executable.name']), ?)"), names.sql());
        assertTrue(names.params().contains(CryptoMiningCatalog.MINER_REGEX));
        assertTrue(names.sql().endsWith("GROUP BY instance_id, cg, name LIMIT 500"), names.sql());
        ScopedSql hours = b.processHistoryHours(s, List.of("xmrig", "java"));
        assertTrue(hours.sql().contains("uniqExact(toStartOfHour(ts)) AS hours"), hours.sql());
        assertTrue(hours.sql().contains("labels['process.executable.name'] IN (?, ?)"), hours.sql());
        assertTrue(hours.params().containsAll(List.of("xmrig", "java", TenantScopedQueryBuilder.PROCESS_PRESENCE_METRIC)));
        assertThrows(IllegalArgumentException.class, () -> b.processHistoryHours(s, List.of()));
        ScopedSql conns = b.poolConnectionMinutes(s, CryptoMiningCatalog.POOL_PORTS);
        assertTrue(conns.sql().contains("FROM xp_metrics_1m"), conns.sql());
        assertTrue(conns.params().containsAll(List.of(TenantScopedQueryBuilder.CONNECTIONS_METRIC, "direction=out", "peer=public",
                "^port=(?:3333|4444|5555|7777|14433|14444|45700)$")), String.valueOf(conns.params()));
        assertTrue(conns.sql().endsWith("GROUP BY instance_id, labels_key LIMIT 2000"), conns.sql());
        assertThrows(IllegalArgumentException.class, () -> b.poolConnectionMinutes(s, List.of(0)));
        ScopedSql dns = b.poolDnsLookups(s, List.of("nanopool.org", "supportxmr.com"));
        assertTrue(dns.sql().contains("FROM xp_dns_names"), dns.sql());
        assertTrue(dns.sql().contains("AND (name = ? OR endsWith(name, ?) OR name = ? OR endsWith(name, ?))"), dns.sql());
        assertTrue(dns.params().containsAll(List.of("nanopool.org", ".nanopool.org", "supportxmr.com", ".supportxmr.com")));
        assertTrue(dns.params().containsAll(List.of(TO.minusSeconds(3600).toEpochMilli(), TO.toEpochMilli())), "no 7-day lookback");
        assertTrue(dns.sql().endsWith("GROUP BY instance_id, name ORDER BY seen_ms DESC LIMIT 200"), dns.sql());
        assertThrows(IllegalArgumentException.class, () -> b.poolDnsLookups(s, List.of("x' OR 1=1")));
        ScopedSql apm = b.apmHostRequests(s);
        assertTrue(apm.sql().contains("FROM xp_span_stats_1m"), apm.sql());
        assertTrue(apm.sql().contains("AND entry = 1 AND held = 0"), apm.sql());
        assertTrue(apm.sql().endsWith("GROUP BY instance_id"), apm.sql());
        assertTrue(apm.params().containsAll(List.of(TO.minusSeconds(3600).getEpochSecond(), TO.getEpochSecond())));
    }
}
