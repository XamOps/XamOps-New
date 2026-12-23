package com.xammer.cloud.service.autospotting.cost;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * When XamOps started managing each group: the earliest confirmed, non-dry-run ENABLE or ADOPT plan. A group with
 * no such plan is absent from the result (never managed). PD-21: what happened before this time is not counted.
 * The SQL text is shared with {@code GroupInstanceIndex} so the two readers cannot drift. Read only.
 */
@Component
public class ManagedSinceReader {
    /** The plans that start management. */
    public static final String MANAGED_PLAN = "kind IN ('ENABLE', 'ADOPT') AND confirmed_at IS NOT NULL AND dry_run = false";
    /** One group: {@code min(confirmed_at)}, null when never managed. Parameter: the group id. */
    public static final String SINGLE_SQL = "SELECT min(confirmed_at) FROM spot_plan WHERE group_id = ? AND " + MANAGED_PLAN;
    /** A subselect (correlated on {@code alias.group_id}) for use inside other queries. */
    public static String subselect(String groupIdColumn) {
        return "(SELECT min(p.confirmed_at) FROM spot_plan p WHERE p.group_id = " + groupIdColumn
                + " AND p.kind IN ('ENABLE', 'ADOPT') AND p.confirmed_at IS NOT NULL AND p.dry_run = false)";
    }

    private final JdbcTemplate jdbc;

    @Autowired
    public ManagedSinceReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Management start by group id; a missing key means the group was never managed. */
    public Map<UUID, Instant> forGroups(Collection<UUID> groupIds) {
        Map<UUID, Instant> out = new HashMap<>();
        if (groupIds == null || groupIds.isEmpty()) {
            return out;
        }
        String in = "(" + String.join(",", java.util.Collections.nCopies(groupIds.size(), "?")) + ")";
        jdbc.query("SELECT group_id, min(confirmed_at) FROM spot_plan WHERE group_id IN " + in + " AND "
                        + MANAGED_PLAN + " GROUP BY group_id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    Timestamp at = rs.getTimestamp(2);
                    if (at != null) {
                        out.put(rs.getObject(1, UUID.class), at.toInstant());
                    }
                }, groupIds.toArray());
        return out;
    }
}
