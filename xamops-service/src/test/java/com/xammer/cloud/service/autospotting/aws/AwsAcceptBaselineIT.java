package com.xammer.cloud.service.autospotting.aws;
import com.xammer.cloud.domain.autospotting.CompensationTarget;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.service.autospotting.core.ops.OperationRecord;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.autoscaling.model.InstanceMaintenancePolicy;
import software.amazon.awssdk.services.autoscaling.model.InstancesDistribution;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplate;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateOverrides;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateSpecification;
import software.amazon.awssdk.services.autoscaling.model.MixedInstancesPolicy;
import org.mockito.Mockito;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * D-23d-05 through the whole path (PlanService, ConfirmService, OperationRunner, the AWS fake): "Accept as baseline"
 * on a PAUSED(DRIFT) group is a DB-only op. It makes no ASG write, records the live configuration as the new
 * baseline and ends the pause; and no confirmed op ever parks forever on a program that doesn't exist.
 */
@Tag("containers")
class AwsAcceptBaselineIT {
    private static final String DESIRED = "{\"shape\":\"MIXED_INSTANCES_POLICY\",\"launchTemplate\":{\"id\":\"lt-0abc\","
            + "\"version\":\"$Default\"},\"overrides\":[\"m5.large\",\"m5a.large\",\"m6i.large\"],"
            + "\"instancesDistribution\":{\"onDemandAllocationStrategy\":\"prioritized\",\"onDemandBaseCapacity\":1,"
            + "\"onDemandPercentageAboveBaseCapacity\":50,\"spotAllocationStrategy\":\"price-capacity-optimized\"},"
            + "\"capacityRebalance\":true}";

    /** DESIRED with XamOps owning the maintenance policy (100/200). */
    private static final String DESIRED_OWNED = DESIRED.substring(0, DESIRED.length() - 1)
            + ",\"instanceMaintenancePolicy\":{\"owned\":true,\"min\":100,\"max\":200}}";
    private static AutoScalingGroup converted(int pct) {
        return converted(pct, List.of("m5.large", "m5a.large", "m6i.large"));
    }
    private static AutoScalingGroup converted(int pct, List<String> types) {
        var list = new ArrayList<software.amazon.awssdk.services.autoscaling.model.Instance>();
        for (int i = 1; i <= 4; i++) {
            list.add(FakeAws.instance("i-" + i, false));
        }
        return FakeAws.asg("web-asg").launchTemplate((LaunchTemplateSpecification) null).capacityRebalance(true)
                .instances(list).tags(FakeAws.tag(AwsGroupFacts.MARKER_TAG, "marker"))
                .mixedInstancesPolicy(MixedInstancesPolicy.builder().launchTemplate(LaunchTemplate.builder()
                        .launchTemplateSpecification(LaunchTemplateSpecification.builder().launchTemplateId("lt-0abc")
                                .version("$Default").build())
                        .overrides(types.stream()
                                .map(t -> LaunchTemplateOverrides.builder().instanceType(t).build()).toList()).build())
                        .instancesDistribution(InstancesDistribution.builder().onDemandAllocationStrategy("prioritized")
                                .onDemandBaseCapacity(1).onDemandPercentageAboveBaseCapacity(pct)
                                .spotAllocationStrategy("price-capacity-optimized").build()).build()).build();
    }

    private static String col(AwsOpsHarness h, String column) {
        return h.jdbc.queryForObject("SELECT " + column + "::text FROM spot_group WHERE id = ?", String.class,
                h.f.groupId);
    }

    @Test
    void acceptAsBaselineRecordsTheLiveConfigWithoutAnAsgWriteAndEndsActive() {
        // The customer's hand edit took OnDemandPercentageAboveBase 50 -> 75; they keep it.
        try (AwsOpsHarness h = new AwsOpsHarness(converted(75), GroupState.PAUSED, "MANAGED", DESIRED, null, "DRIFT",
                GroupState.ACTIVE)) {
            h.jdbc.update("UPDATE spot_group SET drift_status = 'MATERIAL' WHERE id = ?", h.f.groupId);
            var plan = h.planThroughService(OperationKind.ACCEPT_BASELINE, null);
            UUID op = h.confirmPlan(plan.getId());
            assertThat(h.runToEnd(op)).as("op " + h.jdbc.queryForList("SELECT status || ' ' || coalesce(error_code, '')"
                    + " || ' ' || coalesce(wait_reason, '') FROM spot_operation WHERE id = ?", String.class, op))
                    .isEqualTo("SUCCEEDED");
            assertThat(h.f.updates).as("DB only: no ASG write").isEmpty();
            assertThat(h.groupState()).isEqualTo("ACTIVE");
            assertThat(col(h, "pause_reason")).isNull();
            assertThat(col(h, "drift_status")).isEqualTo("NONE");
            assertThat(h.f.json(col(h, "desired_config")).path("instancesDistribution")
                    .path("onDemandPercentageAboveBaseCapacity").asInt()).as("the live value is the baseline").isEqualTo(75);
            assertThat(col(h, "desired_config")).doesNotContain("acceptedFields");
            assertThat(col(h, "desired_fingerprint")).as("the live hash")
                    .isEqualTo(AwsFingerprint.of(AwsGroupFacts.from(FakeAws.REGION, h.f.group()), false));
            assertThat(h.count("SELECT count(*) FROM autospotting_audit WHERE group_id = ? AND event_type = 'BASELINE_ACCEPTED'"
                    + " AND before_state IS NOT NULL", h.f.groupId)).isEqualTo(1);
        }
    }

