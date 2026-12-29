package com.xammer.cloud.xampulse.service.platform;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Static checks on the shipped ClickHouse DDL: tenancy shape and row-policy coverage. */
class XamPulseClickHouseScriptsTest {

    private static final Pattern CREATE_TABLE = Pattern.compile(
            "CREATE TABLE IF NOT EXISTS (xp_[a-z0-9_]+)\\s*\\((.*?)\\)\\s*ENGINE\\s*=\\s*\\{\\{REPLICATED\\}\\}([A-Za-z]+)(\\([^)]*\\))?(.*?);",
            Pattern.DOTALL);

    private static String script(String version) throws Exception {
        return ClickHouseMigrationRunner.loadClasspathScripts().stream().filter(s -> s.version().equals(version))
                .findFirst().orElseThrow().content();
    }

    private static boolean isLanding(String table) {
        return table.startsWith("xp_land_") || table.equals("xp_schema_version");
    }

    @Test
    void everyNonLandingTableLeadsItsSortKeyWithTenantId() throws Exception {
        int checked = 0;
        for (String v : List.of("V001", "V002", "V004", "V005")) {
            Matcher m = CREATE_TABLE.matcher(script(v));
            while (m.find()) {
                String table = m.group(1);
                if (isLanding(table)) {
                    continue;
                }
                checked++;
                String tail = m.group(5);
                Matcher ord = Pattern.compile("ORDER BY \\(([^)]*)\\)").matcher(tail);
                assertTrue(ord.find(), table + " has no ORDER BY");
                assertTrue(ord.group(1).trim().startsWith("tenant_id"), table + " ORDER BY must start with tenant_id: " + ord.group(1));
                assertTrue(m.group(2).contains("tenant_id UInt64"), table + " must have tenant_id UInt64");
            }
        }
        assertTrue(checked >= 9, "expected the main tables to be checked, got " + checked);
    }

    @Test
    void everyNonLandingTableHasARowPolicyForTheReaderRole() throws Exception {
        Set<String> tables = new java.util.TreeSet<>();
        for (String v : List.of("V001", "V002", "V004", "V005")) {
            Matcher m = CREATE_TABLE.matcher(script(v));
            while (m.find()) {
                if (!isLanding(m.group(1))) {
                    tables.add(m.group(1));
                }
            }
        }
        String policies = script("V007");
        for (String t : tables) {
            assertTrue(Pattern.compile("ROW POLICY IF NOT EXISTS \\w+ ON " + t + "\\s+USING tenant_id = toUInt64OrZero\\(getSetting\\('SQL_xp_tenant'\\)\\) AS permissive TO xp_reader_role")
                    .matcher(policies).find(), "row policy missing for " + t);
        }
        assertEquals(tables.size(), Pattern.compile("CREATE ROW POLICY").matcher(policies).results().count());
    }

    @Test
    void landingTablesAreShortLivedAndNeverGrantedToTheReader() throws Exception {
        String grants = script("V006");
        assertFalse(grants.contains("xp_land_"), "reader/writer must not be granted landing tables");
        for (String v : List.of("V001", "V002")) {
            Matcher m = CREATE_TABLE.matcher(script(v));
            while (m.find()) {
                if (m.group(1).startsWith("xp_land_")) {
                    assertTrue(m.group(5).contains("toIntervalHour(2)"), m.group(1) + " needs a 2 hour TTL");
                }
            }
        }
    }

    @Test
    void materialisedViewsDropRowsWithoutAGatewayStampedTenant() throws Exception {
        for (String v : List.of("V001", "V002")) {
            String s = script(v);
            Matcher m = Pattern.compile("CREATE MATERIALIZED VIEW IF NOT EXISTS (xp_mv_land_[a-z_]+) .*?;", Pattern.DOTALL).matcher(s);
            while (m.find()) {
                assertTrue(m.group(0).contains("WHERE toUInt64OrZero(ResourceAttributes['xp.tenant_id']) != 0"), m.group(1));
            }
        }
    }

    @Test
    void writerCanInsertTheSliceETablesAndReaderCanSelectTheBaselineSource() throws Exception {
        String v006 = script("V006");
        // The reader must be able to read the baselineSamples source.
        assertTrue(v006.contains("GRANT SELECT ON xp_metrics_1h TO xp_reader_role"));
        // V008 confirms the writer's INSERT on the two slice-E targets.
        String v008 = script("V008");
        assertTrue(v008.contains("GRANT INSERT ON xp_baseline TO xp_writer_role"));
        assertTrue(v008.contains("GRANT INSERT ON xp_events TO xp_writer_role"));
    }

