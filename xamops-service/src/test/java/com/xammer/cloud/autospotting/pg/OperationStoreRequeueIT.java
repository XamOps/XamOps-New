package com.xammer.cloud.autospotting.pg;

import com.xammer.cloud.service.autospotting.core.ops.OperationStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * F-5 (stateful live test 2026-12-25, review #10) on real PostgreSQL: the requeue after a lost lease moves only a
 * RUNNING op to WAITING, due now, and leaves an op another holder already moved on untouched.
 */
@Tag("containers")
class OperationStoreRequeueIT {

    @Test
    void onlyARunningOpIsRequeuedAndItBecomesDueAtOnce() {
        try (PgHarness.Database db = PgHarness.emptySchema();
             AnnotationConfigApplicationContext ctx = OpsContexts.contextFor(db)) {
            JdbcTemplate jdbc = db.jdbc();
            OperationStore store = ctx.getBean(OperationStore.class);
            UUID g = StatefulReviewFixesIT.group(jdbc);
            UUID running = StatefulReviewFixesIT.op(jdbc, g, "ENABLE", "RUNNING", "FORWARD", null);

            assertThat(store.requeueAfterLeaseLoss(running)).isTrue();
            assertThat(jdbc.queryForObject("SELECT status || '/' || wait_reason FROM spot_operation WHERE id = ?", String.class, running))
                    .isEqualTo("WAITING/BACKOFF");
            assertThat(jdbc.queryForObject("SELECT next_attempt_at <= now() FROM spot_operation WHERE id = ?", Boolean.class, running))
                    .isTrue();
            // already moved on (WAITING, then claimed by another holder, or finished): nothing changes
            assertThat(store.requeueAfterLeaseLoss(running)).isFalse();
            for (String status : new String[] {"QUEUED", "SUCCEEDED", "FAILED", "CANCELLED"}) {
                UUID other = StatefulReviewFixesIT.op(jdbc, g, "CONFIG_APPLY", status, "FORWARD", null);
                assertThat(store.requeueAfterLeaseLoss(other)).as(status).isFalse();
                assertThat(jdbc.queryForObject("SELECT status FROM spot_operation WHERE id = ?", String.class, other)).isEqualTo(status);
            }
        }
    }
}
