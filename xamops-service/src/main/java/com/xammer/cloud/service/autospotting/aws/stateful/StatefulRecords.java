package com.xammer.cloud.service.autospotting.aws.stateful;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Row types of the four stateful tables (design.md 9.1). */
public final class StatefulRecords {

    private StatefulRecords() {
    }

    /** {@code STATELESS}: the customer chose "this group is stateless" for a suspected group (PD-02); no hook is ever installed. */
    public enum OptInState { DECLARED, ACTIVE, DISABLING, STATELESS }

    public enum HandoffStatus {
        QUEUED, RUNNING, WAITING, SUCCEEDED, FAILED;

        public boolean active() {
            return this == QUEUED || this == RUNNING || this == WAITING;
        }
    }

    public enum Trigger { LAUNCH_HOOK, TERMINATE_HOOK, INTERRUPTION, REBALANCE, RECONCILE }

    public record OptIn(UUID groupId, long cloudAccountId, String declaredBy, Instant declaredAt, String ackJson,
                        boolean tagged, boolean hooksInstalled, OptInState state, long version) {
    }

    public record SlotRow(UUID id, UUID groupId, String name, String az, List<String> volumeIds,
                          Map<String, String> deviceMap, String mountPath, boolean firstUse, SlotState state,
                          String ownerInstanceId, String lastOwnerInstanceId, int index, long generation,
                          Instant availableSince, Instant strandedNotifiedAt, Instant updatedAt, long version) {
    }

    public record HandoffRow(UUID id, UUID groupId, long cloudAccountId, UUID slotId, Trigger trigger,
                             String decision, String decisionRow, String donorInstanceId,
                             String recipientInstanceId, String hookName, String hookActionToken, String eventId,
                             UUID plannedOperationId, String idempotencyKey, HandoffStatus status, String phase,
                             int stepSeq, Integer firstMutationSeq, String errorCode, String errorMessage,
                             String requestedBy, Instant eventTime, Instant deadlineAt, Instant createdAt,
                             Instant updatedAt, Instant finishedAt, long version) {
        public boolean compensating() {
            return "COMPENSATING".equals(phase);
        }
    }

    public record StepRow(UUID handoffId, int seq, String name, String status, String idempotencyToken,
                          String input, String output, long leaseGeneration, int attempts, Instant intentAt,
                          Instant completedAt) {
    }
}
