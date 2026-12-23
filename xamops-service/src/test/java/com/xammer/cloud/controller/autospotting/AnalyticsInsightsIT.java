package com.xammer.cloud.controller.autospotting;
import com.xammer.cloud.autospotting.pg.PgHarness;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.aws.events.AwsEventStore;
import com.xammer.cloud.service.autospotting.core.reconcile.GroupInstanceIndex;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
/** The insights SQL on real PostgreSQL: a swept Spot launch and an interruption event show in every aggregate. */
@Tag("containers")
class AnalyticsInsightsIT {
    private static final Instant NOW = Instant.parse("2026-12-22T14:00:00Z");
    private PgHarness.Database db;
    private JdbcTemplate jdbc;
    @BeforeEach
    void setUp() {
        db = PgHarness.emptySchema();
        jdbc = db.jdbc();
    }
    @AfterEach
    void tearDown() {
        db.close();
    }
    @Test
    void sweptLaunchAndInterruptionFeedTheTabAggregates() {
        UUID id = UUID.randomUUID();
        Instant created = Instant.parse("2026-12-20T00:00:00Z");
        jdbc.update("INSERT INTO spot_group (id, provider, cloud_account_id, client_id, group_key, state,"
                + " config_mode, state_changed_at, created_by, created_at, updated_at, last_capacity)"
                + " VALUES (?, 'AWS', 7, 1, 'ap-south-1/web-asg', ?, 'MANAGED', now(), 't', ?, now(), ?::jsonb)", id,
                GroupState.ACTIVE.name(), Timestamp.from(created), "{\"spot\":1,\"onDemand\":0}");
        jdbc.update("INSERT INTO spot_plan (id, group_id, cloud_account_id, kind, status, from_state, version,"
                + " schema_version, live_fingerprint, body, requires_full_spot_optin, warning_ids, dry_run,"
                + " created_by, created_at, expires_at, confirmed_at)"
                + " VALUES (?, ?, 7, 'ENABLE', 'CONFIRMED', 'UNMANAGED', 1, 1, 'fp', CAST('{}' AS jsonb), false,"
                + " CAST('[]' AS jsonb), false, 'tester', ?, ?, ?)",
                UUID.randomUUID(), id, Timestamp.from(created), Timestamp.from(created.plusSeconds(900)), Timestamp.from(created));
        SpotGroup g = new SpotGroup();
        g.setId(id);
        g.setCloudAccountId(7L);
        g.setGroupKey("ap-south-1/web-asg");
        g.setCreatedAt(created);
        g.setState(GroupState.ACTIVE);
        g.setLastCapacity("{\"spot\":1,\"onDemand\":0}");
        new GroupInstanceIndex(jdbc, new ObjectMapper()).sync(g, "{\"instanceIds\":[\"i-1\"],\"instanceFacts\":[{\"id\":"
                + "\"i-1\",\"type\":\"c5a.large\",\"lifecycle\":\"spot\",\"az\":\"ap-south-1a\",\"launchedAt\":"
                + "\"2026-12-22T10:00:00Z\",\"platform\":\"Linux/UNIX\"}]}", NOW);
        new AwsEventStore(jdbc).insertEvent(id, "INTERRUPTION_WARNING", "evt-1", "i-1", null, null,
                "spot", null, Instant.parse("2026-12-22T13:13:00Z"), NOW);
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        ClientUserDetails user = new ClientUserDetails("o", "x", List.of(new SimpleGrantedAuthority("ROLE_USER")), 7L, 100L, "t");
        when(access.requireAccess(user, 7L)).thenReturn(account);
        SpotGroupRepository repo = mock(SpotGroupRepository.class);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(g));
        AnalyticsInsightsDto d = new AnalyticsInsightsController(access, repo, jdbc, new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC), null).insights(7L, null, null, user).getBody();
        assertThat(d.hasEvents()).isTrue();
        assertThat(d.spotHours()).isEqualTo(4.0);
        assertThat(d.spotShare()).isEqualTo(100.0);
        assertThat(d.heatmap()).singleElement().satisfies(c -> {
            assertThat(c.instanceType()).isEqualTo("c5a.large");
            assertThat(c.zone()).isEqualTo("ap-south-1a");
            assertThat(c.interruptions()).isEqualTo(1);
        });
        assertThat(d.events()).extracting(e -> e.eventType()).containsExactly("INTERRUPTION_WARNING", "LAUNCH");
        assertThat(d.eventsDelivered()).isTrue();
        assertThat(d.groups()).singleElement().satisfies(r -> {
            assertThat(r.instanceTypes()).containsExactly("c5a.large");
            assertThat(r.spotNow()).isEqualTo(1L);
            assertThat(r.lastInterruptionAt()).isEqualTo(Instant.parse("2026-12-22T13:13:00Z"));
        });
    }
    @Test
    void moreThanTwentyThousandEventsKeepTheKpiEqualToTheTableCount() {
        UUID id = UUID.randomUUID();
        Instant created = Instant.parse("2026-12-20T00:00:00Z");
        jdbc.update("INSERT INTO spot_group (id, provider, cloud_account_id, client_id, group_key, state,"
                + " config_mode, state_changed_at, created_by, created_at, updated_at)"
                + " VALUES (?, 'AWS', 7, 1, 'ap-south-1/web-asg', ?, 'MANAGED', now(), 't', ?, now())", id,
                GroupState.ACTIVE.name(), Timestamp.from(created));
        jdbc.update("INSERT INTO spot_plan (id, group_id, cloud_account_id, kind, status, from_state, version,"
                + " schema_version, live_fingerprint, body, requires_full_spot_optin, warning_ids, dry_run,"
                + " created_by, created_at, expires_at, confirmed_at)"
                + " VALUES (?, ?, 7, 'ENABLE', 'CONFIRMED', 'UNMANAGED', 1, 1, 'fp', CAST('{}' AS jsonb), false,"
                + " CAST('[]' AS jsonb), false, 'tester', ?, ?, ?)",
                UUID.randomUUID(), id, Timestamp.from(created), Timestamp.from(created.plusSeconds(900)), Timestamp.from(created));
        jdbc.update("INSERT INTO spot_group_event (provider, group_id, event_type, event_key, instance_id, instance_type,"
                + " zone, lifecycle, occurred_at, source) SELECT 'AWS', ?, 'LAUNCH', 'k' || g, 'i-' || g, 'c5a.large',"
                + " 'ap-south-1a', 'spot', ?::timestamptz + (g || ' seconds')::interval, 'SWEEP'"
                + " FROM generate_series(1, 20500) g", id, Timestamp.from(Instant.parse("2026-12-21T00:00:00Z")));
        jdbc.update("INSERT INTO spot_group_event (provider, group_id, event_type, event_key, instance_id, instance_type,"
                + " zone, lifecycle, occurred_at, source) SELECT 'AWS', ?, 'INTERRUPTION_WARNING', 'w' || g, 'i-' || g,"
                + " NULL, NULL, 'spot', ?::timestamptz + (g || ' seconds')::interval, 'EVENT'"
                + " FROM generate_series(1, 300) g", id, Timestamp.from(Instant.parse("2026-12-21T12:00:00Z")));
        SpotGroup g = new SpotGroup();
        g.setId(id);
        g.setCloudAccountId(7L);
        g.setGroupKey("ap-south-1/web-asg");
        g.setCreatedAt(created);
        g.setState(GroupState.ACTIVE);
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        ClientUserDetails user = new ClientUserDetails("o", "x", List.of(new SimpleGrantedAuthority("ROLE_USER")), 7L, 100L, "t");
        when(access.requireAccess(user, 7L)).thenReturn(account);
        SpotGroupRepository repo = mock(SpotGroupRepository.class);
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(g));
        AnalyticsInsightsDto d = new AnalyticsInsightsController(access, repo, jdbc, new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC), null).insights(7L, null, null, user).getBody();
        Long tableCount = jdbc.queryForObject("SELECT count(*) FROM spot_group_event WHERE event_type = 'LAUNCH'"
                + " AND lower(lifecycle) = 'spot'", Long.class);
        assertThat(tableCount).isEqualTo(20_500L);
        assertThat(d.spotLaunches()).isEqualTo(tableCount);
        assertThat(d.heatmap()).singleElement().satisfies(c -> {
            assertThat(c.instanceType()).isEqualTo("c5a.large");
            assertThat(c.zone()).isEqualTo("ap-south-1a");
            assertThat(c.interruptions()).isEqualTo(300);
            assertThat(c.events()).hasSize(AnalyticsInsightsController.HEAT_EVENT_LIMIT);
        });
        assertThat(d.events()).hasSize(AnalyticsInsightsController.EVENT_LIMIT);
        assertThat(d.truncated()).isTrue();
    }
}
