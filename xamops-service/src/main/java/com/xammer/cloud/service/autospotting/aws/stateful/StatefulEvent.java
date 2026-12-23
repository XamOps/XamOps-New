package com.xammer.cloud.service.autospotting.aws.stateful;

import java.time.Instant;
import java.util.UUID;

/**
 * An event the stateful mechanism reacts to: a lifecycle action (launch or terminate hook), a Spot
 * interruption notice or a rebalance recommendation. {@code engaged} is true when the existing listener would
 * only record the event (freeze, account switch, unreadable switch store, record-only): the mechanism still
 * receives it and applies {@code engaged-hook-behavior} and {@code engaged-background-behavior} (PD-30, PD-31).
 */
public record StatefulEvent(Kind kind, long cloudAccountId, UUID groupId, String region, String groupName,
                            String instanceId, String hookName, String hookActionToken, String eventId,
                            Instant eventTime, boolean engaged) {

    public enum Kind { LAUNCH_HOOK, TERMINATE_HOOK, INTERRUPTION, REBALANCE }
}
