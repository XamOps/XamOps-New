package com.xammer.cloud.service.autospotting.cost;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The instance intervals of an account's groups, from {@code spot_group_event}: each LAUNCH row joined to the
 * TERMINATE row of the same group and instance. These rows are written by the reconciler whether or not the
 * ledger writer is on, so they exist in every environment ({@code spot_usage_interval} does not). An open
 * interval ({@code end} null) is still running. Clipped to the time XamOps managed the group and capped for groups
 * that left management (see {@link #SQL}). Read only.
 */
@Component
public class InstanceIntervalReader {

    /** One instance's run: {@code lifecycle} and {@code zone} may be null when no writer filled them. */
    public record Interval(UUID groupId, String instanceId, String type, String zone, String lifecycle,
                           Instant start, Instant end) {
    }

    /**
     * Clipped to the time XamOps managed the group (PD-21): a group with no confirmed ENABLE or ADOPT plan has no
     * intervals, {@code start} is the later of the launch and that time. {@code cap_at} is when the group last
     * entered GONE or REVERTED, set only while it is in one of those states: nothing sweeps such a group, so no
     * TERMINATE row will ever close its instances, and the interval stops there instead of running to now.
     */
    static final String SQL = "SELECT l.group_id, l.instance_id,"
            + " COALESCE(l.instance_type, (SELECT o.instance_type FROM spot_group_event o WHERE o.group_id = l.group_id"
            + "   AND o.instance_id = l.instance_id AND o.instance_type IS NOT NULL LIMIT 1)) AS instance_type,"
            + " COALESCE(l.zone, (SELECT o.zone FROM spot_group_event o WHERE o.group_id = l.group_id"
            + "   AND o.instance_id = l.instance_id AND o.zone IS NOT NULL LIMIT 1)) AS zone,"
            + " COALESCE(l.lifecycle, (SELECT o.lifecycle FROM spot_group_event o WHERE o.group_id = l.group_id"
            + "   AND o.instance_id = l.instance_id AND o.lifecycle IS NOT NULL LIMIT 1)) AS lifecycle,"
            + " GREATEST(l.occurred_at, ms.managed_since) AS start_at,"
            + " CASE WHEN c.cap_at IS NULL THEN te.end_at WHEN te.end_at IS NULL THEN c.cap_at"
            + "   ELSE LEAST(te.end_at, c.cap_at) END AS end_at"
            + " FROM spot_group_event l JOIN spot_group g ON g.id = l.group_id AND g.cloud_account_id = ?"
            + " JOIN (SELECT group_id, min(confirmed_at) AS managed_since FROM spot_plan WHERE "
            + ManagedSinceReader.MANAGED_PLAN + " GROUP BY group_id) ms ON ms.group_id = l.group_id"
            + " LEFT JOIN (SELECT group_id, max(effective_at) AS cap_at FROM spot_group_transition"
            + "   WHERE to_state IN ('GONE', 'REVERTED') GROUP BY group_id) c"
            + "   ON c.group_id = g.id AND g.state IN ('GONE', 'REVERTED')"
            + " LEFT JOIN LATERAL (SELECT min(t.occurred_at) AS end_at FROM spot_group_event t"
            + "   WHERE t.group_id = l.group_id AND t.event_type = 'TERMINATE' AND t.instance_id = l.instance_id) te ON true"
            + " WHERE l.event_type = 'LAUNCH' AND l.instance_id IS NOT NULL AND l.occurred_at < ?"
            + " AND NOT EXISTS (SELECT 1 FROM spot_group_event t WHERE t.group_id = l.group_id"
            + "   AND t.event_type = 'TERMINATE' AND t.instance_id = l.instance_id AND t.occurred_at < ?)"
            + " ORDER BY l.group_id, l.occurred_at";
    private final JdbcTemplate jdbc;

    @Autowired
    public InstanceIntervalReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Intervals of the account that started before {@code until} and did not end before {@code since}. */
    public List<Interval> read(Long cloudAccountId, Instant since, Instant until) {
        List<Interval> all = jdbc.query(SQL, (rs, i) -> {
            Timestamp end = rs.getTimestamp("end_at");
            return new Interval(rs.getObject("group_id", UUID.class), rs.getString("instance_id"),
                    rs.getString("instance_type"), rs.getString("zone"), rs.getString("lifecycle"),
                    rs.getTimestamp("start_at").toInstant(), end == null ? null : end.toInstant());
        }, cloudAccountId, Timestamp.from(until), Timestamp.from(since));
        // An interval that ended before management started, or before the group left management, has no hours.
        return all.stream().filter(iv -> iv.end() == null || iv.end().isAfter(iv.start())).toList();
    }
}
