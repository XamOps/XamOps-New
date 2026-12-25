package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.core.lease.LeaseService;
import com.xammer.cloud.service.autospotting.core.lifecycle.StatefulGroupPauser;
import com.xammer.cloud.service.autospotting.core.GroupLookup;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptInState;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.JobRunner;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lease.LeaseProperties;
import com.xammer.cloud.service.autospotting.notify.AutoSpottingNotificationService;
import com.xammer.cloud.service.autospotting.notify.NotificationEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse;
import software.amazon.awssdk.services.autoscaling.model.Instance;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesResponse;
import software.amazon.awssdk.services.ec2.model.Volume;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Event intake and the engaged-state table (AC-SF-24, AC-SF-25), the reconciler, and the opt-in rules (PD-02, PD-19, PD-47). */
class StatefulServicesTest {

    private static final UUID GROUP = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private final StatefulStore store = mock(StatefulStore.class);
    private final HandoffRunner runner = mock(HandoffRunner.class);
    private final AwsStepServices services = mock(AwsStepServices.class);

    private static OptIn optIn(OptInState state) {
        return new OptIn(GROUP, 7L, "u", Instant.now(), "{}", true, true, state, 0);
    }

    private static StatefulEvent event(StatefulEvent.Kind kind, boolean engaged) {
        return new StatefulEvent(kind, 7L, GROUP, "ap-south-1", "web-asg", "i-new", "xamops-as-sf-launch", "tok-1", "ev-1",
                Instant.parse("2026-12-24T10:00:00Z"), engaged);
    }

    // ---- intake -----------------------------------------------------------------------------

    @Test
    void aHookEventCreatesOneHandoffKeyedByTheLifecycleTokenWithTheConfiguredDeadline() {
        StatefulProperties props = StatefulProperties.approvedDefaults();
        StatefulHandoffService svc = new StatefulHandoffService(store, props, runner, services);
        HandoffRow launch = svc.row(event(StatefulEvent.Kind.LAUNCH_HOOK, false));
        assertThat(launch.idempotencyKey()).isEqualTo("sfh:tok-1");
        assertThat(launch.trigger()).isEqualTo(Trigger.LAUNCH_HOOK);
        assertThat(launch.recipientInstanceId()).isEqualTo("i-new");
        assertThat(Duration.between(launch.createdAt(), launch.deadlineAt()).toSeconds()).isEqualTo(600);
        HandoffRow term = svc.row(event(StatefulEvent.Kind.TERMINATE_HOOK, false));
        assertThat(term.donorInstanceId()).isEqualTo("i-new");
        assertThat(Duration.between(term.createdAt(), term.deadlineAt()).toSeconds()).isEqualTo(300);
        HandoffRow hit = svc.row(event(StatefulEvent.Kind.INTERRUPTION, false));
        assertThat(hit.idempotencyKey()).isEqualTo("sfi:ev-1");
        assertThat(hit.deadlineAt()).isEqualTo(Instant.parse("2026-12-24T10:02:00Z"));
    }

    @Test
    void aGroupWithNoOptInRowIsIgnored() {
        StatefulHandoffService svc = new StatefulHandoffService(store, StatefulProperties.approvedDefaults(), runner, services);
        when(store.optIn(GROUP)).thenReturn(Optional.empty());
        assertThat(svc.handle(event(StatefulEvent.Kind.LAUNCH_HOOK, false))).isFalse();
        verify(store, never()).insertHandoff(any());
    }

    @Test
    void withTheFlagOffNothingIsHandledAndNothingIsRead() {
        StatefulHandoffService svc = new StatefulHandoffService(store, StatefulProperties.approvedDefaults(false), runner, services);
        assertThat(svc.handle(event(StatefulEvent.Kind.LAUNCH_HOOK, false))).isFalse();
        verify(store, never()).optIn(any());
    }

    @Test
    void aDuplicateEventIsHarmlessBecauseTheInsertReportsNoNewRow() {
        StatefulHandoffService svc = new StatefulHandoffService(store, StatefulProperties.approvedDefaults(), runner, services);
        when(store.optIn(GROUP)).thenReturn(Optional.of(optIn(OptInState.ACTIVE)));
        when(store.insertHandoff(any())).thenReturn(false);
        assertThat(svc.handle(event(StatefulEvent.Kind.LAUNCH_HOOK, false))).isTrue();
        verify(runner, never()).run(any());
    }

