package com.xammer.cloud.dto.autospotting.v2;

import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;

import java.util.UUID;

/**
 * The one description of a group's state, built from the spine row and used by the group list, the group detail and
 * Analytics, so the badge, the Config tab, the Progress tab, the history and the Analytics table cannot disagree.
 * {@code inFallback} is true while the group runs on its fallback configuration (FALLBACK, DEGRADED) or is PAUSED
 * from it. {@code pausedFromState} and {@code pauseReason} say why a paused group is paused.
 */
public record GroupStateView(String state, String configMode, boolean inFallback, String pausedFromState,
                             String pauseReason, UUID lastOperationId) {
    public static GroupStateView of(SpotGroup g) {
        GroupState state = g.getState();
        GroupState from = g.getPausedFromState();
        boolean inFallback = state == GroupState.FALLBACK || state == GroupState.DEGRADED
                || (state == GroupState.PAUSED && from == GroupState.FALLBACK);
        return new GroupStateView(state == null ? null : state.name(),
                g.getConfigMode() == null ? null : g.getConfigMode().name(), inFallback,
                from == null ? null : from.name(), g.getPauseReason() == null ? null : g.getPauseReason().name(),
                g.getCurrentOperationId());
    }
}
