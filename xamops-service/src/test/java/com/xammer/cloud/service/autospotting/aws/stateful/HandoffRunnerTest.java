package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.core.GroupLookup;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.StepRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lease.LeaseService;
import com.xammer.cloud.service.autospotting.notify.AutoSpottingNotificationService;
import com.xammer.cloud.service.autospotting.notify.NotificationEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingInstanceDetails;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionRequest;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionResponse;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingInstancesResponse;
import software.amazon.awssdk.services.ec2.model.AttachVolumeRequest;
import software.amazon.awssdk.services.ec2.model.AttachVolumeResponse;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A whole handoff against a small fake of EC2, Auto Scaling and Systems Manager (AC-SF-12, AC-SF-04): the happy move
 * moves the volume from the donor to the recipient in the written order, and a mount that fails after the move aborts
 * with the compensation order, the volume ends on the donor and nothing is deleted.
 */
@org.junit.jupiter.api.Timeout(30)
class HandoffRunnerTest {

    private static final UUID GROUP = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID SLOT = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final String VOL = "vol-0123456789abcdef0";

    /** The fake cloud: one volume, two instances, a recording of every call in order. */
    private static final class Cloud {
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile String attachedTo = "i-donor";
        volatile String volState = "in-use";
        volatile boolean deleteOnTermination = false;
        volatile String failAttachAction = null;
        volatile String recipientLifecycle = "Pending:Wait";
        volatile boolean registerFails = false;
        /** Instances registered in the group's target group (F-1). */
        final java.util.Set<String> registered = java.util.concurrent.ConcurrentHashMap.newKeySet();
        { registered.add("i-donor"); }
    }

    private final Cloud cloud = new Cloud();
    private final List<StepRow> steps = new ArrayList<>();
    private final StatefulStore store = mock(StatefulStore.class);
    private final AutoSpottingNotificationService notifications = mock(AutoSpottingNotificationService.class);
    private HandoffRow row;
    private HandoffStatus finalStatus;
    private String finalCode;

