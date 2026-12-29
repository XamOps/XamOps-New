package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Reads stored deploys and configuration changes (xp_changes), one statement per account. The account of each change
 * is the tenant the statement ran for, never a value read from the row. User reads authorise through
 * {@link QueryScopeFactory#build}; system callers pass a scope they built with
 * {@link QueryScopeFactory#forStoredIncident} from a stored incident's account.
 */
@Service("xpChangeQueryService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeQueryService {

    /** Most changes one read returns. */
    public static final int MAX_CHANGES = 500;
    /** Most history rows one read returns. */
    public static final int MAX_HISTORY = 2000;

    /** The columns change ranking compares with earlier incidents. */
    public record HistoryChange(Long accountId, String changeId, Instant ts, String category, String service,
                                List<String> resources) {
        public HistoryChange {
            resources = resources == null ? List.of() : List.copyOf(resources);
        }
    }

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public ChangeQueryService(QueryScopeFactory scopes, ClickHouseExecutor executor) {
        this.scopes = scopes;
        this.executor = executor;
    }

    /** The changes in the user's accessible accounts among {@code accountIds}, newest first, at most {@code limit}. */
    public List<ChangeEvent> changes(ClientUserDetails user, List<Long> accountIds, Instant from, Instant to, int limit) {
        return changesInScope(scopes.build(user, accountIds, from, to), limit);
    }

    /** The changes in an already-authorised scope, newest first, at most {@code limit} (1..500). */
    public List<ChangeEvent> changesInScope(QueryScope scope, int limit) {
        int cap = Math.max(1, Math.min(limit, MAX_CHANGES));
        List<ChangeEvent> out = new ArrayList<>();
        for (ClickHouseExecutor.TenantRows t : executor.queryEach(scope, s -> builder.changes(s, cap))) {
            for (Map<String, Object> row : t.rows()) {
                out.add(change(t.tenantId(), row));
            }
        }
        out.sort(Comparator.comparing(ChangeEvent::ts).reversed());
        return out.size() > cap ? List.copyOf(out.subList(0, cap)) : out;
    }

    /** Stored changes of the given categories in the scope, newest first, at most 2000. Empty categories read nothing. */
    public List<HistoryChange> history(QueryScope scope, Collection<String> categories) {
        if (categories == null || categories.isEmpty()) {
            return List.of();
        }
        List<String> cats = List.copyOf(categories);
        List<HistoryChange> out = new ArrayList<>();
        for (ClickHouseExecutor.TenantRows t : executor.queryEach(scope, s -> builder.changeHistory(s, cats, MAX_HISTORY))) {
            for (Map<String, Object> row : t.rows()) {
                out.add(new HistoryChange(t.tenantId(), Rows.s(row, "change_id"), Instant.ofEpochMilli(Rows.l(row, "ts_ms")),
                        Rows.s(row, "category"), Rows.s(row, "service"), resources(Rows.s(row, "resources_txt"))));
            }
        }
        out.sort(Comparator.comparing(HistoryChange::ts).reversed());
        return out.size() > MAX_HISTORY ? List.copyOf(out.subList(0, MAX_HISTORY)) : out;
    }

    private static ChangeEvent change(long tenantId, Map<String, Object> row) {
        return new ChangeEvent(Rows.s(row, "change_id"), tenantId, Instant.ofEpochMilli(Rows.l(row, "ts_ms")),
                Rows.s(row, "source"), Rows.s(row, "category"), Rows.s(row, "status"), Rows.s(row, "title"),
                Rows.s(row, "service"), Rows.s(row, "environment"), Rows.s(row, "version"), Rows.s(row, "commit_sha"),
                Rows.s(row, "repo"), Rows.s(row, "actor"), Rows.s(row, "region"), resources(Rows.s(row, "resources_txt")),
                Rows.s(row, "url"), Rows.s(row, "detail"));
    }

    private static List<String> resources(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String r : text.split("\n")) {
            if (!r.isBlank()) {
                out.add(r);
            }
        }
        return out;
    }
}