    /**
     * Review 2 (D-23d-05): in FALLBACK mode the accepted non-Spot fields (instance types, maintenance policy) go into
     * desired_config and accepted_fields too, so the later FALLBACK_EXIT returns the Spot mix without undoing them.
     */
    @Test
    void aFallbackModeAcceptKeepsEveryAcceptedFieldThroughTheNextExit() {
        // In fallback (100% On-Demand) the customer added m7i.large and set their own maintenance policy 90/120.
        AutoScalingGroup live = converted(100, List.of("m5.large", "m5a.large", "m6i.large", "m7i.large")).toBuilder()
                .instanceMaintenancePolicy(InstanceMaintenancePolicy.builder().minHealthyPercentage(90)
                        .maxHealthyPercentage(120).build()).build();
        try (AwsOpsHarness h = new AwsOpsHarness(live, GroupState.PAUSED, "FALLBACK", DESIRED_OWNED, null, "DRIFT",
                GroupState.FALLBACK)) {
            h.jdbc.update("UPDATE spot_group SET drift_status = 'MATERIAL' WHERE id = ?", h.f.groupId);
            var plan = h.planThroughService(OperationKind.ACCEPT_BASELINE, null);
            UUID op = h.confirmPlan(plan.getId());
            assertThat(h.runToEnd(op)).as("op " + h.jdbc.queryForList("SELECT status || ' ' || coalesce(error_code, '')"
                    + " || ' ' || coalesce(wait_reason, '') FROM spot_operation WHERE id = ?", String.class, op))
                    .isEqualTo("SUCCEEDED");
            assertThat(h.f.updates).as("DB only: no ASG write").isEmpty();
            assertThat(h.groupState()).isEqualTo("FALLBACK");
            assertThat(col(h, "config_mode")).isEqualTo("FALLBACK");
            assertThat(col(h, "pause_reason")).isNull();
            assertThat(col(h, "drift_status")).isEqualTo("NONE");
            var desired = h.f.json(col(h, "desired_config"));
            assertThat(desired.path("instancesDistribution").path("onDemandPercentageAboveBaseCapacity").asInt())
                    .as("the stored Spot settings are kept for the exit").isEqualTo(50);
            assertThat(desired.path("overrides").toString()).as("the accepted type list").contains("m7i.large");
            assertThat(AwsMaintenancePolicy.owns(desired)).as("the policy is the customer's now").isFalse();
            assertThat(col(h, "accepted_fields")).contains("\"overrides\"").contains("\"instanceMaintenancePolicy\"");
            // The later exit writes the Spot mix back, and neither the old type list nor XamOps' 100/200.
            UUID exit = UUID.randomUUID();
            h.store.insertQueued(OperationRecord.builder(exit, h.f.groupId, 7L, OperationKind.FALLBACK_EXIT)
                    .priorState(GroupState.FALLBACK).compensationTarget(CompensationTarget.FALLBACK)
                    .targetConfigJson(col(h, "desired_config")).requestedBy("system:fallback").build());
            h.store.claimForRun(exit);
            h.runner.runClaimed(h.lease, exit);
            assertThat(h.f.updates).as("the exit's ASG write").isNotEmpty();
            var sent = h.f.updates.get(0);
            assertThat(sent.mixedInstancesPolicy().instancesDistribution().onDemandPercentageAboveBaseCapacity())
                    .isEqualTo(50);
            if (sent.mixedInstancesPolicy().launchTemplate() != null) {
                // The request carries only fields that differ: a type list is sent only when it changes.
                assertThat(sent.mixedInstancesPolicy().launchTemplate().overrides().stream()
                        .map(o -> o.instanceType()).toList()).contains("m7i.large");
            }
            if (sent.instanceMaintenancePolicy() != null) {
                assertThat(sent.instanceMaintenancePolicy().minHealthyPercentage()).isEqualTo(90);
                assertThat(sent.instanceMaintenancePolicy().maxHealthyPercentage()).isEqualTo(120);
            }
        }
    }
    /**
     * Review 3 (D-23d-05): the baseline stores the fingerprint FINALIZE_BASELINE verified against the reviewed plan,
     * never a second read. After that step the cloud group is edited (or becomes unreadable): the op still records
     * the plan's fingerprint, so the next sweep sees the later edit as drift.
     */
    private void afterFinalize(AwsOpsHarness h, java.util.function.Supplier<DescribeAutoScalingGroupsResponse> after) {
        var before = h.f.group();
        Mockito.doAnswer(inv -> {
            boolean finalized = h.count("SELECT count(*) FROM spot_operation_step WHERE name = 'FINALIZE_BASELINE'"
                    + " AND status = 'DONE'") > 0;
            return finalized ? after.get()
                    : DescribeAutoScalingGroupsResponse.builder().autoScalingGroups(before).build();
        }).when(h.f.aws.asg).describeAutoScalingGroups(Mockito.any(DescribeAutoScalingGroupsRequest.class));
    }
    @Test
    void aCloudEditAfterFinalizationIsNotStoredAsTheAcceptedFingerprint() {
        try (AwsOpsHarness h = new AwsOpsHarness(converted(75), GroupState.PAUSED, "MANAGED", DESIRED, null, "DRIFT",
                GroupState.ACTIVE)) {
            h.jdbc.update("UPDATE spot_group SET drift_status = 'MATERIAL' WHERE id = ?", h.f.groupId);
            String planned = AwsFingerprint.of(AwsGroupFacts.from(FakeAws.REGION, h.f.group()), false);
            var plan = h.planThroughService(OperationKind.ACCEPT_BASELINE, null);
            UUID op = h.confirmPlan(plan.getId());
            afterFinalize(h, () -> DescribeAutoScalingGroupsResponse.builder().autoScalingGroups(converted(90)).build());
            assertThat(h.runToEnd(op)).isEqualTo("SUCCEEDED");
            assertThat(col(h, "desired_fingerprint")).as("the plan's fingerprint, not the later edit's").isEqualTo(planned)
                    .isNotEqualTo(AwsFingerprint.of(AwsGroupFacts.from(FakeAws.REGION, converted(90)), false));
        }
    }
    @Test
    void aFailedReadAfterFinalizationStillStoresTheVerifiedFingerprint() {
        try (AwsOpsHarness h = new AwsOpsHarness(converted(75), GroupState.PAUSED, "MANAGED", DESIRED, null, "DRIFT",
                GroupState.ACTIVE)) {
            h.jdbc.update("UPDATE spot_group SET drift_status = 'MATERIAL' WHERE id = ?", h.f.groupId);
            String planned = AwsFingerprint.of(AwsGroupFacts.from(FakeAws.REGION, h.f.group()), false);
            var plan = h.planThroughService(OperationKind.ACCEPT_BASELINE, null);
            UUID op = h.confirmPlan(plan.getId());
            afterFinalize(h, () -> {
                throw AutoScalingException.builder().message("boom").build();
            });
            assertThat(h.runToEnd(op)).isEqualTo("SUCCEEDED");
            assertThat(col(h, "desired_fingerprint")).isEqualTo(planned);
            assertThat(col(h, "drift_status")).isEqualTo("NONE");
        }
    }
    @Test
    void anOpWhoseKindHasNoProgramFailsInsteadOfWaitingForever() {
        try (AwsOpsHarness h = new AwsOpsHarness(converted(50), GroupState.ACTIVE, "MANAGED", DESIRED, null, null,
                null)) {
            UUID op = UUID.randomUUID();
            h.store.insertQueued(OperationRecord.builder(op, h.f.groupId, 7L, OperationKind.MIG_POLICY_UPDATE)
                    .priorState(GroupState.ACTIVE).compensationTarget(CompensationTarget.PRIOR_CONFIG)
                    .targetConfigJson(DESIRED).requestedBy("tester").build());
            assertThat(h.runToEnd(op)).isEqualTo("FAILED");
            assertThat(h.jdbc.queryForObject("SELECT error_code FROM spot_operation WHERE id = ?", String.class, op))
                    .isEqualTo("AS_KIND_NOT_SUPPORTED");
            assertThat(h.groupState()).isEqualTo("ACTIVE");
            assertThat(h.f.updates).isEmpty();
        }
    }
}
