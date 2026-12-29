package com.xammer.cloud.autospotting.pg;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
/**
 * {@code V20261231_12__feature_connection_control_gap.sql} on real PostgreSQL: one open gap per account and feature,
 * closed gaps may repeat, the gap survives the connection row (no foreign key), and an idempotent re-run.
 */
@Tag("containers")
class FeatureConnectionControlGapMigrationIT {
    static final String VERSION = "20261231.11";
    private static void gap(JdbcTemplate jdbc, long accountId, String endedAt) {
        jdbc.update("INSERT INTO feature_connection_control_gap (cloud_account_id, feature, reason, started_at,"
                + " ended_at) VALUES (?, 'AUTOSPOTTING', 'ROLE_MISSING', now(), " + endedAt + ")", accountId);
    }
    @Test
    void theMigrationAllowsOnlyOneOpenGapAndIsIdempotent() {
        try (PgHarness.Database db = PgHarness.hibernateBase(jdbc -> jdbc.execute(
                "DROP TABLE IF EXISTS feature_connection_control_gap"))) {
            JdbcTemplate jdbc = db.jdbc();
            assertThat(db.appliedVersions()).contains(VERSION);
            gap(jdbc, 7L, "now()");
            gap(jdbc, 7L, "now()");
            gap(jdbc, 7L, "NULL");
            assertThatThrownBy(() -> gap(jdbc, 7L, "NULL")).isInstanceOf(DataIntegrityViolationException.class);
            gap(jdbc, 8L, "NULL");
            jdbc.execute(PgHarness.migration(VERSION).sql());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM feature_connection_control_gap", Integer.class))
                    .isEqualTo(4);
        }
    }
}
