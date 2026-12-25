package com.xammer.cloud.autospotting.pg;

import com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The SQL of the stateful review fixes on real PostgreSQL (review of 2026-12-25): which finished operations count as
 * having undone themselves (F-3, review #3).
 */
@Tag("containers")
class StatefulReviewFixesIT {

    static UUID group(JdbcTemplate jdbc) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO spot_group (id, provider, cloud_account_id, client_id, group_key, state, config_mode,"
                + " state_changed_at, created_by, created_at, updated_at) VALUES (?, 'AWS', 7, 1, ?, 'ACTIVE', 'MANAGED',"
                + " ?, 'test', ?, ?)", id, "ap-south-1/g-" + id, now, now, now);
        return id;
    }

    static UUID op(JdbcTemplate jdbc, UUID group, String kind, String status, String phase, UUID preemptedBy) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO spot_operation (id, group_id, cloud_account_id, kind, action_class, status, phase, prior_state,"
                        + " compensation_target, requested_by, deadline_at, created_at, updated_at, preempted_by_op)"
                        + " VALUES (?, ?, 7, ?, 'PROGRESS', ?, ?, 'UNMANAGED', 'SNAPSHOT', 'test', ?, ?, ?, ?)",
                id, group, kind, status, phase, Timestamp.from(Instant.now().plusSeconds(3600)), now, now, preemptedBy);
        return id;
    }

    @Test
    void onlyAnOperationThatProvablyUndidItselfCountsAsCompensated() {
        try (PgHarness.Database db = PgHarness.emptySchema()) {
            JdbcTemplate jdbc = db.jdbc();
            StatefulStore store = new StatefulStore(jdbc.getDataSource());
            UUID g = group(jdbc);
            UUID succeeded = op(jdbc, g, "ENABLE", "SUCCEEDED", "COMPENSATING", null);
            UUID failed = op(jdbc, g, "ENABLE", "FAILED", "COMPENSATING", null);
            UUID forward = op(jdbc, g, "ENABLE", "FAILED", "FORWARD", null);
            UUID revertOk = op(jdbc, g, "REVERT", "SUCCEEDED", "FORWARD", null);
            UUID revertFailed = op(jdbc, g, "REVERT", "FAILED", "FORWARD", null);
            UUID cancelledByGoodRevert = op(jdbc, g, "ENABLE", "CANCELLED", "COMPENSATING", revertOk);
            UUID cancelledByFailedRevert = op(jdbc, g, "ENABLE", "CANCELLED", "COMPENSATING", revertFailed);
            assertThat(store.operationFinishedCompensated(succeeded)).isTrue();
            assertThat(store.operationFinishedCompensated(cancelledByGoodRevert)).isTrue();
            assertThat(store.operationFinishedCompensated(failed)).as("a failed compensation keeps the pause").isFalse();
            assertThat(store.operationFinishedCompensated(forward)).isFalse();
            assertThat(store.operationFinishedCompensated(cancelledByFailedRevert)).isFalse();
            assertThat(store.operationFinishedCompensated(null)).isFalse();
        }
    }
}
