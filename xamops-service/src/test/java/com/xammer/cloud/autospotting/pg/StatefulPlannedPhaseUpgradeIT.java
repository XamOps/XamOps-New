package com.xammer.cloud.autospotting.pg;

import com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Round-2 review #1: a database that already has {@code spot_stateful_handoff} from V20261228_1 (built before
 * {@code planned_operation_phase} existed) gets the column from V20261228_2, and the code that writes and reads it works
 * on the upgraded schema. V20261228_1 keeps its original checksum, so such a database also passes Flyway validation.
 */
@Tag("containers")
class StatefulPlannedPhaseUpgradeIT {

    private static boolean hasColumn(JdbcTemplate jdbc) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = current_schema()"
                + " AND table_name = 'spot_stateful_handoff' AND column_name = 'planned_operation_phase'", Integer.class);
        return n != null && n == 1;
    }

    @Test
    void aSchemaFromV20261228_1GetsThePlannedPhaseColumnAndTheF3QueryWorks() {
        try (PgHarness.Database db = PgHarness.hibernateBaseUpTo("20261228.1")) {
            JdbcTemplate jdbc = db.jdbc();
            assertThat(PgHarness.tableExists(jdbc, "spot_stateful_handoff")).isTrue();
            assertThat(hasColumn(jdbc)).as("the pre-fix schema has no column").isFalse();
            UUID g = StatefulReviewFixesIT.group(jdbc);
            UUID op = StatefulReviewFixesIT.op(jdbc, g, "ENABLE", "SUCCEEDED", "COMPENSATING", null);
            UUID before = StatefulReviewFixesIT.handoff(jdbc, g, op, null);

            db.migrateRest();

            assertThat(db.appliedVersions()).contains("20261228.2");
            assertThat(hasColumn(jdbc)).isTrue();
            StatefulStore store = new StatefulStore(jdbc.getDataSource());
            // a handoff written before the upgrade has no leg: the pause is kept
            assertThat(store.failureAnsweredByCompensation(before)).isFalse();
            store.setPlannedPhase(before, "FORWARD");
            assertThat(store.failureAnsweredByCompensation(before)).isTrue();
            // a second run of the additive migration changes nothing
            jdbc.execute(PgHarness.migration("20261228.2").sql());
            assertThat(hasColumn(jdbc)).isTrue();
        }
    }
}
