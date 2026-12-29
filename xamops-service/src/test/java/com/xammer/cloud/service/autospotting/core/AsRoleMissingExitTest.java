package com.xammer.cloud.service.autospotting.core;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService.TransitionRequest;
import com.xammer.cloud.service.autospotting.notify.AutoSpottingNotificationService;
import com.xammer.cloud.service.autospotting.notify.NotificationEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
class AsRoleMissingExitTest {
    final SpotGroupRepository groups = mock(SpotGroupRepository.class);
    final GroupLifecycleService lifecycle = mock(GroupLifecycleService.class);
    final AutoSpottingNotificationService notifications = mock(AutoSpottingNotificationService.class);
    final AsRoleMissingExit exit = new AsRoleMissingExit(groups, lifecycle, notifications);
    final CloudAccount account = new CloudAccount();
    private static SpotGroup group(GroupState state) {
        SpotGroup g = new SpotGroup();
        g.setId(java.util.UUID.randomUUID());
        g.setState(state);
        return g;
    }
    AsRoleMissingExitTest() {
        Client client = new Client();
        client.setId(77L);
        account.setId(5L);
        account.setClient(client);
        account.setAccountName("Acme");
    }
    @Test
    void convertedGroupsBecomeUnmanagedFromTheDayTheRoleWentMissing() {
        when(groups.findByCloudAccountId(5L)).thenReturn(List.of(group(GroupState.ACTIVE), group(GroupState.PAUSED),
                group(GroupState.APPLYING), group(GroupState.UNMANAGED), group(GroupState.GONE)));
        Instant since = Instant.parse("2026-12-01T00:00:00Z");
        int released = exit.releaseGroups(account, since, Instant.parse("2026-12-31T00:00:00Z"));
        assertThat(released).isEqualTo(2);
        ArgumentCaptor<TransitionRequest> req = ArgumentCaptor.forClass(TransitionRequest.class);
        verify(lifecycle, times(2)).transitionUnderRowLock(any(), req.capture());
        assertThat(req.getAllValues()).allSatisfy(r -> {
            assertThat(r.to()).isEqualTo(GroupState.UNMANAGED);
            assertThat(r.reason()).isEqualTo("ROLE_MISSING_EXIT");
            assertThat(r.effectiveAt()).isEqualTo(since);
        });
    }
    @Test
    void oneGroupFailingDoesNotStopTheOthersButFailsTheExit() {
        SpotGroup bad = group(GroupState.ACTIVE);
        SpotGroup good = group(GroupState.DEGRADED);
        when(groups.findByCloudAccountId(5L)).thenReturn(List.of(bad, good));
        when(lifecycle.transitionUnderRowLock(eq(bad), any())).thenThrow(new IllegalStateException("x"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> exit.releaseGroups(account, Instant.now(), Instant.now()))
                .isInstanceOf(AutoSpottingApiException.class).hasMessageContaining("1 group");
        verify(lifecycle).transitionUnderRowLock(eq(good), any());
    }
    @Test
    void theNoticesAreMandatoryEventsDedupedPerEpisode() {
        Instant since = Instant.parse("2026-12-01T00:00:00Z");
        exit.noticeRoleMissing(account, since);
        exit.noticeExit(account, since, 3);
        verify(notifications).record(eq(NotificationEvent.AS_ROLE_MISSING), eq(77L), eq(5L), eq(null), eq(null),
                eq("as_role_missing:5:" + since.getEpochSecond()), any());
        verify(notifications).record(eq(NotificationEvent.AS_ROLE_MISSING_EXIT), eq(77L), eq(5L), eq(null), eq(null),
                eq("as_role_missing_exit:5:" + since.getEpochSecond()), any());
        assertThat(NotificationEvent.AS_ROLE_MISSING_EXIT.mandatory()).isTrue();
    }
    @Test
    void theConnectionNoticesCarryTheirReasonAndAreNotAllMandatory() {
        Instant at = Instant.parse("2027-01-05T10:00:00Z");
        exit.noticeConnected(account, at, true);
        exit.noticeRoleUnusable(account, at, "PERMISSIONS_MISSING");
        exit.noticeDisconnected(account, at);
        verify(notifications).record(eq(NotificationEvent.AS_CONNECTED), eq(77L), eq(5L), eq(null), eq(null),
                eq("as_connected:5:" + at.getEpochSecond()), any());
        verify(notifications).record(eq(NotificationEvent.AS_ROLE_UNUSABLE), eq(77L), eq(5L), eq(null), eq(null),
                eq("as_role_unusable:5:" + at.getEpochSecond()), any());
        verify(notifications).record(eq(NotificationEvent.AS_DISCONNECTED), eq(77L), eq(5L), eq(null), eq(null),
                eq("as_disconnected:5:" + at.getEpochSecond()), any());
        assertThat(NotificationEvent.AS_ROLE_UNUSABLE.mandatory()).isTrue();
        assertThat(NotificationEvent.AS_CONNECTED.mandatory()).isFalse();
        assertThat(NotificationEvent.AS_DISCONNECTED.mandatory()).isFalse();
    }
}
