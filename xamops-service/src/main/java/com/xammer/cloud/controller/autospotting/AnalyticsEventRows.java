package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.service.autospotting.core.AsDayZone;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.EventRow;
import com.xammer.cloud.controller.autospotting.AnalyticsInsightsController.Transition;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import com.xammer.cloud.service.autospotting.spi.LaunchFailureReasons;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The event rows shared by the insights endpoint (newest 200) and the paged events endpoint. Read only. */
final class AnalyticsEventRows {
    /** What a launch before XamOps managed the group says in the list; such rows are not in any figure. */
    static final String NOT_COUNTED = " (before XamOps managed this group, not counted)";
    static final String TYPE_NOT_RECORDED = "Type not recorded";
    static final String ZONE_NOT_RECORDED = "Zone not recorded";
    static final String SHOWN_IN = "('INTERRUPTION_WARNING','PREEMPTION','REBALANCE_RECOMMENDATION','LAUNCH',"
            + "'TERMINATE','LAUNCH_FAILED','FALLBACK_ENTER','FALLBACK_EXIT')";
    static final String COLUMNS = "SELECT id, group_id, event_type, instance_id, instance_type, zone, lifecycle,"
            + " failure_class, failure_code, occurred_at, source FROM spot_group_event";

    private AnalyticsEventRows() {
    }

