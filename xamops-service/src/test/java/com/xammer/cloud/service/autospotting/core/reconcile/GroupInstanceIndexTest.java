package com.xammer.cloud.service.autospotting.core.reconcile;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
/** FEAT-002: the sweep parses the instance facts, indexes lifecycle and records launches after group creation. */
class GroupInstanceIndexTest {
    private static final Instant CREATED = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-22T10:05:00Z");
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final GroupInstanceIndex index = new GroupInstanceIndex(jdbc, new ObjectMapper());
    private final List<List<Object>> calls = new ArrayList<>();
    private final UUID id = UUID.randomUUID();
    private SpotGroup group() {
        SpotGroup g = new SpotGroup();
        g.setId(id);
        g.setGroupKey("ap-south-1/web-asg");
        g.setCreatedAt(CREATED);
        return g;
    }
    @SuppressWarnings("unchecked")
    private void confirmedAt(Instant at) {
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
                .thenReturn(at == null ? List.of() : List.of(java.sql.Timestamp.from(at)));
    }

    private void capture() {
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
            calls.add(Arrays.asList(inv.getArguments()));
            return 0;
        });
    }
    private static String fact(String id, String type, String lifecycle, String launchedAt) {
        return "{\"id\":\"" + id + "\",\"type\":\"" + type + "\",\"lifecycle\":\"" + lifecycle
                + "\",\"az\":\"ap-south-1a\",\"launchedAt\":" + (launchedAt == null ? "null" : "\"" + launchedAt + "\"")
                + ",\"platform\":\"Linux/UNIX\"}";
    }
    private List<List<Object>> withSql(String fragment) {
        return calls.stream().filter(c -> ((String) c.get(0)).contains(fragment)).toList();
    }
    @Test
    void writesLifecycleToTheIndexAndRecordsOnlyLaunchesAfterManagementStarted() {
        capture();
        confirmedAt(CREATED);
        String health = "{\"instanceIds\":[\"i-new\",\"i-old\",\"i-nofact\"],\"instanceFacts\":["
                + fact("i-new", "c5a.large", "spot", "2026-12-22T10:00:00Z") + ","
                + fact("i-old", "m5.large", "on-demand", "2026-12-19T10:00:00Z") + "]}";
        index.sync(group(), health, NOW);
        List<List<Object>> idx = withSql("INSERT INTO spot_group_instance");
        assertThat(idx).hasSize(3);
        assertThat(idx.get(0)).contains("i-new", "spot");
        assertThat(idx.get(1)).contains("i-old", "on-demand");
        assertThat(idx.get(2)).contains("i-nofact").doesNotContain("spot", "on-demand");
        // Only i-new is a launch: one locked enrich-or-insert (InstanceEventSql runs on its own connection; the
        // row contents are asserted in LaunchEventDedupeIT).
        verify(jdbc, times(1)).execute(any(ConnectionCallback.class));
    }
    @Test
    void aLaunchBetweenPlanCreationAndConfirmationIsNotAnAutoSpottingLaunch() {
        capture();
        confirmedAt(null); // the plan row exists (created_at is set) but no ENABLE/ADOPT plan is confirmed yet
        String health = "{\"instanceIds\":[\"i-new\"],\"instanceFacts\":["
                + fact("i-new", "c5a.large", "spot", "2026-12-22T10:00:00Z") + "]}";
        index.sync(group(), health, NOW);
        assertThat(withSql("INSERT INTO spot_group_instance")).hasSize(1);
        verify(jdbc, times(0)).execute(any(ConnectionCallback.class));
    }

    @Test
    void aLaunchBeforeTheConfirmedStartIsNotRecordedButOneAfterIs() {
        capture();
        confirmedAt(Instant.parse("2026-12-22T10:30:00Z"));
        String health = "{\"instanceIds\":[\"i-a\",\"i-b\"],\"instanceFacts\":["
                + fact("i-a", "c5a.large", "spot", "2026-12-22T10:00:00Z") + ","
                + fact("i-b", "c5a.large", "spot", "2026-12-22T10:40:00Z") + "]}";
        index.sync(group(), health, NOW.plusSeconds(3600));
        verify(jdbc, times(1)).execute(any(ConnectionCallback.class));
    }

    @Test
    void aHealthJsonWithoutFactsStillIndexesTheIdsAndRecordsNoLaunch() {
        capture();
        index.sync(group(), "{\"instanceIds\":[\"i-1\"]}", NOW);
        assertThat(withSql("INSERT INTO spot_group_instance")).hasSize(1);
        assertThat(withSql("spot_group_event")).isEmpty();
    }
    @Test
    void neverThrows() {
        confirmedAt(CREATED);
        doThrow(new RuntimeException("db down")).when(jdbc).update(anyString(), any(Object[].class));
        String health = "{\"instanceIds\":[\"i-1\"],\"instanceFacts\":[" + fact("i-1", "c5a.large", "spot",
                "2026-12-22T10:00:00Z") + "]}";
        assertThatCode(() -> index.sync(group(), health, NOW)).doesNotThrowAnyException();
    }
    @Test
    @SuppressWarnings("unchecked")
    void aDepartedInstanceWhoseTerminateFailedStaysIndexedAndIsRetriedNextSweep() {
        capture();
        confirmedAt(CREATED);
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(java.util.Map.<String, Object>of("instance_id", "i-gone", "lifecycle", "spot")));
        when(jdbc.execute(any(ConnectionCallback.class)))
                .thenThrow(new RuntimeException("db blip"))
                .thenReturn(1);
        String health = "{\"instanceIds\":[]}";
        index.sync(group(), health, NOW);
        assertThat(withSql("DELETE FROM spot_group_instance")).isEmpty(); // nothing deleted: the interval is still open
        index.sync(group(), health, NOW.plusSeconds(300));
        List<List<Object>> deletes = withSql("DELETE FROM spot_group_instance");
        assertThat(deletes).hasSize(1); // the retry recorded the TERMINATE, then removed the row
        assertThat(deletes.get(0)).contains("i-gone");
        verify(jdbc, times(2)).execute(any(ConnectionCallback.class));
    }
    @Test
    void aPreManagementInstanceFillsItsExistingRowsAndInsertsNoLaunch() {
        capture();
        confirmedAt(Instant.parse("2026-12-22T10:30:00Z"));
        String health = "{\"instanceIds\":[\"i-old\"],\"instanceFacts\":["
                + fact("i-old", "m5.large", "on-demand", "2026-12-22T10:00:00Z") + "]}";
        index.sync(group(), health, NOW.plusSeconds(3600));
        verify(jdbc, times(0)).execute(any(ConnectionCallback.class)); // no locked insert: it is not a launch of ours
        List<List<Object>> enrich = withSql("UPDATE spot_group_event SET instance_type = COALESCE(instance_type, ?),"
                + " lifecycle");
        assertThat(enrich).hasSize(1);
        assertThat(enrich.get(0)).contains("m5.large", "on-demand", "i-old", "LAUNCH", "SWEEP");
        assertThat(withSql("INSERT INTO spot_group_event")).isEmpty();
        List<List<Object>> warnings = withSql("event_type IN ('INTERRUPTION_WARNING','PREEMPTION','REBALANCE_RECOMMENDATION')");
        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0)).contains("m5.large", "on-demand", "i-old");
    }
    @Test
    void anUnmanagedGroupStillFillsRowsButNeverCreatesALaunch() {
        capture();
        confirmedAt(null);
        String health = "{\"instanceIds\":[\"i-1\"],\"instanceFacts\":["
                + fact("i-1", "c5a.large", "spot", "2026-12-22T10:00:00Z") + "]}";
        index.sync(group(), health, NOW);
        verify(jdbc, times(0)).execute(any(ConnectionCallback.class));
        assertThat(withSql("lifecycle = COALESCE(lifecycle, ?), zone = COALESCE(zone, ?),")).hasSize(1);
    }
    @Test
    void thePlatformOfTheFactsIsRecordedOnTheGroup() {
        capture();
        confirmedAt(CREATED);
        String health = "{\"instanceIds\":[\"i-1\"],\"instanceFacts\":["
                + fact("i-1", "c5a.large", "spot", "2026-12-22T10:00:00Z") + "]}";
        index.sync(group(), health, NOW);
        List<List<Object>> platform = withSql("UPDATE spot_group SET platform_details = ?");
        assertThat(platform).hasSize(1);
        assertThat(platform.get(0)).contains("Linux/UNIX", id);
    }
}
