package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.AuditRecord;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Audit records of the stateful mechanism (design.md section 10). The mapping of {@code action} to
 * {@code event_type}, {@code outcome} and {@code actor_type} is fixed here so a caller names only the action.
 * Every record is written through {@link AutoSpottingAuditWriter}, which requires the caller's transaction, so
 * an audit row commits with the state change or step result it records. {@code operation_id} is the handoff
 * id for {@code HANDOFF} and {@code HANDOFF_STEP} records and the plan's operation id for
 * {@code STATEFUL_CONFIG} records written by ENABLE or REVERT. No volume contents and no raw SSM output.
 */
@Component
public class StatefulAudit {

    private final AutoSpottingAuditWriter writer;

    public StatefulAudit(AutoSpottingAuditWriter writer) {
        this.writer = writer;
    }

    /** The event type of an action (design.md section 10 table). */
    static String eventType(String action) {
        return switch (action) {
            case "STATEFUL_OPTIN", "STATEFUL_OPTOUT", "STATEFUL_HOOKS_INSTALLED", "STATEFUL_HOOKS_REMOVED" -> "STATEFUL_CONFIG";
            case "HANDOFF_STEP" -> "HANDOFF_STEP";
            case "SLOTLESS_INSTANCE_SERVING", "SLOT_STRANDED", "SLOT_MISMATCH", "SLOT_REPAIRED", "SLOT_TAG_FAILED" -> "SLOT";
            default -> "HANDOFF";
        };
    }

    /** The outcome of an action when the caller does not say (design.md section 10 table). */
    static String defaultOutcome(String action) {
        return switch (action) {
            case "HANDOFF_ABORTED", "HANDOFF_TIMEOUT", "SLOT_MISMATCH", "SLOT_STRANDED", "DONOR_REJOIN_FAILED",
                 "DONOR_DRAIN_INCOMPLETE" -> "FAILED";
            case "HANDOFF_ABANDONED_NO_SLOT", "HANDOFF_ABANDONED_UNREACHABLE", "HANDOFF_ATTEMPTS_EXHAUSTED",
                 "EVENT_REJECTED" -> "BLOCKED";
            default -> "OK";
        };
    }

    /** Write one record in the caller's transaction. {@code outcome} null takes the table's default. */
    public void write(String action, String outcome, UUID operationId, Integer stepSeq, Long accountId, UUID groupId,
                      String groupKey, Actor actor, String errorCode, String detailsJson) {
        writer.write(AuditRecord.builder(eventType(action), actor == null ? Actor.system() : actor, action,
                        outcome == null ? defaultOutcome(action) : outcome)
                .operationId(operationId).stepSeq(stepSeq).provider("AWS").cloudAccountId(accountId).groupId(groupId)
                .groupKey(groupKey).errorCode(errorCode).details(detailsJson).build());
    }

    /** A handoff record: the handoff id is the operation id. */
    public void handoff(String action, StatefulRecords.HandoffRow row, String groupKey, String errorCode, String detailsJson) {
        write(action, null, row.id(), null, row.cloudAccountId(), row.groupId(), groupKey, null, errorCode, detailsJson);
    }
}
