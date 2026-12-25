package com.xammer.cloud.autospotting.lifecycle;

import com.xammer.cloud.domain.autospotting.ConfigMode;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.PauseReason;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.repository.autospotting.SpotGroupLifecycleRepository;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService.TransitionRequest;
import com.xammer.cloud.service.autospotting.notify.AutoSpottingNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A group that leaves fallback by any path other than the fallback exit must not keep {@code config_mode=FALLBACK}:
 * the drift check would compare the live config to the old fallback fingerprint and pause the group (DR2).
 */
class GroupLifecycleServiceTest {
    private final FencedTx fenced = mock(FencedTx.class);
    private final SpotGroupLifecycleRepository repo = mock(SpotGroupLifecycleRepository.class);
    private final GroupLifecycleService service = new GroupLifecycleService(fenced, repo,
            mock(AutoSpottingAuditWriter.class), mock(AutoSpottingNotificationService.class));
    private final LeaseHandle handle = mock(LeaseHandle.class);

    @SuppressWarnings("unchecked")
    @BeforeEach
    void stub() {
        when(fenced.call(any(), any())).thenAnswer(inv -> ((Supplier<Object>) inv.getArgument(1)).get());
        when(repo.latestEffectiveAt(any())).thenReturn(null);
        when(repo.transition(any(), any(), anyLong(), any(), any(), any(), any(), any(), any())).thenReturn(1);
    }

    private SpotGroup group(GroupState state, ConfigMode mode) {
        SpotGroup g = new SpotGroup();
        g.setId(UUID.randomUUID());
        g.setProvider(Provider.AWS);
        g.setState(state);
        g.setConfigMode(mode);
        g.setVersion(3L);
        return g;
    }

    private ConfigMode modeWritten(GroupState from, GroupState to) {
        SpotGroup g = group(from, ConfigMode.FALLBACK);
        GroupLifecycleService.Result r = service.transition(handle, g,
                TransitionRequest.of(to, "TEST", Actor.system(), null, Instant.now()));
        assertThat(r).isEqualTo(GroupLifecycleService.Result.APPLIED);
        ArgumentCaptor<ConfigMode> mode = ArgumentCaptor.forClass(ConfigMode.class);
        verify(repo).transition(eq(g.getId()), eq(from), anyLong(), eq(to), any(), any(), mode.capture(), any(), any());
        return mode.getValue();
    }

    @Test
    void leavingFallbackToActiveRevertedOrGoneResetsTheModeAndClearsTheFallbackFingerprint() {
        for (GroupState[] edge : new GroupState[][] {{GroupState.APPLYING, GroupState.ACTIVE},
                {GroupState.REVERTING, GroupState.REVERTED}, {GroupState.ACTIVE, GroupState.GONE}}) {
            org.mockito.Mockito.clearInvocations(repo);
            assertThat(modeWritten(edge[0], edge[1])).as(edge[1].name()).isEqualTo(ConfigMode.MANAGED);
            verify(repo).setFallbackFingerprint(any(), eq(null));
        }
    }

    @Test
    void pausedDegradedAndFallbackTargetsKeepTheModeAlone() {
        for (GroupState to : new GroupState[] {GroupState.PAUSED, GroupState.DEGRADED, GroupState.FALLBACK}) {
            org.mockito.Mockito.clearInvocations(repo);
            SpotGroup g = group(GroupState.ACTIVE, ConfigMode.MANAGED);
            TransitionRequest req = TransitionRequest.of(to, "TEST", Actor.system(), null, Instant.now());
            if (to == GroupState.PAUSED) {
                req = req.withPause(PauseReason.DRIFT, GroupState.ACTIVE);
            }
            service.transition(handle, g, req);
            ArgumentCaptor<ConfigMode> mode = ArgumentCaptor.forClass(ConfigMode.class);
            verify(repo).transition(any(), any(), anyLong(), eq(to), any(), any(), mode.capture(), any(), any());
            assertThat(mode.getValue()).as(to.name()).isNull();
            verify(repo, never()).setFallbackFingerprint(any(), any());
        }
    }

    @Test
    void anExplicitModeIsNeverOverridden() {
        SpotGroup g = group(GroupState.APPLYING, ConfigMode.FALLBACK);
        service.transition(handle, g, TransitionRequest.of(GroupState.ACTIVE, "FALLBACK_EXIT", Actor.system(), null,
                Instant.now()).withConfigMode(ConfigMode.MANAGED));
        ArgumentCaptor<ConfigMode> mode = ArgumentCaptor.forClass(ConfigMode.class);
        verify(repo).transition(any(), any(), anyLong(), eq(GroupState.ACTIVE), any(), any(), mode.capture(), any(), any());
        assertThat(mode.getValue()).isEqualTo(ConfigMode.MANAGED);
    }
}
