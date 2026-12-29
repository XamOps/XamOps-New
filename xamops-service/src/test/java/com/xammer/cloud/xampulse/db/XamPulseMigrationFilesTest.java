package com.xammer.cloud.xampulse.db;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Structural checks on the Postgres migrations (read straight from the source tree). */
class XamPulseMigrationFilesTest {

    private static final Path DIR = Path.of("src/main/resources/db/migration");
    private static final Pattern NAME = Pattern.compile("^V(\\d{8})_(\\d+)__(.+)\\.sql$");
    /** Tables that join to their tenant through a parent row instead of carrying cloud_account_id. */
    private static final Set<String> PARENT_JOINED = Set.of("xp_agent_credential", "xp_alert_state", "xp_incident_event", "xp_migration_log");
    /** System-wide by design, holding no tenant data: the halted agent releases of the staged rollout (one row per version). */
    private static final Set<String> SYSTEM = Set.of("xp_release_halt");

    private static long key(Path p) {
        Matcher m = NAME.matcher(p.getFileName().toString());
        assertTrue(m.matches(), p.getFileName().toString());
        return Long.parseLong(m.group(1)) * 1_000_000L + Long.parseLong(m.group(2));
    }

    private static List<Path> xamPulse() throws IOException {
        try (Stream<Path> s = Files.list(DIR)) {
            return s.filter(p -> p.getFileName().toString().contains("__xampulse_")).sorted(Comparator.comparingLong(XamPulseMigrationFilesTest::key)).toList();
        }
    }

    /**
     * Eighteen XamPulse migrations, and no version that two files share. Ordering against other teams' migrations is not
     * checked: they land later with later dates (V20261130_1 came after XamPulse's V20261124_*), production runs Flyway
     * out of order, and an applied migration is never re-ordered. Two files with one version are the real failure: a
     * merge shows no conflict and Flyway is off locally, so only start-up on UAT would find it.
     */
    @Test
    void eighteenXamPulseMigrationsExistAndNoVersionIsUsedTwice() throws IOException {
        assertEquals(18, xamPulse().size());
        Pattern versioned = Pattern.compile("^V([0-9._]+)__.+\\.sql$");
        java.util.Map<String, List<String>> byVersion = new java.util.TreeMap<>();
        try (Stream<Path> all = Files.list(DIR)) {
            for (Path p : all.toList()) {
                Matcher m = versioned.matcher(p.getFileName().toString());
                if (m.matches()) {
                    // Flyway reads "_" as "." and ignores leading zeros: V1_01 and V1.1 are the same version.
                    String v = Stream.of(m.group(1).replace('_', '.').split("\\.")).map(s -> String.valueOf(Long.parseLong(s)))
                            .reduce((a, b) -> a + "." + b).orElseThrow();
                    byVersion.computeIfAbsent(v, k -> new java.util.ArrayList<>()).add(p.getFileName().toString());
                }
            }
        }
        assertTrue(byVersion.size() > 100, "expected to read the whole migration folder");
        byVersion.forEach((v, files) -> assertEquals(1, files.size(), "version " + v + " is used by " + files));
    }

    @Test
    void migrationsAreIdempotentJsonFreeAndTenantKeyed() throws IOException {
        Pattern create = Pattern.compile("CREATE TABLE (IF NOT EXISTS )?(xp_[a-z_]+)\\s*\\((.*?)\\n\\);", Pattern.DOTALL);
        int tables = 0;
        for (Path p : xamPulse()) {
            String sql = Files.readString(p, StandardCharsets.UTF_8);
            assertFalse(sql.toLowerCase().contains("jsonb"), p + " must not use jsonb");
            assertFalse(Pattern.compile("(?i)drop\\s+table").matcher(sql).find(), p + " must not drop tables");
            Matcher m = create.matcher(sql);
            while (m.find()) {
                tables++;
                assertEquals("IF NOT EXISTS ", m.group(1), m.group(2) + " must use IF NOT EXISTS");
                if (!PARENT_JOINED.contains(m.group(2)) && !SYSTEM.contains(m.group(2))) {
                    assertTrue(m.group(3).contains("cloud_account_id"), m.group(2) + " needs cloud_account_id");
                }
            }
            for (String idx : findAll(sql, "CREATE INDEX [^\\n;]*")) {
                assertTrue(idx.contains("IF NOT EXISTS"), idx);
            }
        }
        assertEquals(21, tables, "all XamPulse tables are covered");
    }

    @Test
    void everyCloudAccountIdColumnIsIndexed() throws IOException {
        StringBuilder all = new StringBuilder();
        for (Path p : xamPulse()) {
            all.append(Files.readString(p));
        }
        Matcher t = Pattern.compile("CREATE TABLE IF NOT EXISTS (xp_[a-z_]+)\\s*\\((.*?)\\n\\);", Pattern.DOTALL).matcher(all);
        while (t.find()) {
            if (t.group(2).contains("cloud_account_id") && !t.group(1).equals("xp_account_config")) {
                assertTrue(Pattern.compile("CREATE INDEX IF NOT EXISTS \\w+ ON " + t.group(1) + " \\([^)]*cloud_account_id").matcher(all).find()
                        || t.group(2).contains("UNIQUE") || t.group(2).contains("cloud_account_id BIGINT PRIMARY KEY"),
                        t.group(1) + " lacks an index on cloud_account_id");
            }
        }
    }

    @Test
    void alertStateKeyAndTabGrantGuard() throws IOException {
        String alerting = Files.readString(DIR.resolve("V20261124_2__xampulse_alerting.sql"));
        assertTrue(alerting.contains("PRIMARY KEY (rule_id, group_key)"));
        String predefined = Files.readString(DIR.resolve("V20261205_1__xampulse_predefined_alerts.sql"));
        assertTrue(predefined.contains("ADD COLUMN IF NOT EXISTS origin"));
        assertTrue(predefined.contains("predefined_email_sent_at"));
        assertTrue(predefined.contains("CREATE TABLE IF NOT EXISTS xp_predefined_alert_state"));
        assertTrue(predefined.contains("cloud_account_id, condition_key, resource_key"));
        assertTrue(predefined.contains("active_incident_id BIGINT REFERENCES xp_incident(id)"));
        String grants = Files.readString(DIR.resolve("V20261124_5__xampulse_tab_access_grants.sql"));
        assertTrue(grants.contains("to_regclass('user_tab_access')"));
        assertTrue(grants.contains("NOT EXISTS"));
        for (String k : List.of("xp-overview", "xp-hosts", "xp-containers", "xp-logs", "xp-metrics", "xp-alerts", "xp-insights", "xp-setup")) {
            assertTrue(grants.contains("'" + k + "'"), k);
        }
        assertTrue(grants.contains("'secops-xamsecure', 'finops-cost'"));
    }

    private static List<String> findAll(String s, String regex) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile(regex).matcher(s);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }
}
