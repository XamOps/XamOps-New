package com.xammer.cloud.xampulse.service.change;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xamai.spi.GroundingProvider;
import com.xammer.cloud.xamai.sre.SreTools;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.controller.XamPulseIncidentChangesController;
import com.xammer.cloud.xampulse.controller.agent.XamPulseChangeIngestController;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.dto.XpChangeFeedItem;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.platform.ClickHouseWrites;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.LogPatternService;
import com.xammer.cloud.xampulse.service.query.LogQueryService;
import com.xammer.cloud.xampulse.service.query.MetricQueryService;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import com.xammer.cloud.xampulse.service.stream.TicketStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
/**
 * Cross-cutting isolation of change awareness: every path that writes or reads changes sees only its own account.
 * Account 7 is the user's; 9 belongs to the same client but the user may not see it.
 */
class ChangeIsolationTest {
    private static final long A = 7L;
    private static final long HIDDEN = 9L;
    private static final String HOST = "i-0abc1234def567890";
    private static final Instant OPENED = Instant.parse("2026-12-29T10:00:00Z");
    private static final Instant FROM = OPENED.minusSeconds(7200);
    private final ClientUserDetails user = new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");
    private final ChangeRankingService ranking = mock(ChangeRankingService.class);
    private XamPulseAccessGuard guard;
    private static final class MemoryStore implements TicketStore {
        final Map<String, String> data = new HashMap<>();
        public void put(String k, String v, Duration ttl) { data.put(k, v); }
        public Optional<String> getAndDelete(String k) { return Optional.ofNullable(data.remove(k)); }
        public Optional<String> get(String k) { return Optional.ofNullable(data.get(k)); }
        public boolean putIfAbsent(String k, String v, Duration ttl) { return data.putIfAbsent(k, v) == null; }
    }
    private static CloudAccount account(Long id) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setAwsAccountId("12345678901" + id);
        return a;
    }
    private static XpIncident incident(Long id, Long accountId) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(accountId);
        i.setTitle("High CPU");
        i.setSeverity("HIGH");
        i.setState("OPEN");
        i.setOpenedAt(OPENED);
        i.setSummaryJson("{\"instanceIds\":[\"" + HOST + "\"]}");
        return i;
    }
    @BeforeEach
    void setUp() {
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        CloudAccount mine = account(A);
        CloudAccount hidden = account(HIDDEN);
        when(accounts.findByClientId(1L)).thenReturn(List.of(mine, hidden));
        when(access.canAccess(any(), eq(mine))).thenReturn(true);
        when(access.canAccess(any(), eq(hidden))).thenReturn(false);
        when(access.requireAccess(any(), anyLong())).thenAnswer(inv -> {
            if (!Long.valueOf(A).equals(inv.getArgument(1))) {
                throw new AccessDeniedException("no");
            }
            return mine;
        });
        guard = new XamPulseAccessGuard(access, accounts);
        when(ranking.rankForAccount(any(), anyList(), any(), any(), any(), anyInt()))
                .thenReturn(new ChangeRankingService.IncidentChanges(OPENED, FROM, OPENED.plusSeconds(300), 0, List.of()));
    }
    @Test
    void aTokenOfAccountACannotWriteAccountB() {
        List<List<Object>> rows = new ArrayList<>();
        ClickHouseWrites writes = (table, columns, r) -> rows.addAll(r);
        ChangeIngestTokenService tokens = mock(ChangeIngestTokenService.class);
        String token = "xpc_" + "a".repeat(43);
        when(tokens.authenticate(anyString())).thenReturn(Optional.empty());
        when(tokens.authenticate(token)).thenReturn(Optional.of(new ChangeIngestTokenService.Authenticated(A, 3L)));
        XamPulseChangeIngestController controller = new XamPulseChangeIngestController(tokens, new ChangeIngestRateLimiter(60),
                new ChangeIngestService(new ChangeWriter(writes), new MemoryStore()), new ObjectMapper());
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/v1/agent/xampulse/changes");
        r.setRemoteAddr("203.0.113.5");
        r.addHeader("Authorization", "Bearer " + token);
        r.setContentType("application/json");
        r.setContent(("{\"title\":\"Deploy\",\"accountId\":" + HIDDEN + ",\"tenant\":" + HIDDEN + ",\"tenant_id\":" + HIDDEN + "}")
                .getBytes(StandardCharsets.UTF_8));
        assertThat(controller.post(r).getStatusCode().value()).isEqualTo(202);
        assertThat(rows).singleElement().satisfies(row -> assertThat(row.get(0)).isEqualTo(A));
    }
    @Test
    @SuppressWarnings("unchecked")
    void theOverviewFeedReadsOnlyTheUsersAccounts() {
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        List<List<Long>> statementTenants = new ArrayList<>();
        doAnswer(inv -> {
            QueryScope s = inv.getArgument(0);
            Function<QueryScope, ScopedSql> f = inv.getArgument(1);
            List<ClickHouseExecutor.TenantRows> out = new ArrayList<>();
            for (Long id : s.accountIds()) {
                statementTenants.add(f.apply(s.forTenant(id)).tenantIds());
                out.add(new ClickHouseExecutor.TenantRows(id, List.of(ChangeFeedServiceTest.row("c" + id, OPENED.minusSeconds(60),
                        "DEPLOY", "", ""))));
            }
            return out;
        }).when(executor).queryEach(any(), any());
        ChangeIntelligenceService intel = mock(ChangeIntelligenceService.class);
        when(intel.changes(any(), anyLong(), isNull(), any(), any())).thenReturn(List.of());
        ChangeFeedService feed = new ChangeFeedService(guard,
                new ChangeQueryService(new QueryScopeFactory(guard, new XamPulseProperties()), executor), intel);
        List<XpChangeFeedItem> out = feed.feed(user, List.of(A), FROM, OPENED);
        assertThat(out).extracting(XpChangeFeedItem::accountId).containsOnly(A);
        assertThat(statementTenants).containsExactly(List.of(A));
        verify(intel).changes(user, A, null, FROM, OPENED);
        assertThatThrownBy(() -> feed.feed(user, List.of(A, HIDDEN), FROM, OPENED)).isInstanceOf(XamPulseException.class);
        assertThatThrownBy(() -> feed.feed(user, List.of(HIDDEN), FROM, OPENED)).isInstanceOf(XamPulseException.class);
        verify(intel, never()).changes(any(), eq(HIDDEN), any(), any(), any());
        assertThat(statementTenants).containsExactly(List.of(A));
    }
    @Test
    void theIncidentEndpointRanksOnlyTheIncidentsOwnAccessibleAccount() {
        Map<Long, XpIncident> stored = Map.of(42L, incident(42L, A), 44L, incident(44L, HIDDEN));
        XpIncidentRepository repo = mock(XpIncidentRepository.class);
        when(repo.findByIdAndCloudAccountIdIn(anyLong(), any())).thenAnswer(inv -> {
            XpIncident i = stored.get(inv.<Long>getArgument(0));
            Collection<Long> allowed = inv.getArgument(1);
            return i != null && allowed.contains(i.getCloudAccountId()) ? Optional.of(i) : Optional.empty();
        });
        IncidentService incidents = new IncidentService(repo, mock(XpIncidentEventRepository.class), guard,
                new ObjectMapper().registerModule(new JavaTimeModule()));
        XamPulseIncidentChangesController controller = new XamPulseIncidentChangesController(incidents, ranking);
        assertThatThrownBy(() -> controller.changes(user, 44L))
                .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(404));
        verifyNoInteractions(ranking);
        assertThat(controller.changes(user, 42L).accountId()).isEqualTo(A);
        verify(ranking).rankForAccount(eq(A), eq(List.of(HOST)), eq(OPENED), any(), eq(42L), anyInt());
    }
    @Test
    @SuppressWarnings("unchecked")
    void theXamAiToolReadsOnlyTheStoredIncidentsAccount() throws Exception {
        ObjectProvider<GroundingProvider> op = mock(ObjectProvider.class);
        SreTools tools = new SreTools(mock(QueryScopeFactory.class), mock(MetricQueryService.class), mock(LogQueryService.class),
                mock(LogPatternService.class), mock(XpIncidentRepository.class), mock(XpIncidentEventRepository.class), op,
                new ObjectMapper());
        when(ranking.lookback()).thenReturn(Duration.ofMinutes(120));
        tools.setChanges(ranking);
        Instant now = OPENED.plusSeconds(3600);
        tools.forIncident(incident(42L, A), now).find("get_recent_changes").orElseThrow().handler()
                .run(null, Map.of("accountId", HIDDEN));
        verify(ranking).rankForAccount(eq(A), eq(List.of(HOST)), eq(OPENED), eq(now), eq(42L), anyInt());
        verify(ranking, never()).rankForAccount(eq(HIDDEN), anyList(), any(), any(), any(), anyInt());
    }
    @Test
    void theChatLineReadsOnlyTheAlertsAccount() {
        when(ranking.rankForAccount(any(), anyList(), any(), any(), any(), anyInt(), eq(true)))
                .thenReturn(new ChangeRankingService.IncidentChanges(OPENED, FROM, OPENED.plusSeconds(300), 0, List.of()));
        new RecentChangeLineService(ranking, 0.6).lineFor(A, HOST, OPENED);
        verify(ranking).rankForAccount(eq(A), eq(List.of(HOST)), eq(OPENED), any(), isNull(), anyInt(), eq(true));
        verify(ranking, never()).rankForAccount(eq(HIDDEN), anyList(), any(), any(), any(), anyInt(), eq(true));
    }
}
