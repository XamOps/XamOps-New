package com.xammer.cloud.service.autospotting.aws;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.OperationKind;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.autoscaling.model.InstancesDistribution;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplate;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateOverrides;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateSpecification;
import software.amazon.awssdk.services.autoscaling.model.MixedInstancesPolicy;
import software.amazon.awssdk.services.autoscaling.model.UpdateAutoScalingGroupRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * D-23d-04 through the whole path (the real provider's plan, ConfirmService, OperationRunner and the AWS fake): the
 * UI's "Re-apply" on a PAUSED(DRIFT) group targets the stored configuration of its config_mode, writes it to the
 * ASG, and ends in that mode's state with the pause and the drift cleared.
 */
@Tag("containers")
class AwsDriftReapplyIT {
    private static final String DESIRED = "{\"shape\":\"MIXED_INSTANCES_POLICY\",\"launchTemplate\":{\"id\":\"lt-0abc\","
            + "\"version\":\"$Default\"},\"overrides\":[\"m5.large\",\"m5a.large\",\"m6i.large\"],"
            + "\"instancesDistribution\":{\"onDemandAllocationStrategy\":\"prioritized\",\"onDemandBaseCapacity\":1,"
            + "\"onDemandPercentageAboveBaseCapacity\":50,\"spotAllocationStrategy\":\"price-capacity-optimized\"},"
            + "\"capacityRebalance\":true}";

    private static AutoScalingGroup converted(int pct) {
        var list = new ArrayList<software.amazon.awssdk.services.autoscaling.model.Instance>();
        for (int i = 1; i <= 4; i++) {
            list.add(FakeAws.instance("i-" + i, false));
        }
        return FakeAws.asg("web-asg").launchTemplate((LaunchTemplateSpecification) null).capacityRebalance(true)
                .instances(list).tags(FakeAws.tag(AwsGroupFacts.MARKER_TAG, "marker"))
                .mixedInstancesPolicy(MixedInstancesPolicy.builder().launchTemplate(LaunchTemplate.builder()
                        .launchTemplateSpecification(LaunchTemplateSpecification.builder().launchTemplateId("lt-0abc")
                                .version("$Default").build())
                        .overrides(List.of("m5.large", "m5a.large", "m6i.large").stream()
                                .map(t -> LaunchTemplateOverrides.builder().instanceType(t).build()).toList()).build())
                        .instancesDistribution(InstancesDistribution.builder().onDemandAllocationStrategy("prioritized")
                                .onDemandBaseCapacity(1).onDemandPercentageAboveBaseCapacity(pct)
                                .spotAllocationStrategy("price-capacity-optimized").build()).build()).build();
    }

    /** The plan the UI's "Re-apply" makes through PlanService ({kind, groupId}, no profile), then confirmed. */
    private static UUID reapplyAndConfirm(AwsOpsHarness h) {
        var plan = h.planThroughService(OperationKind.CONFIG_APPLY, null);
        return h.confirmPlan(plan.getId());
    }

    private static Integer sentPct(UpdateAutoScalingGroupRequest r) {
        return r.mixedInstancesPolicy() == null || r.mixedInstancesPolicy().instancesDistribution() == null ? null
                : r.mixedInstancesPolicy().instancesDistribution().onDemandPercentageAboveBaseCapacity();
    }

    private static String col(AwsOpsHarness h, String column) {
        return h.jdbc.queryForObject("SELECT " + column + "::text FROM spot_group WHERE id = ?", String.class,
                h.f.groupId);
    }

    @Test
    void aFallbackModeReapplyWritesTheFallbackConfigAndEndsInFallback() {
        // The customer's hand edit took OnDemandPercentageAboveBase 100 -> 50 on a group in fallback.
        try (AwsOpsHarness h = new AwsOpsHarness(converted(50), GroupState.PAUSED, "FALLBACK", DESIRED, null, "DRIFT",
                GroupState.FALLBACK)) {
            h.jdbc.update("UPDATE spot_group SET drift_status = 'MATERIAL' WHERE id = ?", h.f.groupId);
            UUID op = reapplyAndConfirm(h);
            assertThat(h.runToEnd(op)).as("op error " + h.jdbc.queryForList("SELECT error_code || ' ' || coalesce(error_message, '') FROM spot_operation WHERE id = ?", String.class, op)).isEqualTo("SUCCEEDED");
            assertThat(h.f.updates.stream().map(AwsDriftReapplyIT::sentPct).filter(p -> p != null).toList())
                    .as("the ASG write").containsExactly(100);
            assertThat(h.groupState()).isEqualTo("FALLBACK");
            assertThat(col(h, "config_mode")).isEqualTo("FALLBACK");
            assertThat(col(h, "pause_reason")).isNull();
            assertThat(col(h, "paused_from_state")).isNull();
            assertThat(col(h, "drift_status")).isEqualTo("NONE");
            assertThat(col(h, "fallback_fingerprint")).as("the live hash is the fallback baseline")
                    .isEqualTo(AwsFingerprint.of(AwsGroupFacts.from(FakeAws.REGION, h.f.group())));
            assertThat(col(h, "desired_config")).as("the managed target is kept for the exit").contains("\"onDemandPercentageAboveBaseCapacity\": 50");
        }
    }

    @Test
    void aManagedModeReapplyWritesDesiredConfigAndEndsActive() {
        // The customer's hand edit took OnDemandPercentageAboveBase 50 -> 100 on a managed group.
        try (AwsOpsHarness h = new AwsOpsHarness(converted(100), GroupState.PAUSED, "MANAGED", DESIRED, null, "DRIFT",
                GroupState.ACTIVE)) {
            h.jdbc.update("UPDATE spot_group SET drift_status = 'MATERIAL' WHERE id = ?", h.f.groupId);
            h.f.spotInstances.add("i-4");
            UUID op = reapplyAndConfirm(h);
            assertThat(h.runToEnd(op)).as("op error " + h.jdbc.queryForList("SELECT error_code || ' ' || coalesce(error_message, '') FROM spot_operation WHERE id = ?", String.class, op)).isEqualTo("SUCCEEDED");
            assertThat(h.f.updates.stream().map(AwsDriftReapplyIT::sentPct).filter(p -> p != null).toList())
                    .as("the ASG write").containsExactly(50);
            assertThat(h.groupState()).isEqualTo("ACTIVE");
            assertThat(col(h, "pause_reason")).isNull();
            assertThat(col(h, "drift_status")).isEqualTo("NONE");
        }
    }
}
