package com.xammer.cloud.service.autospotting.core.reconcile;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import org.junit.jupiter.api.Test;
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
    void writesLifecycleToTheIndexAndRecordsOnlyLaunchesAfterTheGroupWasCreated() {
        capture();
        String health = "{\"instanceIds\":[\"i-new\",\"i-old\",\"i-nofact\"],\"instanceFacts\":["
                + fact("i-new", "c5a.large", "spot", "2026-12-22T10:00:00Z") + ","
                + fact("i-old", "m5.large", "on-demand", "2026-12-19T10:00:00Z") + "]}";
        index.sync(group(), health, NOW);
        List<List<Object>> idx = withSql("INSERT INTO spot_group_instance");
        assertThat(idx).hasSize(3);
        assertThat(idx.get(0)).contains("i-new", "spot");
        assertThat(idx.get(1)).contains("i-old", "on-demand");
        assertThat(idx.get(2)).contains("i-nofact").doesNotContain("spot", "on-demand");
        // Only i-new is a launch: the enrich UPDATE runs first (mock returns 0), then the INSERT.
        List<List<Object>> inserts = withSql("INSERT INTO spot_group_event");
        assertThat(inserts).hasSize(1);
        assertThat(inserts.get(0)).contains("LAUNCH", "inst:i-new", "i-new", "c5a.large", "ap-south-1a", "spot", "SWEEP");
        assertThat(withSql("UPDATE spot_group_event")).hasSize(1);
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
        doThrow(new RuntimeException("db down")).when(jdbc).update(anyString(), any(Object[].class));
        String health = "{\"instanceIds\":[\"i-1\"],\"instanceFacts\":[" + fact("i-1", "c5a.large", "spot",
                "2026-12-22T10:00:00Z") + "]}";
        assertThatCode(() -> index.sync(group(), health, NOW)).doesNotThrowAnyException();
    }
}
