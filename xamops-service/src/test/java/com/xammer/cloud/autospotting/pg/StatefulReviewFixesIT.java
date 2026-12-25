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
 * having undone themselves, and which leg planned a failed handoff (F-3, reviews #3 and #7).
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

    static UUID handoff(JdbcTemplate jdbc, UUID group, UUID op, String plannedPhase) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO spot_stateful_handoff (id, group_id, cloud_account_id, trigger, decision, planned_operation_id,"
                        + " idempotency_key, status, deadline_at, created_at, updated_at) VALUES (?, ?, 7, 'LAUNCH_HOOK', 'MOVE', ?,"
                        + " ?, 'FAILED', ?, ?, ?)", id, group, op, "k-" + id, now, now, now);
        return id;
    }

    @Test
    void aRecordedNoticeCountsAsAnInterruptionForTheDrainButNotForDonorChoice() {
        // Round-2 review #6: the RECORD_ONLY row ends a drain wait; donor selection (lastEventAt) ignores it.
        try (PgHarness.Database db = PgHarness.hibernateBase(jdbc0 -> { })) {
            JdbcTemplate jdbc = db.jdbc();
            StatefulStore store = new StatefulStore(jdbc.getDataSource());
            UUID g = group(jdbc);
            Instant now = Instant.now();
            var row = com.xammer.cloud.service.autospotting.aws.stateful.StatefulHandoffService.recorded(
                    new com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow(UUID.randomUUID(), g, 7L, null,
                            com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger.INTERRUPTION, null, null,
                            "i-donor", null, null, null, "ev-1", null, "sfi:ev-1",
                            com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus.QUEUED, "FORWARD", 0, null,
                            null, null, "SYSTEM", now, now.plusSeconds(120), now, now, null, 0L));
            assertThat(store.insertHandoff(row)).isTrue();
            assertThat(store.insertHandoff(row)).as("a redelivered notice is recorded once").isFalse();
            assertThat(store.interruptionNoticed(g, "i-donor", now.minusSeconds(120))).isTrue();
            assertThat(store.interruptionNoticed(g, "i-other", now.minusSeconds(120))).isFalse();
            assertThat(store.lastEventAt(g, "i-donor")).isEmpty();
            assertThat(store.openHandoffs()).isEmpty();
        }
    }

    @Test
    void onlyAFailureOfTheForwardLegOfAnOperationThatProvablyUndidItselfIsAnswered() {
        try (PgHarness.Database db = PgHarness.hibernateBase(jdbc0 -> { })) {
            JdbcTemplate jdbc = db.jdbc();
            StatefulStore store = new StatefulStore(jdbc.getDataSource());
            UUID g = group(jdbc);
            UUID succeeded = op(jdbc, g, "ENABLE", "SUCCEEDED", "COMPENSATING", null);
            UUID failed = op(jdbc, g, "ENABLE", "FAILED", "COMPENSATING", null);
            UUID forwardOnly = op(jdbc, g, "FALLBACK_ENTER", "SUCCEEDED", "FORWARD", null);
            UUID revertOk = op(jdbc, g, "REVERT", "SUCCEEDED", "FORWARD", null);
            UUID revertFailed = op(jdbc, g, "REVERT", "FAILED", "FORWARD", null);
            UUID cancelledByGoodRevert = op(jdbc, g, "ENABLE", "CANCELLED", "COMPENSATING", revertOk);
            UUID cancelledByFailedRevert = op(jdbc, g, "ENABLE", "CANCELLED", "COMPENSATING", revertFailed);

            UUID h1 = handoff(jdbc, g, succeeded, null);
            store.setPlannedPhase(h1, "FORWARD");
            assertThat(store.failureAnsweredByCompensation(h1)).isTrue();
            UUID h2 = handoff(jdbc, g, cancelledByGoodRevert, null);
            store.setPlannedPhase(h2, "FORWARD");
            assertThat(store.failureAnsweredByCompensation(h2)).isTrue();
            // review #3: a compensation that failed, or a REVERT that failed, keeps the pause
            UUID h3 = handoff(jdbc, g, failed, null);
            store.setPlannedPhase(h3, "FORWARD");
            assertThat(store.failureAnsweredByCompensation(h3)).isFalse();
            UUID h4 = handoff(jdbc, g, cancelledByFailedRevert, null);
            store.setPlannedPhase(h4, "FORWARD");
            assertThat(store.failureAnsweredByCompensation(h4)).isFalse();
            // a forward-only op that succeeded did not undo its failed handoffs
            UUID h5 = handoff(jdbc, g, forwardOnly, null);
            store.setPlannedPhase(h5, "FORWARD");
            assertThat(store.failureAnsweredByCompensation(h5)).isFalse();
            // review #7: a handoff the compensation leg planned itself is not undone by that compensation
            UUID h6 = handoff(jdbc, g, succeeded, null);
            store.setPlannedPhase(h6, "COMPENSATING");
            assertThat(store.failureAnsweredByCompensation(h6)).isFalse();
            // no recorded leg (and no planned operation): keep the pause
            assertThat(store.failureAnsweredByCompensation(handoff(jdbc, g, succeeded, null))).isFalse();
            assertThat(store.failureAnsweredByCompensation(handoff(jdbc, g, null, null))).isFalse();
            assertThat(store.failureAnsweredByCompensation(null)).isFalse();
        }
    }
}