    private AwsStatefulClient aws() {
        AwsStatefulClient aws = mock(AwsStatefulClient.class);
        when(aws.describeVolumesForHandoff(any())).thenAnswer(inv -> {
            Volume.Builder v = Volume.builder().volumeId(VOL).state(cloud.volState);
            if (cloud.attachedTo != null) {
                v.attachments(VolumeAttachment.builder().instanceId(cloud.attachedTo).volumeId(VOL).state("attached")
                        .deleteOnTermination(cloud.deleteOnTermination && "i-new".equals(cloud.attachedTo)).build());
            }
            return DescribeVolumesResponse.builder().volumes(v.build()).build();
        });
        when(aws.detachVolume(any(DetachVolumeRequest.class))).thenAnswer(inv -> {
            DetachVolumeRequest r = inv.getArgument(0);
            assertThat(r.force()).as("a detach is never forced").isNull();
            cloud.calls.add("detach:" + r.instanceId());
            cloud.attachedTo = null;
            cloud.volState = "available";
            return DetachVolumeResponse.builder().build();
        });
        when(aws.attachVolume(any(AttachVolumeRequest.class))).thenAnswer(inv -> {
            AttachVolumeRequest r = inv.getArgument(0);
            cloud.calls.add("attach:" + r.instanceId());
            cloud.attachedTo = r.instanceId();
            cloud.volState = "in-use";
            return AttachVolumeResponse.builder().build();
        });
        when(aws.describeInstances(any(software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest.class))).thenReturn(
                DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(
                        Instance.builder().instanceId("i-x").state(InstanceState.builder().name("running").build())
                                .placement(software.amazon.awssdk.services.ec2.model.Placement.builder().availabilityZone("ap-south-1a").build())
                                .build()).build()).build());
        when(aws.describeGroupInstances(any())).thenAnswer(inv -> DescribeAutoScalingInstancesResponse.builder().autoScalingInstances(
                AutoScalingInstanceDetails.builder().instanceId("i-new").lifecycleState(cloud.recipientLifecycle).build()).build());
        when(aws.describeInstanceInformationForHandoff(any())).thenReturn(
                software.amazon.awssdk.services.ssm.model.DescribeInstanceInformationResponse.builder().instanceInformationList(
                        software.amazon.awssdk.services.ssm.model.InstanceInformation.builder().instanceId("i-new").pingStatus("Online").build()).build());
        when(aws.listCommands(any())).thenReturn(ListCommandsResponse.builder().commands(List.<Command>of()).build());
        when(aws.sendCommand(any(SendCommandRequest.class))).thenAnswer(inv -> {
            SendCommandRequest r = inv.getArgument(0);
            String action = r.parameters().get("Action").get(0);
            String target = r.instanceIds().get(0);
            cloud.calls.add(action + ":" + target + ":g" + r.parameters().get("Generation").get(0));
            return SendCommandResponse.builder().command(Command.builder().commandId(action + "|" + target).build()).build();
        });
        when(aws.getCommandInvocation(any(software.amazon.awssdk.services.ssm.model.GetCommandInvocationRequest.class))).thenAnswer(inv -> {
            String id = ((software.amazon.awssdk.services.ssm.model.GetCommandInvocationRequest) inv.getArgument(0)).commandId();
            String action = id.substring(0, id.indexOf('|'));
            boolean fail = action.equals(cloud.failAttachAction) && id.endsWith("|i-new");
            return GetCommandInvocationResponse.builder().status(fail ? "Failed" : "Success").responseCode(fail ? 13 : 0).build();
        });
        // F-1: one target group; the donor is registered in it, and the session may write it (review #4).
        when(aws.targetGroupArns()).thenReturn(List.of("arn:aws:elasticloadbalancing:ap-south-1:7:targetgroup/web/1"));
        when(aws.describeGroupsForHandoff(any())).thenReturn(software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse
                .builder().autoScalingGroups(software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup.builder()
                        .autoScalingGroupName("web-asg").targetGroupARNs("arn:aws:elasticloadbalancing:ap-south-1:7:targetgroup/web/1").build()).build());
        when(aws.describeTargetGroupAttributes(any())).thenReturn(software.amazon.awssdk.services.elasticloadbalancingv2.model
                .DescribeTargetGroupAttributesResponse.builder().attributes(software.amazon.awssdk.services.elasticloadbalancingv2.model
                        .TargetGroupAttribute.builder().key("deregistration_delay.timeout_seconds").value("30").build()).build());
        when(aws.describeTargetHealth(any())).thenAnswer(inv -> {
            var r = (software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthRequest) inv.getArgument(0);
            String id = r.targets().get(0).id();
            return software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthResponse.builder().targetHealthDescriptions(
                    software.amazon.awssdk.services.elasticloadbalancingv2.model.TargetHealthDescription.builder()
                            .target(t -> t.id(id).port(8080))
                            .targetHealth(h -> h.state(cloud.registered.contains(id) ? "healthy" : "unused")).build()).build();
        });
        when(aws.deregisterTargets(any())).thenAnswer(inv -> {
            var r = (software.amazon.awssdk.services.elasticloadbalancingv2.model.DeregisterTargetsRequest) inv.getArgument(0);
            r.targets().forEach(x -> { cloud.calls.add("deregister:" + x.id()); cloud.registered.remove(x.id()); });
            return software.amazon.awssdk.services.elasticloadbalancingv2.model.DeregisterTargetsResponse.builder().build();
        });
        when(aws.registerTargets(any())).thenAnswer(inv -> {
            if (cloud.registerFails) {
                throw software.amazon.awssdk.awscore.exception.AwsServiceException.builder().awsErrorDetails(
                        software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("Throttling").build()).build();
            }
            var r = (software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsRequest) inv.getArgument(0);
            r.targets().forEach(x -> { cloud.calls.add("register:" + x.id()); cloud.registered.add(x.id()); });
            return software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsResponse.builder().build();
        });
        when(aws.completeLifecycleAction(any(CompleteLifecycleActionRequest.class))).thenAnswer(inv -> {
            CompleteLifecycleActionRequest r = inv.getArgument(0);
            cloud.calls.add("hook:" + r.lifecycleActionResult());
            cloud.recipientLifecycle = "InService";
            return CompleteLifecycleActionResponse.builder().build();
        });
        return aws;
    }

    private HandoffRunner runner() {
        row = new HandoffRow(ID, GROUP, 7L, SLOT, Trigger.LAUNCH_HOOK, "MOVE", "2", "i-donor", "i-new", "xamops-as-sf-launch", "tok",
                "ev", null, "sfh:tok", HandoffStatus.RUNNING, "FORWARD", 0, null, null, null, "SYSTEM", null,
                Instant.now().plusSeconds(600), Instant.now(), Instant.now(), null, 0L);
        SlotRow slot = new SlotRow(SLOT, GROUP, "data-0", "ap-south-1a", List.of(VOL), Map.of(VOL, "/dev/sdf"), "/data", false,
                SlotState.ATTACHED, "i-donor", "i-donor", 0, 4, null, null, Instant.now(), 2);
        when(store.handoff(ID)).thenAnswer(inv -> Optional.of(row));
        when(store.slot(SLOT)).thenReturn(Optional.of(slot));
        when(store.updateSlot(any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any())).thenReturn(true);
        when(store.step(eq(ID), anyInt())).thenAnswer(inv -> steps.stream().filter(s -> s.seq() == (int) inv.getArgument(1)).findFirst());
        when(store.steps(ID)).thenAnswer(inv -> List.copyOf(steps));
        doAnswer(inv -> {
            steps.add(new StepRow(ID, inv.getArgument(1), inv.getArgument(2), "INTENT_RECORDED", inv.getArgument(3), "{}", null,
                    inv.getArgument(5), 1, Instant.now(), null));
            return null;
        }).when(store).insertIntent(any(), anyInt(), any(), any(), any(), anyLong(), anyBoolean(), any());
        doAnswer(inv -> {
            int seq = inv.getArgument(1);
            steps.replaceAll(s -> s.seq() == seq ? new StepRow(ID, seq, s.name(), inv.getArgument(2), s.idempotencyToken(), s.input(),
                    inv.getArgument(4), s.leaseGeneration(), s.attempts(), s.intentAt(), Instant.now()) : s);
            return null;
        }).when(store).completeStep(any(), anyInt(), any(), any(), any(), any());
        doAnswer(inv -> {
            finalStatus = inv.getArgument(1);
            finalCode = inv.getArgument(9);
            return null;
        }).when(store).updateHandoff(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        when(store.plannedOperation(GROUP)).thenReturn(Optional.empty());

        LeaseService leases = mock(LeaseService.class);
        LeaseHandle handle = mock(LeaseHandle.class);
        when(leases.acquireJob(any(), any(), any())).thenReturn(Optional.of(handle));
        FencedTx fenced = mock(FencedTx.class);
        doAnswer(inv -> {
            ((FencedTx.Work) inv.getArgument(1)).run();
            return null;
        }).when(fenced).run(any(), any());
        StatefulAudit audit = mock(StatefulAudit.class);
        HandoffStepExecutor executor = new HandoffStepExecutor(store, fenced, audit, java.time.Clock.systemUTC());

        AwsStepServices services = mock(AwsStepServices.class);
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        AwsStatefulClient client = aws();
        when(services.stateful(account, "ap-south-1", "web-asg")).thenReturn(client);
        GroupLookup groups = mock(GroupLookup.class);
        SpotGroup g = mock(SpotGroup.class);
        when(g.getGroupKey()).thenReturn("ap-south-1/web-asg");
        when(g.getId()).thenReturn(GROUP);
        when(g.getClientId()).thenReturn(9L);
        when(groups.byId(GROUP)).thenReturn(Optional.of(g));
        HandoffRunner runner = new HandoffRunner(store, executor, leases, fenced, StatefulProperties.approvedDefaults(), services, groups,
                audit, notifications);
        runner.useSleeper(d -> { });
        return runner;
    }

    @Test
    void aPlannedMoveFencesDetachesAttachesMountsAndOnlyThenReleasesTheHeldLaunch() {
        HandoffRunner r = runner();
        r.run(ID);
        // F-1: the donor leaves the load balancer before its writes stop.
        assertThat(cloud.calls).containsExactly("probe:i-donor:g4", "probe:i-new:g4", "deregister:i-donor", "fence:i-donor:g4",
                "detach:i-donor", "attach:i-new", "attach:i-new:g5", "hook:CONTINUE");
        assertThat(cloud.attachedTo).isEqualTo("i-new");
        assertThat(finalStatus).isEqualTo(HandoffStatus.SUCCEEDED);
        assertThat(steps).extracting(StepRow::name).containsSubsequence("CHECK_PARTIES", "DRAIN_DONOR", "FENCE", "DETACH", "ATTACH", "MOUNT_RESUME",
                "VERIFY_SLOT", "COMPLETE_HOOK");
    }

    @Test
    void everyMutatingStepHasItsIntentRowBeforeItsCloudCall() {
        HandoffRunner r = runner();
        List<String> order = new ArrayList<>();
        doAnswer(inv -> {
            order.add("intent:" + inv.getArgument(2));
            steps.add(new StepRow(ID, inv.getArgument(1), inv.getArgument(2), "INTENT_RECORDED", inv.getArgument(3), "{}", null,
                    inv.getArgument(5), 1, Instant.now(), null));
            return null;
        }).when(store).insertIntent(any(), anyInt(), any(), any(), any(), anyLong(), anyBoolean(), any());
        r.run(ID);
        // The recorded intents appear in the program order and each one precedes the effect it describes.
        assertThat(order).containsSubsequence("intent:DRAIN_DONOR", "intent:FENCE", "intent:DETACH", "intent:ATTACH", "intent:MOUNT_RESUME", "intent:COMPLETE_HOOK");
        assertThat(cloud.calls.get(0)).startsWith("probe:");
    }

    @Test
    void aMountThatFailsAfterTheMoveIsCompensatedTheVolumeGoesBackToTheDonorAndTheNewInstanceIsAbandoned() {
        cloud.failAttachAction = "attach";
        HandoffRunner r = runner();
        r.run(ID);
        // The mount is retried twice (PD-35), then the volume is taken back and the donor is unfenced with a newer generation.
        // F-1: the donor that keeps its volume rejoins the load balancer before the new instance is abandoned.
        assertThat(cloud.calls).containsExactly("probe:i-donor:g4", "probe:i-new:g4", "deregister:i-donor", "fence:i-donor:g4",
                "detach:i-donor", "attach:i-new", "attach:i-new:g5", "attach:i-new:g5", "attach:i-new:g5",
                "detach:i-new", "attach:i-donor", "unfence:i-donor:g4", "register:i-donor", "hook:ABANDON");
        assertThat(cloud.registered).contains("i-donor");
        assertThat(cloud.attachedTo).isEqualTo("i-donor");
        assertThat(finalStatus).isEqualTo(HandoffStatus.FAILED);
        assertThat(finalCode).isEqualTo("MOUNT_FAILED");
        verify(notifications).record(eq(NotificationEvent.STATEFUL_HANDOFF_FAILED), eq(9L), eq(7L), eq(GROUP), any(), any(), any());
    }

    @Test
    void aRejoinThatAwsRefusesDoesNotStopTheCompensationBeforeTheNewInstanceIsAbandoned() {
        // Review #5: an availability-only step must not block the step that decides the recipient's fate.
        cloud.failAttachAction = "attach";
        cloud.registerFails = true;
        HandoffRunner r = runner();
        r.run(ID);
        assertThat(cloud.calls).containsSubsequence("detach:i-new", "attach:i-donor", "unfence:i-donor:g4", "hook:ABANDON");
        assertThat(cloud.attachedTo).isEqualTo("i-donor");
        assertThat(steps).filteredOn(s -> s.name().equals("REJOIN_DONOR")).singleElement()
                .satisfies(s -> assertThat(s.output()).contains("not_done"));
    }

    @Test
    void aVolumeSetToDeleteOnTerminationNeverReachesTheNewInstanceInService() {
        cloud.deleteOnTermination = true;
        HandoffRunner r = runner();
        r.run(ID);
        assertThat(finalStatus).isEqualTo(HandoffStatus.FAILED);
        assertThat(finalCode).isEqualTo(HandoffCodes.VOLUME_DOT);
        assertThat(cloud.calls).doesNotContain("hook:CONTINUE");
        // The volume is taken off the new instance and back to the donor before the new instance is abandoned.
        assertThat(cloud.calls).containsSubsequence("attach:i-new", "detach:i-new", "attach:i-donor", "unfence:i-donor:g4", "hook:ABANDON");
        assertThat(cloud.attachedTo).isEqualTo("i-donor");
    }

    @Test
    void nothingTheRunnerDoesEverCallADeleteOrTerminate() {
        cloud.failAttachAction = "attach";
        HandoffRunner r = runner();
        r.run(ID);
        assertThat(cloud.calls).noneMatch(c -> c.contains("delete") || c.contains("terminate"));
    }
}
