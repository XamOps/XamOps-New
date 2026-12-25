package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.core.GroupLookup;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptInState;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.core.JobRunner;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lease.LeaseProperties;
import com.xammer.cloud.service.autospotting.notify.AutoSpottingNotificationService;
import com.xammer.cloud.service.autospotting.notify.NotificationEvent;
import com.xammer.cloud.service.autospotting.core.lifecycle.StatefulGroupPauser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeLifecycleHooksRequest;
import software.amazon.awssdk.services.autoscaling.model.Instance;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The {@code slot-reconcile} job (design.md 4.6, PD-25: every 5 minutes) and handoff recovery. Under the job
 * lease it, for every opted-in group:
 * <ul>
 *   <li>resumes handoffs that are open and not running here (a crashed holder), without waiting for a lease;</li>
 *   <li>lists instances in {@code Pending:Wait} and {@code Terminating:Wait} and enqueues the missing handoff, so a
 *       lost event delays a handoff and never strands one (the hook is completed by instance id);</li>
 *   <li>moves {@code PENDING_RELEASE} slots to {@code AVAILABLE} when EC2 says {@code available};</li>
 *   <li>attaches an {@code AVAILABLE} slot to an in-service instance of the same AZ that owns no slot;</li>
 *   <li>marks a slot {@code STRANDED} and alerts after {@code stranded-after} (PD-26), once;</li>
 *   <li>removes the stray hooks of a group whose opt-out is in progress;</li>
 *   <li>applies the failed-handoff group action (PD-12) and purges old {@code sfh:}/{@code sfg:} lease rows.</li>
 * </ul>
 * It never deletes a volume, a snapshot or an instance. It runs while the freeze or a switch is engaged when
 * {@code engaged-background-behavior=RUN} (PD-31), so data safety does not depend on the switches.
 */
@Component
public class SlotReconciler {

    private static final Logger log = LoggerFactory.getLogger(SlotReconciler.class);
    public static final String JOB = "slot-reconcile";
    private static final int MAX_GROUPS_PER_TICK = 200;

    private final StatefulStore store;
    private final StatefulProperties props;
    private final StatefulHandoffService handoffs;
    private final AwsStepServices services;
    private final GroupLookup groups;
    private final JobRunner jobRunner;
    private final LeaseProperties leaseProperties;
    private final FencedTx fenced;
    private final StatefulAudit audit;
    private final AutoSpottingNotificationService notifications;
    private final StatefulGroupPauser pauser;
    private final com.xammer.cloud.service.autospotting.core.lease.LeaseService leaseRepository;
    private final StatefulDisabler disabler;
    private final Clock clock = Clock.systemUTC();

    public SlotReconciler(StatefulStore store, StatefulProperties props, StatefulHandoffService handoffs,
                          AwsStepServices services, GroupLookup groups, JobRunner jobRunner,
                          LeaseProperties leaseProperties, FencedTx fenced, StatefulAudit audit,
                          AutoSpottingNotificationService notifications, StatefulGroupPauser pauser,
                          com.xammer.cloud.service.autospotting.core.lease.LeaseService leaseRepository, StatefulDisabler disabler) {
        this.store = store;
        this.props = props;
        this.handoffs = handoffs;
        this.services = services;
        this.groups = groups;
        this.jobRunner = jobRunner;
        this.leaseProperties = leaseProperties;
        this.fenced = fenced;
        this.audit = audit;
        this.notifications = notifications;
        this.pauser = pauser;
        this.leaseRepository = leaseRepository;
        this.disabler = disabler;
    }