    /** The UTC day range of a request: whole days, the analytics endpoint's default and limits. */
    static LocalDate[] range(LocalDate from, LocalDate to, java.time.Clock clock) {
        LocalDate end = to != null ? to : LocalDate.now(clock.withZone(AsDayZone.IST));
        LocalDate start = from != null ? from : end.minusDays(AnalyticsController.DEFAULT_DAYS - 1L);
        if (start.isAfter(end)) {
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CHECK_FAILED",
                    "The start date must not be after the end date.");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > AnalyticsController.MAX_DAYS) {
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CHECK_FAILED",
                    "The range can be at most " + AnalyticsController.MAX_DAYS + " days.");
        }
        return new LocalDate[] {start, end};
    }

    static String inList(int n) {
        return "(" + String.join(",", Collections.nCopies(n, "?")) + ")";
    }

    static Object[] append(Object[] ids, Object... more) {
        Object[] out = java.util.Arrays.copyOf(ids, ids.length + more.length);
        System.arraycopy(more, 0, out, ids.length, more.length);
        return out;
    }

    /** One row; a launch or launch failure before the group was managed says it is not counted. */
    static EventRow row(ResultSet rs, Map<UUID, SpotGroup> byId, Map<UUID, Instant> managedSince) throws SQLException {
        UUID gid = rs.getObject("group_id", UUID.class);
        String type = rs.getString("event_type");
        Instant at = rs.getTimestamp("occurred_at").toInstant();
        String failureCode = rs.getString("failure_code");
        String outcome = "LAUNCH_FAILED".equals(type) ? "Launch failed: " + LaunchFailureReasons.textOf(failureCode)
                : outcome(type, rs.getString("lifecycle"), rs.getString("failure_class"));
        if ("LAUNCH".equals(type) || "LAUNCH_FAILED".equals(type)) {
            Instant since = managedSince.get(gid);
            if (since == null || at.isBefore(since)) {
                outcome += NOT_COUNTED;
            }
        }
        SpotGroup g = byId.get(gid);
        return new EventRow(rs.getLong("id"), at, gid, g == null ? "" : g.getGroupKey(), type, outcome,
                rs.getString("instance_id"), rs.getString("instance_type"), rs.getString("zone"),
                rs.getString("lifecycle"), rs.getString("source"), failureCode);
    }

    /** What a received event meant, in words. */
    static String outcome(String type, String lifecycle, String failureClass) {
        return switch (type) {
            case "INTERRUPTION_WARNING" -> "Interruption warning (2 minutes notice)";
            case "PREEMPTION" -> "Preempted";
            case "REBALANCE_RECOMMENDATION" -> "Rebalance recommended";
            case "LAUNCH" -> "spot".equalsIgnoreCase(lifecycle) ? "Spot instance launched"
                    : "on-demand".equalsIgnoreCase(lifecycle) ? "On-Demand instance launched" : "Instance launched";
            case "TERMINATE" -> "Instance terminated";
            case "FALLBACK_ENTER" -> "Fell back to On-Demand";
            case "FALLBACK_EXIT" -> "Back on Spot";
            case "LAUNCH_FAILED" -> "Launch failed";
            default -> type;
        };
    }

    /**
     * Rows that carry only an instance id (interruptions, rebalance, preemptions, terminations) with the type and
     * zone of the instance's LAUNCH row filled in. A read failure keeps the rows as they are.
     */
    static List<EventRow> withLaunchFacts(JdbcTemplate jdbc, List<EventRow> events, String in, Object[] ids) {
        Set<String> missing = new LinkedHashSet<>();
        for (EventRow e : events) {
            if (e.instanceId() != null && (e.instanceType() == null || e.zone() == null)
                    && ("INTERRUPTION_WARNING".equals(e.eventType()) || "PREEMPTION".equals(e.eventType())
                    || "REBALANCE_RECOMMENDATION".equals(e.eventType()) || "TERMINATE".equals(e.eventType()))) {
                missing.add(e.instanceId());
            }
        }
        if (missing.isEmpty()) {
            return events;
        }
        try {
            Map<String, String[]> facts = new HashMap<>();
            jdbc.query("SELECT instance_id, instance_type, zone FROM spot_group_event WHERE group_id IN " + in
                            + " AND event_type = 'LAUNCH' AND instance_id IN " + inList(missing.size())
                            + " ORDER BY occurred_at",
                    (RowCallbackHandler) rs -> {
                        String[] f = facts.computeIfAbsent(rs.getString(1), k -> new String[2]);
                        if (rs.getString(2) != null) {
                            f[0] = rs.getString(2);
                        }
                        if (rs.getString(3) != null) {
                            f[1] = rs.getString(3);
                        }
                    }, append(ids, missing.toArray()));
            return enrich(events, facts);
        } catch (Exception e) {
            return events;
        }
    }

    /** The events with a missing type or zone filled from {@code facts} (instance id to {type, zone}). */
    static List<EventRow> enrich(List<EventRow> events, Map<String, String[]> facts) {
        List<EventRow> out = new ArrayList<>(events.size());
        for (EventRow e : events) {
            String[] f = e.instanceId() == null ? null : facts.get(e.instanceId());
            if (f == null || (e.instanceType() != null && e.zone() != null)) {
                out.add(e);
                continue;
            }
            out.add(new EventRow(e.id(), e.occurredAt(), e.groupId(), e.groupKey(), e.eventType(), e.outcome(),
                    e.instanceId(), e.instanceType() == null ? f[0] : e.instanceType(),
                    e.zone() == null ? f[1] : e.zone(), e.lifecycle(), e.source()));
        }
        return out;
    }

    /** The group state entries of the groups, each with the time of the next one (null: current). */
    static List<Transition> transitions(JdbcTemplate jdbc, String in, Object[] ids) {
        return jdbc.query("SELECT group_id, to_state, effective_at, LEAD(effective_at)"
                        + " OVER (PARTITION BY group_id ORDER BY effective_at, id), from_state FROM spot_group_transition"
                        + " WHERE group_id IN " + in,
                (rs, i) -> {
                    Timestamp next = rs.getTimestamp(4);
                    return new Transition(rs.getObject("group_id", UUID.class), rs.getString("to_state"),
                            rs.getTimestamp("effective_at").toInstant(), next == null ? null : next.toInstant(),
                            rs.getString(5));
                }, ids);
    }

    /** Synthetic FALLBACK_ENTER and FALLBACK_EXIT rows (negative ids) for the transitions inside {@code [from, to)}. */
    static List<EventRow> fallbackRows(List<Transition> transitions, Map<UUID, String> keyById, Instant from,
                                       Instant to) {
        List<EventRow> out = new ArrayList<>();
        long synthetic = 0;
        for (Transition t : transitions) {
            if (!"FALLBACK".equals(t.toState())) {
                continue;
            }
            String gkey = keyById.getOrDefault(t.groupId(), "");
            if (!t.at().isBefore(from) && t.at().isBefore(to)) {
                out.add(new EventRow(--synthetic, t.at(), t.groupId(), gkey, "FALLBACK_ENTER",
                        outcome("FALLBACK_ENTER", null, null), null, null, null, null, "TRANSITION"));
            }
            if (t.next() != null && !t.next().isBefore(from) && t.next().isBefore(to)) {
                out.add(new EventRow(--synthetic, t.next(), t.groupId(), gkey, "FALLBACK_EXIT",
                        outcome("FALLBACK_EXIT", null, null), null, null, null, null, "TRANSITION"));
            }
        }
        return out;
    }
}
