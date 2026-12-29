package com.xammer.cloud.xampulse.service.change;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.dto.XpChange;
import com.xammer.cloud.xampulse.dto.XpChangeFeedItem;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
/**
 * The Overview feed merges stored changes (real ChangeQueryService over a fake ClickHouse) with host changes. Accounts
 * 7 and 11 are the user's; 9 belongs to the same client but the user may not see it.
 */
class ChangeFeedServiceTest {
    static final Instant FROM = Instant.parse("2026-12-29T08:00:00Z");
    static final Instant TO = Instant.parse("2026-12-29T10:00:00Z");
    static final String HOST = "i-0abc1234def567890";
    private final ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
    private final ChangeIntelligenceService intel = mock(ChangeIntelligenceService.class);
    private final ClientUserDetails user = mock(ClientUserDetails.class);
    private final List<Long> statementTenants = new ArrayList<>();
    private ChangeFeedService feed;
    static XamPulseAccessGuard guard(Long... visible) {
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        when(access.requireAccess(any(), anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(1);
            if (!List.of(visible).contains(id)) {
                throw new AccessDeniedException("no");
            }
            CloudAccount a = new CloudAccount();
            a.setId(id);
            return a;
        });
        return new XamPulseAccessGuard(access, mock(CloudAccountRepository.class));
    }
    @BeforeEach
    void setUp() {
        XamPulseAccessGuard guard = guard(7L, 11L);
        ChangeQueryService query = new ChangeQueryService(new QueryScopeFactory(guard, new XamPulseProperties()), executor);
        feed = new ChangeFeedService(guard, query, intel);
        when(intel.changes(any(), anyLong(), any(), any(), any())).thenReturn(List.of());
    }
    /** Answers queryEach like the real executor: one statement per tenant. */
    @SuppressWarnings("unchecked")
    private void stored(Map<Long, List<Map<String, Object>>> rows) {
        doAnswer(inv -> {
            QueryScope s = inv.getArgument(0);
            Function<QueryScope, ScopedSql> f = inv.getArgument(1);
            List<ClickHouseExecutor.TenantRows> out = new ArrayList<>();
            for (Long id : s.accountIds()) {
                f.apply(s.forTenant(id));
                statementTenants.add(id);
                out.add(new ClickHouseExecutor.TenantRows(id, rows.getOrDefault(id, List.of())));
            }
            return out;
        }).when(executor).queryEach(any(), any());
    }
    static Map<String, Object> row(String id, Instant ts, String category, String resources, String url) {
        Map<String, Object> r = new HashMap<>();
        r.put("change_id", id);
        r.put("ts_ms", ts.toEpochMilli());
        r.put("source", "DEPLOY_API");
        r.put("category", category);
        r.put("status", "SUCCEEDED");
        r.put("title", "Change " + id);
        r.put("service", "checkout-api");
        r.put("environment", "prod");
        r.put("version", "v1.42");
        r.put("commit_sha", "3f9c2ab");
        r.put("repo", "acme/shop");
        r.put("actor", "dev@example.com");
        r.put("region", "us-east-1");
        r.put("resources_txt", resources);
        r.put("url", url);
        r.put("detail", "");
        return r;
    }
    static XpChange hostChange(Instant ts, String kind, String instance) {
        return new XpChange(ts, instance, kind, kind + " on " + instance, "", "AGENT", null, null, false, List.of());
    }
    private void hostChanges(Long account, XpChange... changes) {
        when(intel.changes(any(), eq(account), isNull(), eq(FROM), eq(TO))).thenReturn(List.of(changes));
    }
    @Test
    void storedAndHostChangesAreMergedNewestFirstWithOriginAndKind() {
        stored(Map.of(7L, List.of(row("d1", TO.minusSeconds(60), "DEPLOY",
                "arn:aws:autoscaling:x:autoScalingGroupName/web\n" + HOST, "https://github.com/acme/shop/actions/runs/1"),
                row("c1", TO.minusSeconds(3600), "CONFIG", "", ""))));
        hostChanges(7L, hostChange(TO.minusSeconds(30), "RESTART", "i-0aaa1234def567890"),
                hostChange(TO.minusSeconds(600), "REBOOT", HOST));
        List<XpChangeFeedItem> out = feed.feed(user, List.of(7L), FROM, TO);
        assertThat(out).extracting(XpChangeFeedItem::origin, XpChangeFeedItem::kind, XpChangeFeedItem::instanceId).containsExactly(
                tuple("HOST", "RESTART", "i-0aaa1234def567890"),
                tuple("EXTERNAL", "DEPLOY", HOST),
                tuple("HOST", "REBOOT", HOST),
                tuple("EXTERNAL", "CONFIG", null));
        XpChangeFeedItem deploy = out.get(1);
        assertThat(deploy).extracting(XpChangeFeedItem::accountId, XpChangeFeedItem::title, XpChangeFeedItem::service,
                XpChangeFeedItem::version, XpChangeFeedItem::status, XpChangeFeedItem::source, XpChangeFeedItem::actor,
                XpChangeFeedItem::url, XpChangeFeedItem::changeId)
                .containsExactly(7L, "Change d1", "checkout-api", "v1.42", "SUCCEEDED", "DEPLOY_API", "dev@example.com",
                        "https://github.com/acme/shop/actions/runs/1", "d1");
        assertThat(out.get(3).url()).isNull();
        XpChangeFeedItem restart = out.get(0);
        assertThat(restart.changeId()).isNull();
        assertThat(restart.actor()).isNull();
        assertThat(restart.source()).isEqualTo("AGENT");
        assertThat(restart.title()).isEqualTo("RESTART on i-0aaa1234def567890");
    }
    @Test
    void theFeedIsCappedAtTwoHundredNewest() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            rows.add(row("s" + i, TO.minusSeconds(2L * i + 1), "DEPLOY", "", ""));
        }
        stored(Map.of(7L, rows));
        List<XpChange> hosts = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            hosts.add(hostChange(TO.minusSeconds(2L * i + 2), "RESTART", HOST));
        }
        when(intel.changes(any(), eq(7L), isNull(), eq(FROM), eq(TO))).thenReturn(hosts);
        List<XpChangeFeedItem> out = feed.feed(user, List.of(7L), FROM, TO);
        assertThat(out).hasSize(ChangeFeedService.MAX_ITEMS);
        for (int i = 1; i < out.size(); i++) {
            assertThat(out.get(i).ts()).isBeforeOrEqualTo(out.get(i - 1).ts());
        }
        assertThat(out.getLast().ts()).isEqualTo(TO.minusSeconds(200));
    }
    @Test
    void anInaccessibleAccountOfTheSameClientFailsBeforeAnythingIsRead() {
        stored(Map.of());
        assertThatThrownBy(() -> feed.feed(user, List.of(7L, 9L), FROM, TO))
                .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(404));
        verifyNoInteractions(executor, intel);
    }
    @Test
    void eachAccountsRowsCarryItsOwnAccountId() {
        stored(Map.of(7L, List.of(row("a7", TO.minusSeconds(10), "DEPLOY", "", "")),
                11L, List.of(row("a11", TO.minusSeconds(20), "IAM", "", ""))));
        hostChanges(7L, hostChange(TO.minusSeconds(30), "RESTART", "i-0777777777777777a"));
        hostChanges(11L, hostChange(TO.minusSeconds(40), "PACKAGE", "i-0111111111111111a"));
        List<XpChangeFeedItem> out = feed.feed(user, List.of(7L, 11L), FROM, TO);
        assertThat(out).extracting(XpChangeFeedItem::title, XpChangeFeedItem::accountId).containsExactly(
                tuple("Change a7", 7L), tuple("Change a11", 11L),
                tuple("RESTART on i-0777777777777777a", 7L), tuple("PACKAGE on i-0111111111111111a", 11L));
        assertThat(statementTenants).containsExactly(7L, 11L);
    }
    @Test
    void oneSourceFailingStillReturnsTheOther() {
        when(executor.queryEach(any(), any())).thenThrow(XamPulseException.storeUnavailable());
        hostChanges(7L, hostChange(TO.minusSeconds(30), "RESTART", HOST));
        assertThat(feed.feed(user, List.of(7L), FROM, TO)).extracting(XpChangeFeedItem::origin).containsExactly("HOST");
        stored(Map.of(7L, List.of(row("d1", TO.minusSeconds(60), "DEPLOY", "", ""))));
        when(intel.changes(any(), eq(7L), isNull(), any(), any())).thenThrow(new IllegalStateException("boom"));
        hostChanges(11L, hostChange(TO.minusSeconds(90), "REBOOT", HOST));
        assertThat(feed.feed(user, List.of(7L, 11L), FROM, TO)).extracting(XpChangeFeedItem::origin, XpChangeFeedItem::accountId)
                .containsExactly(tuple("EXTERNAL", 7L), tuple("HOST", 11L));
    }
    @Test
    void hostChangesAreReadFleetWideForEachAccount() {
        stored(Map.of());
        feed.feed(user, List.of(7L, 11L), FROM, TO);
        verify(intel).changes(user, 7L, null, FROM, TO);
        verify(intel).changes(user, 11L, null, FROM, TO);
    }
    @Test
    void aRangeTooWideIsTheCallersErrorNotAnEmptyFeed() {
        stored(Map.of());
        Instant longAgo = TO.minusSeconds(40L * 86_400);
        when(intel.changes(any(), anyLong(), any(), eq(longAgo), any())).thenThrow(XamPulseException.tooBroad(30));
        assertThatThrownBy(() -> feed.feed(user, List.of(7L), longAgo, TO))
                .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(400));
    }
}