    /** Once at startup: resume what a crashed instance left open (design.md 9.1 "Recovery"). */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!props.enabled()) {
            return;
        }
        try {
            resumeOpen();
        } catch (RuntimeException e) {
            log.warn("stateful startup recovery failed: {}", e.toString());
        }
    }

    @Scheduled(scheduler = "spotTaskScheduler", fixedDelayString = "${autospotting.stateful.reconcile-interval-ms:300000}",
            initialDelayString = "${autospotting.stateful.reconcile-initial-delay-ms:120000}")
    public void scheduledTick() {
        if (!props.enabled()) {
            return;
        }
        jobRunner.runLeased(JOB, null, leaseProperties.reconcilerTtl(), leaseProperties.reconcilerHeartbeat(),
                Duration.ZERO, this::runOnce);
    }

    /** One pass; public for tests. */
    public void runOnce(LeaseHandle handle) {
        resumeOpen();
        int n = 0;
        for (OptIn optIn : store.optIns()) {
            if (n++ >= MAX_GROUPS_PER_TICK) {
                break;
            }
            try {
                reconcileGroup(handle, optIn);
            } catch (RuntimeException e) {
                log.warn("slot reconcile of group {} failed: {}", optIn.groupId(), e.toString());
            }
        }
        applyGroupActions();
        try {
            leaseRepository.purgeJobRows(List.of("sfh:", "sfg:"), props.leaseRowRetention());
        } catch (RuntimeException e) {
            log.debug("stateful lease row purge skipped: {}", e.toString());
        }
    }

    private void resumeOpen() {
        for (HandoffRow h : store.openHandoffs()) {
            if (!handoffs.running(h.id())) {
                handoffs.submitResume(h.id());
            }
        }
    }

    private void applyGroupActions() {
        if (props.failedHandoffGroupAction() != StatefulProperties.FailedHandoffAction.PAUSE_GROUP) {
            return;
        }
        for (HandoffRow h : store.failedWithoutGroupAction()) {
            // F-3: the failures of an operation that finished compensating were already answered by the compensation
            // (the group is back to its prior shape); pausing the group for them would stop a healthy group.
            if (store.operationFinishedCompensated(h.plannedOperationId())) {
                store.markGroupActionApplied(h.id());
                audit.write("HANDOFF_FAILURE_COMPENSATED", null, null, null, null, h.groupId(), null, null, null,
                        "{\"handoff\":\"" + h.id() + "\",\"operation\":\"" + h.plannedOperationId() + "\"}");
                continue;
            }
            StatefulGroupPauser.Outcome o = pauser.pause(h.groupId());
            if (o != StatefulGroupPauser.Outcome.NOT_YET) {
                store.markGroupActionApplied(h.id());
            }
        }
    }

    private void reconcileGroup(LeaseHandle handle, OptIn optIn) {
        SpotGroup group = groups.byId(optIn.groupId()).orElse(null);
        CloudAccount account = services.account(optIn.cloudAccountId()).orElse(null);
        if (group == null || account == null) {
            return;
        }
        String[] parts = group.getGroupKey().split("/", 2);
        AwsStatefulClient aws = services.stateful(account, parts[0], parts[1]);
        if (optIn.state() == OptInState.DISABLING) {
            disabler.advance(optIn, group); // STATEFUL_DISABLE (PD-47): the recorded intent is the DISABLING state
            return;
        }
        if (optIn.state() == OptInState.STATELESS) {
            return;
        }
        List<SlotRow> slots = store.slots(optIn.groupId());
        AutoScalingGroup asg = aws.describeGroups(DescribeAutoScalingGroupsRequest.builder()
                .autoScalingGroupNames(parts[1]).build()).autoScalingGroups().stream().findFirst().orElse(null);
        if (asg == null) {
            return;
        }
        enqueueWaiting(optIn, group, asg);
        Instant now = clock.instant();
        HandoffEnv env = null;
        for (SlotRow s : slots) {
            HandoffEnvLite lite = new HandoffEnvLite(aws, s);
            if (s.state() == SlotState.PENDING_RELEASE && lite.allAvailable()) {
                setAvailable(handle, s, now);
            }
        }
        slots = store.slots(optIn.groupId());
        assignAvailable(optIn, group, asg, slots, aws, now);
        markStranded(handle, optIn, group, slots, now);
    }

    /** Pending:Wait and Terminating:Wait instances with no handoff yet: the event was lost or is late. */
    private void enqueueWaiting(OptIn optIn, SpotGroup group, AutoScalingGroup asg) {
        for (Instance i : asg.instances()) {
            String state = i.lifecycleStateAsString();
            StatefulEvent.Kind kind;
            if ("Pending:Wait".equals(state)) {
                kind = StatefulEvent.Kind.LAUNCH_HOOK;
            } else if ("Terminating:Wait".equals(state)) {
                kind = StatefulEvent.Kind.TERMINATE_HOOK;
            } else {
                continue;
            }
            // The event path may already serve this hook under its lifecycle-token key; a second handoff would race
            // it (live test 2026-12-24: the duplicate abandoned the recipient the first one was moving to).
            Trigger trigger = kind == StatefulEvent.Kind.LAUNCH_HOOK ? Trigger.LAUNCH_HOOK : Trigger.TERMINATE_HOOK;
            if (store.hasHookHandoff(optIn.groupId(), trigger, i.instanceId())) {
                continue;
            }
            String[] parts = group.getGroupKey().split("/", 2);
            handoffs.handle(new StatefulEvent(kind, optIn.cloudAccountId(), optIn.groupId(), parts[0], parts[1],
                    i.instanceId(), kind == StatefulEvent.Kind.LAUNCH_HOOK ? StatefulEventSink.LAUNCH_HOOK_NAME
                    : StatefulEventSink.TERMINATE_HOOK_NAME, null, "reconcile", null, false));
        }
    }

    private void setAvailable(LeaseHandle handle, SlotRow s, Instant now) {
        fenced.run(handle, () -> {
            store.updateSlot(s.id(), s.version(), SlotState.AVAILABLE, null, s.ownerInstanceId(), false,
                    s.availableSince() == null ? now : s.availableSince(), now);
            audit.write("SLOT_REPAIRED", null, null, null, null, s.groupId(), null, null, null,
                    "{\"slot\":\"" + s.name() + "\",\"to\":\"AVAILABLE\"}");
        });
    }

    /** An AVAILABLE slot and an in-service instance of its AZ that owns no slot: attach it (trigger RECONCILE). */
    private void assignAvailable(OptIn optIn, SpotGroup group, AutoScalingGroup asg, List<SlotRow> slots,
                                 AwsStatefulClient aws, Instant now) {
        java.util.Set<String> owners = new java.util.HashSet<>();
        slots.stream().filter(s -> s.ownerInstanceId() != null).forEach(s -> owners.add(s.ownerInstanceId()));
        for (SlotRow s : slots) {
            if (s.state() != SlotState.AVAILABLE && s.state() != SlotState.STRANDED) {
                continue;
            }
            if (store.activeOnSlot(s.id()).isPresent()) {
                continue;
            }
            for (Instance i : asg.instances()) {
                if (!"InService".equals(i.lifecycleStateAsString()) || owners.contains(i.instanceId())
                        || !s.az().equals(i.availabilityZone())) {
                    continue;
                }
                UUID id = UUID.randomUUID();
                HandoffRow row = new HandoffRow(id, optIn.groupId(), optIn.cloudAccountId(), s.id(), Trigger.RECONCILE,
                        "CLAIM", "R", null, i.instanceId(), null, null, "reconcile", null,
                        "sfr:" + s.id() + ":" + s.generation(), HandoffStatus.QUEUED, "FORWARD", 0, null, null, null,
                        "SYSTEM", null, now.plus(props.launchHookTimeout()), now, now, null, 0L);
                if (store.insertHandoff(row)) {
                    handoffs.submit(id);
                }
                owners.add(i.instanceId());
                break;
            }
        }
    }

    private void markStranded(LeaseHandle handle, OptIn optIn, SpotGroup group, List<SlotRow> slots, Instant now) {
        for (SlotRow s : slots) {
            if (s.state() != SlotState.AVAILABLE || s.availableSince() == null
                    || s.availableSince().plus(props.strandedAfter()).isAfter(now) || s.strandedNotifiedAt() != null) {
                continue;
            }
            fenced.run(handle, () -> {
                store.updateSlot(s.id(), s.version(), SlotState.STRANDED, null, null, false, s.availableSince(), now);
                store.markStrandedNotified(s.id(), now);
                audit.write("SLOT_STRANDED", null, null, null, optIn.cloudAccountId(), s.groupId(), group.getGroupKey(), null,
                        "SLOT_STRANDED", "{\"slot\":\"" + s.name() + "\"}");
                if (group.getClientId() != null) {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("groupKey", group.getGroupKey());
                    p.put("provider", "AWS");
                    p.put("occurredAt", now.toString());
                    p.put("errorCode", "SLOT_STRANDED");
                    p.put("severity", "MEDIUM");
                    notifications.record(NotificationEvent.STATEFUL_SLOT_STRANDED, group.getClientId(), optIn.cloudAccountId(),
                            group.getId(), null, "sf_stranded:" + s.id() + ":" + s.generation(), p);
                }
            });
        }
    }

    /** Minimal volume read the reconciler needs, without a HandoffEnv (no handoff row yet). */
    private static final class HandoffEnvLite {
        private final AwsStatefulClient aws;
        private final SlotRow slot;

        HandoffEnvLite(AwsStatefulClient aws, SlotRow slot) {
            this.aws = aws;
            this.slot = slot;
        }

        boolean allAvailable() {
            var vols = aws.describeVolumesForHandoff(software.amazon.awssdk.services.ec2.model.DescribeVolumesRequest.builder()
                    .volumeIds(slot.volumeIds()).build()).volumes();
            return vols.size() == slot.volumeIds().size() && vols.stream().allMatch(v -> "available".equals(v.stateAsString()));
        }
    }
}
