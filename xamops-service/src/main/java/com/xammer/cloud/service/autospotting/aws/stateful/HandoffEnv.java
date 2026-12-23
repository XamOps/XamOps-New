package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingInstancesRequest;
import software.amazon.awssdk.services.autoscaling.model.RecordLifecycleActionHeartbeatRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesRequest;
import software.amazon.awssdk.services.ec2.model.Volume;
import software.amazon.awssdk.services.ec2.model.VolumeAttachment;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Everything one handoff's steps share: the group, the AWS client, the store, the properties and a few reads
 * that more than one step needs. The handoff and slot rows are re-read through {@link #reload()} after a step
 * changed them, so a step always sees what a crashed predecessor wrote.
 */
public final class HandoffEnv {

    final AwsStatefulClient aws;
    final StatefulStore store;
    final StatefulProperties props;
    final Clock clock;
    final SsmCommands.Sleeper sleeper;
    final FencedTx fenced;
    final UUID handoffId;
    final UUID groupId;
    final String groupName;
    final String region;
    final String documentName;
    final StatefulAudit audit;
    /** End of the write pause a planned move may cause (PD-03); null until the fence ran, and for interruptions. */
    private volatile java.time.Instant pauseDeadline;
    private volatile HandoffRow row;
    private volatile SlotRow slot;

    public HandoffEnv(AwsStatefulClient aws, StatefulStore store, StatefulProperties props, Clock clock,
                      SsmCommands.Sleeper sleeper, FencedTx fenced, UUID handoffId, UUID groupId, String groupName,
                      String region, String documentName, StatefulAudit audit) {
        this.aws = aws;
        this.store = store;
        this.props = props;
        this.clock = clock;
        this.sleeper = sleeper;
        this.fenced = fenced;
        this.handoffId = handoffId;
        this.groupId = groupId;
        this.groupName = groupName;
        this.region = region;
        this.documentName = documentName;
        this.audit = audit;
        reload();
    }

    public HandoffRow row() {
        return row;
    }

    /** The slot of this handoff, or null before {@code SELECT_SLOT} chose one. */
    public SlotRow slot() {
        return slot;
    }

    public void reload() {
        this.row = store.handoff(handoffId).orElseThrow(() -> new IllegalStateException("handoff row gone " + handoffId));
        this.slot = row.slotId() == null ? null : store.slot(row.slotId()).orElse(null);
    }

    public void pauseDeadline(java.time.Instant deadline) {
        this.pauseDeadline = deadline;
    }

    /** The write-pause deadline of a planned move, or null. */
    public java.time.Instant pauseDeadline() {
        return pauseDeadline;
    }

    /** {@code end}, or the write-pause deadline when that is earlier. */
    public java.time.Instant capToPause(java.time.Instant end) {
        java.time.Instant p = pauseDeadline;
        return p != null && p.isBefore(end) ? p : end;
    }

    /** True when the write pause of a planned move has run out (PD-03). */
    public boolean pauseExceeded() {
        java.time.Instant p = pauseDeadline;
        return p != null && !clock.instant().isBefore(p);
    }

    public SsmCommands ssm() {
        return new SsmCommands(aws, clock, sleeper, props.ssmPollInterval(), documentName);
    }

    /** Run a database write fenced on the handle's lease. */
    public void fencedWrite(com.xammer.cloud.service.autospotting.core.lease.LeaseHandle handle, Runnable work) {
        fenced.run(handle, work::run);
        reload();
    }

    public <T> T fencedCall(com.xammer.cloud.service.autospotting.core.lease.LeaseHandle handle, Supplier<T> work) {
        T t = fenced.call(handle, work);
        reload();
        return t;
    }

    /** Extend the lifecycle action's timeout while a handoff step runs (design.md 4.2). Never throws. */
    public void heartbeat() {
        HandoffRow r = row;
        if (r.hookName() == null || hookInstance(r) == null) {
            return;
        }
        try {
            // The token is optional: a hook found by the reconciler has none, and the instance id names the action.
            RecordLifecycleActionHeartbeatRequest.Builder b = RecordLifecycleActionHeartbeatRequest.builder()
                    .autoScalingGroupName(groupName).lifecycleHookName(r.hookName()).instanceId(hookInstance(r));
            if (r.hookActionToken() != null) {
                b.lifecycleActionToken(r.hookActionToken());
            }
            aws.recordHeartbeat(b.build());
        } catch (RuntimeException e) {
            // A failed heartbeat is not a failed step: the hook default decides if the work runs too long.
        }
    }

    /** The instance a lifecycle action of this handoff belongs to: the terminating donor or the launching recipient. */
    public static String hookInstance(HandoffRow r) {
        return r.trigger() == StatefulRecords.Trigger.TERMINATE_HOOK ? r.donorInstanceId() : r.recipientInstanceId();
    }

    /** The volumes of {@code ids}, by id. A volume DescribeVolumes does not return is absent from the map. */
    public Map<String, Volume> volumes(List<String> ids) {
        Map<String, Volume> out = new java.util.LinkedHashMap<>();
        for (Volume v : aws.describeVolumesForHandoff(DescribeVolumesRequest.builder().volumeIds(ids).build()).volumes()) {
            out.put(v.volumeId(), v);
        }
        return out;
    }

    /** True when every volume of the slot reports {@code available}. */
    public boolean allAvailable(SlotRow s) {
        Map<String, Volume> vols = volumes(s.volumeIds());
        return vols.size() == s.volumeIds().size() && vols.values().stream().allMatch(v -> "available".equals(v.stateAsString()));
    }

    /** The attachment of {@code v} to {@code instanceId}, if any. */
    public static VolumeAttachment attachmentTo(Volume v, String instanceId) {
        for (VolumeAttachment a : v.attachments()) {
            if (instanceId.equals(a.instanceId())) {
                return a;
            }
        }
        return null;
    }

    /** The EC2 state name of an instance ({@code running}, {@code shutting-down}, ...) or null when unknown. */
    public String ec2State(String instanceId) {
        var res = aws.describeInstances(DescribeInstancesRequest.builder().instanceIds(instanceId).build());
        for (var r : res.reservations()) {
            for (var i : r.instances()) {
                return i.state() == null ? null : i.state().nameAsString();
            }
        }
        return null;
    }

    /** The Auto Scaling lifecycle state of an instance ({@code Pending:Wait}, ...) or null. */
    public String lifecycleState(String instanceId) {
        var res = aws.describeGroupInstances(DescribeAutoScalingInstancesRequest.builder().instanceIds(instanceId).build());
        return res.autoScalingInstances().isEmpty() ? null : res.autoScalingInstances().get(0).lifecycleState();
    }

    /** The slot's volume ids in the order of the slot row. */
    public List<String> volumeIds() {
        return new ArrayList<>(slot.volumeIds());
    }

    /** The device of each volume, in the order of {@link #volumeIds()}. */
    public List<String> devices() {
        List<String> d = new ArrayList<>();
        for (String v : slot.volumeIds()) {
            d.add(slot.deviceMap().getOrDefault(v, "/dev/sdf"));
        }
        return d;
    }
}
