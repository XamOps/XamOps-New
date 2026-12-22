package com.xammer.cloud.autospotting.pg;

import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.service.autospotting.aws.InstanceEventSql;
import com.xammer.cloud.service.autospotting.cost.InstanceIntervalReader;
import com.xammer.cloud.service.autospotting.cost.InstanceIntervalReader.Interval;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** FEAT-003: LAUNCH rows are joined to the TERMINATE row of the same group and instance, scoped to the account. */
@Tag("containers")
class InstanceIntervalReaderIT {

    private static final Instant SINCE = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2027-01-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private PgHarness.Database db;
    private JdbcTemplate jdbc;
    private InstanceIntervalReader reader;
    private UUID mine;
    private UUID other;

    private UUID group(long account, String key) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO spot_group (id, provider, cloud_account_id, client_id, group_key, state,"
                + " config_mode, state_changed_at, created_by, created_at, updated_at)"
                + " VALUES (?, 'AWS', ?, 1, ?, ?, 'MANAGED', now(), 't', now(), now())", id, account, key,
                GroupState.ACTIVE.name());
        return id;
    }

    private void event(UUID g, String type, String id, String instanceType, String lifecycle, String at) {
        InstanceEventSql.upsert(jdbc, g, type, "inst:" + id, id, instanceType, "ap-south-1a", lifecycle, null,
                Instant.parse(at), "SWEEP", NOW);
    }

    @BeforeEach
    void setUp() {
        db = PgHarness.emptySchema();
        jdbc = db.jdbc();
        reader = new InstanceIntervalReader(jdbc);
        mine = group(1, "ap-south-1/web");
        other = group(2, "ap-south-1/other");
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    @Test
    void launchesJoinTheirTerminateRowAndOpenOnesHaveNoEnd() {
        event(mine, "LAUNCH", "i-1", "c5a.large", "spot", "2026-12-22T10:00:00Z");
        event(mine, "TERMINATE", "i-1", null, null, "2026-12-22T14:00:00Z");
        event(mine, "LAUNCH", "i-2", "m5.large", "on-demand", "2026-12-23T01:00:00Z");

        List<Interval> rows = reader.read(1L, SINCE, UNTIL);

        assertThat(rows).hasSize(2);
        Interval closed = rows.stream().filter(r -> r.instanceId().equals("i-1")).findFirst().orElseThrow();
        assertThat(closed.type()).isEqualTo("c5a.large");
        assertThat(closed.lifecycle()).isEqualTo("spot");
        assertThat(closed.zone()).isEqualTo("ap-south-1a");
        assertThat(closed.start()).isEqualTo(Instant.parse("2026-12-22T10:00:00Z"));
        assertThat(closed.end()).isEqualTo(Instant.parse("2026-12-22T14:00:00Z"));
        Interval open = rows.stream().filter(r -> r.instanceId().equals("i-2")).findFirst().orElseThrow();
        assertThat(open.end()).isNull();
        assertThat(open.groupId()).isEqualTo(mine);
    }

    @Test
    void otherAccountsGroupsAreNeverRead() {
        event(other, "LAUNCH", "i-9", "c5a.large", "spot", "2026-12-22T10:00:00Z");
        assertThat(reader.read(1L, SINCE, UNTIL)).isEmpty();
    }

    @Test
    void anIntervalThatEndedBeforeTheWindowOrStartedAfterItIsLeftOut() {
        event(mine, "LAUNCH", "i-old", "c5a.large", "spot", "2026-11-20T10:00:00Z");
        event(mine, "TERMINATE", "i-old", null, null, "2026-11-25T10:00:00Z");
        event(mine, "LAUNCH", "i-late", "c5a.large", "spot", "2027-01-02T00:00:00Z");
        event(mine, "LAUNCH", "i-span", "c5a.large", "spot", "2026-11-30T20:00:00Z");
        event(mine, "TERMINATE", "i-span", null, null, "2026-12-01T02:00:00Z");

        assertThat(reader.read(1L, SINCE, UNTIL)).extracting(Interval::instanceId).containsExactly("i-span");
    }

    @Test
    void aLaunchWithoutAnInstanceIdIsIgnored() {
        jdbc.update("INSERT INTO spot_group_event (provider, group_id, event_type, event_key, occurred_at, source,"
                + " recorded_at) VALUES ('AWS', ?, 'LAUNCH', 'act-1', ?, 'EVENT', now())", mine,
                Timestamp.from(Instant.parse("2026-12-22T10:00:00Z")));
        assertThat(reader.read(1L, SINCE, UNTIL)).isEmpty();
    }
}
