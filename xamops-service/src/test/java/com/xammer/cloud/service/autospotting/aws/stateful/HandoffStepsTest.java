package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.StepRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.Step;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionRequest;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionResponse;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingInstancesResponse;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingInstanceDetails;
import software.amazon.awssdk.services.ec2.model.AttachVolumeRequest;
import software.amazon.awssdk.services.ec2.model.AttachVolumeResponse;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesResponse;
import software.amazon.awssdk.services.ec2.model.DetachVolumeRequest;
import software.amazon.awssdk.services.ec2.model.DetachVolumeResponse;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceState;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.ec2.model.Volume;
import software.amazon.awssdk.services.ec2.model.VolumeAttachment;
import software.amazon.awssdk.services.ssm.model.Command;
import software.amazon.awssdk.services.ssm.model.GetCommandInvocationResponse;
import software.amazon.awssdk.services.ssm.model.ListCommandsResponse;
import software.amazon.awssdk.services.ssm.model.SendCommandRequest;
import software.amazon.awssdk.services.ssm.model.SendCommandResponse;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Behavior of the handoff steps and the write-ahead executor against mocked AWS (AC-SF-12, AC-SF-13). */
class HandoffStepsTest {

    private static final String VOL = "vol-0123456789abcdef0";

    private static Volume volume(String state, String attachedTo, boolean dot) {
        Volume.Builder b = Volume.builder().volumeId(VOL).state(state);
        if (attachedTo != null) {
            b.attachments(VolumeAttachment.builder().instanceId(attachedTo).volumeId(VOL).state("attached").deleteOnTermination(dot).build());
        }
        return b.build();
    }

    private static void volumeIs(EnvFixture f, Volume v) {
        when(f.aws.describeVolumesForHandoff(any(DescribeVolumesRequest.class)))
                .thenReturn(DescribeVolumesResponse.builder().volumes(v).build());
    }

    private static void ssmAnswers(EnvFixture f, String status, int exit) {
        when(f.aws.listCommands(any())).thenReturn(ListCommandsResponse.builder().commands(List.of()).build());
        when(f.aws.sendCommand(any(SendCommandRequest.class))).thenReturn(SendCommandResponse.builder()
                .command(Command.builder().commandId("cmd-1").build()).build());
        when(f.aws.getCommandInvocation(any(software.amazon.awssdk.services.ssm.model.GetCommandInvocationRequest.class)))
                .thenReturn(GetCommandInvocationResponse.builder().status(status).responseCode(exit).build());
    }

    private static void ec2State(EnvFixture f, String state) {
        when(f.aws.describeInstances(any(software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest.class)))
                .thenReturn(DescribeInstancesResponse.builder().reservations(Reservation.builder()
                        .instances(Instance.builder().instanceId("i-donor").state(InstanceState.builder().name(state).build()).build()).build()).build());
    }

