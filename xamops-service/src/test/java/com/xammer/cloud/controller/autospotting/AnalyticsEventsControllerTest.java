package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsEventsPageDto;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.EventRow;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.cost.ManagedSinceReader;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The paged events endpoint: slicing, total, size clamp, the 2000 cap, the not-counted note and tenancy. */
class AnalyticsEventsControllerTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final UUID G = UUID.randomUUID();
    private final CloudAccountAccessService access = mock(CloudAccountAccessService.class);
    private final SpotGroupRepository repo = mock(SpotGroupRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ManagedSinceReader managed = mock(ManagedSinceReader.class);
    private final AnalyticsEventsController controller = new AnalyticsEventsController(access, repo, jdbc, managed,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final ClientUserDetails user = new ClientUserDetails("o", "x",
            List.of(new SimpleGrantedAuthority("ROLE_USER")), 7L, 100L, "t");

    private void account(int rows, Instant managedSince) throws Exception {
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        when(access.requireAccess(user, 7L)).thenReturn(account);
        SpotGroup g = new SpotGroup();
        g.setId(G);
        g.setGroupKey("ap-south-1/web");
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(g));
        when(managed.forGroups(any())).thenReturn(managedSince == null ? Map.of() : Map.of(G, managedSince));
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            List<Object> out = new ArrayList<>();
            if (sql.contains("spot_group_event")) {
                RowMapper<?> mapper = inv.getArgument(1);
                for (int i = 0; i < rows; i++) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("group_id", UUID.class)).thenReturn(G);
                    when(rs.getString("event_type")).thenReturn("LAUNCH");
                    when(rs.getString("lifecycle")).thenReturn("spot");
                    when(rs.getLong("id")).thenReturn((long) (rows - i));
                    when(rs.getTimestamp("occurred_at")).thenReturn(Timestamp.from(NOW.minusSeconds(60L * i)));
                    out.add(mapper.mapRow(rs, i));
                }
            }
            return out;
        });
    }

    @Test
    void slicesThePageAndReportsTheTotal() throws Exception {
        account(60, Instant.parse("2026-12-01T00:00:00Z"));
        AnalyticsEventsPageDto p = controller.events(7L, null, null, 1, 25, user).getBody();
        assertThat(p.total()).isEqualTo(60);
        assertThat(p.capped()).isFalse();
        assertThat(p.page()).isEqualTo(1);
        assertThat(p.items()).hasSize(25);
        assertThat(p.items().get(0).id()).isEqualTo(35L);
        assertThat(controller.events(7L, null, null, 2, 25, user).getBody().items()).hasSize(10);
        assertThat(controller.events(7L, null, null, 9, 25, user).getBody().items()).isEmpty();
    }

    @Test
    void theEventsQuerySelectsEveryColumnTheRowMapperReads() throws Exception {
        account(0, Instant.parse("2026-12-01T00:00:00Z"));
        org.mockito.ArgumentCaptor<String> sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<RowMapper> mapperCaptor = org.mockito.ArgumentCaptor.forClass(RowMapper.class);
        controller.events(7L, null, null, 0, 25, user);
        verify(jdbc, org.mockito.Mockito.atLeastOnce()).query(sqlCaptor.capture(), mapperCaptor.capture(),
                any(Object[].class));
        int idx = -1;
        for (int i = 0; i < sqlCaptor.getAllValues().size(); i++) {
            if (sqlCaptor.getAllValues().get(i).startsWith("SELECT id, group_id, event_type")) {
                idx = i;
            }
        }
        assertThat(idx).as("the events query ran").isNotNegative();
        String sql = sqlCaptor.getAllValues().get(idx);
        String select = sql.substring("SELECT".length(), sql.indexOf(" FROM "));
        java.util.Set<String> selected = new java.util.HashSet<>(
                java.util.Arrays.asList(select.replace(" ", "").split(",")));
        ResultSet rs = mock(ResultSet.class, inv -> {
            if (inv.getMethod().getName().startsWith("get") && inv.getArguments().length > 0
                    && inv.getArgument(0) instanceof String col && !selected.contains(col)) {
                throw new java.sql.SQLException("The column " + col + " was not found in this ResultSet.");
            }
            return org.mockito.Mockito.RETURNS_DEFAULTS.answer(inv);
        });
        doReturn(G).when(rs).getObject("group_id", UUID.class);
        doReturn("LAUNCH_FAILED").when(rs).getString("event_type");
        doReturn(Timestamp.from(NOW)).when(rs).getTimestamp("occurred_at");
        assertThat(mapperCaptor.getAllValues().get(idx).mapRow(rs, 0)).isNotNull();
    }
    @Test
    void sizeIsClampedToOneToOneHundredAndAPageBelowZeroIsZero() throws Exception {
        account(150, Instant.parse("2026-12-01T00:00:00Z"));
        assertThat(controller.events(7L, null, null, 0, 1000, user).getBody().items()).hasSize(100);
        AnalyticsEventsPageDto p = controller.events(7L, null, null, -3, 0, user).getBody();
        assertThat(p.size()).isEqualTo(1);
        assertThat(p.page()).isZero();
        assertThat(p.items()).hasSize(1);
    }

    @Test
    void moreThanTwoThousandIsCappedAtTheNewestTwoThousand() throws Exception {
        account(AnalyticsEventsController.MAX_EVENTS + 1, Instant.parse("2026-12-01T00:00:00Z"));
        AnalyticsEventsPageDto p = controller.events(7L, null, null, 0, 100, user).getBody();
        assertThat(p.capped()).isTrue();
        assertThat(p.total()).isEqualTo(AnalyticsEventsController.MAX_EVENTS);
    }

    @Test
    void aLaunchBeforeManagementSaysItIsNotCounted() throws Exception {
        account(2, NOW.minusSeconds(90)); // both rows (now, 60 s older) are after management
        List<EventRow> items = controller.events(7L, null, null, 0, 25, user).getBody().items();
        assertThat(items.get(0).outcome()).isEqualTo("Spot instance launched");
        assertThat(items.get(1).outcome()).isEqualTo("Spot instance launched");
        account(2, NOW.minusSeconds(30));
        items = controller.events(7L, null, null, 0, 25, user).getBody().items();
        assertThat(items.get(0).outcome()).isEqualTo("Spot instance launched");
        assertThat(items.get(1).outcome()).endsWith("(before XamOps managed this group, not counted)");
        account(1, null); // never managed
        assertThat(controller.events(7L, null, null, 0, 25, user).getBody().items().get(0).outcome())
                .contains("not counted");
    }

    @Test
    void theRangeIsReadInIstDays() throws Exception {
        account(1, Instant.parse("2026-12-01T00:00:00Z"));
        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        controller.events(7L, LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 21), 0, 25, user);
        verify(jdbc, org.mockito.Mockito.atLeastOnce()).query(anyString(), any(RowMapper.class), args.capture());
        // 20 Dec 00:00 IST to the end of 21 Dec IST: an event at 18:31 UTC on 21 Dec is on 22 Dec IST and is not in the range.
        assertThat(args.getAllValues().stream().flatMap(a -> java.util.Arrays.stream(a))
                .filter(o -> o instanceof Timestamp).map(o -> ((Timestamp) o).toInstant()).toList())
                .contains(Instant.parse("2026-12-19T18:30:00Z"), Instant.parse("2026-12-21T18:30:00Z"));
    }
    @Test
    void tenancyAndRangeRulesAreThoseOfTheInsightsEndpoint() {
        when(access.requireAccess(user, 99L)).thenThrow(new AccessDeniedException("no"));
        assertThatThrownBy(() -> controller.events(99L, null, null, 0, 25, user)).isInstanceOf(AccessDeniedException.class);
        when(access.requireAccess(user, 7L)).thenReturn(new CloudAccount());
        assertThatThrownBy(() -> controller.events(7L, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 1), 0, 25, user))
                .isInstanceOf(AutoSpottingApiException.class);
    }
}
