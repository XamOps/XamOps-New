package com.xammer.cloud.autospotting.list;

import com.xammer.cloud.domain.autospotting.ConfigMode;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.PauseReason;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.GroupRowDto;
import com.xammer.cloud.dto.autospotting.v2.GroupStateView;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** One description of a group's state, shared by the list row, the detail head and Analytics. */
class GroupStateViewTest {
    private static SpotGroup group(GroupState state, ConfigMode mode, GroupState pausedFrom, PauseReason reason) {
        SpotGroup g = new SpotGroup();
        g.setId(UUID.randomUUID());
        g.setProvider(Provider.AWS);
        g.setGroupKey("ap-south-1/e2e-as-asg-sf");
        g.setState(state);
        g.setConfigMode(mode);
        g.setPausedFromState(pausedFrom);
        g.setPauseReason(reason);
        return g;
    }

    @Test
    void activeIsNotInFallback() {
        assertThat(GroupStateView.of(group(GroupState.ACTIVE, ConfigMode.MANAGED, null, null)).inFallback()).isFalse();
    }

    @Test
    void fallbackAndDegradedAreInFallback() {
        assertThat(GroupStateView.of(group(GroupState.FALLBACK, ConfigMode.FALLBACK, null, null)).inFallback()).isTrue();
        assertThat(GroupStateView.of(group(GroupState.DEGRADED, ConfigMode.MANAGED, null, null)).inFallback()).isTrue();
    }

    @Test
    void pausedFromFallbackIsInFallbackAndSaysWhy() {
        GroupStateView v = GroupStateView.of(group(GroupState.PAUSED, ConfigMode.FALLBACK, GroupState.FALLBACK,
                PauseReason.DRIFT));
        assertThat(v.inFallback()).isTrue();
        assertThat(v.pausedFromState()).isEqualTo("FALLBACK");
        assertThat(v.pauseReason()).isEqualTo("DRIFT");
        assertThat(v.state()).isEqualTo("PAUSED");
    }

    @Test
    void pausedFromActiveIsNotInFallback() {
        GroupStateView v = GroupStateView.of(group(GroupState.PAUSED, ConfigMode.MANAGED, GroupState.ACTIVE,
                PauseReason.DRIFT));
        assertThat(v.inFallback()).isFalse();
        assertThat(v.pausedFromState()).isEqualTo("ACTIVE");
    }

    @Test
    void theListRowTheDetailHeadAndAnalyticsReadTheSameView() {
        SpotGroup g = group(GroupState.PAUSED, ConfigMode.FALLBACK, GroupState.FALLBACK, PauseReason.DRIFT);
        GroupRowDto stale = GroupRowDto.fromSpine(group(GroupState.ACTIVE, ConfigMode.MANAGED, null, null), false);
        GroupRowDto head = stale.withState(g);
        assertThat(head.state()).isEqualTo("PAUSED");
        assertThat(head.stateView()).isEqualTo(GroupStateView.of(g));
    }

    @Test
    void aRemovedRowKeepsItsOwnStateAndIsFlagged() {
        GroupRowDto row = GroupRowDto.fromSpine(group(GroupState.GONE, ConfigMode.MANAGED, null, null), true);
        assertThat(row.removedFromAws()).isTrue();
        assertThat(row.state()).isEqualTo("GONE");
        assertThat(row.enableAllowed()).isFalse();
        assertThat(row.monthlySavings()).isNull();
        assertThat(row.savingsUnknown()).isFalse();
    }
}
