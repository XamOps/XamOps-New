package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptInState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.autoscaling.model.DeleteLifecycleHookRequest;
import software.amazon.awssdk.services.autoscaling.model.DeleteTagsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeLifecycleHooksRequest;
import software.amazon.awssdk.services.autoscaling.model.Tag;

/**
 * {@code STATEFUL_DISABLE} (PD-47): removes data preservation from a group that stays on Spot. The recorded intent
 * is the opt-in state {@code DISABLING}; each call below is check-before-act and idempotent, so a crash repeats
 * safely. The order is the one of {@code StatefulProgramSteps}: launch hook, wait for in-flight handoffs, terminate
 * hook, group tag last, then the database rows. A group with a handoff still running is left for the next tick.
 */
@Component
public class StatefulDisabler {

    private static final Logger log = LoggerFactory.getLogger(StatefulDisabler.class);

    private final StatefulStore store;
    private final AwsStepServices services;

    public StatefulDisabler(StatefulStore store, AwsStepServices services) {
        this.store = store;
        this.services = services;
    }

    /** Advance one DISABLING group. Returns true when the opt-in is gone. */
    public boolean advance(OptIn optIn, SpotGroup group) {
        if (optIn.state() != OptInState.DISABLING) {
            return false;
        }
        CloudAccount account = services.account(optIn.cloudAccountId()).orElse(null);
        if (account == null) {
            return false;
        }
        String[] parts = group.getGroupKey().split("/", 2);
        AwsStatefulClient aws = services.stateful(account, parts[0], parts[1]);
        try {
            removeHook(aws, parts[1], StatefulEventSink.LAUNCH_HOOK_NAME);
            if (store.hasActiveHandoff(optIn.groupId())) {
                return false;
            }
            removeHook(aws, parts[1], StatefulEventSink.TERMINATE_HOOK_NAME);
            if (!aws.describeGroupTags(software.amazon.awssdk.services.autoscaling.model.DescribeTagsRequest.builder()
                    .filters(software.amazon.awssdk.services.autoscaling.model.Filter.builder().name("auto-scaling-group")
                                    .values(parts[1]).build(),
                            software.amazon.awssdk.services.autoscaling.model.Filter.builder().name("key")
                                    .values("xamops:autospotting:stateful").build()).build()).tags().isEmpty()) {
                aws.untagGroup(DeleteTagsRequest.builder().tags(Tag.builder().resourceId(parts[1])
                        .resourceType("auto-scaling-group").key("xamops:autospotting:stateful").build()).build());
            }
            store.deleteSlots(optIn.groupId());
            store.deleteOptIn(optIn.groupId());
            return true;
        } catch (RuntimeException e) {
            log.warn("STATEFUL_DISABLE of {} not finished yet: {}", group.getGroupKey(), e.toString());
            return false;
        }
    }

    private static void removeHook(AwsStatefulClient aws, String group, String hook) {
        boolean present = aws.describeLifecycleHooks(DescribeLifecycleHooksRequest.builder().autoScalingGroupName(group)
                .lifecycleHookNames(hook).build()).lifecycleHooks().stream().anyMatch(h -> hook.equals(h.lifecycleHookName()));
        if (present) {
            aws.deleteLifecycleHook(DeleteLifecycleHookRequest.builder().autoScalingGroupName(group).lifecycleHookName(hook).build());
        }
    }
}