    @Test
    void engagedHandleNormallyStillServesTheHook() throws Exception {
        StatefulProperties p = StatefulProperties.approvedDefaults().withEngaged(StatefulProperties.EngagedHook.HANDLE_NORMALLY,
                StatefulProperties.EngagedBackground.RUN);
        StatefulHandoffService svc = new StatefulHandoffService(store, p, runner, services);
        when(store.optIn(GROUP)).thenReturn(Optional.of(optIn(OptInState.ACTIVE)));
        when(store.insertHandoff(any())).thenReturn(true);
        assertThat(svc.handle(event(StatefulEvent.Kind.LAUNCH_HOOK, true))).isTrue();
        verify(store).insertHandoff(any());
        Thread.sleep(200);
        verify(runner).run(any());
    }

    @Test
    void engagedCompleteWithDefaultCompletesTheActionAtOnceAndCreatesNoHandoff() {
        StatefulProperties p = StatefulProperties.approvedDefaults().withEngaged(StatefulProperties.EngagedHook.COMPLETE_WITH_DEFAULT,
                StatefulProperties.EngagedBackground.RUN);
        StatefulHandoffService svc = new StatefulHandoffService(store, p, runner, services);
        when(store.optIn(GROUP)).thenReturn(Optional.of(optIn(OptInState.ACTIVE)));
        CloudAccount account = mock(CloudAccount.class);
        AwsStatefulClient aws = mock(AwsStatefulClient.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        when(services.stateful(account, "ap-south-1", "web-asg")).thenReturn(aws);
        assertThat(svc.handle(event(StatefulEvent.Kind.LAUNCH_HOOK, true))).isTrue();
        ArgumentCaptor<CompleteLifecycleActionRequest> cap = ArgumentCaptor.forClass(CompleteLifecycleActionRequest.class);
        verify(aws).completeLifecycleAction(cap.capture());
        assertThat(cap.getValue().lifecycleActionResult()).isEqualTo("ABANDON");
        verify(store, never()).insertHandoff(any());
    }

    @Test
    void engagedHoldToTimeoutDoesNothingAndRecordOnlyBackgroundSkipsTheInterruption() {
        StatefulProperties hold = StatefulProperties.approvedDefaults().withEngaged(StatefulProperties.EngagedHook.HOLD_TO_TIMEOUT,
                StatefulProperties.EngagedBackground.RECORD_ONLY);
        StatefulHandoffService svc = new StatefulHandoffService(store, hold, runner, services);
        when(store.optIn(GROUP)).thenReturn(Optional.of(optIn(OptInState.ACTIVE)));
        assertThat(svc.handle(event(StatefulEvent.Kind.LAUNCH_HOOK, true))).isTrue();
        assertThat(svc.handle(event(StatefulEvent.Kind.INTERRUPTION, true))).isFalse();
        // Round-2 review #6: RECORD_ONLY acts on nothing but records the notice, as a finished row with no steps.
        ArgumentCaptor<HandoffRow> cap = ArgumentCaptor.forClass(HandoffRow.class);
        verify(store).insertHandoff(cap.capture());
        assertThat(cap.getValue().trigger()).isEqualTo(Trigger.INTERRUPTION);
        assertThat(cap.getValue().decision()).isEqualTo(StatefulHandoffService.RECORDED);
        assertThat(cap.getValue().status()).isEqualTo(StatefulRecords.HandoffStatus.SUCCEEDED);
        assertThat(cap.getValue().idempotencyKey()).startsWith("sfi-rec:");
        verify(runner, never()).run(any());
        assertThat(svc.handle(event(StatefulEvent.Kind.REBALANCE, true))).isFalse();
        verify(store, org.mockito.Mockito.times(1)).insertHandoff(any());
    }

    // ---- reconciler ------------------------------------------------------------------------------

    private SlotRow slot(SlotState state, String owner, Instant availableSince) {
        return new SlotRow(UUID.fromString("00000000-0000-0000-0000-0000000000b1"), GROUP, "data-0", "ap-south-1a",
                List.of("vol-0123456789abcdef0"), Map.of("vol-0123456789abcdef0", "/dev/sdf"), "/data", false, state, owner, owner, 0, 4,
                availableSince, null, Instant.now(), 2);
    }

    private SlotReconciler reconciler(StatefulHandoffService handoffs, FencedTx fenced, AutoSpottingNotificationService notifications,
                                      StatefulGroupPauser pauser) {
        return new SlotReconciler(store, StatefulProperties.approvedDefaults(), handoffs, services, mock(GroupLookup.class),
                mock(JobRunner.class), mock(LeaseProperties.class), fenced, mock(StatefulAudit.class), notifications, pauser,
                mock(LeaseService.class), mock(StatefulDisabler.class));
    }

    @Test
    void anAvailableSlotAndASlotlessInServiceInstanceOfTheSameZoneStartAReconcileClaim() {
        GroupLookup groups = mock(GroupLookup.class);
        SpotGroup g = mock(SpotGroup.class);
        when(g.getGroupKey()).thenReturn("ap-south-1/web-asg");
        when(g.getId()).thenReturn(GROUP);
        when(groups.byId(GROUP)).thenReturn(Optional.of(g));
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        AwsStatefulClient aws = mock(AwsStatefulClient.class);
        when(services.stateful(account, "ap-south-1", "web-asg")).thenReturn(aws);
        when(aws.describeGroups(any())).thenReturn(DescribeAutoScalingGroupsResponse.builder().autoScalingGroups(AutoScalingGroup.builder()
                .instances(Instance.builder().instanceId("i-free").lifecycleState("InService").availabilityZone("ap-south-1a").build())
                .build()).build());
        when(aws.describeVolumesForHandoff(any())).thenReturn(DescribeVolumesResponse.builder().volumes(Volume.builder()
                .volumeId("vol-0123456789abcdef0").state("available").build()).build());
        when(store.optIns()).thenReturn(List.of(optIn(OptInState.ACTIVE)));
        SlotRow free = slot(SlotState.AVAILABLE, null, Instant.now());
        when(store.slots(GROUP)).thenReturn(List.of(free));
        when(store.activeOnSlot(free.id())).thenReturn(Optional.empty());
        when(store.insertHandoff(any())).thenReturn(true);
        when(store.openHandoffs()).thenReturn(List.of());
        StatefulHandoffService handoffs = mock(StatefulHandoffService.class);
        SlotReconciler r = new SlotReconciler(store, StatefulProperties.approvedDefaults(), handoffs, services, groups,
                mock(JobRunner.class), mock(LeaseProperties.class), mock(FencedTx.class), mock(StatefulAudit.class),
                mock(AutoSpottingNotificationService.class), mock(StatefulGroupPauser.class), mock(LeaseService.class),
                mock(StatefulDisabler.class));
        r.runOnce(mock(LeaseHandle.class));
        ArgumentCaptor<HandoffRow> cap = ArgumentCaptor.forClass(HandoffRow.class);
        verify(store).insertHandoff(cap.capture());
        assertThat(cap.getValue().trigger()).isEqualTo(Trigger.RECONCILE);
        assertThat(cap.getValue().decision()).isEqualTo("CLAIM");
        assertThat(cap.getValue().recipientInstanceId()).isEqualTo("i-free");
        assertThat(cap.getValue().idempotencyKey()).isEqualTo("sfr:" + free.id() + ":4");
        verify(handoffs).submit(any());
    }

    @Test
    void aWaitingInstanceThatTheEventPathAlreadyServesGetsNoSecondHandoffAndAnUnservedOneDoes() {
        // Live test 2026-12-24: a reconcile handoff keyed by the instance raced the event handoff keyed by the token.
        GroupLookup groups = mock(GroupLookup.class);
        SpotGroup g = mock(SpotGroup.class);
        when(g.getGroupKey()).thenReturn("ap-south-1/web-asg");
        when(g.getId()).thenReturn(GROUP);
        when(groups.byId(GROUP)).thenReturn(Optional.of(g));
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        AwsStatefulClient aws = mock(AwsStatefulClient.class);
        when(services.stateful(account, "ap-south-1", "web-asg")).thenReturn(aws);
        when(aws.describeGroups(any())).thenReturn(DescribeAutoScalingGroupsResponse.builder().autoScalingGroups(AutoScalingGroup.builder()
                .instances(Instance.builder().instanceId("i-served").lifecycleState("Pending:Wait").availabilityZone("ap-south-1a").build(),
                        Instance.builder().instanceId("i-lost").lifecycleState("Pending:Wait").availabilityZone("ap-south-1a").build())
                .build()).build());
        when(store.optIns()).thenReturn(List.of(optIn(OptInState.ACTIVE)));
        when(store.slots(GROUP)).thenReturn(List.of());
        when(store.openHandoffs()).thenReturn(List.of());
        when(store.hasHookHandoff(GROUP, Trigger.LAUNCH_HOOK, "i-served")).thenReturn(true);
        StatefulHandoffService handoffs = mock(StatefulHandoffService.class);
        SlotReconciler r = new SlotReconciler(store, StatefulProperties.approvedDefaults(), handoffs, services, groups,
                mock(JobRunner.class), mock(LeaseProperties.class), mock(FencedTx.class), mock(StatefulAudit.class),
                mock(AutoSpottingNotificationService.class), mock(StatefulGroupPauser.class), mock(LeaseService.class),
                mock(StatefulDisabler.class));
        r.runOnce(mock(LeaseHandle.class));
        ArgumentCaptor<StatefulEvent> cap = ArgumentCaptor.forClass(StatefulEvent.class);
        verify(handoffs).handle(cap.capture());
        assertThat(cap.getValue().instanceId()).isEqualTo("i-lost");
    }

    @Test
    void aSlotAvailableForLongerThanTheStrandedWindowIsMarkedStrandedOnceAndTheCustomerIsAlerted() {
        GroupLookup groups = mock(GroupLookup.class);
        SpotGroup g = mock(SpotGroup.class);
        when(g.getGroupKey()).thenReturn("ap-south-1/web-asg");
        when(g.getId()).thenReturn(GROUP);
        when(g.getClientId()).thenReturn(9L);
        when(groups.byId(GROUP)).thenReturn(Optional.of(g));
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        AwsStatefulClient aws = mock(AwsStatefulClient.class);
        when(services.stateful(account, "ap-south-1", "web-asg")).thenReturn(aws);
        when(aws.describeGroups(any())).thenReturn(DescribeAutoScalingGroupsResponse.builder().autoScalingGroups(AutoScalingGroup.builder().build()).build());
        when(store.optIns()).thenReturn(List.of(optIn(OptInState.ACTIVE)));
        SlotRow old = slot(SlotState.AVAILABLE, null, Instant.now().minus(Duration.ofMinutes(31)));
        when(store.slots(GROUP)).thenReturn(List.of(old));
        when(store.openHandoffs()).thenReturn(List.of());
        FencedTx fenced = mock(FencedTx.class);
        doAnswer(inv -> {
            ((FencedTx.Work) inv.getArgument(1)).run();
            return null;
        }).when(fenced).run(any(), any());
        AutoSpottingNotificationService notifications = mock(AutoSpottingNotificationService.class);
        SlotReconciler r = new SlotReconciler(store, StatefulProperties.approvedDefaults(), mock(StatefulHandoffService.class), services, groups,
                mock(JobRunner.class), mock(LeaseProperties.class), fenced, mock(StatefulAudit.class), notifications,
                mock(StatefulGroupPauser.class), mock(LeaseService.class), mock(StatefulDisabler.class));
        r.runOnce(mock(LeaseHandle.class));
        verify(store).updateSlot(eq(old.id()), eq(2L), eq(SlotState.STRANDED), any(), any(), anyBoolean(), any(), any());
        verify(notifications).record(eq(NotificationEvent.STATEFUL_SLOT_STRANDED), eq(9L), eq(7L), eq(GROUP), any(), any(), any());
    }

    @Test
    void aSlotAvailableForLessThanTheStrandedWindowIsLeftAlone() {
        GroupLookup groups = mock(GroupLookup.class);
        SpotGroup g = mock(SpotGroup.class);
        when(g.getGroupKey()).thenReturn("ap-south-1/web-asg");
        when(groups.byId(GROUP)).thenReturn(Optional.of(g));
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        AwsStatefulClient aws = mock(AwsStatefulClient.class);
        when(services.stateful(account, "ap-south-1", "web-asg")).thenReturn(aws);
        when(aws.describeGroups(any())).thenReturn(DescribeAutoScalingGroupsResponse.builder().autoScalingGroups(AutoScalingGroup.builder().build()).build());
        when(store.optIns()).thenReturn(List.of(optIn(OptInState.ACTIVE)));
        when(store.slots(GROUP)).thenReturn(List.of(slot(SlotState.AVAILABLE, null, Instant.now().minus(Duration.ofMinutes(5)))));
        when(store.openHandoffs()).thenReturn(List.of());
        SlotReconciler r = new SlotReconciler(store, StatefulProperties.approvedDefaults(), mock(StatefulHandoffService.class), services, groups,
                mock(JobRunner.class), mock(LeaseProperties.class), mock(FencedTx.class), mock(StatefulAudit.class),
                mock(AutoSpottingNotificationService.class), mock(StatefulGroupPauser.class), mock(LeaseService.class), mock(StatefulDisabler.class));
        r.runOnce(mock(LeaseHandle.class));
        verify(store, never()).updateSlot(any(), anyLong(), eq(SlotState.STRANDED), any(), any(), anyBoolean(), any(), any());
    }

    @Test
    void aFailedHandoffPausesTheGroupOnceAndTheMarkIsOnlySetWhenThePauseCouldBeApplied() {
        StatefulGroupPauser pauser = mock(StatefulGroupPauser.class);
        HandoffRow failed = new HandoffRow(UUID.randomUUID(), GROUP, 7L, null, Trigger.LAUNCH_HOOK, "MOVE", "2", "i-a", "i-b", "h", "t", "e",
                null, "k", StatefulRecords.HandoffStatus.FAILED, "COMPENSATING", 3, 2, HandoffCodes.ABORTED, "x", "SYSTEM", null,
                Instant.now(), Instant.now(), Instant.now(), Instant.now(), 1);
        when(store.failedWithoutGroupAction()).thenReturn(List.of(failed));
        when(store.optIns()).thenReturn(List.of());
        when(store.openHandoffs()).thenReturn(List.of());
        SlotReconciler r = reconciler(mock(StatefulHandoffService.class), mock(FencedTx.class), mock(AutoSpottingNotificationService.class), pauser);
        when(pauser.pause(GROUP)).thenReturn(StatefulGroupPauser.Outcome.NOT_YET);
        r.runOnce(mock(LeaseHandle.class));
        verify(store, never()).markGroupActionApplied(any());
        when(pauser.pause(GROUP)).thenReturn(StatefulGroupPauser.Outcome.PAUSED);
        r.runOnce(mock(LeaseHandle.class));
        verify(store).markGroupActionApplied(failed.id());
    }

    @Test
    void theFailuresOfAnOperationThatFinishedCompensatingDoNotPauseTheGroup() {
        // F-3 (live test 2026-12-25): a compensated ENABLE's failed handoffs paused the group after the next ENABLE.
        StatefulGroupPauser pauser = mock(StatefulGroupPauser.class);
        UUID op = UUID.randomUUID();
        HandoffRow failed = new HandoffRow(UUID.randomUUID(), GROUP, 7L, null, Trigger.LAUNCH_HOOK, "MOVE", "2", "i-a", "i-b", "h", "t", "e",
                op, "k", StatefulRecords.HandoffStatus.FAILED, "COMPENSATING", 3, 2, HandoffCodes.ABORTED, "x", "SYSTEM", null,
                Instant.now(), Instant.now(), Instant.now(), Instant.now(), 1);
        when(store.failedWithoutGroupAction()).thenReturn(List.of(failed));
        when(store.optIns()).thenReturn(List.of());
        when(store.openHandoffs()).thenReturn(List.of());
        when(store.failureAnsweredByCompensation(failed.id())).thenReturn(true);
        SlotReconciler r = reconciler(mock(StatefulHandoffService.class), mock(FencedTx.class), mock(AutoSpottingNotificationService.class), pauser);
        r.runOnce(mock(LeaseHandle.class));
        verify(pauser, never()).pause(any());
        verify(store).markGroupActionApplied(failed.id());
    }

    // ---- opt-in ------------------------------------------------------------------------------------

    private StatefulOptInService optInService(StatefulProperties props) {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        return new StatefulOptInService(store, props, mock(StatefulAudit.class), tm);
    }

    private CloudAccount account() {
        CloudAccount a = mock(CloudAccount.class);
        when(a.getId()).thenReturn(7L);
        return a;
    }

    private SpotGroup group() {
        SpotGroup g = mock(SpotGroup.class);
        when(g.getId()).thenReturn(GROUP);
        when(g.getGroupKey()).thenReturn("ap-south-1/web-asg");
        return g;
    }

    private static StatefulOptInService.Declaration declaration(boolean declared, boolean stateless, List<String> acks) {
        return new StatefulOptInService.Declaration(declared, stateless, false, acks, null);
    }

    @Test
    void anAccountOutsideTheFirstReleaseAllowlistCannotDeclare() {
        StatefulOptInService svc = optInService(StatefulProperties.approvedDefaults());
        assertThatThrownBy(() -> svc.declare(account(), group(), declaration(true, false, List.of()), Actor.system(), "u"))
                .isInstanceOfSatisfying(AutoSpottingApiException.class, e -> assertThat(e.getMessage()).contains("not available"));
    }

    @Test
    void theCustomerMakesExactlyOneChoiceAndEveryAcknowledgementMustBeKnown() {
        StatefulOptInService svc = optInService(StatefulProperties.approvedDefaults().withAllowlist("7", true));
        assertThatThrownBy(() -> svc.declare(account(), group(), declaration(true, true, List.of()), Actor.system(), "u"))
                .isInstanceOf(AutoSpottingApiException.class);
        assertThatThrownBy(() -> svc.declare(account(), group(), declaration(false, false, List.of()), Actor.system(), "u"))
                .isInstanceOf(AutoSpottingApiException.class);
        assertThatThrownBy(() -> svc.declare(account(), group(), declaration(true, false, List.of("ACK_MADE_UP")), Actor.system(), "u"))
                .isInstanceOf(AutoSpottingApiException.class);
    }

    @Test
    void aDeclarationIsStoredWithItsAcknowledgementsAndAStatelessChoiceIsStoredAsStateless() {
        StatefulOptInService svc = optInService(StatefulProperties.approvedDefaults().withAllowlist("7", true));
        when(store.optIn(GROUP)).thenReturn(Optional.empty(), Optional.of(new OptIn(GROUP, 7L, "u", Instant.now(), "{}", false, false,
                OptInState.DECLARED, 0)));
        svc.declare(account(), group(), declaration(true, false, List.of("ACK_AZ_BOUND")), Actor.system(), "user@x");
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(store).upsertOptIn(eq(GROUP), eq(7L), eq("user@x"), json.capture(), eq(OptInState.DECLARED), any());
        assertThat(json.getValue()).contains("ACK_AZ_BOUND").contains("documentName");
        when(store.optIn(GROUP)).thenReturn(Optional.of(new OptIn(GROUP, 7L, "u", Instant.now(), "{}", false, false, OptInState.DECLARED, 0)));
        svc.declare(account(), group(), declaration(false, true, List.of()), Actor.system(), "user@x");
        verify(store).upsertOptIn(eq(GROUP), eq(7L), eq("user@x"), any(), eq(OptInState.STATELESS), any());
    }

    @Test
    void aProtectedGroupCannotBeMarkedStatelessOrClearedAndDisableRecordsTheIntent() {
        StatefulOptInService svc = optInService(StatefulProperties.approvedDefaults().withAllowlist("7", true));
        when(store.optIn(GROUP)).thenReturn(Optional.of(optIn(OptInState.ACTIVE)));
        assertThatThrownBy(() -> svc.declare(account(), group(), declaration(false, true, List.of()), Actor.system(), "u"))
                .isInstanceOf(AutoSpottingApiException.class);
        assertThatThrownBy(() -> svc.clear(account(), group(), Actor.system())).isInstanceOf(AutoSpottingApiException.class);
        svc.requestDisable(account(), group(), Actor.system());
        verify(store).setOptInState(GROUP, OptInState.DISABLING);
    }

    @Test
    void aDeclarationThatInstalledNothingCanBeCleared() {
        StatefulOptInService svc = optInService(StatefulProperties.approvedDefaults().withAllowlist("7", true));
        when(store.optIn(GROUP)).thenReturn(Optional.of(new OptIn(GROUP, 7L, "u", Instant.now(), "{}", false, false, OptInState.DECLARED, 0)));
        svc.clear(account(), group(), Actor.system());
        verify(store).deleteOptIn(GROUP);
    }
}
