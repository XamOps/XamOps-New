package com.xammer.cloud.autospotting.pg;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.aws.InstanceEventSql;
import com.xammer.cloud.service.autospotting.aws.AwsLaunchEventRecorder;
import com.xammer.cloud.service.autospotting.aws.events.AwsEventStore;
import com.xammer.cloud.service.autospotting.core.reconcile.GroupInstanceIndex;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import software.amazon.awssdk.services.autoscaling.model.Activity;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * A launch seen by the reconciler sweep, the event pipeline and the activity poll is one {@code spot_group_event}
 * row with its type and lifecycle filled, in any arrival order; an instance launched before the group row existed
 * records nothing (FEAT-002: Analytics showed 0 Spot launches).
 */
@Tag("containers")
class LaunchEventDedupeIT {
    private static final Instant CREATED = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant LAUNCHED = Instant.parse("2026-12-22T10:00:00Z");
    private static final Instant SWEEP_AT = Instant.parse("2026-12-22T10:05:00Z");
    private PgHarness.Database db;
    private JdbcTemplate jdbc;
    private UUID group;
    private SpotGroup spotGroup;
    private GroupInstanceIndex index;
    private AwsEventStore store;
    private AwsLaunchEventRecorder recorder;
    @BeforeEach
    void setUp() {
        db = PgHarness.emptySchema();
        jdbc = db.jdbc();
        group = UUID.randomUUID();
        jdbc.update("INSERT INTO spot_group (id, provider, cloud_account_id, client_id, group_key, state,"
                + " config_mode, state_changed_at, created_by, created_at, updated_at)"
                + " VALUES (?, 'AWS', 1, 1, 'ap-south-1/web-asg', ?, 'MANAGED', now(), 't', ?, now())", group,
                GroupState.ACTIVE.name(), Timestamp.from(CREATED));
        jdbc.update("INSERT INTO spot_plan (id, group_id, cloud_account_id, kind, status, from_state, version,"
                + " schema_version, live_fingerprint, body, requires_full_spot_optin, warning_ids, dry_run,"
                + " created_by, created_at, expires_at, confirmed_at)"
                + " VALUES (?, ?, 1, 'ENABLE', 'CONFIRMED', 'UNMANAGED', 1, 1, 'fp', CAST('{}' AS jsonb), false,"
                + " CAST('[]' AS jsonb), false, 'tester', ?, ?, ?)",
                UUID.randomUUID(), group, Timestamp.from(CREATED), Timestamp.from(CREATED.plusSeconds(900)), Timestamp.from(CREATED));
        spotGroup = new SpotGroup();
        spotGroup.setId(group);
        spotGroup.setGroupKey("ap-south-1/web-asg");
        spotGroup.setCreatedAt(CREATED);
        index = new GroupInstanceIndex(jdbc, new ObjectMapper());
        store = new AwsEventStore(jdbc);
        recorder = new AwsLaunchEventRecorder(jdbc);
    }
    @AfterEach
    void tearDown() {
        db.close();
    }
    private static String health(String id, String type, String lifecycle, Instant launchedAt) {
        return "{\"instanceIds\":[\"" + id + "\"],\"instanceFacts\":[{\"id\":\"" + id + "\",\"type\":\"" + type
                + "\",\"lifecycle\":\"" + lifecycle + "\",\"az\":\"ap-south-1a\",\"launchedAt\":\"" + launchedAt
                + "\",\"platform\":\"Linux/UNIX\"}]}";
    }
    private List<Map<String, Object>> launches() {
        return jdbc.queryForList("SELECT * FROM spot_group_event WHERE event_type = 'LAUNCH'");
    }
    private void assertOneEnrichedSpotLaunch() {
        List<Map<String, Object>> rows = launches();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("lifecycle", "spot").containsEntry("instance_type", "c5a.large")
                .containsEntry("instance_id", "i-1").containsEntry("zone", "ap-south-1a");
    }
    @Test
    void aSweepAloneRecordsOneSpotLaunchWithTypeAndLifecycle() {
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT);
        assertOneEnrichedSpotLaunch();
        assertThat(launches().get(0)).containsEntry("event_key", "inst:i-1").containsEntry("source", "SWEEP");
        assertThat(((Timestamp) launches().get(0).get("occurred_at")).toInstant()).isEqualTo(LAUNCHED);
        // The index carries the lifecycle for later events, and the Analytics query counts it as a Spot launch.
        assertThat(store.lifecycleOf("i-1")).isEqualTo("spot");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM spot_group_event WHERE event_type = 'LAUNCH'"
                + " AND lifecycle = 'spot' AND instance_type IS NOT NULL", Integer.class)).isEqualTo(1);
        // A second sweep is a no-op.
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT.plusSeconds(300));
        assertThat(launches()).hasSize(1);
    }
    @Test
    void anEventRowWithNoTypeIsEnrichedByTheSweep() {
        store.insertEvent(group, "LAUNCH", "act-1", "i-1", null, "ap-south-1a", null, null, LAUNCHED.plusSeconds(20),
                SWEEP_AT);
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT);
        assertOneEnrichedSpotLaunch();
        assertThat(launches().get(0)).containsEntry("event_key", "act-1").containsEntry("source", "EVENT");
        assertThat(((Timestamp) launches().get(0).get("occurred_at")).toInstant()).isEqualTo(LAUNCHED.plusSeconds(20));
    }
    @Test
    void aSweepRowIsEnrichedAndTimedByTheLaterEvent() {
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT);
        store.insertEvent(group, "LAUNCH", "act-1", "i-1", null, "ap-south-1a", null, null, LAUNCHED.plusSeconds(20),
                SWEEP_AT.plusSeconds(60));
        assertOneEnrichedSpotLaunch();
        assertThat(launches().get(0)).containsEntry("source", "EVENT");
        assertThat(((Timestamp) launches().get(0).get("occurred_at")).toInstant()).isEqualTo(LAUNCHED.plusSeconds(20));
    }
    @Test
    void aPollRowIsEnrichedByTheSweepAndNotDuplicated() {
        Activity launch = Activity.builder().activityId("act-9").description("Launching a new EC2 instance: i-1")
                .statusCode("Successful").startTime(LAUNCHED.plusSeconds(15))
                .details("{\"Availability Zone\":\"ap-south-1a\"}").build();
        assertThat(recorder.record(group, List.of(launch), SWEEP_AT)).isEqualTo(1);
        assertThat(launches().get(0).get("lifecycle")).isNull();
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT);
        assertOneEnrichedSpotLaunch();
        assertThat(launches().get(0)).containsEntry("event_key", "act-9").containsEntry("source", "POLL");
        // Polling the same activity again changes nothing.
        recorder.record(group, List.of(launch), SWEEP_AT.plusSeconds(60));
        assertThat(launches()).hasSize(1);
    }
    @Test
    void anInstanceLaunchedBeforeTheGroupWasCreatedRecordsNothing() {
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", CREATED.minusSeconds(3600)), SWEEP_AT);
        assertThat(launches()).isEmpty();
        // It is still indexed, so a later event resolves its group and lifecycle.
        assertThat(store.lifecycleOf("i-1")).isEqualTo("spot");
    }

    @Test
    void aLaunchBeforeTheEnablePlanIsConfirmedRecordsNothing() {
        jdbc.update("UPDATE spot_plan SET confirmed_at = NULL, status = 'OPEN' WHERE group_id = ?", group);
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", CREATED.plusSeconds(3600)), SWEEP_AT);
        assertThat(launches()).isEmpty();
        assertThat(store.lifecycleOf("i-1")).isEqualTo("spot");
    }

    private List<Map<String, Object>> terminates() {
        return jdbc.queryForList("SELECT * FROM spot_group_event WHERE event_type = 'TERMINATE'");
    }

    @Test
    void anInstanceThatLeftTheGroupGetsOneSweepTerminateRow() {
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT);
        Instant gone = SWEEP_AT.plusSeconds(600);
        index.sync(spotGroup, "{\"instanceIds\":[]}", gone);
        assertThat(terminates()).hasSize(1);
        assertThat(terminates().get(0)).containsEntry("event_key", "inst:i-1").containsEntry("instance_id", "i-1")
                .containsEntry("source", "SWEEP").containsEntry("lifecycle", "spot");
        assertThat(((Timestamp) terminates().get(0).get("occurred_at")).toInstant()).isEqualTo(gone);
        // Later sweeps with the instance still gone add nothing.
        index.sync(spotGroup, "{\"instanceIds\":[]}", gone.plusSeconds(300));
        assertThat(terminates()).hasSize(1);
    }

    @Test
    void aTerminateEventOverwritesTheSweepTimeOfTheSameInstance() {
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT);
        Instant gone = SWEEP_AT.plusSeconds(600);
        index.sync(spotGroup, "{\"instanceIds\":[]}", gone);
        Instant real = SWEEP_AT.plusSeconds(120);
        store.insertEvent(group, "TERMINATE", "act-7", "i-1", null, "ap-south-1a", null, null, real,
                gone.plusSeconds(30));
        assertThat(terminates()).hasSize(1);
        assertThat(terminates().get(0)).containsEntry("source", "EVENT");
        assertThat(((Timestamp) terminates().get(0).get("occurred_at")).toInstant()).isEqualTo(real);
    }

    @Test
    void aStillRunningInstanceGetsNoTerminateRow() {
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT);
        index.sync(spotGroup, health("i-1", "c5a.large", "spot", LAUNCHED), SWEEP_AT.plusSeconds(300));
        assertThat(terminates()).isEmpty();
    }
    @Test
    void concurrentEventAndSweepWritersLeaveOneRowPerInstance() throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 25; i++) {
                String id = "i-c" + i;
                java.util.concurrent.CyclicBarrier gate = new java.util.concurrent.CyclicBarrier(2);
                var a = pool.submit(() -> {
                    gate.await();
                    store.insertEvent(group, "LAUNCH", "act-" + id, id, null, "ap-south-1a", null, null,
                            LAUNCHED.plusSeconds(20), SWEEP_AT);
                    return null;
                });
                var b = pool.submit(() -> {
                    gate.await();
                    index.sync(spotGroup, health(id, "c5a.large", "spot", LAUNCHED), SWEEP_AT);
                    return null;
                });
                a.get(30, java.util.concurrent.TimeUnit.SECONDS);
                b.get(30, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM spot_group_event WHERE event_type = 'LAUNCH'"
                        + " AND instance_id = ?", Integer.class, id)).as(id).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aSweepFactForAPreManagedInstanceFillsThePollRowAndInsertsNothing() {
        Instant before = CREATED.minusSeconds(3600);
        InstanceEventSql.upsert(jdbc, group, "LAUNCH", "act-1", "i-old", null, null, null, null, before, "POLL", SWEEP_AT);
        jdbc.update("INSERT INTO spot_group_event (provider, group_id, event_type, event_key, instance_id, occurred_at,"
                + " source, recorded_at) VALUES ('AWS', ?, 'INTERRUPTION_WARNING', 'w1', 'i-old', ?, 'EVENT', now())",
                group, Timestamp.from(SWEEP_AT));
        index.sync(spotGroup, health("i-old", "m5.large", "on-demand", before), SWEEP_AT);
        List<Map<String, Object>> rows = launches();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("instance_type", "m5.large").containsEntry("lifecycle", "on-demand")
                .containsEntry("source", "POLL");
        assertThat(jdbc.queryForObject("SELECT instance_type FROM spot_group_event WHERE event_type = 'INTERRUPTION_WARNING'",
                String.class)).isEqualTo("m5.large");
        // a pre-managed instance with no row at all gets none
        index.sync(spotGroup, health("i-none", "m5.large", "on-demand", before), SWEEP_AT.plusSeconds(300));
        assertThat(launches()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT platform_details FROM spot_group WHERE id = ?", String.class, group))
                .isEqualTo("Linux/UNIX");
    }
}
