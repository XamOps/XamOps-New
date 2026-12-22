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
 * interval ({@code end} null) is still running. Read only.
 */
@Component
public class InstanceIntervalReader {

    /** One instance's run: {@code lifecycle} and {@code zone} may be null when no writer filled them. */
    public record Interval(UUID groupId, String instanceId, String type, String zone, String lifecycle,
                           Instant start, Instant end) {
    }

    static final String SQL = "SELECT l.group_id, l.instance_id, l.instance_type, l.zone, l.lifecycle,"
            + " l.occurred_at AS start_at,"
            + " (SELECT min(t.occurred_at) FROM spot_group_event t WHERE t.group_id = l.group_id"
            + "   AND t.event_type = 'TERMINATE' AND t.instance_id = l.instance_id) AS end_at"
            + " FROM spot_group_event l JOIN spot_group g ON g.id = l.group_id AND g.cloud_account_id = ?"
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
        return jdbc.query(SQL, (rs, i) -> {
            Timestamp end = rs.getTimestamp("end_at");
            return new Interval(rs.getObject("group_id", UUID.class), rs.getString("instance_id"),
                    rs.getString("instance_type"), rs.getString("zone"), rs.getString("lifecycle"),
                    rs.getTimestamp("start_at").toInstant(), end == null ? null : end.toInstant());
        }, cloudAccountId, Timestamp.from(until), Timestamp.from(since));
    }
}
