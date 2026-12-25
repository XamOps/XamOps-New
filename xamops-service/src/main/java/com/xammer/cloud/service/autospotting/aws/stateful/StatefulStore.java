package com.xammer.cloud.service.autospotting.aws.stateful;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptInState;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.StepRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The four stateful tables (design.md 9.1), JdbcTemplate only. This class is plain SQL: a caller that must be
 * fenced (every handoff write) runs the call inside {@code FencedTx}, whose transaction the JdbcTemplate
 * joins, so the fence check is the first statement of the same transaction.
 */
@Repository
public class StatefulStore {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() { };
    private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() { };

    private final JdbcTemplate jdbc;

    public StatefulStore(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    // ---- opt-in --------------------------------------------------------------------------------

    private static final RowMapper<OptIn> OPT_IN = (rs, i) -> new OptIn(rs.getObject("group_id", UUID.class),
            rs.getLong("cloud_account_id"), rs.getString("declared_by"), instant(rs, "declared_at"),
            rs.getString("ack_json"), rs.getBoolean("tagged"), rs.getBoolean("hooks_installed"),
            OptInState.valueOf(rs.getString("state")), rs.getLong("version"));

    public Optional<OptIn> optIn(UUID groupId) {
        return jdbc.query("SELECT * FROM spot_stateful_group WHERE group_id = ?", OPT_IN, groupId).stream().findFirst();
    }

    /** The opt-in row of a group addressed by account and group key ({@code region/name}), if any. */
    public Optional<OptIn> optInForGroupKey(long cloudAccountId, String groupKey) {
        return jdbc.query("SELECT o.* FROM spot_stateful_group o JOIN spot_group g ON g.id = o.group_id"
                + " WHERE g.cloud_account_id = ? AND g.group_key = ? AND g.provider = 'AWS'", OPT_IN, cloudAccountId, groupKey)
                .stream().findFirst();
    }

    public List<OptIn> optIns() {
        return jdbc.query("SELECT * FROM spot_stateful_group", OPT_IN);
    }

    public void upsertOptIn(UUID groupId, long accountId, String declaredBy, String ackJson, OptInState state, Instant now) {
        jdbc.update("INSERT INTO spot_stateful_group (group_id, cloud_account_id, declared_by, declared_at, ack_json, state)"
                        + " VALUES (?, ?, ?, ?, ?::jsonb, ?)"
                        + " ON CONFLICT (group_id) DO UPDATE SET declared_by = EXCLUDED.declared_by,"
                        + " declared_at = EXCLUDED.declared_at, ack_json = EXCLUDED.ack_json, state = EXCLUDED.state,"
                        + " version = spot_stateful_group.version + 1",
                groupId, accountId, declaredBy, Timestamp.from(now), ackJson, state.name());
    }

    public void setOptInState(UUID groupId, OptInState state) {
        jdbc.update("UPDATE spot_stateful_group SET state = ?, version = version + 1 WHERE group_id = ?", state.name(), groupId);
    }

    public void setTagged(UUID groupId, boolean tagged) {
        jdbc.update("UPDATE spot_stateful_group SET tagged = ?, version = version + 1 WHERE group_id = ?", tagged, groupId);
    }

    public void setHooksInstalled(UUID groupId, boolean installed) {
        jdbc.update("UPDATE spot_stateful_group SET hooks_installed = ?, version = version + 1 WHERE group_id = ?",
                installed, groupId);
    }

    public void deleteOptIn(UUID groupId) {
        jdbc.update("DELETE FROM spot_stateful_group WHERE group_id = ?", groupId);
    }

    // ---- slots ---------------------------------------------------------------------------------

    private static final RowMapper<SlotRow> SLOT = (rs, i) -> new SlotRow(rs.getObject("id", UUID.class),
            rs.getObject("group_id", UUID.class), rs.getString("name"), rs.getString("az"),
            read(rs.getString("volume_ids"), STRINGS), read(rs.getString("device_map"), STRING_MAP),
            rs.getString("mount_path"), rs.getBoolean("first_use"), SlotState.valueOf(rs.getString("state")),
            rs.getString("owner_instance_id"), rs.getString("last_owner_instance_id"), rs.getInt("slot_index"),
            rs.getLong("generation"), instant(rs, "available_since"), instant(rs, "stranded_notified_at"),
            instant(rs, "updated_at"), rs.getLong("version"));

    public List<SlotRow> slots(UUID groupId) {
        return jdbc.query("SELECT * FROM spot_stateful_slot WHERE group_id = ? ORDER BY slot_index, name", SLOT, groupId);
    }

    public Optional<SlotRow> slot(UUID slotId) {
        return jdbc.query("SELECT * FROM spot_stateful_slot WHERE id = ?", SLOT, slotId).stream().findFirst();
    }

    public void insertSlot(SlotRow s) {
        jdbc.update("INSERT INTO spot_stateful_slot (id, group_id, name, az, volume_ids, device_map, mount_path, first_use,"
                        + " state, owner_instance_id, last_owner_instance_id, slot_index, generation, available_since, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT (group_id, name) DO NOTHING",
                s.id(), s.groupId(), s.name(), s.az(), write(s.volumeIds()), write(s.deviceMap()), s.mountPath(),
                s.firstUse(), s.state().name(), s.ownerInstanceId(), s.lastOwnerInstanceId(), s.index(),
                s.generation(), ts(s.availableSince()), Timestamp.from(s.updatedAt()));
    }

    /**
     * Change a slot's state and owner, bumping the generation when the owner changes. Compare-and-set on
     * {@code version} so two writers cannot both win.
     *
     * @return true when the row was updated
     */
    public boolean updateSlot(UUID slotId, long expectedVersion, SlotState state, String owner, String lastOwner,
                              boolean bumpGeneration, Instant availableSince, Instant now) {
        return jdbc.update("UPDATE spot_stateful_slot SET state = ?, owner_instance_id = ?,"
                        + " last_owner_instance_id = COALESCE(?, last_owner_instance_id),"
                        + " generation = generation + ?, available_since = ?, updated_at = ?, version = version + 1"
                        + " WHERE id = ? AND version = ?",
                state.name(), owner, lastOwner, bumpGeneration ? 1 : 0, ts(availableSince), Timestamp.from(now),
                slotId, expectedVersion) == 1;
    }

    public void markStrandedNotified(UUID slotId, Instant now) {
        jdbc.update("UPDATE spot_stateful_slot SET stranded_notified_at = ? WHERE id = ?", Timestamp.from(now), slotId);
    }

    public void clearFirstUse(UUID slotId) {
        jdbc.update("UPDATE spot_stateful_slot SET first_use = false WHERE id = ?", slotId);
    }

    public void deleteSlots(UUID groupId) {
        jdbc.update("DELETE FROM spot_stateful_slot WHERE group_id = ?", groupId);
    }

    // ---- handoffs ------------------------------------------------------------------------------

    private static final RowMapper<HandoffRow> HANDOFF = (rs, i) -> new HandoffRow(rs.getObject("id", UUID.class),
            rs.getObject("group_id", UUID.class), rs.getLong("cloud_account_id"), rs.getObject("slot_id", UUID.class),
            Trigger.valueOf(rs.getString("trigger")), rs.getString("decision"), rs.getString("decision_row"),
            rs.getString("donor_instance_id"), rs.getString("recipient_instance_id"), rs.getString("hook_name"),
            rs.getString("hook_action_token"), rs.getString("event_id"), rs.getObject("planned_operation_id", UUID.class),
            rs.getString("idempotency_key"), HandoffStatus.valueOf(rs.getString("status")), rs.getString("phase"),
            rs.getInt("step_seq"), (Integer) rs.getObject("first_mutation_seq"), rs.getString("error_code"),
            rs.getString("error_message"), rs.getString("requested_by"), instant(rs, "event_time"),
            instant(rs, "deadline_at"), instant(rs, "created_at"), instant(rs, "updated_at"),
            instant(rs, "finished_at"), rs.getLong("version"));

    public Optional<HandoffRow> handoff(UUID id) {
        return jdbc.query("SELECT * FROM spot_stateful_handoff WHERE id = ?", HANDOFF, id).stream().findFirst();
    }

    public Optional<HandoffRow> handoffByKey(long accountId, String idempotencyKey) {
        return jdbc.query("SELECT * FROM spot_stateful_handoff WHERE cloud_account_id = ? AND idempotency_key = ?",
                HANDOFF, accountId, idempotencyKey).stream().findFirst();
    }

    /**
     * Insert a handoff; a duplicate event (the same account and idempotency key) inserts nothing.
     *
     * @return true when this call created the row
     */
    public boolean insertHandoff(HandoffRow h) {
        return jdbc.update("INSERT INTO spot_stateful_handoff (id, group_id, cloud_account_id, slot_id, trigger, decision,"
                        + " decision_row, donor_instance_id, recipient_instance_id, hook_name, hook_action_token, event_id,"
                        + " planned_operation_id, idempotency_key, status, phase, step_seq, requested_by, event_time,"
                        + " deadline_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT (cloud_account_id, idempotency_key) DO NOTHING",
                h.id(), h.groupId(), h.cloudAccountId(), h.slotId(), h.trigger().name(), h.decision(), h.decisionRow(),
                h.donorInstanceId(), h.recipientInstanceId(), h.hookName(), h.hookActionToken(), h.eventId(),
                h.plannedOperationId(), h.idempotencyKey(), h.status().name(), h.phase(), h.stepSeq(), h.requestedBy(),
                ts(h.eventTime()), Timestamp.from(h.deadlineAt()), Timestamp.from(h.createdAt()),
                Timestamp.from(h.updatedAt())) == 1;
    }

    /** Active (non-terminal) handoffs of a group. */
    public List<HandoffRow> activeHandoffs(UUID groupId) {
        return jdbc.query("SELECT * FROM spot_stateful_handoff WHERE group_id = ? AND status IN ('QUEUED','RUNNING','WAITING')"
                + " ORDER BY created_at", HANDOFF, groupId);
    }

    /**
     * Whether a hook handoff already exists for {@code instanceId} (as recipient of a LAUNCH_HOOK, as donor of a
     * TERMINATE_HOOK), whatever its key: the event path keys by the lifecycle token, the reconciler by the instance.
     */
    public boolean hasHookHandoff(UUID groupId, Trigger trigger, String instanceId) {
        String column = trigger == Trigger.LAUNCH_HOOK ? "recipient_instance_id" : "donor_instance_id";
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM spot_stateful_handoff WHERE group_id = ?"
                + " AND trigger = ? AND " + column + " = ?)", Boolean.class, groupId, trigger.name(), instanceId));
    }
    public boolean hasActiveHandoff(UUID groupId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM spot_stateful_handoff WHERE group_id = ?"
                + " AND status IN ('QUEUED','RUNNING','WAITING'))", Boolean.class, groupId));
    }

    /** The active handoff on {@code slotId}, if any. */
    public Optional<HandoffRow> activeOnSlot(UUID slotId) {
        return jdbc.query("SELECT * FROM spot_stateful_handoff WHERE slot_id = ? AND status IN ('QUEUED','RUNNING','WAITING')",
                HANDOFF, slotId).stream().findFirst();
    }

    /** Handoffs a crashed holder left open, for recovery. */
    public List<HandoffRow> openHandoffs() {
        return jdbc.query("SELECT * FROM spot_stateful_handoff WHERE status IN ('QUEUED','RUNNING','WAITING') ORDER BY created_at",
                HANDOFF);
    }

    public List<HandoffRow> recentHandoffs(UUID groupId, int limit) {
        return jdbc.query("SELECT * FROM spot_stateful_handoff WHERE group_id = ? ORDER BY created_at DESC LIMIT ?",
                HANDOFF, groupId, limit);
    }

    /** The count of attempts of a planned operation: FAILED handoffs that ran a mutating step (design.md 9.1). */
    public int plannedAttempts(UUID plannedOperationId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM spot_stateful_handoff WHERE planned_operation_id = ?"
                + " AND status = 'FAILED' AND first_mutation_seq IS NOT NULL", Integer.class, plannedOperationId);
        return n == null ? 0 : n;
    }

    public void updateHandoff(UUID id, HandoffStatus status, String phase, UUID slotId, String decision,
                              String decisionRow, String recipient, String donor, UUID plannedOperationId,
                              String errorCode, String errorMessage, Instant now) {
        boolean terminal = !status.active();
        jdbc.update("UPDATE spot_stateful_handoff SET status = ?, phase = COALESCE(?, phase), slot_id = COALESCE(?, slot_id),"
                        + " decision = COALESCE(?, decision), decision_row = COALESCE(?, decision_row),"
                        + " recipient_instance_id = COALESCE(?, recipient_instance_id),"
                        + " donor_instance_id = COALESCE(?, donor_instance_id),"
                        + " planned_operation_id = COALESCE(?, planned_operation_id), error_code = COALESCE(?, error_code),"
                        + " error_message = COALESCE(?, error_message), updated_at = ?,"
                        + " finished_at = CASE WHEN ? THEN ? ELSE finished_at END, version = version + 1 WHERE id = ?",
                status.name(), phase, slotId, decision, decisionRow, recipient, donor, plannedOperationId, errorCode,
                truncate(errorMessage, 1000), Timestamp.from(now), terminal, Timestamp.from(now), id);
    }

    /** When the newest interruption or rebalance handoff row of {@code instanceId} in the group was created. */
    public Optional<Instant> lastEventAt(UUID groupId, String instanceId) {
        return jdbc.query("SELECT MAX(created_at) FROM spot_stateful_handoff WHERE group_id = ? AND donor_instance_id = ?"
                        + " AND trigger IN ('INTERRUPTION','REBALANCE') AND decision IS DISTINCT FROM 'RECORDED'",
                rs -> rs.next() && rs.getTimestamp(1) != null ? Optional.of(rs.getTimestamp(1).toInstant()) : Optional.<Instant>empty(),
                groupId, instanceId);
    }

    /**
     * Seconds new instances were held by a launch hook since {@code since} (PD-09): the overlap On-Demand or Spot time
     * that is deducted from the savings. Only handoffs that held a recipient count.
     */
    public long heldSeconds(UUID groupId, Instant since, Instant now) {
        Long n = jdbc.queryForObject("SELECT COALESCE(SUM(EXTRACT(EPOCH FROM (COALESCE(finished_at, ?) - created_at))), 0)::bigint"
                + " FROM spot_stateful_handoff WHERE group_id = ? AND trigger = 'LAUNCH_HOOK' AND recipient_instance_id IS NOT NULL"
                + " AND created_at >= ?", Long.class, Timestamp.from(now), groupId, Timestamp.from(since));
        return n == null ? 0 : n;
    }

    /** Failed handoffs whose group action (PD-12) has not been applied yet. */
    public List<HandoffRow> failedWithoutGroupAction() {
        return jdbc.query("SELECT * FROM spot_stateful_handoff WHERE status = 'FAILED' AND NOT group_action_applied"
                + " AND trigger <> 'RECONCILE' AND error_code IS NOT NULL AND error_code <> ? ORDER BY created_at",
                HANDOFF, HandoffCodes.ABANDONED_NO_SLOT);
    }

    /** Record which leg of the planned operation planned this handoff (review #7). */
    public void setPlannedPhase(UUID handoffId, String phase) {
        jdbc.update("UPDATE spot_stateful_handoff SET planned_operation_phase = ? WHERE id = ?", phase, handoffId);
    }

    /**
     * True only when the failed handoff {@code handoffId} was planned by the FORWARD leg of an operation that then
     * positively undid itself (stateful live test F-3, reviews #3 and #7): the operation ended SUCCEEDED in its
     * COMPENSATING phase, or it was CANCELLED while compensating by a REVERT that then SUCCEEDED. A compensation that
     * FAILED keeps the safety pause, and so does a failure of a handoff the compensation leg planned itself (nothing
     * undid it).
     */
    public boolean failureAnsweredByCompensation(UUID handoffId) {
        if (handoffId == null) {
            return false;
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM spot_stateful_handoff h"
                + " JOIN spot_operation o ON o.id = h.planned_operation_id WHERE h.id = ?"
                + " AND h.planned_operation_phase = 'FORWARD'"
                + " AND o.phase = 'COMPENSATING' AND (o.status = 'SUCCEEDED' OR (o.status = 'CANCELLED' AND EXISTS ("
                + " SELECT 1 FROM spot_operation r WHERE r.id = o.preempted_by_op AND r.kind = 'REVERT'"
                + " AND r.status = 'SUCCEEDED'))))", Boolean.class, handoffId));
    }

    /**
     * Whether a Spot interruption notice for {@code instanceId} arrived since {@code since}: an INTERRUPTION handoff
     * (any status), including one only RECORDED because the account switch or freeze is engaged (round-2 review #6).
     */
    public boolean interruptionNoticed(UUID groupId, String instanceId, Instant since) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM spot_stateful_handoff WHERE group_id = ?"
                + " AND trigger = 'INTERRUPTION' AND donor_instance_id = ? AND created_at >= ?)", Boolean.class,
                groupId, instanceId, Timestamp.from(since)));
    }

    public void markGroupActionApplied(UUID handoffId) {
        jdbc.update("UPDATE spot_stateful_handoff SET group_action_applied = true WHERE id = ?", handoffId);
    }

    /** The opt-in's recorded SSM document name (from the stack output at confirm time), or null. */
    public String documentName(UUID groupId) {
        return optIn(groupId).map(o -> {
            try {
                return JSON.readTree(o.ackJson()).path("documentName").asText(null);
            } catch (JsonProcessingException e) {
                return null;
            }
        }).orElse(null);
    }

    /** Planned operation (ENABLE, ADOPT, FALLBACK_*, REVERT) running or waiting on the group, if any. */
    public Optional<PlannedOp> plannedOperation(UUID groupId) {
        return jdbc.query("SELECT id, kind, phase FROM spot_operation WHERE group_id = ? AND status IN ('RUNNING','WAITING')"
                        + " AND NOT dry_run AND kind IN ('ENABLE','ADOPT','FALLBACK_ENTER','FALLBACK_EXIT','REVERT')"
                        + " ORDER BY created_at DESC LIMIT 1",
                rs -> rs.next() ? Optional.of(new PlannedOp(rs.getObject("id", UUID.class),
                        com.xammer.cloud.domain.autospotting.OperationKind.valueOf(rs.getString("kind")),
                        "COMPENSATING".equals(rs.getString("phase")))) : Optional.<PlannedOp>empty(),
                groupId);
    }

    public void setStepSeq(UUID id, int seq, Instant now) {
        jdbc.update("UPDATE spot_stateful_handoff SET step_seq = ?, updated_at = ? WHERE id = ?", seq, Timestamp.from(now), id);
    }

    // ---- steps ---------------------------------------------------------------------------------

    private static final RowMapper<StepRow> STEP = (rs, i) -> new StepRow(rs.getObject("handoff_id", UUID.class),
            rs.getInt("seq"), rs.getString("name"), rs.getString("status"), rs.getString("idempotency_token"),
            rs.getString("input"), rs.getString("output"), rs.getLong("lease_generation"), rs.getInt("attempts"),
            instant(rs, "intent_at"), instant(rs, "completed_at"));

    public Optional<StepRow> step(UUID handoffId, int seq) {
        return jdbc.query("SELECT * FROM spot_stateful_handoff_step WHERE handoff_id = ? AND seq = ?", STEP, handoffId, seq)
                .stream().findFirst();
    }

    public List<StepRow> steps(UUID handoffId) {
        return jdbc.query("SELECT * FROM spot_stateful_handoff_step WHERE handoff_id = ? ORDER BY seq", STEP, handoffId);
    }

    /** Insert the intent row of a step and, for a mutating step, stamp {@code first_mutation_seq} once. */
    public void insertIntent(UUID handoffId, int seq, String name, String token, String inputJson, long leaseGeneration,
                             boolean mutating, Instant now) {
        jdbc.update("INSERT INTO spot_stateful_handoff_step (handoff_id, seq, name, status, idempotency_token, input,"
                        + " lease_generation, attempts, intent_at) VALUES (?, ?, ?, 'INTENT_RECORDED', ?, ?::jsonb, ?, 1, ?)"
                        + " ON CONFLICT (handoff_id, seq) DO NOTHING",
                handoffId, seq, name, token, inputJson == null ? "{}" : inputJson, leaseGeneration, Timestamp.from(now));
        if (mutating) {
            jdbc.update("UPDATE spot_stateful_handoff SET first_mutation_seq = ? WHERE id = ? AND first_mutation_seq IS NULL",
                    seq, handoffId);
        }
    }

    public void bumpAttempt(UUID handoffId, int seq) {
        jdbc.update("UPDATE spot_stateful_handoff_step SET attempts = attempts + 1 WHERE handoff_id = ? AND seq = ?", handoffId, seq);
    }

    public void completeStep(UUID handoffId, int seq, String status, List<String> requestIds, String outputJson, Instant now) {
        jdbc.update("UPDATE spot_stateful_handoff_step SET status = ?, cloud_request_ids = ?::jsonb, output = ?::jsonb,"
                        + " completed_at = ? WHERE handoff_id = ? AND seq = ?",
                status, write(requestIds == null ? List.of() : requestIds), outputJson == null ? "{}" : outputJson,
                Timestamp.from(now), handoffId, seq);
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static String write(Object o) {
        try {
            return JSON.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize", e);
        }
    }

    private static <T> T read(String json, TypeReference<T> type) throws SQLException {
        try {
            return JSON.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new SQLException("bad json in stateful table", e);
        }
    }
}
