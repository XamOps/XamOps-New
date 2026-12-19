package com.xammer.cloud.service.autospotting.aws;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.repository.autospotting.ReconcilerStore;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.repository.autospotting.SpotOperationRepository;
import com.xammer.cloud.service.autospotting.core.lease.LeaseService;
import com.xammer.cloud.service.autospotting.core.ops.PreemptionService;
import com.xammer.cloud.service.autospotting.core.reconcile.DriftClassifier;
import com.xammer.cloud.service.autospotting.core.reconcile.FallbackEnqueuer;
import com.xammer.cloud.service.autospotting.core.reconcile.GoneDetector;
import com.xammer.cloud.service.autospotting.core.reconcile.HealthPass;
import com.xammer.cloud.service.autospotting.core.reconcile.SpotReconciler;
import com.xammer.cloud.service.autospotting.core.reconcile.SweepOrder;
import com.xammer.cloud.service.autospotting.core.reconcile.SwitchPauseApplier;
import com.xammer.cloud.service.autospotting.obs.AutoSpottingMetrics;
import com.xammer.cloud.service.autospotting.spi.ProviderRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.autoscaling.model.Activity;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.autoscaling.model.DescribeScalingActivitiesRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeScalingActivitiesResponse;
import software.amazon.awssdk.services.autoscaling.model.InstancesDistribution;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplate;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateOverrides;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateSpecification;
import software.amazon.awssdk.services.autoscaling.model.MixedInstancesPolicy;
import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
/**
 * D-23d-02 on real PostgreSQL with the production reconciler: a customer's hand edit of a managed field pauses the
 * group for DRIFT, and a Spot shortage that would normally trigger FALLBACK_ENTER lands in the same sweep. No fallback
 * runs for a PAUSED(DRIFT) group (design-core 2.1, design-aws 6.3), so no ASG write follows and the state stays.
 */
@Tag("containers")
class AwsDriftFallbackSweepIT {
    private static final String DESIRED = "{\"shape\":\"MIXED_INSTANCES_POLICY\",\"launchTemplate\":{\"id\":\"lt-0abc\","
            + "\"version\":\"$Default\"},\"overrides\":[\"m5.large\",\"m5a.large\",\"m6i.large\"],"
            + "\"instancesDistribution\":{\"onDemandAllocationStrategy\":\"prioritized\",\"onDemandBaseCapacity\":1,"
            + "\"onDemandPercentageAboveBaseCapacity\":50,\"spotAllocationStrategy\":\"price-capacity-optimized\"},"
            + "\"capacityRebalance\":true}";

    private static AutoScalingGroup converted(int pct, int instances) {
        var list = new ArrayList<software.amazon.awssdk.services.autoscaling.model.Instance>();
        for (int i = 1; i <= instances; i++) {
            list.add(FakeAws.instance("i-" + i, false));
        }
        return FakeAws.asg("web-asg").launchTemplate((LaunchTemplateSpecification) null).capacityRebalance(true)
                .desiredCapacity(5).maxSize(8).instances(list)
                .tags(FakeAws.tag(AwsGroupFacts.MARKER_TAG, "marker"))
                .mixedInstancesPolicy(MixedInstancesPolicy.builder().launchTemplate(LaunchTemplate.builder()
                        .launchTemplateSpecification(LaunchTemplateSpecification.builder().launchTemplateId("lt-0abc")
                                .version("$Default").build())
                        .overrides(List.of("m5.large", "m5a.large", "m6i.large").stream()
                                .map(t -> LaunchTemplateOverrides.builder().instanceType(t).build()).toList()).build())
                        .instancesDistribution(InstancesDistribution.builder().onDemandAllocationStrategy("prioritized")
                                .onDemandBaseCapacity(1).onDemandPercentageAboveBaseCapacity(pct)
                                .spotAllocationStrategy("price-capacity-optimized").build()).build()).build();
    }

    private static void spotShortage(AwsOpsHarness h) {
        doAnswer(inv -> {
            Instant now = h.f.clock.instant();
            Activity[] acts = new Activity[3];
            for (int i = 0; i < 3; i++) {
                acts[i] = Activity.builder().activityId("fail-" + i).statusCode("Failed")
                        .description("Launching a new EC2 instance").startTime(now.minusSeconds(60L * (i + 1)))
                        .statusMessage("There is no Spot capacity available that matches your request.").build();
            }
            return DescribeScalingActivitiesResponse.builder().activities(acts).build();
        }).when(h.f.aws.asg).describeScalingActivities(any(DescribeScalingActivitiesRequest.class));
    }

