package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.stateful.LaunchDecisionTable.DonorFact;
import com.xammer.cloud.service.autospotting.aws.stateful.LaunchDecisionTable.SlotFact;
import com.xammer.cloud.service.autospotting.aws.stateful.PlannedOp.Market;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.Instance;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Builds the facts of the launch decision table (design.md 4.4) from the database, {@code DescribeVolumes},
 * EC2 and Auto Scaling. The table itself is a pure function ({@link LaunchDecisionTable}); this class is the
 * only reader of the cloud for it. Slot availability is read from EC2 and never trusted from the database.
 */
final class HandoffFacts {

    private HandoffFacts() {
    }

    /** The AZ of an instance, or null when EC2 does not know it. */
    static String azOf(HandoffEnv env, String instanceId) {
        for (var r : env.aws.describeInstances(DescribeInstancesRequest.builder().instanceIds(instanceId).build()).reservations()) {
            for (Instance i : r.instances()) {
                return i.placement() == null ? null : i.placement().availabilityZone();
            }
        }
        return null;
    }

    static LaunchDecisionTable.Facts launchFacts(HandoffEnv env, HandoffRow row, Instant now, Instant waitCutoff) {
        String az = azOf(env, row.recipientInstanceId());
        Optional<PlannedOp> planned = env.store.plannedOperation(env.groupId);
        boolean exhausted = planned.isPresent()
                && env.store.plannedAttempts(planned.get().operationId()) >= env.props.maxPlannedHandoffAttempts();
        List<SlotRow> all = env.store.slots(env.groupId);
        List<SlotRow> inAz = all.stream().filter(s -> s.az().equals(az)).toList();
        List<SlotFact> slotFacts = new ArrayList<>();
        for (SlotRow s : inAz) {
            Optional<HandoffRow> active = env.store.activeOnSlot(s.id());
            boolean available = env.allAvailable(s);
            if (available && s.state() != SlotState.AVAILABLE && active.isEmpty()) {
                // SELECT_SLOT writes AVAILABLE itself when EC2 says so; the reconciler is only a backstop.
                s = markAvailableInMemory(s, now);
            }
            slotFacts.add(new SlotFact(s.id(), s.name(), s.index(), s.state(), s.ownerInstanceId(), s.lastOwnerInstanceId(),
                    active.isPresent(), active.map(h -> h.recipientInstanceId() != null).orElse(false), available,
                    ownerLeaving(env, s.ownerInstanceId()), s.updatedAt()));
        }
        List<DonorFact> donors = donors(env, inAz, now);
        return new LaunchDecisionTable.Facts(planned.orElse(null), exhausted, !inAz.isEmpty(), slotFacts, donors,
                waitCutoff != null && !now.isBefore(waitCutoff), now);
    }

    private static SlotRow markAvailableInMemory(SlotRow s, Instant now) {
        return new SlotRow(s.id(), s.groupId(), s.name(), s.az(), s.volumeIds(), s.deviceMap(), s.mountPath(), s.firstUse(),
                SlotState.AVAILABLE, null, s.ownerInstanceId() != null ? s.ownerInstanceId() : s.lastOwnerInstanceId(),
                s.index(), s.generation(), s.availableSince() == null ? now : s.availableSince(), s.strandedNotifiedAt(),
                s.updatedAt(), s.version());
    }

    /** True when the owner is shutting down, stopping, or in an Auto Scaling Terminating state. */
    static boolean ownerLeaving(HandoffEnv env, String owner) {
        if (owner == null) {
            return false;
        }
        String ec2 = env.ec2State(owner);
        if (ec2 == null || "shutting-down".equals(ec2) || "stopping".equals(ec2) || "terminated".equals(ec2) || "stopped".equals(ec2)) {
            return true;
        }
        String lc = env.lifecycleState(owner);
        return lc != null && lc.startsWith("Terminating");
    }

    private static List<DonorFact> donors(HandoffEnv env, List<SlotRow> inAz, Instant now) {
        Map<String, SlotRow> owners = inAz.stream().filter(s -> s.ownerInstanceId() != null)
                .collect(Collectors.toMap(SlotRow::ownerInstanceId, s -> s, (a, b) -> a));
        if (owners.isEmpty()) {
            return List.of();
        }
        Map<String, Instance> instances = new java.util.HashMap<>();
        for (var r : env.aws.describeInstances(DescribeInstancesRequest.builder().instanceIds(owners.keySet()).build()).reservations()) {
            for (Instance i : r.instances()) {
                instances.put(i.instanceId(), i);
            }
        }
        Map<String, String> health = new java.util.HashMap<>();
        for (var a : env.aws.describeGroupInstances(DescribeAutoScalingInstancesRequest.builder()
                .instanceIds(owners.keySet()).build()).autoScalingInstances()) {
            health.put(a.instanceId(), a.healthStatus());
        }
        List<DonorFact> out = new ArrayList<>();
        for (var e : owners.entrySet()) {
            Instance i = instances.get(e.getKey());
            if (i == null || i.state() == null || !"running".equals(i.state().nameAsString())) {
                continue;
            }
            SlotRow s = e.getValue();
            boolean active = env.store.activeOnSlot(s.id()).isPresent();
            Market market = "spot".equals(i.instanceLifecycleAsString()) ? Market.SPOT : Market.ON_DEMAND;
            out.add(new DonorFact(i.instanceId(), s.id(), active, market, "Unhealthy".equalsIgnoreCase(health.get(i.instanceId())),
                    env.store.lastEventAt(env.groupId, i.instanceId()).orElse(null), i.launchTime()));
        }
        return out;
    }
}
