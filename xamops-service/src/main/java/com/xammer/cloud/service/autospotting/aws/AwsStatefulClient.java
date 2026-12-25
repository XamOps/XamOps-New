package com.xammer.cloud.service.autospotting.aws;

import software.amazon.awssdk.services.autoscaling.AutoScalingClient;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionRequest;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionResponse;
import software.amazon.awssdk.services.autoscaling.model.CreateOrUpdateTagsRequest;
import software.amazon.awssdk.services.autoscaling.model.CreateOrUpdateTagsResponse;
import software.amazon.awssdk.services.autoscaling.model.DeleteLifecycleHookRequest;
import software.amazon.awssdk.services.autoscaling.model.DeleteLifecycleHookResponse;
import software.amazon.awssdk.services.autoscaling.model.DeleteTagsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingInstancesRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingInstancesResponse;
import software.amazon.awssdk.services.autoscaling.model.DescribeLifecycleHooksRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeLifecycleHooksResponse;
import software.amazon.awssdk.services.autoscaling.model.DescribeTagsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeTagsResponse;
import software.amazon.awssdk.services.autoscaling.model.PutLifecycleHookRequest;
import software.amazon.awssdk.services.autoscaling.model.PutLifecycleHookResponse;
import software.amazon.awssdk.services.autoscaling.model.RecordLifecycleActionHeartbeatRequest;
import software.amazon.awssdk.services.autoscaling.model.RecordLifecycleActionHeartbeatResponse;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.AttachVolumeRequest;
import software.amazon.awssdk.services.ec2.model.AttachVolumeResponse;
import software.amazon.awssdk.services.ec2.model.CreateTagsRequest;
import software.amazon.awssdk.services.ec2.model.CreateTagsResponse;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesResponse;
import software.amazon.awssdk.services.ec2.model.DetachVolumeRequest;
import software.amazon.awssdk.services.ec2.model.DetachVolumeResponse;
import software.amazon.awssdk.services.eventbridge.EventBridgeClient;
import software.amazon.awssdk.services.eventbridge.model.DescribeRuleRequest;
import software.amazon.awssdk.services.eventbridge.model.DescribeRuleResponse;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.CancelCommandRequest;
import software.amazon.awssdk.services.ssm.model.CancelCommandResponse;
import software.amazon.awssdk.services.ssm.model.DescribeDocumentRequest;
import software.amazon.awssdk.services.ssm.model.DescribeDocumentResponse;
import software.amazon.awssdk.services.ssm.model.DescribeInstanceInformationRequest;
import software.amazon.awssdk.services.ssm.model.DescribeInstanceInformationResponse;
import software.amazon.awssdk.services.ssm.model.GetCommandInvocationRequest;
import software.amazon.awssdk.services.ssm.model.GetCommandInvocationResponse;
import software.amazon.awssdk.services.ssm.model.ListCommandsRequest;
import software.amazon.awssdk.services.ssm.model.ListCommandsResponse;
import software.amazon.awssdk.services.ssm.model.SendCommandRequest;
import software.amazon.awssdk.services.ssm.model.SendCommandResponse;

import java.util.Objects;

/**
 * The AWS client of stateful data preservation (design.md 8.5, 9.5). It holds one SDK client per session mode
 * and exposes <strong>exactly</strong> the calls the mechanism needs. There is deliberately no method that
 * deletes a volume or a snapshot, terminates an instance, changes group configuration
 * ({@code UpdateAutoScalingGroup}) or launches an instance: PD-10 says XamOps gets no delete permission, and
 * a reflection test pins the method list ({@code AwsStatefulClientTest}). {@link AwsMutatingClient} keeps its
 * three writes; this client is separate so a handoff session cannot change the group and the tag step cannot
 * attach a volume.
 *
 * <p>Each group of methods runs on the session of its own mode, so the permission of the call is the
 * intersection of the customer role and that mode's session policy, scoped to one group.
 */
public final class AwsStatefulClient implements AutoCloseable {

