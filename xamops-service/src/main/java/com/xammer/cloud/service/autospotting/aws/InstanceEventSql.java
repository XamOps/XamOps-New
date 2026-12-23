package com.xammer.cloud.service.autospotting.aws;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.PreparedStatement;
import java.sql.SQLException;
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
    static final String LOCK = "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))";
    private InstanceEventSql() {
    }
    /** Enrich the row of this instance and event, or insert it; returns 1 for a new row, 0 when the instance already had one. */
    public static int upsert(JdbcTemplate jdbc, UUID groupId, String eventType, String eventKey, String instanceId,
                             String instanceType, String zone, String lifecycle, String failureClass,
                             Instant occurredAt, String source, Instant now) {
        Timestamp at = Timestamp.from(occurredAt);
        String identity = groupId + "|" + eventType + "|" + (instanceId != null ? instanceId : eventKey);
        // The enrich-then-insert pair runs under a transaction-scoped advisory lock on the instance identity, so
        // concurrent EVENT, POLL and SWEEP writers with different event keys cannot both insert.
        Integer written = jdbc.execute((ConnectionCallback<Integer>) con -> {
            boolean autoCommit = con.getAutoCommit();
            if (autoCommit) {
                con.setAutoCommit(false); // a lock held only for one statement would not serialize the pair
            }
            try {
                try (PreparedStatement lock = con.prepareStatement(LOCK)) {
                    lock.setString(1, identity);
                    lock.execute();
                }
                int updated = new JdbcTemplate(new SingleConnectionDataSource(con, true)).update(ENRICH, instanceType,
                        lifecycle, zone, instanceId, source, at, source, source, groupId, eventType, eventKey,
                        instanceId);
                int result = updated > 0 ? 0 // the fact already had a row (enriched in place): a duplicate writes none
                        : new JdbcTemplate(new SingleConnectionDataSource(con, true)).update(INSERT, groupId,
                                eventType, eventKey, instanceId, instanceType, zone, lifecycle, failureClass, at,
                                source, Timestamp.from(now));
                if (autoCommit) {
                    con.commit();
                }
                return result;
            } catch (SQLException | RuntimeException e) {
                if (autoCommit) {
                    con.rollback();
                }
                throw e;
            } finally {
                if (autoCommit) {
                    con.setAutoCommit(true);
                }
            }
        });
        return written == null ? 0 : written;
    }
    /**
     * Fill the type, zone and lifecycle of an existing row of this instance and event, from the sweep's facts. Never
     * inserts (so an instance launched before XamOps managed the group does not become a launch) and never changes
     * {@code occurred_at}. Returns the rows updated.
     */
    public static int enrichOnly(JdbcTemplate jdbc, UUID groupId, String eventType, String instanceId,
                                 String instanceType, String zone, String lifecycle) {
        Timestamp now = Timestamp.from(Instant.now());
        return jdbc.update(ENRICH, instanceType, lifecycle, zone, instanceId, "SWEEP", now, "SWEEP", "SWEEP", groupId,
                eventType, "inst:" + instanceId, instanceId);
    }

    /** True for the event types that describe one instance and are merged by instance. */
    public static boolean isInstanceEvent(String eventType) {
        return "LAUNCH".equals(eventType) || "TERMINATE".equals(eventType);
    }
}
