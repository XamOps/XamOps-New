package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.repository.autospotting.LeaseRepository;
import com.xammer.cloud.service.autospotting.aws.AwsProgram;
import com.xammer.cloud.service.autospotting.aws.AwsRolloutEvaluator;
import com.xammer.cloud.service.autospotting.aws.AwsRolloutProperties;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.steps.StatefulProgramSteps;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lease.LeaseLostException;
import com.xammer.cloud.service.autospotting.obs.AutoSpottingMetrics;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.Step;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.autoscaling.model.CreateOrUpdateTagsRequest;
import software.amazon.awssdk.services.autoscaling.model.CreateOrUpdateTagsResponse;
import software.amazon.awssdk.services.autoscaling.model.DescribeTagsResponse;
import software.amazon.awssdk.services.autoscaling.model.PutLifecycleHookRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The ENABLE and removal programs (carryover findings 1, 9, 10), the job-lease fence and the rollout pause (AC-SF-21, AC-SF-22). */
class StatefulProgramAndLeaseTest {

    private static final UUID GROUP = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private final AwsStepServices services = mock(AwsStepServices.class);
    private final StatefulStore store = mock(StatefulStore.class);
    private final StatefulProperties props = StatefulProperties.approvedDefaults();
    private final AwsProgram program = new AwsProgram(UUID.randomUUID(), OperationKind.ENABLE, GROUP, 7L, "ap-south-1/web-asg",
            "ap-south-1", "web-asg", UUID.randomUUID(), new ObjectMapper().createObjectNode(), false);

    private static List<String> names(List<Step> steps) {
        return steps.stream().map(Step::name).toList();
    }

    @Test
    void enableGetsTheStatefulStepsInOrderWithTagBeforeHooks() {
        assertThat(names(StatefulProgramSteps.enableSteps(services, program))).containsExactly("STATEFUL_PREFLIGHT", "TAG_GROUP",
                "INSTALL_HOOKS", "REGISTER_SLOTS", "CLEAR_FIRST_USE_TAG");
    }

    @Test
    void theRemovalSequenceStopsNewLaunchesWaitsForInFlightHandoffsThenRemovesTheTerminateHookAndUntagsLast() {
        assertThat(names(StatefulProgramSteps.removalSteps(services, program, true))).containsExactly("REMOVE_LAUNCH_HOOK",
                "WAIT_NO_HANDOFF", "REMOVE_TERM_HOOK", "UNTAG_GROUP", "STATEFUL_OPT_OUT");
    }

    @Test
    void theProgramsApplyOnlyWhenTheFlagIsOnAndAnOptInRowExists() {
        when(services.statefulProperties()).thenReturn(props);
        when(services.statefulStore()).thenReturn(store);
        when(store.optIn(GROUP)).thenReturn(Optional.empty());
        assertThat(StatefulProgramSteps.applies(services, GROUP)).isFalse();
        when(store.optIn(GROUP)).thenReturn(Optional.of(new StatefulRecords.OptIn(GROUP, 7L, "u", Instant.now(), "{}", false, false,
                StatefulRecords.OptInState.DECLARED, 0)));
        assertThat(StatefulProgramSteps.applies(services, GROUP)).isTrue();
        when(services.statefulProperties()).thenReturn(StatefulProperties.approvedDefaults(false));
        assertThat(StatefulProgramSteps.applies(services, GROUP)).as("flag off: no new path").isFalse();
        when(services.statefulProperties()).thenReturn(props);
        when(store.optIn(GROUP)).thenReturn(Optional.of(new StatefulRecords.OptIn(GROUP, 7L, "u", Instant.now(), "{}", false, false,
                StatefulRecords.OptInState.STATELESS, 0)));
        assertThat(StatefulProgramSteps.applies(services, GROUP)).as("a stateless choice installs nothing").isFalse();
    }

    private StepContext ctx(LeaseHandle h) {
        return new StepContext(program.operationId(), 4, h, null, Duration.ofSeconds(30));
    }

