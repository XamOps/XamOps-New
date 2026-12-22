package com.xammer.cloud.service.autospotting.aws;
import org.springframework.jdbc.core.JdbcTemplate;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
/**
 * Writes a per-instance analytics event (LAUNCH, TERMINATE) so the event pipeline, the activity poll and the
 * reconciler sweep collapse to one {@code spot_group_event} row for one instance, in any arrival order. The row
 * is first enriched in place (the instance type, lifecycle and zone fill when null; an EVENT or POLL time
 * replaces a SWEEP time), matched by {@code event_key} or by {@code instance_id}; only when nothing matched is it
 * inserted, with {@code ON CONFLICT DO NOTHING} on {@code ux_sge_dedupe}. No migration: {@code source} is
 * {@code EVENT}, {@code POLL} or {@code SWEEP}.
 */
public final class InstanceEventSql {
    static final String ENRICH = "UPDATE spot_group_event SET instance_type = COALESCE(instance_type, ?),"
            + " lifecycle = COALESCE(lifecycle, ?), zone = COALESCE(zone, ?),"
            + " instance_id = COALESCE(instance_id, ?),"
            + " occurred_at = CASE WHEN ? IN ('EVENT','POLL') AND source = 'SWEEP' THEN ? ELSE occurred_at END,"
            + " source = CASE WHEN ? IN ('EVENT','POLL') AND source = 'SWEEP' THEN ? ELSE source END"
            + " WHERE group_id = ? AND event_type = ? AND (event_key = ? OR instance_id = ?)";
    static final String INSERT = "INSERT INTO spot_group_event"
            + " (provider, group_id, event_type, event_key, instance_id, instance_type, zone, lifecycle,"
            + "  failure_class, occurred_at, source, recorded_at)"
            + " VALUES ('AWS', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
            + " ON CONFLICT (group_id, event_type, event_key) DO NOTHING";
    private InstanceEventSql() {
    }
    /** Enrich the row of this instance and event, or insert it; returns 1 for a new row, 0 when the instance already had one. */
    public static int upsert(JdbcTemplate jdbc, UUID groupId, String eventType, String eventKey, String instanceId,
                             String instanceType, String zone, String lifecycle, String failureClass,
                             Instant occurredAt, String source, Instant now) {
        Timestamp at = Timestamp.from(occurredAt);
        int updated = jdbc.update(ENRICH, instanceType, lifecycle, zone, instanceId, source, at, source, source,
                groupId, eventType, eventKey, instanceId);
        if (updated > 0) {
            return 0; // the fact already had a row (enriched in place): a duplicate writes no new row
        }
        return jdbc.update(INSERT, groupId, eventType, eventKey, instanceId, instanceType, zone, lifecycle,
                failureClass, at, source, Timestamp.from(now));
    }
    /** True for the event types that describe one instance and are merged by instance. */
    public static boolean isInstanceEvent(String eventType) {
        return "LAUNCH".equals(eventType) || "TERMINATE".equals(eventType);
    }
}
