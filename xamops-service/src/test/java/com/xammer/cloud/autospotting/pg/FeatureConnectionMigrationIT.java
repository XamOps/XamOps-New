package com.xammer.cloud.autospotting.pg;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code V20261228_3__feature_connection.sql} on real PostgreSQL (design section 12, repository IT): one row per
 * (account, feature), the state CHECK, the account foreign key, a delete by account, and an idempotent re-run.
 * Hibernate builds the base schema (including a constraint-less {@code feature_connection} from the entity), so the
 * fixture drops that table and lets the migration create the real one.
 */
@Tag("containers")
class FeatureConnectionMigrationIT {
    static final String VERSION = "20261228.1";

    private static void account(JdbcTemplate jdbc, long id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("account_name", "acct-" + id);
        row.put("status", "CONNECTED");
        row.put("provider", "AWS");
        row.put("client_id", 1L);
        PgHarness.insertRow(jdbc, "cloud_account", row);
    }

    private static void connection(JdbcTemplate jdbc, long accountId, String feature, String state) {
        jdbc.update("INSERT INTO feature_connection (cloud_account_id, feature, state, role_name, stack_name,"
                + " external_id) VALUES (?, ?, ?, 'XamOpsAutoSpottingRole', 'XamOps-AutoSpotting-a', 'cipher-text')",
                accountId, feature, state);
    }

    @Test
    void theMigrationEnforcesTheModelAndIsIdempotent() {
        try (PgHarness.Database db = PgHarness.hibernateBase(jdbc -> {
            jdbc.execute("DROP TABLE IF EXISTS feature_connection");
            Map<String, Object> client = new LinkedHashMap<>();
            client.put("id", 1L);
            PgHarness.insertRow(jdbc, "client", client);
            account(jdbc, 1L);
            account(jdbc, 2L);
        })) {
            JdbcTemplate jdbc = db.jdbc();
            assertThat(db.appliedVersions()).contains(VERSION);

            connection(jdbc, 1L, "AUTOSPOTTING", "PENDING");
            // one row per account and feature
            assertThatThrownBy(() -> connection(jdbc, 1L, "AUTOSPOTTING", "PENDING"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            // another feature for the same account is allowed (the table is generic, OQ-06)
            connection(jdbc, 1L, "OTHER_FEATURE", "PENDING");
            // every state of the model is accepted, anything else is not
            for (String state : new String[] {"CONNECTED", "STACK_UNREADABLE", "ROLE_MISSING", "DISCONNECTED"}) {
                jdbc.update("UPDATE feature_connection SET state = ? WHERE cloud_account_id = 1 AND feature = 'AUTOSPOTTING'",
                        state);
            }
            assertThatThrownBy(() -> jdbc.update(
                    "UPDATE feature_connection SET state = 'SUPERSEDED' WHERE cloud_account_id = 1"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            // the foreign key keeps a row from pointing at a missing account
            assertThatThrownBy(() -> connection(jdbc, 99L, "AUTOSPOTTING", "PENDING"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            // counters default
            connection(jdbc, 2L, "AUTOSPOTTING", "PENDING");
            Integer failures = jdbc.queryForObject(
                    "SELECT consecutive_failures FROM feature_connection WHERE cloud_account_id = 2", Integer.class);
            assertThat(failures).isZero();
            // delete by account, as AsConnectionService.onAccountDeleted does
            assertThat(jdbc.update("DELETE FROM feature_connection WHERE cloud_account_id = 1")).isEqualTo(2);

            // idempotent re-run
            jdbc.execute(PgHarness.migration(VERSION).sql());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM feature_connection", Integer.class)).isEqualTo(1);
        }
    }
}
