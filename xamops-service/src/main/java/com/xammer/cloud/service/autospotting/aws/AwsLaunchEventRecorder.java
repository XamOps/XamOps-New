package com.xammer.cloud.service.autospotting.aws;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.autoscaling.model.Activity;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Writes the analytics events a {@code DescribeScalingActivities} page carries to
 * {@code spot_group_event} (design-core.md §8.1, plan-phase-18.md task 18.3, AC-HLT-06): launches,
 * launch failures and terminations by their Auto Scaling {@code ActivityId}, and rebalance
 * recommendations. Every insert is {@code ON CONFLICT DO NOTHING} on {@code ux_sge_dedupe}
 * (launches and terminations go through {@link InstanceEventSql}, which also merges by instance)
 * {@code (group_id, event_type, event_key)}, so a sweep, a poll and the event pipeline that record the
 * same activity collapse to one row. Configuration changes are never rows here (they are audit
 * records), and a failure is classified by {@link AwsSpotFailureMatcher}.
 */
@Component
public class AwsLaunchEventRecorder {

    static final String SQL = "INSERT INTO spot_group_event"
            + " (provider, group_id, event_type, event_key, instance_id, instance_type, zone, lifecycle,"
            + "  failure_class, failure_code, occurred_at, source, recorded_at)"
            + " VALUES ('AWS', ?, ?, ?, ?, NULL, ?, NULL, ?, ?, ?, 'POLL', ?)"
            // A re-poll fills the reason of a failure row recorded before the code existed (the 50-activity window).
            + " ON CONFLICT (group_id, event_type, event_key) DO UPDATE"
            + " SET failure_code = EXCLUDED.failure_code"
            + " WHERE spot_group_event.failure_code IS NULL AND EXCLUDED.failure_code IS NOT NULL";

    private final JdbcTemplate jdbc;

    public AwsLaunchEventRecorder(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** What EC2 says about one instance; any field may be null. */
    public record InstanceFact(String type, String lifecycle, String zone) {
    }

    /** Looks up EC2 facts by instance id. A failure is swallowed by the recorder, never by the lookup. */
    @FunctionalInterface
    public interface InstanceFactsLookup {
        Map<String, InstanceFact> lookup(Collection<String> instanceIds);

        InstanceFactsLookup NONE = ids -> Map.of();
    }

    /** Record the activities without EC2 facts (types stay null until a sweep fills them). */
    public int record(UUID groupId, List<Activity> activities, Instant now) {
        return record(groupId, activities, now, InstanceFactsLookup.NONE);
    }

    /**
     * Record the activities; returns the number of rows written (duplicates write none). A successful launch is
     * written with the instance type, lifecycle and zone EC2 reports, so a short-lived instance or a group that no
     * sweep reads any more is still priced. A failing lookup never fails the caller: the row is written without them.
     */
    public int record(UUID groupId, List<Activity> activities, Instant now, InstanceFactsLookup lookup) {
        Map<String, InstanceFact> facts = factsFor(activities, lookup);
        int written = 0;
        for (Activity a : activities) {
            if (a.activityId() == null || a.startTime() == null) {
                continue;
            }
            String type = typeOf(a);
            if (type == null) {
                continue;
            }
            String failureClass = null;
            String failureCode = null;
            if ("LAUNCH_FAILED".equals(type)) {
                AwsLaunchFailureClassifier.Result r = AwsLaunchFailureClassifier.classify(a.statusMessage());
                failureClass = r.failureClass().name();
                failureCode = r.reasonCode();
            }
            String key = "REBALANCE_RECOMMENDATION".equals(type) ? "act:" + a.activityId() : a.activityId();
            String instanceId = instanceIdOf(a);
            String zone = a.details() == null ? null : zoneOf(a);
            if (InstanceEventSql.isInstanceEvent(type)) {
                // One row per instance whichever of poll, event and sweep lands first (enriched in place).
                InstanceFact f = instanceId == null ? null : facts.get(instanceId);
                written += InstanceEventSql.upsert(jdbc, groupId, type, key, instanceId, f == null ? null : f.type(),
                        zone != null || f == null ? zone : f.zone(), f == null ? null : f.lifecycle(), failureClass,
                        a.startTime(), "POLL", now);
                continue;
            }
            written += jdbc.update(SQL, groupId, type, key, instanceId, zone,
                    failureClass, failureCode, Timestamp.from(a.startTime()), Timestamp.from(now));
        }
        return written;
    }

    /** EC2 facts of the instances launched in these activities; empty when the lookup fails. */
    static Map<String, InstanceFact> factsFor(List<Activity> activities, InstanceFactsLookup lookup) {
        Set<String> ids = new LinkedHashSet<>();
        for (Activity a : activities) {
            if ("LAUNCH".equals(typeOf(a)) && instanceIdOf(a) != null) {
                ids.add(instanceIdOf(a));
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        try {
            Map<String, InstanceFact> found = lookup.lookup(ids);
            return found == null ? Map.of() : found;
        } catch (RuntimeException e) {
            return Map.of(); // analytics must not fail a rollout; a sweep or a later poll fills the facts
        }
    }

    /** The event type of an activity, or null when it is not an analytics event. */
    static String typeOf(Activity a) {
        String description = a.description() == null ? "" : a.description();
        String cause = a.cause() == null ? "" : a.cause().toLowerCase(java.util.Locale.ROOT);
        String code = a.statusCodeAsString();
        if (cause.contains("rebalance recommendation")) {
            return "REBALANCE_RECOMMENDATION";
        }
        if (description.startsWith("Launching")) {
            if ("Successful".equals(code)) {
                return "LAUNCH";
            }
            if ("Failed".equals(code)) {
                return "LAUNCH_FAILED";
            }
            if ("Cancelled".equals(code)) {
                return "LAUNCH_CANCELLED"; // AWS cancelled the activity (a newer one replaced it): not a failure
            }
            return null;
        }
        if (description.startsWith("Terminating") && "Successful".equals(code)) {
            return "TERMINATE";
        }
        return null;
    }

    private static String instanceIdOf(Activity a) {
        String d = a.description() == null ? "" : a.description();
        int i = d.indexOf("i-");
        if (i < 0) {
            return null;
        }
        int end = i;
        while (end < d.length() && (Character.isLetterOrDigit(d.charAt(end)) || d.charAt(end) == '-')) {
            end++;
        }
        return d.substring(i, end);
    }

    private static String zoneOf(Activity a) {
        // Details is a JSON string such as {"Availability Zone":"ap-south-1a"}; read it without a parser.
        String details = a.details();
        int k = details.indexOf("Availability Zone\":\"");
        if (k < 0) {
            return null;
        }
        int start = k + "Availability Zone\":\"".length();
        int end = details.indexOf('"', start);
        return end < 0 ? null : details.substring(start, end);
    }
    /** Interruption warnings of a group since {@code since}, from the events the pipeline recorded (FB-4, §11.1). */
    public int interruptionsSince(UUID groupId, Instant since) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM spot_group_event WHERE group_id = ?"
                + " AND event_type = 'INTERRUPTION_WARNING' AND occurred_at >= ?", Integer.class, groupId,
                Timestamp.from(since));
        return n == null ? 0 : n;
    }
}