    @Test
    void v009ConstrainsTheReaderProfileIdempotentlyAndSortsAfterV008() throws Exception {
        String v009 = script("V009");
        assertTrue(v009.contains("ALTER SETTINGS PROFILE IF EXISTS xp_reader_profile"));
        assertTrue(v009.contains("max_execution_time = 30 MAX 30"));
        assertTrue(v009.contains("max_result_rows = 100000 READONLY"));
        assertTrue(v009.contains("SQL_xp_tenant = '0'"));
        assertFalse(v009.toLowerCase().contains("password"));
        List<String> versions = ClickHouseMigrationRunner.loadClasspathScripts().stream().map(s -> s.version()).sorted().toList();
        assertTrue(versions.indexOf("V009") > versions.indexOf("V008"));
    }

    @Test
    void v010StoresOnDemandCloudWatchPointsTenantScopedAndDeduplicated() throws Exception {
        String v010 = script("V010");
        assertTrue(v010.contains("CREATE TABLE IF NOT EXISTS xp_cloudwatch_points"));
        assertTrue(v010.contains("ReplacingMergeTree(fetched_at)"), "overlapping refreshes must replace, not duplicate");
        assertTrue(v010.contains("ORDER BY (tenant_id, instance_id, metric, dimension, ts)"));
        assertTrue(v010.contains("CREATE ROW POLICY IF NOT EXISTS xp_tenant_cloudwatch_points ON xp_cloudwatch_points"));
        assertTrue(v010.contains("GRANT SELECT ON xp_cloudwatch_points TO xp_reader_role"));
        assertTrue(v010.contains("GRANT INSERT, SELECT ON xp_cloudwatch_points TO xp_writer_role"));
    }
    @Test
    void v011KeepsTenantGuardsAddsIdentityLabelsAndKeepsProcessMetricsOutOfTheRollups() throws Exception {
        String v011 = script("V011");
        List<String> statements = ClickHouseMigrationRunner.splitStatements(v011);
        assertEquals(5, statements.size(), "two landing views and three rollup views");
        for (String s : statements) {
            assertTrue(s.startsWith("ALTER TABLE xp_mv_") && s.contains(" MODIFY QUERY"), "in-place swap, never DROP and CREATE: " + s);
        }
        Matcher land = Pattern.compile("ALTER TABLE (xp_mv_land_metrics_[a-z]+) MODIFY QUERY.*", Pattern.DOTALL).matcher("");
        int landing = 0;
        for (String s : statements) {
            if (land.reset(s).matches()) {
                landing++;
                assertTrue(s.contains("WHERE toUInt64OrZero(ResourceAttributes['xp.tenant_id']) != 0"), land.group(1) + " must keep the tenant guard");
                for (String key : List.of("container.id", "container.name", "container.image.name", "process.pid", "process.executable.name", "process.owner")) {
                    assertTrue(s.contains("'" + key + "'"), land.group(1) + " must copy " + key);
                }
                assertFalse(s.contains("process.command_line"), "command lines must never become labels");
                assertTrue(s.contains("ResourceAttributes), Attributes) AS labels"), "datapoint attributes must win on a clash");
            }
        }
        assertEquals(2, landing);
        assertTrue(v011.contains("multiIf(NOT IsMonotonic, 'GAUGE', AggregationTemporality = 1, 'DELTA', 'COUNTER') AS kind"));
        for (String mv : List.of("xp_mv_metrics_1m", "xp_mv_metrics_5m", "xp_mv_metrics_1h")) {
            String s = statements.stream().filter(x -> x.startsWith("ALTER TABLE " + mv + " ")).findFirst().orElseThrow();
            assertTrue(s.contains("WHERE NOT startsWith(metric, 'process.')"), mv);
        }
    }

    @Test
    void v014KeepsDnsNamesTenantScopedAndDeduplicated() throws Exception {
        String v014 = script("V014");
        assertTrue(v014.contains("CREATE TABLE IF NOT EXISTS xp_dns_names"));
        assertTrue(v014.contains("tenant_id UInt64"));
        assertTrue(v014.contains("ReplacingMergeTree(last_seen)"), "a pair resent every 10 minutes must replace, not pile up");
        assertTrue(v014.contains("ORDER BY (tenant_id, ip, name, instance_id)"));
        assertTrue(v014.contains("TTL toDateTime(last_seen) + toIntervalDay(30)"));
        assertTrue(v014.contains("GRANT SELECT ON xp_dns_names TO xp_reader_role"));
        assertTrue(v014.contains("GRANT INSERT, SELECT ON xp_dns_names TO xp_writer_role"));
        assertTrue(Pattern.compile("ROW POLICY IF NOT EXISTS xp_tenant_dns_names ON xp_dns_names\\s+USING tenant_id = toUInt64OrZero\\(getSetting\\('SQL_xp_tenant'\\)\\) AS permissive TO xp_reader_role")
                .matcher(v014).find());
    }

