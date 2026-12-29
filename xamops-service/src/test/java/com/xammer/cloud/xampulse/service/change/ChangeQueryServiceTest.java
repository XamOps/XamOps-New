package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChangeQueryServiceTest {

    private final Instant from = Instant.parse("2026-03-01T10:00:00Z");
    private final Instant to = Instant.parse("2026-03-01T12:00:00Z");
    private final QueryScopeFactory scopes = mock(QueryScopeFactory.class);
    private final ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
    private final List<ScopedSql> seen = new ArrayList<>();
    private final ChangeQueryService svc = new ChangeQueryService(scopes, executor);

    /** Answers queryEach like the real executor: one statement per tenant, rows from {@code rows}. */
    @SuppressWarnings("unchecked")
    private void answer(Map<Long, List<Map<String, Object>>> rows) {
        when(executor.queryEach(any(), any())).thenAnswer(inv -> {
            QueryScope s = inv.getArgument(0);
            Function<QueryScope, ScopedSql> f = inv.getArgument(1);
            List<ClickHouseExecutor.TenantRows> out = new ArrayList<>();
            for (Long id : s.accountIds()) {
                ScopedSql q = f.apply(s.forTenant(id));
                assertThat(q.sql()).contains("WHERE tenant_id IN (?)");
                assertThat(q.params().getFirst()).isEqualTo(id);
                seen.add(q);
                out.add(new ClickHouseExecutor.TenantRows(id, rows.getOrDefault(id, List.of())));
            }
            return out;
        });
    }

    private static Map<String, Object> row(String id, long tsMs, String resources) {
        Map<String, Object> r = new HashMap<>();
        r.put("tenant_id", 999L); // never read: the account is the statement's tenant
        r.put("change_id", id);
        r.put("ts_ms", tsMs);
        r.put("source", "DEPLOY_API");
        r.put("category", "DEPLOY");
        r.put("status", "SUCCEEDED");
        r.put("title", "Deploy " + id);
        r.put("service", "checkout");
        r.put("environment", "prod");
        r.put("version", "v1.42");
        r.put("commit_sha", "3f9c2ab");
        r.put("repo", "acme/shop");
        r.put("actor", "ci");
        r.put("region", "us-east-1");
        r.put("resources_txt", resources);
        r.put("url", "https://example.com/run/1");
        r.put("detail", "{\"k\":1}");
        return r;
    }

    @Test
    void rowsAreMappedWithTheAccountOfTheStatementTheyCameFrom() {
        long t = to.toEpochMilli();
        answer(Map.of(7L, List.of(row("a", t - 60_000, "i-1\narn:aws:autoscaling:x:autoScalingGroupName/web"), row("b", t - 1_000, ""))));
        List<ChangeEvent> out = svc.changesInScope(QueryScope.of(List.of(7L), from, to), 50);
        assertThat(out).extracting(ChangeEvent::changeId).containsExactly("b", "a");
        ChangeEvent a = out.get(1);
        assertThat(a.accountId()).isEqualTo(7L);
        assertThat(a.ts()).isEqualTo(Instant.ofEpochMilli(t - 60_000));
        assertThat(a.resources()).containsExactly("i-1", "arn:aws:autoscaling:x:autoScalingGroupName/web");
        assertThat(a).extracting(ChangeEvent::source, ChangeEvent::category, ChangeEvent::status, ChangeEvent::title,
                ChangeEvent::service, ChangeEvent::environment, ChangeEvent::version, ChangeEvent::commitSha, ChangeEvent::repo,
                ChangeEvent::actor, ChangeEvent::region, ChangeEvent::url, ChangeEvent::detail)
                .containsExactly("DEPLOY_API", "DEPLOY", "SUCCEEDED", "Deploy a", "checkout", "prod", "v1.42", "3f9c2ab",
                        "acme/shop", "ci", "us-east-1", "https://example.com/run/1", "{\"k\":1}");
        assertThat(out.get(0).resources()).isEmpty();
        assertThat(seen).singleElement().satisfies(q -> {
            assertThat(q.tenantIds()).containsExactly(7L);
            assertThat(q.sql()).contains("FROM xp_changes FINAL WHERE tenant_id IN (?)");
        });
    }

    @Test
    void theUserPathAuthorisesExactlyTheRequestedAccounts() {
        ClientUserDetails user = mock(ClientUserDetails.class);
        when(scopes.build(user, List.of(3L, 4L), from, to)).thenReturn(QueryScope.of(List.of(3L, 4L), from, to));
        answer(Map.of(3L, List.of(row("x", to.toEpochMilli() - 5_000, "")), 4L, List.of(row("y", to.toEpochMilli() - 9_000, ""))));
        List<ChangeEvent> out = svc.changes(user, List.of(3L, 4L), from, to, 20);
        verify(scopes).build(user, List.of(3L, 4L), from, to);
        assertThat(out).extracting(ChangeEvent::changeId, ChangeEvent::accountId).containsExactly(
                org.assertj.core.groups.Tuple.tuple("x", 3L), org.assertj.core.groups.Tuple.tuple("y", 4L));
        assertThat(seen).extracting(ScopedSql::tenantIds).containsExactly(List.of(3L), List.of(4L));
    }

    @Test
    void theLimitIsCappedAcrossAccounts() {
        long t = to.toEpochMilli();
        answer(Map.of(1L, List.of(row("a", t - 1, ""), row("b", t - 3, ""), row("c", t - 5, "")),
                2L, List.of(row("d", t - 2, ""), row("e", t - 4, ""), row("f", t - 6, ""))));
        List<ChangeEvent> out = svc.changesInScope(QueryScope.of(List.of(1L, 2L), from, to), 4);
        assertThat(out).extracting(ChangeEvent::changeId).containsExactly("a", "d", "b", "e");
        assertThat(seen).allSatisfy(q -> assertThat(q.params().getLast()).isEqualTo(4));
        seen.clear();
        svc.changesInScope(QueryScope.of(List.of(1L), from, to), 100_000);
        assertThat(seen.getFirst().params().getLast()).isEqualTo(ChangeQueryService.MAX_CHANGES);
    }

    @Test
    void historyReadsOnlyTheCategoriesAskedFor() {
        answer(Map.of(7L, List.of(row("h", to.toEpochMilli() - 1_000, "i-1"))));
        List<ChangeQueryService.HistoryChange> out = svc.history(QueryScope.of(List.of(7L), from, to), List.of("DEPLOY"));
        assertThat(out).singleElement().satisfies(h -> {
            assertThat(h.accountId()).isEqualTo(7L);
            assertThat(h.changeId()).isEqualTo("h");
            assertThat(h.category()).isEqualTo("DEPLOY");
            assertThat(h.service()).isEqualTo("checkout");
            assertThat(h.resources()).containsExactly("i-1");
        });
        assertThat(seen.getFirst().sql()).contains(" AND category IN (?)");
        assertThat(seen.getFirst().params()).contains("DEPLOY").endsWith(ChangeQueryService.MAX_HISTORY);
    }

    @Test
    void anEmptyCategoryListReadsNothing() {
        ClickHouseExecutor none = mock(ClickHouseExecutor.class);
        assertThat(new ChangeQueryService(scopes, none).history(QueryScope.of(List.of(7L), from, to), List.of())).isEmpty();
        verifyNoInteractions(none);
    }
}