    @Test
    void attachRefusesAVolumeThatWouldBeDeletedAtTermination() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "CLAIM", null, "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.AVAILABLE, null, 4));
        // available first, then attached to the recipient with DeleteOnTermination=true
        when(f.aws.describeVolumesForHandoff(any(DescribeVolumesRequest.class)))
                .thenReturn(DescribeVolumesResponse.builder().volumes(volume("available", null, false)).build())
                .thenReturn(DescribeVolumesResponse.builder().volumes(volume("available", null, false)).build())
                .thenReturn(DescribeVolumesResponse.builder().volumes(volume("in-use", "i-new", true)).build());
        when(f.aws.attachVolume(any(AttachVolumeRequest.class))).thenReturn(AttachVolumeResponse.builder().build());
        StepOutcome o = new HandoffSteps.Attach(f.env, false).execute(f.ctx(2));
        assertThat(o).isInstanceOf(StepOutcome.Failed.class);
        assertThat(((StepOutcome.Failed) o).code()).isEqualTo(HandoffCodes.VOLUME_DOT);
    }

    @Test
    void detachIsNeverForcedAndWaitsForAvailable() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.FENCED, "i-donor", 4));
        when(f.aws.describeVolumesForHandoff(any(DescribeVolumesRequest.class)))
                .thenReturn(DescribeVolumesResponse.builder().volumes(volume("in-use", "i-donor", false)).build())
                .thenReturn(DescribeVolumesResponse.builder().volumes(volume("in-use", "i-donor", false)).build())
                .thenReturn(DescribeVolumesResponse.builder().volumes(volume("available", null, false)).build());
        when(f.aws.detachVolume(any(DetachVolumeRequest.class))).thenReturn(DetachVolumeResponse.builder().build());
        ec2State(f, "running");
        StepOutcome o = new HandoffSteps.Detach(f.env).execute(f.ctx(3));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        org.mockito.ArgumentCaptor<DetachVolumeRequest> cap = org.mockito.ArgumentCaptor.forClass(DetachVolumeRequest.class);
        verify(f.aws).detachVolume(cap.capture());
        assertThat(cap.getValue().force()).isNull();
        assertThat(cap.getValue().instanceId()).isEqualTo("i-donor");
    }

    @Test
    void aPlannedMoveThatWouldPauseWritesLongerThanAllowedStopsWithWritePauseExceeded() {
        // PD-03: at most 60 s of write pause. The detach wait ends at the pause deadline, not at its own 60 s budget.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.FENCED, "i-donor", 4));
        volumeIs(f, volume("in-use", "i-donor", false));
        when(f.aws.detachVolume(any(DetachVolumeRequest.class))).thenReturn(DetachVolumeResponse.builder().build());
        f.env.pauseDeadline(EnvFixture.T0.plusSeconds(20));
        StepOutcome o = new HandoffSteps.Detach(f.env).execute(f.ctx(3));
        assertThat(((StepOutcome.Failed) o).code()).isEqualTo(HandoffCodes.WRITE_PAUSE_EXCEEDED);
        assertThat(f.now.get()).isBefore(EnvFixture.T0.plusSeconds(30));
    }

    @Test
    void theMountBudgetIsCutToWhatIsLeftOfTheWritePause() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.FENCED, "i-new", 7));
        f.env.pauseDeadline(EnvFixture.T0.minusSeconds(1));
        StepOutcome o = new HandoffSteps.MountResume(f.env, false).execute(f.ctx(5));
        assertThat(((StepOutcome.Failed) o).code()).isEqualTo(HandoffCodes.WRITE_PAUSE_EXCEEDED);
        verify(f.aws, never()).sendCommand(any(SendCommandRequest.class));
    }

    @Test
    void fenceIsSkippedForADonorEc2SaysIsGone() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "shutting-down");
        volumeIs(f, volume("in-use", "i-donor", false));
        StepOutcome o = new HandoffSteps.Fence(f.env).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("donor_gone");
        verify(f.aws, never()).sendCommand(any(SendCommandRequest.class));
    }

    @Test
    void fenceRetriesPlannedFailuresTwiceThenFailsWithoutDetaching() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        ssmAnswers(f, "Failed", 10);
        StepOutcome o = new HandoffSteps.Fence(f.env).execute(f.ctx(2));
        assertThat(o).isInstanceOf(StepOutcome.Failed.class);
        verify(f.aws, Mockito.times(3)).sendCommand(any(SendCommandRequest.class));
        verify(f.aws, never()).detachVolume(any(DetachVolumeRequest.class));
    }

    @Test
    void anInvocationNotYetRegisteredRightAfterSendIsPolledAgainNotFailed() {
        // Live test 2026-12-24: GetCommandInvocation answers InvocationDoesNotExist for a few seconds after SendCommand.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        ssmAnswers(f, "Success", 0);
        when(f.aws.getCommandInvocation(any(software.amazon.awssdk.services.ssm.model.GetCommandInvocationRequest.class)))
                .thenThrow(software.amazon.awssdk.services.ssm.model.InvocationDoesNotExistException.builder().message("not yet").build())
                .thenReturn(GetCommandInvocationResponse.builder().status("Success").responseCode(0).build());
        StepOutcome o = new HandoffSteps.Fence(f.env).execute(f.ctx(2));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        verify(f.aws, Mockito.times(1)).sendCommand(any(SendCommandRequest.class));
    }

    @Test
    void anInterruptionFenceNeverRetries() {
        var row = EnvFixture.row(Trigger.INTERRUPTION, "FENCE_DETACH", "i-donor", null, EnvFixture.SLOT);
        EnvFixture f = new EnvFixture(row, EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        f.now.set(EnvFixture.T0.plusSeconds(1));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        ssmAnswers(f, "Failed", 10);
        new HandoffSteps.Fence(f.env).execute(f.ctx(1));
        verify(f.aws, Mockito.times(1)).sendCommand(any(SendCommandRequest.class));
    }

    @Test
    void theFenceSendsTheDeclaredParametersAndAtLeast30SecondsOfSsmTimeout() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 7));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        ssmAnswers(f, "Success", 0);
        StepOutcome o = new HandoffSteps.Fence(f.env).execute(f.ctx(2));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        org.mockito.ArgumentCaptor<SendCommandRequest> cap = org.mockito.ArgumentCaptor.forClass(SendCommandRequest.class);
        verify(f.aws).sendCommand(cap.capture());
        SendCommandRequest r = cap.getValue();
        assertThat(r.timeoutSeconds()).isGreaterThanOrEqualTo(30);
        assertThat(r.parameters().get("Action")).containsExactly("fence");
        assertThat(r.parameters().get("Generation")).containsExactly("7");
        assertThat(r.parameters().get("SlotOwner")).containsExactly("i-donor");
        assertThat(r.parameters().get("SlotId")).containsExactly(EnvFixture.SLOT.toString());
        assertThat(r.instanceIds()).containsExactly("i-donor");
    }

    @Test
    void mountUsesTheNextGenerationAndNeverRetriesAPathInUse() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.FENCED, "i-new", 7));
        ssmAnswers(f, "Failed", 6);
        StepOutcome o = new HandoffSteps.MountResume(f.env, false).execute(f.ctx(5));
        assertThat(((StepOutcome.Failed) o).code()).isEqualTo("PATH_IN_USE");
        org.mockito.ArgumentCaptor<SendCommandRequest> cap = org.mockito.ArgumentCaptor.forClass(SendCommandRequest.class);
        verify(f.aws, Mockito.times(1)).sendCommand(cap.capture());
        assertThat(cap.getValue().parameters().get("Generation")).containsExactly("8");
        assertThat(cap.getValue().parameters().get("Action")).containsExactly("attach");
    }

    @Test
    void aProbeThatStaysPendingIsCancelledAtTheBudgetAndTheDonorIsUnreachable() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        ssmAnswers(f, "Pending", -1);
        StepOutcome o = new HandoffSteps.CheckParties(f.env).execute(f.ctx(1));
        assertThat(o).isInstanceOf(StepOutcome.Failed.class);
        assertThat(((StepOutcome.Failed) o).code()).isEqualTo(HandoffCodes.ABANDONED_UNREACHABLE);
        verify(f.aws).cancelCommand(any(software.amazon.awssdk.services.ssm.model.CancelCommandRequest.class));
        // 10 s probe budget, sent with the AWS minimum of 30.
        org.mockito.ArgumentCaptor<SendCommandRequest> cap = org.mockito.ArgumentCaptor.forClass(SendCommandRequest.class);
        verify(f.aws).sendCommand(cap.capture());
        assertThat(cap.getValue().timeoutSeconds()).isEqualTo(30);
        // nothing mutated: no fence, no detach
        verify(f.aws, never()).detachVolume(any(DetachVolumeRequest.class));
    }

    @Test
    void aRecipientWhoseHookScriptsAreNotWrittenYetIsProbedAgainWithANewTokenUntilTheyAppear() {
        // Live test 2026-12-24: the SSM agent is Online before the user data has written /opt/xamops/hooks.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "CLAIM", null, "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.AVAILABLE, null, 4));
        when(f.aws.describeInstanceInformationForHandoff(any())).thenReturn(
                software.amazon.awssdk.services.ssm.model.DescribeInstanceInformationResponse.builder().instanceInformationList(
                        software.amazon.awssdk.services.ssm.model.InstanceInformation.builder().instanceId("i-new").pingStatus("Online").build()).build());
        ssmAnswers(f, "Failed", StatefulDocument.EXIT_HOOK_MISSING);
        when(f.aws.getCommandInvocation(any(software.amazon.awssdk.services.ssm.model.GetCommandInvocationRequest.class)))
                .thenReturn(GetCommandInvocationResponse.builder().status("Failed").responseCode(StatefulDocument.EXIT_HOOK_MISSING).build())
                .thenReturn(GetCommandInvocationResponse.builder().status("Failed").responseCode(StatefulDocument.EXIT_HOOK_MISSING).build())
                .thenReturn(GetCommandInvocationResponse.builder().status("Success").responseCode(0).build());
        StepOutcome o = new HandoffSteps.CheckParties(f.env).execute(f.ctx(1));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        org.mockito.ArgumentCaptor<SendCommandRequest> cap = org.mockito.ArgumentCaptor.forClass(SendCommandRequest.class);
        verify(f.aws, Mockito.times(3)).sendCommand(cap.capture());
        assertThat(cap.getAllValues().stream().map(r -> r.parameters().get("Token").get(0)).distinct().count()).isEqualTo(3);
        assertThat(cap.getAllValues()).allSatisfy(r -> assertThat(r.parameters().get("Token").get(0)).matches("^[0-9a-f-]{36}$"));
    }

    @Test
    void aRecipientThatNeverGetsItsHookScriptsIsAbandonedWhenTheRecipientWaitEnds() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "CLAIM", null, "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.AVAILABLE, null, 4));
        when(f.aws.describeInstanceInformationForHandoff(any())).thenReturn(
                software.amazon.awssdk.services.ssm.model.DescribeInstanceInformationResponse.builder().instanceInformationList(
                        software.amazon.awssdk.services.ssm.model.InstanceInformation.builder().instanceId("i-new").pingStatus("Online").build()).build());
        ssmAnswers(f, "Failed", StatefulDocument.EXIT_HOOK_MISSING);
        StepOutcome o = new HandoffSteps.CheckParties(f.env).execute(f.ctx(1));
        assertThat(((StepOutcome.Failed) o).code()).isEqualTo("STATEFUL_HOOK_SCRIPT_MISSING");
        verify(f.aws, never()).attachVolume(any(AttachVolumeRequest.class));
    }

    // ---- F-1: the donor drains from its load balancer before the fence -----------------------------------

    private static final String TG = "arn:aws:elasticloadbalancing:ap-south-1:7:targetgroup/web/1";

    private static void oneTargetGroup(EnvFixture f, String delaySeconds) {
        when(f.aws.targetGroupArns()).thenReturn(List.of(TG));
        when(f.aws.describeGroupsForHandoff(any())).thenReturn(software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse
                .builder().autoScalingGroups(software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup.builder()
                        .autoScalingGroupName("web-asg").targetGroupARNs(TG).build()).build());
        when(f.aws.describeTargetGroupAttributes(any())).thenReturn(software.amazon.awssdk.services.elasticloadbalancingv2.model
                .DescribeTargetGroupAttributesResponse.builder().attributes(software.amazon.awssdk.services.elasticloadbalancingv2.model
                        .TargetGroupAttribute.builder().key("deregistration_delay.timeout_seconds").value(delaySeconds).build()).build());
    }

    private static software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthResponse health(String state) {
        return software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthResponse.builder().targetHealthDescriptions(
                software.amazon.awssdk.services.elasticloadbalancingv2.model.TargetHealthDescription.builder()
                        .target(t -> t.id("i-donor").port(8080)).targetHealth(h -> h.state(state)).build()).build();
    }

    @Test
    void aPlannedMoveDeregistersTheDonorAndWaitsUntilItsConnectionsHaveDrained() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "30");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"), health("draining"), health("draining"), health("unused"));
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"deregistered\":1").contains("\"drained\":true");
        org.mockito.ArgumentCaptor<software.amazon.awssdk.services.elasticloadbalancingv2.model.DeregisterTargetsRequest> cap =
                org.mockito.ArgumentCaptor.forClass(software.amazon.awssdk.services.elasticloadbalancingv2.model.DeregisterTargetsRequest.class);
        verify(f.aws).deregisterTargets(cap.capture());
        assertThat(cap.getValue().targetGroupArn()).isEqualTo(TG);
        assertThat(cap.getValue().targets()).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo("i-donor");
            assertThat(t.port()).isEqualTo(8080);
        });
        // the fence has not been sent: the drain only takes the donor out of the load balancer
        verify(f.aws, never()).sendCommand(any(SendCommandRequest.class));
    }

    @Test
    void theDrainWaitIsCappedByTheTargetGroupsDeregistrationDelay() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "10");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"), health("draining"));
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"drained\":false");
        verify(f.audit).handoff(org.mockito.ArgumentMatchers.eq("DONOR_DRAIN_INCOMPLETE"), any(), any(), any(),
                org.mockito.ArgumentMatchers.contains("still_registered"));
        assertThat(f.now.get()).isBetween(EnvFixture.T0.plusSeconds(10), EnvFixture.T0.plusSeconds(13));
    }

    @Test
    void aSpotInterruptionOfTheDonorDuringTheDrainEndsTheWaitSoTheFenceStartsAtOnce() {
        // Review #6: the drain must not eat the 2-minute notice.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "300");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"), health("draining"));
        when(f.store.activeHandoffs(EnvFixture.GROUP)).thenReturn(List.of(
                EnvFixture.row(Trigger.INTERRUPTION, "FENCE_DETACH", "i-donor", null, EnvFixture.SLOT)));
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"cutShort\":\"interruption\"");
        assertThat(f.now.get()).isEqualTo(EnvFixture.T0);
    }

    @Test
    void aNoticeOnlyRecordedUnderRecordOnlyAlsoEndsTheDrainWait() {
        // Round-2 review #6: with the switch engaged and RECORD_ONLY there is no active interruption row.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "300");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"), health("draining"));
        when(f.store.interruptionNoticed(org.mockito.ArgumentMatchers.eq(EnvFixture.GROUP), org.mockito.ArgumentMatchers.eq("i-donor"), any()))
                .thenReturn(true);
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"cutShort\":\"interruption\"");
        assertThat(f.now.get()).isEqualTo(EnvFixture.T0);
    }

    @Test
    void aDonorThatEc2IsStoppingEndsTheDrainWait() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        when(f.aws.describeInstances(any(software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest.class)))
                .thenReturn(DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(Instance.builder()
                        .instanceId("i-donor").state(InstanceState.builder().name("running").build()).build()).build()).build())
                .thenReturn(DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(Instance.builder()
                        .instanceId("i-donor").state(InstanceState.builder().name("shutting-down").build()).build()).build()).build());
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "300");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"), health("draining"));
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"cutShort\":\"donor_shutting-down\"");
    }

    @Test
    void anInterruptionOnlyDeregistersTheDonorAndDoesNotWait() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.INTERRUPTION, "FENCE_DETACH", "i-donor", null, EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "300");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"), health("draining"));
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, false).execute(f.ctx(1));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"waited\":false");
        verify(f.aws).deregisterTargets(any());
        assertThat(f.now.get()).isEqualTo(EnvFixture.T0);
    }

    @Test
    void aDrainThatAwsRefusesIsRecordedAndTheMoveGoesOn() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "30");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"));
        when(f.aws.deregisterTargets(any())).thenThrow(software.amazon.awssdk.awscore.exception.AwsServiceException.builder()
                .awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("AccessDenied").build()).build());
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        assertThat(((StepOutcome.Done) o).outputJson()).contains("not_done").contains("AWS_ACCESSDENIED");
        verify(f.audit).handoff(org.mockito.ArgumentMatchers.eq("DONOR_DRAIN_INCOMPLETE"), any(), any(),
                org.mockito.ArgumentMatchers.eq("AWS_ACCESSDENIED"), org.mockito.ArgumentMatchers.contains("not_done"));
    }

    @Test
    void aTargetGroupOutsideTheSessionsScopeIsNotTouchedAndIsAudited() {
        // Review #4: the session can write only the target groups it was built for.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "30");
        when(f.aws.targetGroupArns()).thenReturn(List.of());
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"deregistered\":0");
        verify(f.aws, never()).deregisterTargets(any());
        verify(f.audit).handoff(org.mockito.ArgumentMatchers.eq("DONOR_DRAIN_INCOMPLETE"), any(), any(), any(),
                org.mockito.ArgumentMatchers.contains("target_group_not_in_session"));
    }

    @Test
    void aDrainUnderAScopeFromAFailedTargetGroupReadIsAudited() {
        // Round-2 review #4: the session was built from the last good list after a failed read.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        oneTargetGroup(f, "30");
        when(f.aws.targetGroupScopeError()).thenReturn("AWS_THROTTLING");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("healthy"), health("unused"));
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"deregistered\":1");
        verify(f.audit).handoff(org.mockito.ArgumentMatchers.eq("DONOR_DRAIN_INCOMPLETE"), any(), any(),
                org.mockito.ArgumentMatchers.eq("AWS_THROTTLING"), org.mockito.ArgumentMatchers.contains("target_group_scope_read_failed"));
    }

    @Test
    void aDonorThatIsNotInAnyTargetGroupIsLeftAlone() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        volumeIs(f, volume("in-use", "i-donor", false));
        when(f.aws.describeGroupsForHandoff(any())).thenReturn(software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse
                .builder().autoScalingGroups(software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup.builder()
                        .autoScalingGroupName("web-asg").build()).build());
        StepOutcome o = new HandoffSteps.DrainDonor(f.env, true).execute(f.ctx(2));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"targetGroups\":0");
        verify(f.aws, never()).deregisterTargets(any());
    }

    @Test
    void aDonorThatKeepsItsVolumeRejoinsItsTargetGroupsWhenTheMoveIsUndone() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.FENCED, "i-donor", 4));
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("DRAIN_DONOR", "DONE"), done("FENCE", "DONE")), true)))
                .containsExactly("UNFENCE_DONOR", "REJOIN_DONOR", "COMPLETE_HOOK");
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("DRAIN_DONOR", "DONE")), false)))
                .doesNotContain("REJOIN_DONOR");
        ec2State(f, "running");
        oneTargetGroup(f, "30");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("unused"));
        StepOutcome o = new HandoffSteps.RejoinDonor(f.env).execute(f.ctx(101));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"registered\":1");
        verify(f.aws).registerTargets(any());
    }

    @Test
    void aDonorStillDrainingWhenTheMoveIsUndoneIsRegisteredAgain() {
        // Review #1: DRAIN_DONOR's wait (120 s) is shorter than the default deregistration delay (300 s), so an undo can
        // find the donor 'draining'. It must be registered again, or ELB drops it for good when the delay ends.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        oneTargetGroup(f, "300");
        when(f.aws.describeTargetHealth(any())).thenReturn(health("draining"));
        StepOutcome o = new HandoffSteps.RejoinDonor(f.env).execute(f.ctx(101));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"registered\":1");
        org.mockito.ArgumentCaptor<software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsRequest> cap =
                org.mockito.ArgumentCaptor.forClass(software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsRequest.class);
        verify(f.aws).registerTargets(cap.capture());
        assertThat(cap.getValue().targets()).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo("i-donor");
            assertThat(t.port()).isEqualTo(8080);
        });
    }

    @Test
    void aRejoinUnderANarrowerScopeThanTheDrainAuditsTheTargetGroupItCannotWrite() {
        // Round-2 review #3: drained under one scope, rejoined under a narrower one (here none).
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        oneTargetGroup(f, "300");
        when(f.aws.targetGroupArns()).thenReturn(List.of());
        StepOutcome o = new HandoffSteps.RejoinDonor(f.env).execute(f.ctx(101));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"rejoin\":\"not_done\"").contains("\"notInSession\":1");
        verify(f.aws, never()).registerTargets(any());
        verify(f.audit).handoff(org.mockito.ArgumentMatchers.eq("DONOR_REJOIN_FAILED"), any(), any(), any(),
                org.mockito.ArgumentMatchers.contains("target_group_not_in_session"));
    }

    @Test
    void aRegisterErrorOnOneTargetGroupDoesNotStopTheOthersAndTheAuditHasTheRealCount() {
        // Round-2 review #5: two target groups, the first fails, the second still gets the donor back.
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        String tg2 = "arn:aws:elasticloadbalancing:ap-south-1:7:targetgroup/api/2";
        when(f.aws.describeGroupsForHandoff(any())).thenReturn(software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse
                .builder().autoScalingGroups(software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup.builder()
                        .autoScalingGroupName("web-asg").targetGroupARNs(TG, tg2).build()).build());
        when(f.aws.targetGroupArns()).thenReturn(List.of(TG, tg2));
        when(f.aws.describeTargetHealth(any())).thenReturn(health("draining"));
        when(f.aws.registerTargets(any()))
                .thenThrow(software.amazon.awssdk.awscore.exception.AwsServiceException.builder().awsErrorDetails(
                        software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("Throttling").build()).build())
                .thenReturn(software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsResponse.builder().build());
        StepOutcome o = new HandoffSteps.RejoinDonor(f.env).execute(f.ctx(101));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("\"registered\":1").contains("\"failed\":1");
        verify(f.aws, org.mockito.Mockito.times(2)).registerTargets(any());
        verify(f.audit).handoff(org.mockito.ArgumentMatchers.eq("DONOR_REJOIN_FAILED"), any(), any(),
                org.mockito.ArgumentMatchers.eq("AWS_THROTTLING"),
                org.mockito.ArgumentMatchers.argThat(s -> s.contains("\"registered\":1") && s.contains(TG) && !s.contains("notInSession\":[\"")));
    }

    @Test
    void aDonorAlreadyServingIsNotRegisteredTwice() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        ec2State(f, "running");
        oneTargetGroup(f, "300");
        for (String state : List.of("initial", "healthy", "unhealthy", "unavailable")) {
            when(f.aws.describeTargetHealth(any())).thenReturn(health(state));
            assertThat(((StepOutcome.Done) new HandoffSteps.RejoinDonor(f.env).execute(f.ctx(101))).outputJson())
                    .as(state).contains("\"registered\":0");
        }
        verify(f.aws, never()).registerTargets(any());
    }

    @Test
    void completeHookIsDoneWhenTheInstanceAlreadyLeftTheWaitState() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "CLAIM", null, "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-new", 4));
        when(f.aws.describeGroupInstances(any())).thenReturn(DescribeAutoScalingInstancesResponse.builder()
                .autoScalingInstances(AutoScalingInstanceDetails.builder().instanceId("i-new").lifecycleState("InService").build()).build());
        StepOutcome o = new HandoffSteps.CompleteHook(f.env, "CONTINUE").execute(f.ctx(6));
        assertThat(((StepOutcome.Done) o).outputJson()).contains("already_completed");
        verify(f.aws, never()).completeLifecycleAction(any(CompleteLifecycleActionRequest.class));
    }

    @Test
    void completeHookSendsTheResultAndTheTokenWhenTheInstanceIsHeld() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "ABANDON", null, "i-new", null), null);
        when(f.aws.describeGroupInstances(any())).thenReturn(DescribeAutoScalingInstancesResponse.builder()
                .autoScalingInstances(AutoScalingInstanceDetails.builder().instanceId("i-new").lifecycleState("Pending:Wait").build()).build());
        when(f.aws.completeLifecycleAction(any(CompleteLifecycleActionRequest.class))).thenReturn(CompleteLifecycleActionResponse.builder().build());
        new HandoffSteps.CompleteHook(f.env, "ABANDON").execute(f.ctx(1));
        org.mockito.ArgumentCaptor<CompleteLifecycleActionRequest> cap = org.mockito.ArgumentCaptor.forClass(CompleteLifecycleActionRequest.class);
        verify(f.aws).completeLifecycleAction(cap.capture());
        assertThat(cap.getValue().lifecycleActionResult()).isEqualTo("ABANDON");
        assertThat(cap.getValue().lifecycleActionToken()).isEqualTo("tok-1");
        assertThat(cap.getValue().lifecycleHookName()).isEqualTo("xamops-as-sf-launch");
    }

    // ---- the write-ahead executor ------------------------------------------------------------

    private static final class RecordingStep implements Step {
        final java.util.List<String> calls = new java.util.ArrayList<>();
        final boolean mutates;
        StepOutcome probeResult = new StepOutcome.InProgress(java.time.Duration.ZERO, null);

        RecordingStep(boolean mutates) {
            this.mutates = mutates;
        }

        @Override
        public String name() {
            return "FENCE";
        }

        @Override
        public boolean mutates() {
            return mutates;
        }

        @Override
        public StepOutcome execute(com.xammer.cloud.service.autospotting.spi.StepContext ctx) {
            calls.add("execute");
            return new StepOutcome.Done("{}", List.of());
        }

        @Override
        public StepOutcome probe(com.xammer.cloud.service.autospotting.spi.StepContext ctx) {
            calls.add("probe");
            return probeResult;
        }

        @Override
        public String describeIntent(com.xammer.cloud.service.autospotting.spi.StepContext ctx) {
            return "x";
        }
    }

    @Test
    void theIntentRowIsWrittenBeforeTheStepExecutesAndAMutatingStepStampsFirstMutation() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        when(f.store.step(EnvFixture.HANDOFF, 2)).thenReturn(java.util.Optional.empty());
        RecordingStep step = new RecordingStep(true);
        HandoffStepExecutor exec = new HandoffStepExecutor(f.store, f.fenced, f.audit, f.clock);
        StepOutcome o = exec.run(f.handle, f.env, step, 2, java.time.Duration.ofSeconds(70));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        InOrder order = Mockito.inOrder(f.store);
        order.verify(f.store).insertIntent(any(), org.mockito.ArgumentMatchers.eq(2), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.eq(true), any());
        order.verify(f.store).completeStep(any(), org.mockito.ArgumentMatchers.eq(2), org.mockito.ArgumentMatchers.eq("DONE"), any(), any(), any());
        assertThat(step.calls).containsExactly("execute");
    }

    @Test
    void aReadOnlyStepDoesNotStampFirstMutation() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        when(f.store.step(EnvFixture.HANDOFF, 1)).thenReturn(java.util.Optional.empty());
        new HandoffStepExecutor(f.store, f.fenced, f.audit, f.clock).run(f.handle, f.env, new RecordingStep(false), 1, java.time.Duration.ofSeconds(70));
        verify(f.store).insertIntent(any(), org.mockito.ArgumentMatchers.eq(1), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.eq(false), any());
    }

    private static StepRow stepRow(String status) {
        return new StepRow(EnvFixture.HANDOFF, 2, "FENCE", status, "tok", "{}", "{\"fenced\":true}", 1, 1, EnvFixture.T0, null);
    }

    @Test
    void aResumedIntentRecordedStepProbesFirstAndAdoptsADoneProbe() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        when(f.store.step(EnvFixture.HANDOFF, 2)).thenReturn(java.util.Optional.of(stepRow("INTENT_RECORDED")));
        RecordingStep step = new RecordingStep(true);
        step.probeResult = new StepOutcome.Done("{\"adopted\":true}", List.of());
        StepOutcome o = new HandoffStepExecutor(f.store, f.fenced, f.audit, f.clock).run(f.handle, f.env, step, 2, java.time.Duration.ofSeconds(70));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        assertThat(step.calls).containsExactly("probe");
        verify(f.store, never()).insertIntent(any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyBoolean(), any());
    }

    @Test
    void aResumedStepWhoseProbeSaysNotYetReExecutesWithoutANewIntentRow() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        when(f.store.step(EnvFixture.HANDOFF, 2)).thenReturn(java.util.Optional.of(stepRow("INTENT_RECORDED")));
        RecordingStep step = new RecordingStep(true);
        new HandoffStepExecutor(f.store, f.fenced, f.audit, f.clock).run(f.handle, f.env, step, 2, java.time.Duration.ofSeconds(70));
        assertThat(step.calls).containsExactly("probe", "execute");
        verify(f.store, never()).insertIntent(any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyBoolean(), any());
    }

    @Test
    void aDoneStepIsNotRunAgainOnResume() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-donor", "i-new", EnvFixture.SLOT),
                EnvFixture.slot(SlotState.ATTACHED, "i-donor", 4));
        when(f.store.step(EnvFixture.HANDOFF, 2)).thenReturn(java.util.Optional.of(stepRow("DONE")));
        RecordingStep step = new RecordingStep(true);
        StepOutcome o = new HandoffStepExecutor(f.store, f.fenced, f.audit, f.clock).run(f.handle, f.env, step, 2, java.time.Duration.ofSeconds(70));
        assertThat(o).isInstanceOf(StepOutcome.Done.class);
        assertThat(step.calls).isEmpty();
    }

    // ---- programs --------------------------------------------------------------------------------

    private static List<String> names(List<Step> steps) {
        return steps.stream().map(Step::name).toList();
    }

    @Test
    void theForwardProgramsFollowTheDecision() {
        EnvFixture move = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-d", "i-n", EnvFixture.SLOT), EnvFixture.slot(SlotState.ATTACHED, "i-d", 1));
        assertThat(names(HandoffPrograms.forward(move.env))).containsExactly("CHECK_PARTIES", "DRAIN_DONOR", "FENCE", "DETACH",
                "ATTACH", "MOUNT_RESUME", "VERIFY_SLOT", "TAG_SLOT_STATE", "COMPLETE_HOOK");
        EnvFixture claim = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "CLAIM", null, "i-n", EnvFixture.SLOT), EnvFixture.slot(SlotState.AVAILABLE, null, 1));
        assertThat(names(HandoffPrograms.forward(claim.env))).containsExactly("CHECK_PARTIES", "ATTACH", "MOUNT_RESUME",
                "VERIFY_SLOT", "TAG_SLOT_STATE", "COMPLETE_HOOK");
        EnvFixture abandon = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "ABANDON", null, "i-n", null), null);
        assertThat(names(HandoffPrograms.forward(abandon.env))).containsExactly("COMPLETE_HOOK");
        EnvFixture release = new EnvFixture(EnvFixture.row(Trigger.TERMINATE_HOOK, "FENCE_DETACH", "i-d", null, EnvFixture.SLOT), EnvFixture.slot(SlotState.ATTACHED, "i-d", 1));
        assertThat(names(HandoffPrograms.forward(release.env))).containsExactly("DRAIN_DONOR", "FENCE", "DETACH", "COMPLETE_HOOK");
        EnvFixture interrupt = new EnvFixture(EnvFixture.row(Trigger.INTERRUPTION, "FENCE_DETACH", "i-d", null, EnvFixture.SLOT), EnvFixture.slot(SlotState.ATTACHED, "i-d", 1));
        assertThat(names(HandoffPrograms.forward(interrupt.env))).containsExactly("DRAIN_DONOR", "FENCE", "DETACH");
    }

    private static StepRow done(String name, String status) {
        return new StepRow(EnvFixture.HANDOFF, 1, name, status, "t", "{}", "{}", 1, 1, EnvFixture.T0, EnvFixture.T0);
    }

    @Test
    void compensationFollowsTheStepReached() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.LAUNCH_HOOK, "MOVE", "i-d", "i-n", EnvFixture.SLOT), EnvFixture.slot(SlotState.FENCED, "i-d", 1));
        // fence ran, detach not: unfence the donor, abandon the new instance
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("FENCE", "DONE")), true)))
                .containsExactly("UNFENCE_DONOR", "COMPLETE_HOOK");
        // detach done, attach not: back to a donor that keeps running
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("FENCE", "DONE"), done("DETACH", "DONE")), true)))
                .containsExactly("ATTACH_DONOR", "MOUNT_DONOR", "COMPLETE_HOOK");
        // ... or leave the slot available when the donor is leaving
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("FENCE", "DONE"), done("DETACH", "DONE")), false)))
                .containsExactly("RELEASE_SLOT", "COMPLETE_HOOK");
        // attach done, mount failed: detach from the recipient first
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("FENCE", "DONE"), done("DETACH", "DONE"), done("ATTACH", "DONE")), true)))
                .containsExactly("DETACH_RECIPIENT", "ATTACH_DONOR", "MOUNT_DONOR", "COMPLETE_HOOK");
        // failure before any mutation: only abandon the new instance
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(), true))).containsExactly("COMPLETE_HOOK");
        // a skipped fence (gone donor) does not call for an unfence
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("FENCE", "SKIPPED")), false))).containsExactly("COMPLETE_HOOK");
    }

    @Test
    void anInterruptionNeverTriesToBringTheDonorBack() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.INTERRUPTION, "FENCE_DETACH", "i-d", null, EnvFixture.SLOT), EnvFixture.slot(SlotState.FENCED, "i-d", 1));
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("FENCE", "DONE")), true))).containsExactly("RELEASE_SLOT");
    }

    @Test
    void aTerminateHookCompensationStillLetsTheInstanceTerminate() {
        EnvFixture f = new EnvFixture(EnvFixture.row(Trigger.TERMINATE_HOOK, "FENCE_DETACH", "i-d", null, EnvFixture.SLOT), EnvFixture.slot(SlotState.FENCED, "i-d", 1));
        assertThat(names(HandoffPrograms.compensation(f.env, List.of(done("FENCE", "DONE")), false))).containsExactly("COMPLETE_HOOK");
    }
}