    /** The SDK clients of the five sessions. Some are shared between modes where one service is used twice. */
    public record Sessions(
            AutoScalingClient readAutoScaling, Ec2Client readEc2, SsmClient readSsm, EventBridgeClient readEvents,
            AutoScalingClient hooks, AutoScalingClient handoffAsg, Ec2Client volumes, SsmClient commands,
            software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client targets) {
        public Sessions {
            Objects.requireNonNull(readAutoScaling, "readAutoScaling");
            Objects.requireNonNull(readEc2, "readEc2");
            Objects.requireNonNull(readSsm, "readSsm");
            Objects.requireNonNull(readEvents, "readEvents");
            Objects.requireNonNull(hooks, "hooks");
            Objects.requireNonNull(handoffAsg, "handoffAsg");
            Objects.requireNonNull(volumes, "volumes");
            Objects.requireNonNull(commands, "commands");
            Objects.requireNonNull(targets, "targets");
        }
    }

    private final String region;
    private final Sessions s;
    private final java.util.List<String> targetGroupArns;
    private final String targetGroupScopeError;
    public AwsStatefulClient(String region, Sessions sessions) {
        this(region, java.util.List.of(), null, sessions);
    }
    /**
     * {@code targetGroupArns}: the target groups the HANDOFF_ASG session may drain (review #4).
     * {@code targetGroupScopeError}: the error of the last read of the group's target groups when the list is not
     * fresh (round-2 review #4), else null.
     */
    public AwsStatefulClient(String region, java.util.List<String> targetGroupArns, String targetGroupScopeError, Sessions sessions) {
        this.region = region;
        this.targetGroupArns = targetGroupArns == null ? java.util.List.of() : java.util.List.copyOf(targetGroupArns);
        this.targetGroupScopeError = targetGroupScopeError;
        this.s = Objects.requireNonNull(sessions, "sessions");
    }
    /** The error of the target-group read this client's scope came from, or null when the read was fresh. */
    public String targetGroupScopeError() {
        return targetGroupScopeError;
    }

    /** The target groups this client's HANDOFF_ASG session may register and deregister targets in. */
    public java.util.List<String> targetGroupArns() {
        return targetGroupArns;
    }

    public String region() {
        return region;
    }

    // ---- STATEFUL_READ -------------------------------------------------------------------------

    public DescribeVolumesResponse describeVolumes(DescribeVolumesRequest r) {
        return s.readEc2().describeVolumes(r);
    }

    public DescribeInstancesResponse describeInstances(DescribeInstancesRequest r) {
        return s.readEc2().describeInstances(r);
    }

    public DescribeLifecycleHooksResponse describeLifecycleHooks(DescribeLifecycleHooksRequest r) {
        return s.readAutoScaling().describeLifecycleHooks(r);
    }

    public DescribeTagsResponse describeGroupTags(DescribeTagsRequest r) {
        return s.readAutoScaling().describeTags(r);
    }

    public DescribeDocumentResponse describeDocument(DescribeDocumentRequest r) {
        return s.readSsm().describeDocument(r);
    }

    public DescribeInstanceInformationResponse describeInstanceInformation(DescribeInstanceInformationRequest r) {
        return s.readSsm().describeInstanceInformation(r);
    }

    public DescribeRuleResponse describeRule(DescribeRuleRequest r) {
        return s.readEvents().describeRule(r);
    }

    // ---- HOOKS ---------------------------------------------------------------------------------

    public DescribeAutoScalingGroupsResponse describeGroups(DescribeAutoScalingGroupsRequest r) {
        return s.hooks().describeAutoScalingGroups(r);
    }

    public PutLifecycleHookResponse putLifecycleHook(PutLifecycleHookRequest r) {
        return s.hooks().putLifecycleHook(r);
    }

    public DeleteLifecycleHookResponse deleteLifecycleHook(DeleteLifecycleHookRequest r) {
        return s.hooks().deleteLifecycleHook(r);
    }

    public CreateOrUpdateTagsResponse tagGroup(CreateOrUpdateTagsRequest r) {
        return s.hooks().createOrUpdateTags(r);
    }

    public software.amazon.awssdk.services.autoscaling.model.DeleteTagsResponse untagGroup(DeleteTagsRequest r) {
        return s.hooks().deleteTags(r);
    }

    // ---- HANDOFF_ASG ---------------------------------------------------------------------------

