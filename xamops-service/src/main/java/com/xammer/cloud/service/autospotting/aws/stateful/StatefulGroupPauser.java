package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.PauseReason;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService.TransitionRequest;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * The group action after a failed or skipped handoff (PD-12, design.md 9.3): {@code PAUSE_GROUP}. The handoff
 * itself never writes {@code spot_group} (9.5). This component asks the group state machine for the pause the
 * same way an operator pause does ({@code transitionUnderRowLock}); the customer resumes the group from the UI
 * once the cause is fixed. A group that is not in a pausable state now (an ENABLE or REVERT is applying) is
 * left alone and tried again by the reconciler.
 */
@Component
public class StatefulGroupPauser {

    private static final Set<GroupState> PAUSABLE = Set.of(GroupState.ACTIVE, GroupState.DEGRADED, GroupState.FALLBACK);

    private final SpotGroupRepository groups;
    private final GroupLifecycleService lifecycle;

    public StatefulGroupPauser(SpotGroupRepository groups, GroupLifecycleService lifecycle) {
        this.groups = groups;
        this.lifecycle = lifecycle;
    }

    /** Result of one attempt. */
    public enum Outcome { PAUSED, ALREADY_PAUSED, NOT_YET, GONE }

    public Outcome pause(UUID groupId) {
        SpotGroup group = groups.findById(groupId).orElse(null);
        if (group == null) {
            return Outcome.GONE;
        }
        if (group.getState() == GroupState.PAUSED) {
            return Outcome.ALREADY_PAUSED;
        }
        if (!PAUSABLE.contains(group.getState())) {
            return Outcome.NOT_YET;
        }
        GroupState from = group.getState();
        TransitionRequest request = TransitionRequest
                .of(GroupState.PAUSED, "STATEFUL_HANDOFF_FAILED", Actor.system(), null, Instant.now())
                .withPause(PauseReason.STATEFUL_HANDOFF_FAILED, from);
        GroupLifecycleService.Result result = lifecycle.transitionUnderRowLock(group, request);
        return result == GroupLifecycleService.Result.STALE ? Outcome.NOT_YET : Outcome.PAUSED;
    }
}