    private static SpotReconciler realSweep(AwsOpsHarness h) {
        var c = h.ctx;
        var metrics = c.getBean(AutoSpottingMetrics.class);
        var store = new ReconcilerStore(c.getBean(DataSource.class));
        var healthPass = new HealthPass(c.getBean(SpotOperationRepository.class), c.getBean(PreemptionService.class),
                store, metrics, c.getBean(FallbackEnqueuer.class));
        var lifecycle = c.getBean(com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService.class);
        return new SpotReconciler(new ProviderRegistry(List.of(h.provider)), c.getBean(SpotGroupRepository.class),
                c.getBean(SpotOperationRepository.class),
                c.getBean(com.xammer.cloud.repository.autospotting.SpotPlanRepository.class),
                new SweepOrder(store, 200), store,
                c.getBean(com.xammer.cloud.service.autospotting.core.switches.SwitchService.class),
                new SwitchPauseApplier(
                        c.getBean(com.xammer.cloud.repository.autospotting.AutoSpottingSwitchRepository.class), lifecycle),
                new DriftClassifier(), new GoneDetector(), healthPass, lifecycle, c.getBean(LeaseService.class),
                c.getBean(com.xammer.cloud.service.autospotting.core.lease.LeaseRegistry.class), null,
                c.getBean(com.xammer.cloud.service.autospotting.core.lease.LeaseProperties.class), metrics,
                Duration.ofHours(2));
    }

    @Test
    void aDriftPauseAndAFallbackTriggerInOneSweepWriteNothingAndKeepPausedDrift() {
        try (AwsOpsHarness h = new AwsOpsHarness(converted(50, 4), GroupState.ACTIVE, "MANAGED", DESIRED, null, null,
                null)) {
            String owned = AwsFingerprint.of(AwsGroupFacts.from(FakeAws.REGION, h.f.group()), false);
            h.jdbc.update("UPDATE spot_group SET desired_fingerprint = ? WHERE id = ?", owned, h.f.groupId);
            // The customer's hand edit of OnDemandPercentageAboveBase, and the Spot shortage in the same sweep.
            h.f.replaceGroup(converted(75, 4));
            spotShortage(h);
            h.ctx.getBean(LeaseService.class).releaseGroup(h.lease);
            SpotReconciler sweeper = realSweep(h);
            sweeper.sweepProvider(Provider.AWS);
            sweeper.sweepProvider(Provider.AWS); // the shortage is acted on across two sweeps (10 minutes)
            SpotGroup row = h.ctx.getBean(SpotGroupRepository.class).findById(h.f.groupId).orElseThrow();
            assertThat(row.getState()).isEqualTo(GroupState.PAUSED);
            assertThat(row.getPauseReason().name()).isEqualTo("DRIFT");
            assertThat(h.count("SELECT count(*) FROM spot_operation WHERE group_id = ?", h.f.groupId))
                    .as("no fallback op was queued").isZero();
            assertThat(h.f.updates).as("no ASG write").isEmpty();
            assertThat(h.f.group().mixedInstancesPolicy().instancesDistribution().onDemandPercentageAboveBaseCapacity())
                    .as("the customer's value stands").isEqualTo(75);
        }
    }

    @Test
    void aFallbackEnterQueuedBeforeTheDriftPauseIsCancelledAtStartWithNoWrite() {
        try (AwsOpsHarness h = new AwsOpsHarness(converted(75, 4), GroupState.PAUSED, "MANAGED", DESIRED,
                OperationKind.FALLBACK_ENTER, "DRIFT", GroupState.ACTIVE)) {
            h.runner.runClaimed(h.lease, h.f.opId);
            assertThat(h.opStatus()).isEqualTo("CANCELLED");
            assertThat(h.groupState()).isEqualTo("PAUSED");
            assertThat(h.f.updates).as("no ASG write").isEmpty();
        }
    }

    /** A FALLBACK_EXIT queued while the group was in FALLBACK is cancelled at start once the row has left FALLBACK. */
    @Test
    void aFallbackExitQueuedBeforeTheGroupLeftFallbackIsCancelledAtStartWithNoWrite() {
        try (AwsOpsHarness h = new AwsOpsHarness(converted(75, 4), GroupState.PAUSED, "MANAGED", DESIRED,
                OperationKind.FALLBACK_EXIT, "DRIFT", GroupState.FALLBACK)) {
            h.runner.runClaimed(h.lease, h.f.opId);
            assertThat(h.opStatus()).isEqualTo("CANCELLED");
            assertThat(h.groupState()).isEqualTo("PAUSED");
            assertThat(h.f.updates).as("no ASG write").isEmpty();
        }
    }

    /** enqueueExit decides on the row as it is now: a stale FALLBACK copy of a group that has left it queues nothing. */
    @Test
    void aStaleFallbackCopyDoesNotEnqueueAnExitForAGroupThatLeftFallback() {
        try (AwsOpsHarness h = new AwsOpsHarness(converted(75, 4), GroupState.PAUSED, "MANAGED", DESIRED, null,
                "DRIFT", GroupState.FALLBACK)) {
            SpotGroup stale = h.ctx.getBean(SpotGroupRepository.class).findById(h.f.groupId).orElseThrow();
            stale.setState(GroupState.FALLBACK);
            stale.setConfigMode(com.xammer.cloud.domain.autospotting.ConfigMode.FALLBACK);
            stale.setStateChangedAt(h.f.clock.instant().minus(Duration.ofDays(1)));
            var result = h.ctx.getBean(FallbackEnqueuer.class).enqueueExit(stale, h.f.clock.instant());
            assertThat(result).isEqualTo(FallbackEnqueuer.Result.NOT_ELIGIBLE);
            assertThat(h.count("SELECT count(*) FROM spot_operation WHERE group_id = ?", h.f.groupId))
                    .as("no exit op was queued").isZero();
            assertThat(h.f.updates).as("no ASG write").isEmpty();
        }
    }
}