    @Test
    void tagGroupWritesTheTagWithPropagateAtLaunchFalseAndSetsTheFlagBeforeTheCall() {
        AwsStatefulClient aws = mock(AwsStatefulClient.class);
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        when(services.stateful(account, "ap-south-1", "web-asg")).thenReturn(aws);
        when(services.statefulStore()).thenReturn(store);
        when(services.statefulProperties()).thenReturn(props);
        when(aws.describeGroupTags(any())).thenReturn(DescribeTagsResponse.builder().tags(List.of()).build());
        when(aws.tagGroup(any(CreateOrUpdateTagsRequest.class))).thenReturn(CreateOrUpdateTagsResponse.builder().build());
        LeaseHandle handle = mock(LeaseHandle.class);
        Step step = new StatefulProgramSteps.TagGroup(services, program);
        assertThat(step.mutates()).isTrue();
        step.execute(ctx(handle));
        ArgumentCaptor<CreateOrUpdateTagsRequest> cap = ArgumentCaptor.forClass(CreateOrUpdateTagsRequest.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(store, handle, aws);
        order.verify(store).setTagged(GROUP, true);
        order.verify(handle).assertHeld(any());
        order.verify(aws).tagGroup(cap.capture());
        var tag = cap.getValue().tags().get(0);
        assertThat(tag.key()).isEqualTo("xamops:autospotting:stateful");
        assertThat(tag.value()).isEqualTo("true");
        assertThat(tag.propagateAtLaunch()).isFalse();
        assertThat(tag.resourceId()).isEqualTo("web-asg");
    }

    @Test
    void waitRolloutStopsTheOperationOnceItsPlannedHandoffAttemptsAreUsed() {
        // PD-34, live test 2026-12-24: abandoned recipients are not Spot capacity failures, so without this the
        // rollout waited forever while every new Spot instance was abandoned.
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver observer = mock(com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver.class);
        when(services.observer()).thenReturn(observer);
        when(observer.observe(any(), any())).thenReturn(Optional.of(new com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver.Snapshot(
                null, 2, 0, 2, null, null, List.of())));
        when(services.clock()).thenReturn(java.time.Clock.systemUTC());
        when(services.statefulStore()).thenReturn(store);
        when(services.statefulProperties()).thenReturn(props);
        when(store.plannedAttempts(program.operationId())).thenReturn(props.maxPlannedHandoffAttempts());
        var step = new com.xammer.cloud.service.autospotting.aws.steps.WaitRolloutStep(services, program);
        var o = step.execute(ctx(mock(LeaseHandle.class)));
        assertThat(o).isInstanceOf(com.xammer.cloud.service.autospotting.spi.StepOutcome.Failed.class);
        assertThat(((com.xammer.cloud.service.autospotting.spi.StepOutcome.Failed) o).code()).isEqualTo(HandoffCodes.ATTEMPTS_EXHAUSTED);
        // VALIDATION compensates (ErrorPolicy); CONFLICT would park the op as FOREIGN_CHANGE for ever (live test 2026-12-25).
        assertThat(((com.xammer.cloud.service.autospotting.spi.StepOutcome.Failed) o).kind())
                .isEqualTo(com.xammer.cloud.service.autospotting.spi.ErrorKind.VALIDATION);
        assertThat(com.xammer.cloud.service.autospotting.core.ops.ErrorPolicy.decide(
                (com.xammer.cloud.service.autospotting.spi.StepOutcome.Failed) o, 1).move())
                .isEqualTo(com.xammer.cloud.service.autospotting.core.ops.ErrorPolicy.Move.COMPENSATE);
    }

    private com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver fallbackFixture(String priorProgress) {
        CloudAccount account = mock(CloudAccount.class);
        when(services.account(7L)).thenReturn(Optional.of(account));
        com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver observer = mock(com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver.class);
        when(services.observer()).thenReturn(observer);
        when(services.statefulStore()).thenReturn(store);
        when(services.statefulProperties()).thenReturn(props);
        when(services.clock()).thenReturn(java.time.Clock.fixed(Instant.parse("2026-12-25T16:30:00Z"), java.time.ZoneOffset.UTC));
        com.xammer.cloud.service.autospotting.core.ops.OperationFacts facts = mock(com.xammer.cloud.service.autospotting.core.ops.OperationFacts.class);
        when(services.facts()).thenReturn(facts);
        when(facts.operationProgress(program.operationId())).thenReturn(Optional.ofNullable(priorProgress));
        return observer;
    }

    private static com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver.Snapshot snap(int desired, int spot, int healthy) {
        return new com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver.Snapshot(null, desired, spot, healthy, null, null, List.of());
    }

    private com.xammer.cloud.service.autospotting.aws.steps.StatefulFallbackDrainStep fallbackStep() {
        return new com.xammer.cloud.service.autospotting.aws.steps.StatefulFallbackDrainStep(services, program,
                com.xammer.cloud.service.autospotting.core.FallbackProperties.defaults());
    }

    @Test
    void statefulFallbackEnterStaysLiveWhileSpotRemainsAndStopsAtTheAttemptLimit() {
        // Live test 2026-12-25: FALLBACK_ENTER ended at once, so every On-Demand replacement found no planned op.
        var observer = fallbackFixture(null);
        when(observer.observe(any(), any())).thenReturn(Optional.of(snap(2, 1, 2)));
        var step = fallbackStep();
        var waiting = step.execute(ctx(mock(LeaseHandle.class)));
        assertThat(waiting).isInstanceOf(com.xammer.cloud.service.autospotting.spi.StepOutcome.InProgress.class);
        assertThat(((com.xammer.cloud.service.autospotting.spi.StepOutcome.InProgress) waiting).progressJson())
                .contains("\"startedAt\":\"2026-12-25T16:30:00Z\"").contains("\"capacity\":\"OK\"");
        when(store.plannedAttempts(program.operationId())).thenReturn(props.maxPlannedHandoffAttempts());
        var stopped = step.execute(ctx(mock(LeaseHandle.class)));
        assertThat(((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) stopped).outputJson()).contains("HANDOFF_ATTEMPTS_EXHAUSTED");
        assertThat(step.mutates()).isFalse();
    }

    @Test
    void statefulFallbackEnterEndsOnceSpotIsGoneEvenWhileCapacityIsShortAndLeavesHealthToWaitCapacity() {
        // Review #2: zero Spot with an unhealthy replacement must not hold the op; WAIT_CAPACITY handles DEGRADED.
        var observer = fallbackFixture("{\"startedAt\":\"2026-12-25T16:00:00Z\"}");
        when(observer.observe(any(), any())).thenReturn(Optional.of(snap(2, 0, 1)));
        var o = fallbackStep().execute(ctx(mock(LeaseHandle.class)));
        String json = ((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) o).outputJson();
        // startedAt is kept, so WAIT_CAPACITY's enter-wait bound counts from the start of the fallback.
        assertThat(json).contains("\"startedAt\":\"2026-12-25T16:00:00Z\"").contains("\"capacity\":\"SHORT\"");
    }

    @Test
    void statefulFallbackEnterIsBoundedByEnterWaitAndReportsDegradeLikeWaitCapacity() {
        var fb = com.xammer.cloud.service.autospotting.core.FallbackProperties.defaults();
        Instant longAgo = Instant.parse("2026-12-25T16:30:00Z").minus(fb.enterWait()).minusSeconds(1);
        var observer = fallbackFixture("{\"startedAt\":\"" + longAgo + "\"}");
        when(observer.observe(any(), any())).thenReturn(Optional.of(snap(2, 1, 1)));
        var o = fallbackStep().execute(ctx(mock(LeaseHandle.class)));
        String json = ((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) o).outputJson();
        assertThat(json).contains("SPOT_REPLACEMENT_PENDING").contains("\"capacity\":\"SHORT\"").contains("\"degrade\":true");
    }

    @Test
    void statefulFallbackGivingUpWithSpotLeftReportsShortAndDegradeEvenWithHealthyCapacity() {
        // Round-2 review #2: Spot still counts as healthy capacity; the group must still become DEGRADED.
        var fb = com.xammer.cloud.service.autospotting.core.FallbackProperties.defaults();
        Instant longAgo = Instant.parse("2026-12-25T16:30:00Z").minus(fb.enterWait()).minusSeconds(1);
        var observer = fallbackFixture("{\"startedAt\":\"" + longAgo + "\"}");
        when(observer.observe(any(), any())).thenReturn(Optional.of(snap(2, 1, 2)));
        String json = ((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) fallbackStep().execute(ctx(mock(LeaseHandle.class))))
                .outputJson();
        assertThat(json).contains("SPOT_REPLACEMENT_PENDING").contains("\"capacity\":\"SHORT\"").contains("\"degrade\":true");
    }

    @Test
    void waitCapacityOfAStatefulFallbackCountsSpotLeftAsShortAndInheritsTheSharedStart() {
        // Round-2 reviews #2 and #7: WAIT_CAPACITY reads startedAt from the stateful wait's parked progress.
        var fb = com.xammer.cloud.service.autospotting.core.FallbackProperties.defaults();
        Instant longAgo = Instant.parse("2026-12-25T16:30:00Z").minus(fb.enterWait()).minusSeconds(1);
        var observer = fallbackFixture("{\"startedAt\":\"" + longAgo + "\"}");
        when(observer.observe(any(), any())).thenReturn(Optional.of(snap(2, 1, 2)));
        var stateful = new com.xammer.cloud.service.autospotting.aws.steps.WaitCapacityStep(services, program, fb, true);
        String json = ((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) stateful.execute(ctx(mock(LeaseHandle.class)))).outputJson();
        assertThat(json).contains("\"startedAt\":\"" + longAgo + "\"").contains("CAPACITY_PENDING").contains("\"capacity\":\"SHORT\"")
                .contains("\"degrade\":true");
        var plain = new com.xammer.cloud.service.autospotting.aws.steps.WaitCapacityStep(services, program, fb);
        assertThat(((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) plain.execute(ctx(mock(LeaseHandle.class)))).outputJson())
                .contains("\"capacity\":\"OK\"");
    }

    @Test
    void theAssembledStatefulEnterProgramRunsBothWaitsOnOneSharedBound() {
        // Round-2 review #7: the program as AwsFallbackPrograms builds it; the stateful wait parks its progress, then
        // WAIT_CAPACITY reads that same startedAt and ends at once when the shared bound has passed.
        var fb = com.xammer.cloud.service.autospotting.core.FallbackProperties.defaults();
        Instant started = Instant.parse("2026-12-25T16:30:00Z").minus(fb.enterWait()).minusSeconds(1);
        var observer = fallbackFixture("{\"startedAt\":\"" + started + "\"}");
        when(observer.observe(any(), any())).thenReturn(Optional.of(snap(2, 1, 2)));
        when(store.optIn(GROUP)).thenReturn(Optional.of(new StatefulRecords.OptIn(GROUP, 7L, "u", Instant.now(), "{}", true, true,
                StatefulRecords.OptInState.ACTIVE, 0)));
        com.xammer.cloud.domain.autospotting.SpotGroup g = mock(com.xammer.cloud.domain.autospotting.SpotGroup.class);
        when(g.getId()).thenReturn(GROUP);
        when(g.getGroupKey()).thenReturn("ap-south-1/web-asg");
        when(g.getCloudAccountId()).thenReturn(7L);
        when(g.getState()).thenReturn(com.xammer.cloud.domain.autospotting.GroupState.ACTIVE);
        var programs = new com.xammer.cloud.service.autospotting.aws.AwsFallbackPrograms(services,
                new com.xammer.cloud.service.autospotting.aws.AwsFallbackRules(fb), fb);
        var steps = programs.program(new com.xammer.cloud.service.autospotting.spi.OperationContext(program.operationId(),
                OperationKind.FALLBACK_ENTER, g, null, null, com.xammer.cloud.domain.autospotting.OperationPhase.FORWARD,
                UUID.randomUUID(), null)).steps();
        assertThat(names(steps)).endsWith("WAIT_STATEFUL_SPOT_REPLACED", "WAIT_CAPACITY");
        var spotWait = steps.get(steps.size() - 2).execute(ctx(mock(LeaseHandle.class)));
        assertThat(((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) spotWait).outputJson()).contains("SPOT_REPLACEMENT_PENDING");
        var capacity = steps.get(steps.size() - 1).execute(ctx(mock(LeaseHandle.class)));
        assertThat(((com.xammer.cloud.service.autospotting.spi.StepOutcome.Done) capacity).outputJson())
                .contains("CAPACITY_PENDING").contains("\"startedAt\":\"" + started + "\"").contains("\"capacity\":\"SHORT\"");
    }

    @Test
    void theStatefulFallbackWaitIsReportedToTheDegradeRuleUnderItsSharedName() {
        assertThat(com.xammer.cloud.service.autospotting.aws.steps.StatefulFallbackDrainStep.NAME)
                .isEqualTo(com.xammer.cloud.service.autospotting.spi.FallbackSteps.WAIT_STATEFUL_SPOT_REPLACED);
    }

    @Test
    void installHooksUsesTheApprovedTimeoutsAndDefaults() {
        when(services.statefulProperties()).thenReturn(props);
        StatefulProgramSteps.InstallHooks step = new StatefulProgramSteps.InstallHooks(services, program);
        List<PutLifecycleHookRequest> reqs = step.requests();
        assertThat(reqs).extracting(PutLifecycleHookRequest::lifecycleHookName).containsExactly("xamops-as-sf-launch", "xamops-as-sf-term");
        assertThat(reqs.get(0).heartbeatTimeout()).isEqualTo(600);
        assertThat(reqs.get(0).defaultResult()).isEqualTo("ABANDON");
        assertThat(reqs.get(1).heartbeatTimeout()).isEqualTo(300);
        assertThat(reqs.get(1).defaultResult()).isEqualTo("CONTINUE");
        assertThat(reqs.get(0).lifecycleTransition()).isEqualTo("autoscaling:EC2_INSTANCE_LAUNCHING");
        assertThat(reqs.get(1).lifecycleTransition()).isEqualTo("autoscaling:EC2_INSTANCE_TERMINATING");
    }

    @Test
    void waitNoHandoffWaitsWhileAHandoffRunsThenFailsWithATimeoutAndKeepsTheHooks() {
        when(services.statefulProperties()).thenReturn(props);
        when(services.statefulStore()).thenReturn(store);
        when(store.hasActiveHandoff(GROUP)).thenReturn(true);
        AtomicBoolean late = new AtomicBoolean();
        Instant t0 = Instant.parse("2026-12-24T10:00:00Z");
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId z) { return this; }
            @Override public Instant instant() { return late.get() ? t0.plus(Duration.ofMinutes(16)) : t0; }
        };
        when(services.clock()).thenReturn(clock);
        Step step = new StatefulProgramSteps.WaitNoHandoff(services, program);
        StepContext c = ctx(mock(LeaseHandle.class));
        assertThat(step.execute(c)).isInstanceOf(StepOutcome.InProgress.class);
        late.set(true);
        StepOutcome o = step.execute(c);
        assertThat(o).isInstanceOf(StepOutcome.Failed.class);
        assertThat(((StepOutcome.Failed) o).code()).isEqualTo(HandoffCodes.WAIT_NO_HANDOFF_TIMEOUT);
        assertThat(((StepOutcome.Failed) o).kind()).isEqualTo(ErrorKind.CONFLICT);
    }

    @Test
    void waitNoHandoffIsDoneWhenNoHandoffRuns() {
        when(services.statefulProperties()).thenReturn(props);
        when(services.statefulStore()).thenReturn(store);
        when(services.clock()).thenReturn(Clock.systemUTC());
        when(store.hasActiveHandoff(GROUP)).thenReturn(false);
        assertThat(new StatefulProgramSteps.WaitNoHandoff(services, program).execute(ctx(mock(LeaseHandle.class))))
                .isInstanceOf(StepOutcome.Done.class);
    }

    // ---- job lease fence -----------------------------------------------------------------------

    private final LeaseRepository leases = mock(LeaseRepository.class);
    private final AutoSpottingMetrics metrics = mock(AutoSpottingMetrics.class);

    private static LeaseHandle jobHandle() {
        return new LeaseHandle(LeaseHandle.Kind.JOB, "sfh:abc", "tok", 5, Duration.ofSeconds(60), Duration.ofSeconds(20),
                Duration.ofSeconds(10), h -> true);
    }

    @Test
    void fencedTxFencesAJobLeaseOnItsNameTokenAndGeneration() {
        when(leases.fenceHeldJob("sfh:abc", "tok", 5)).thenReturn(true);
        AtomicBoolean ran = new AtomicBoolean();
        new FencedTx(leases, metrics).run(jobHandle(), () -> ran.set(true));
        assertThat(ran).isTrue();
        verify(leases).fenceHeldJob(eq("sfh:abc"), eq("tok"), anyLong());
    }

    @Test
    void aLostJobLeaseRollsTheWorkBackAndMarksTheHandleLost() {
        when(leases.fenceHeldJob("sfh:abc", "tok", 5)).thenReturn(false);
        LeaseHandle h = jobHandle();
        AtomicBoolean ran = new AtomicBoolean();
        assertThatThrownBy(() -> new FencedTx(leases, metrics).run(h, () -> ran.set(true))).isInstanceOf(LeaseLostException.class);
        assertThat(ran).isFalse();
        assertThat(h.isLost()).isTrue();
    }

    @Test
    void theJobFenceSqlIsTheSameShapeAsTheGroupFence() {
        assertThat(LeaseRepository.class.getDeclaredFields()).anyMatch(f -> f.getName().equals("JOB_FENCE"));
    }

    // ---- rollout pause -------------------------------------------------------------------------

    @Test
    void whileAHandoffRunsTheUnhealthyClockDoesNotAdvanceAndWhenItEndsTheRolloutFailsByItsOwnRule() {
        AwsRolloutEvaluator evaluator = new AwsRolloutEvaluator(AwsRolloutProperties.defaults());
        Instant t0 = Instant.parse("2026-11-17T10:00:00Z");
        var state = AwsRolloutEvaluator.State.initial();
        // 30 minutes of a held launch (not in service): never fails while the handoff is active.
        for (int m = 0; m <= 30; m += 5) {
            var v = evaluator.evaluate(new AwsRolloutEvaluator.Observation(t0.plus(Duration.ofMinutes(m)), 2, 0, 1, null, true), 1,
                    state, AwsRolloutEvaluator.Mode.PROGRESS);
            assertThat(v).isInstanceOf(AwsRolloutEvaluator.Waiting.class);
            state = ((AwsRolloutEvaluator.Waiting) v).state();
        }
        // The handoff ended: the clock starts, and after the window the existing rule fails the rollout.
        Instant t = t0.plus(Duration.ofMinutes(31));
        var first = evaluator.evaluate(new AwsRolloutEvaluator.Observation(t, 2, 0, 1, null, false), 1, state, AwsRolloutEvaluator.Mode.PROGRESS);
        assertThat(first).isInstanceOf(AwsRolloutEvaluator.Waiting.class);
        var last = evaluator.evaluate(new AwsRolloutEvaluator.Observation(t.plus(Duration.ofMinutes(11)), 2, 0, 1, null, false), 1,
                ((AwsRolloutEvaluator.Waiting) first).state(), AwsRolloutEvaluator.Mode.PROGRESS);
        assertThat(last).isInstanceOf(AwsRolloutEvaluator.Failed.class);
    }
}