    @Test
    void v016StoresChangesTenantScopedAndDeduplicated() throws Exception {
        String v016 = script("V016");
        assertTrue(v016.startsWith("--"), "the header comment comes first");
        assertTrue(v016.contains("CREATE TABLE IF NOT EXISTS xp_changes"));
        assertTrue(v016.contains("tenant_id UInt64"));
        assertTrue(v016.contains("ReplacingMergeTree(received_at)"), "a retried post of the same change must replace, not pile up");
        assertTrue(v016.contains("ORDER BY (tenant_id, ts, change_id)"));
        assertTrue(v016.contains("TTL toDateTime(ts) + toIntervalDay(90)"));
        assertTrue(v016.contains("resources Array(String)"));
        assertTrue(v016.contains("GRANT SELECT ON xp_changes TO xp_reader_role"));
        assertTrue(v016.contains("GRANT INSERT, SELECT ON xp_changes TO xp_writer_role"));
        assertTrue(Pattern.compile("ROW POLICY IF NOT EXISTS xp_tenant_changes ON xp_changes\\s+USING tenant_id = toUInt64OrZero\\(getSetting\\('SQL_xp_tenant'\\)\\) AS permissive TO xp_reader_role")
                .matcher(v016).find());
        assertEquals(4, ClickHouseMigrationRunner.splitStatements(v016).size(), "table, two grants and the row policy");
    }

    @Test
    void v015CountsUntracedCallersTenantScopedFillsTheLastDayOnceAndSplitsIntoItsStatements() throws Exception {
        String v015 = script("V015");
        List<String> statements = ClickHouseMigrationRunner.splitStatements(v015);
        assertEquals(6, statements.size(), "table, view, fill, two grants and the row policy: " + statements);
        assertTrue(statements.get(0).startsWith("CREATE TABLE IF NOT EXISTS xp_span_callers_1m"));
        assertTrue(statements.get(0).contains("ORDER BY (tenant_id, service, caller, instance_id, minute)"));
        assertTrue(statements.get(0).contains("TTL minute + toIntervalDay(90)"));
        assertTrue(statements.get(1).startsWith("CREATE MATERIALIZED VIEW IF NOT EXISTS xp_mv_span_callers_1m TO xp_span_callers_1m"),
                "the view comes before the fill, so new spans are counted even if the fill fails");
        String view = statements.get(1);
        String fill = statements.get(2);
        assertTrue(fill.startsWith("INSERT INTO xp_span_callers_1m"));
        // The fill counts exactly what the view counts.
        String viewSelect = view.substring(view.indexOf("WITH"), view.indexOf("WHERE"));
        String fillSelect = fill.substring(fill.indexOf("WITH"), fill.indexOf("WHERE"));
        assertEquals(viewSelect, fillSelect);
        for (String s : List.of(view, fill)) {
            assertTrue(s.contains("WHERE entry = 1 AND held = 0 AND parent_span_id = ''"), "requests no traced service made, as the services count them");
        }
        assertTrue(fill.contains("(SELECT count() FROM xp_span_callers_1m WHERE minute < toStartOfMinute(now()) - INTERVAL 1 MINUTE) = 0"),
                "a second run never counts a span twice");
        assertTrue(v015.contains("GRANT SELECT ON xp_span_callers_1m TO xp_reader_role"));
        assertTrue(v015.contains("GRANT INSERT, SELECT ON xp_span_callers_1m TO xp_writer_role"));
        assertTrue(Pattern.compile("ROW POLICY IF NOT EXISTS xp_tenant_span_callers_1m ON xp_span_callers_1m\\s+USING tenant_id = toUInt64OrZero\\(getSetting\\('SQL_xp_tenant'\\)\\) AS permissive TO xp_reader_role")
                .matcher(v015).find());
    }

    @Test
    void noSecretsOrPasswordsAreInTheScripts() throws Exception {
        String all = ClickHouseMigrationRunner.loadClasspathScripts().stream().map(s -> s.content().toLowerCase()).collect(Collectors.joining("\n"));
        assertFalse(all.contains("password"));
        assertFalse(all.contains("identified by"));
        assertFalse(all.contains("secret"));
    }
}