    public DescribeAutoScalingInstancesResponse describeGroupInstances(DescribeAutoScalingInstancesRequest r) {
        return s.handoffAsg().describeAutoScalingInstances(r);
    }

    public DescribeAutoScalingGroupsResponse describeGroupsForHandoff(DescribeAutoScalingGroupsRequest r) {
        return s.handoffAsg().describeAutoScalingGroups(r);
    }

    public CompleteLifecycleActionResponse completeLifecycleAction(CompleteLifecycleActionRequest r) {
        return s.handoffAsg().completeLifecycleAction(r);
    }

    public RecordLifecycleActionHeartbeatResponse recordHeartbeat(RecordLifecycleActionHeartbeatRequest r) {
        return s.handoffAsg().recordLifecycleActionHeartbeat(r);
    }

    // ---- HANDOFF_ASG: the donor leaves its target groups before a fence (F-1) -------------------
    public software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthResponse describeTargetHealth(
            software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthRequest r) {
        return s.targets().describeTargetHealth(r);
    }
    public software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetGroupAttributesResponse describeTargetGroupAttributes(
            software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetGroupAttributesRequest r) {
        return s.targets().describeTargetGroupAttributes(r);
    }
    public software.amazon.awssdk.services.elasticloadbalancingv2.model.DeregisterTargetsResponse deregisterTargets(
            software.amazon.awssdk.services.elasticloadbalancingv2.model.DeregisterTargetsRequest r) {
        return s.targets().deregisterTargets(r);
    }
    public software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsResponse registerTargets(
            software.amazon.awssdk.services.elasticloadbalancingv2.model.RegisterTargetsRequest r) {
        return s.targets().registerTargets(r);
    }
    // ---- HANDOFF_VOLUME ------------------------------------------------------------------------

    public AttachVolumeResponse attachVolume(AttachVolumeRequest r) {
        return s.volumes().attachVolume(r);
    }

    /** Never forced: the request builder is not given {@code force}, and a request that sets it is refused. */
    public DetachVolumeResponse detachVolume(DetachVolumeRequest r) {
        if (Boolean.TRUE.equals(r.force())) {
            throw new IllegalArgumentException("a forced detach is never used (PD-43)");
        }
        return s.volumes().detachVolume(r);
    }

    public CreateTagsResponse labelVolume(CreateTagsRequest r) {
        return s.volumes().createTags(r);
    }

    public software.amazon.awssdk.services.ec2.model.DeleteTagsResponse unlabelVolume(
            software.amazon.awssdk.services.ec2.model.DeleteTagsRequest r) {
        return s.volumes().deleteTags(r);
    }

    public DescribeVolumesResponse describeVolumesForHandoff(DescribeVolumesRequest r) {
        return s.volumes().describeVolumes(r);
    }

    // ---- HANDOFF_SSM ---------------------------------------------------------------------------

    public SendCommandResponse sendCommand(SendCommandRequest r) {
        return s.commands().sendCommand(r);
    }

    public CancelCommandResponse cancelCommand(CancelCommandRequest r) {
        return s.commands().cancelCommand(r);
    }

    public ListCommandsResponse listCommands(ListCommandsRequest r) {
        return s.commands().listCommands(r);
    }

    public GetCommandInvocationResponse getCommandInvocation(GetCommandInvocationRequest r) {
        return s.commands().getCommandInvocation(r);
    }

    public DescribeInstanceInformationResponse describeInstanceInformationForHandoff(DescribeInstanceInformationRequest r) {
        return s.commands().describeInstanceInformation(r);
    }

    @Override
    public void close() {
        closeQuietly(s.readAutoScaling());
        closeQuietly(s.readEc2());
        closeQuietly(s.readSsm());
        closeQuietly(s.readEvents());
        closeQuietly(s.hooks());
        closeQuietly(s.handoffAsg());
        closeQuietly(s.volumes());
        closeQuietly(s.commands());
        closeQuietly(s.targets());
    }

    private static void closeQuietly(AutoCloseable c) {
        try {
            c.close();
        } catch (Exception ignored) {
            // Closing an evicted client must never fail the caller.
        }
    }
}
