package com.xammer.cloud.service.autospotting.core.reconcile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.aws.InstanceEventSql;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Keeps {@code spot_group_instance} (instance id to group) in step with each reconciler sweep
 * (design-aws.md §9.7, plan-phase-22.md task 22.3). The AWS status reader lists the group's instance ids in
 * its health JSON ({@code instanceIds}); this writes them and removes the ones that left the group, so the
 * event listener resolves an EC2 event's group without an AWS call. Data only: it never touches the cloud and
 * writes {@code spot_group} only the runtime {@code platform_details} column (a fact of the sweep, like
 * {@code last_capacity}); the state and the fenced columns belong to {@link ReconcilerStore}.
 */
@Component
public class GroupInstanceIndex {

    private static final Logger log = LoggerFactory.getLogger(GroupInstanceIndex.class);
    private static final int MAX_INSTANCES = 500;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public GroupInstanceIndex(JdbcTemplate jdbc, @Qualifier("objectMapper") ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** The instance ids a group's health JSON lists; empty when absent or unreadable. */
    static List<String> idsOf(ObjectMapper mapper, String healthJson) {
        List<String> ids = new ArrayList<>();
        if (healthJson == null || healthJson.isBlank()) {
            return ids;
        }
        try {
            JsonNode node = mapper.readTree(healthJson).path("instanceIds");
            if (node.isArray()) {
                for (JsonNode n : node) {
                    String id = n.asText("");
                    if (id.startsWith("i-") && id.length() <= 32 && ids.size() < MAX_INSTANCES) {
                        ids.add(id);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("group instance index: unreadable health JSON ({})", e.toString());
        }
        return ids;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() || v.asText("").isBlank() ? null : v.asText();
    }

    /** The per-instance facts of the sweep's DescribeInstances read, by instance id. */
    private static java.util.Map<String, JsonNode> factsOf(JsonNode root) {
        java.util.Map<String, JsonNode> out = new java.util.HashMap<>();
        JsonNode arr = root.path("instanceFacts");
        if (arr.isArray()) {
            for (JsonNode f : arr) {
                String id = textOrNull(f, "id");
                if (id != null && out.size() < MAX_INSTANCES) {
                    out.put(id, f);
                }
            }
        }
        return out;
    }

    /** A launch the sweep saw, recorded once; instances launched before XamOps managed the group are not launches. */
    private void recordLaunch(UUID groupId, String id, JsonNode fact, Instant managedSince, Instant now) {
        try {
            String launched = fact == null ? null : textOrNull(fact, "launchedAt");
            if (launched != null && managedSince != null) {
                Instant launchedAt = Instant.parse(launched);
                if (!launchedAt.isBefore(managedSince)) {
                    InstanceEventSql.upsert(jdbc, groupId, "LAUNCH", "inst:" + id, id, textOrNull(fact, "type"),
                            textOrNull(fact, "az"), textOrNull(fact, "lifecycle"), null, launchedAt, "SWEEP", now);
                    return;
                }
            }
            if (fact != null) {
                // Not a launch of ours (before management, or the group is not managed): the activity poll may
                // still have written a row with no type or lifecycle; fill it, never create one.
                InstanceEventSql.enrichOnly(jdbc, groupId, "LAUNCH", id, textOrNull(fact, "type"),
                        textOrNull(fact, "az"), textOrNull(fact, "lifecycle"));
            }
        } catch (Exception e) {
            log.debug("group instance index: launch of {} not recorded ({})", id, e.toString());
        }
    }

    /** Fill the type, zone and lifecycle of the instance's interruption and rebalance rows; creates nothing. */
    private void enrichWarnings(UUID groupId, String id, JsonNode fact) {
        try {
            if (fact == null) {
                return;
            }
            jdbc.update("UPDATE spot_group_event SET instance_type = COALESCE(instance_type, ?),"
                            + " zone = COALESCE(zone, ?), lifecycle = COALESCE(lifecycle, ?)"
                            + " WHERE group_id = ? AND instance_id = ? AND event_type IN"
                            + " ('INTERRUPTION_WARNING','PREEMPTION','REBALANCE_RECOMMENDATION')",
                    textOrNull(fact, "type"), textOrNull(fact, "az"), textOrNull(fact, "lifecycle"), groupId, id);
        } catch (Exception e) {
            log.debug("group instance index: warnings of {} not enriched ({})", id, e.toString());
        }
    }

    /** The group's platform (for pricing a group that has no live instance later); written only when it changed. */
    private void recordPlatform(UUID groupId, Map<String, JsonNode> facts) {
        try {
            for (JsonNode f : facts.values()) {
                String platform = textOrNull(f, "platform");
                if (platform != null && platform.length() <= 64) {
                    jdbc.update("UPDATE spot_group SET platform_details = ? WHERE id = ? AND platform_details IS DISTINCT FROM ?",
                            platform, groupId, platform);
                    return;
                }
            }
        } catch (Exception e) {
            log.debug("group instance index: platform of {} not recorded ({})", groupId, e.toString());
        }
    }

    /**
     * A TERMINATE row (key {@code inst:<id>}, source SWEEP, time = this sweep) for each departed index row. Returns
     * the ids whose TERMINATE is persisted; a row whose write failed stays indexed so the next sweep retries it.
     */
    private List<String> recordTerminations(UUID groupId, Instant now) {
        List<String> recorded = new ArrayList<>();
        try {
            for (java.util.Map<String, Object> gone : jdbc.queryForList(
                    "SELECT instance_id, lifecycle FROM spot_group_instance WHERE group_id = ? AND seen_at < ?",
                    groupId, Timestamp.from(now))) {
                String id = String.valueOf(gone.get("instance_id"));
                Object lifecycle = gone.get("lifecycle");
                try {
                    InstanceEventSql.upsert(jdbc, groupId, "TERMINATE", "inst:" + id, id, null, null,
                            lifecycle == null ? null : lifecycle.toString(), null, now, "SWEEP", now);
                    recorded.add(id);
                } catch (Exception e) {
                    log.debug("group instance index: termination of {} not recorded, kept for retry ({})", id, e.toString());
                }
            }
        } catch (Exception e) {
            log.debug("group instance index: terminations of {} not recorded ({})", groupId, e.toString());
        }
        return recorded;
    }
    /**
     * When XamOps started managing the group: the earliest confirmed, non-dry-run ENABLE or ADOPT plan. Null while
     * the group has no such plan (a PLANNED, never-confirmed group), so no launch is attributed to AutoSpotting.
     */
    private Instant managedSince(UUID groupId) {
        try {
            List<Timestamp> rows = jdbc.query(com.xammer.cloud.service.autospotting.cost.ManagedSinceReader.SINGLE_SQL,
                    (rs, i) -> rs.getTimestamp(1), groupId);
            return rows == null || rows.isEmpty() || rows.get(0) == null ? null : rows.get(0).toInstant();
        } catch (Exception e) {
            log.debug("group instance index: management start of {} unreadable ({})", groupId, e.toString());
            return null;
        }
    }

    /** Record the instances of {@code group} from {@code healthJson} and drop the ones that left it. Never throws. */
    public void sync(SpotGroup group, String healthJson, Instant now) {
        try {
            JsonNode root = healthJson == null || healthJson.isBlank() ? null : mapper.readTree(healthJson);
            if (root == null || !root.has("instanceIds")) {
                return; // a status without the list says nothing about membership; keep what we have
            }
            List<String> ids = idsOf(mapper, healthJson);
            String key = group.getGroupKey();
            int slash = key == null ? -1 : key.indexOf('/');
            if (slash <= 0) {
                return;
            }
            String region = key.substring(0, slash);
            UUID groupId = group.getId();
            java.util.Map<String, JsonNode> facts = factsOf(root);
            Instant managedSince = managedSince(groupId);
            for (String id : ids) {
                JsonNode fact = facts.get(id);
                String lifecycle = fact == null ? null : textOrNull(fact, "lifecycle");
                jdbc.update("INSERT INTO spot_group_instance (instance_id, group_id, region, lifecycle, seen_at)"
                                + " VALUES (?, ?, ?, ?, ?) ON CONFLICT (instance_id) DO UPDATE SET"
                                + " group_id = EXCLUDED.group_id, region = EXCLUDED.region,"
                                + " lifecycle = COALESCE(EXCLUDED.lifecycle, spot_group_instance.lifecycle),"
                                + " seen_at = EXCLUDED.seen_at",
                        id, groupId, region, lifecycle, Timestamp.from(now));
                recordLaunch(groupId, id, fact, managedSince, now);
                enrichWarnings(groupId, id, fact);
            }
            recordPlatform(groupId, facts);
            // Instances of this group not in the live list have left it (terminated or replaced): close their
            // interval with a sweep TERMINATE row (an event, when one arrives, replaces its time).
            for (String gone : recordTerminations(groupId, now)) {
                jdbc.update("DELETE FROM spot_group_instance WHERE group_id = ? AND instance_id = ? AND seen_at < ?",
                        groupId, gone, Timestamp.from(now));
            }
        } catch (Exception e) {
            log.warn("group instance index for {} not updated: {}", group.getId(), e.toString());
        }
    }
}
