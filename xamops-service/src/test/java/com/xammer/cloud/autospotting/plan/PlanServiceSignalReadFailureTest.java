package com.xammer.cloud.autospotting.plan;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.domain.autospotting.SpotPlan;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.repository.autospotting.SpotOperationRepository;
import com.xammer.cloud.repository.autospotting.SpotPlanRepository;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService;
import com.xammer.cloud.service.autospotting.core.plan.PlanService;
import com.xammer.cloud.service.autospotting.spi.EligibilityResult;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.GroupStatus;
import com.xammer.cloud.service.autospotting.spi.PlanBody;
import com.xammer.cloud.service.autospotting.spi.ProviderRegistry;
import com.xammer.cloud.service.autospotting.spi.SpotProvider;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
/**
 * D-23d-01: a failed read of a signal unrelated to the group (Cost Explorer COMMITMENT_UTILIZATION) must not
 * skip the first plan's row insert, or the plan can never be confirmed. A failed read of the group itself still does.
 */
class PlanServiceSignalReadFailureTest {
    private final SpotPlanRepository plans = mock(SpotPlanRepository.class);
    private final SpotGroupRepository groups = mock(SpotGroupRepository.class);
    private final GroupLifecycleService lifecycle = mock(GroupLifecycleService.class);
    private final SpotProvider aws = mock(SpotProvider.class);

    private PlanService service() {
        ProviderRegistry providers = mock(ProviderRegistry.class);
        when(providers.find(Provider.AWS)).thenReturn(Optional.of(aws));
        return new PlanService(plans, groups, mock(SpotOperationRepository.class), providers,
                mock(com.xammer.cloud.service.autospotting.core.plan.FeeBasisResolver.class),
                mock(com.xammer.cloud.service.autospotting.core.plan.RevertPreconditions.class),
                mock(com.xammer.cloud.service.autospotting.core.switches.SwitchService.class),
                mock(com.xammer.cloud.service.autospotting.core.switches.AutoSpottingSwitchProperties.class),
                lifecycle, Duration.ofMinutes(15));
    }

    private SpotGroup stubFirstPlan(String failedCheckId) {
        SpotGroup row = new SpotGroup();
        row.setId(UUID.randomUUID());
        row.setProvider(Provider.AWS);
        row.setState(GroupState.UNMANAGED);
        row.setGroupKey("us-east-1/web");
        when(groups.findByProviderAndCloudAccountIdAndGroupKeyAndStateNot(any(), any(), any(), any()))
                .thenReturn(Optional.empty(), Optional.of(row));
        EligibilityResult eligibility = new EligibilityResult(List.of(EligibilityResult.Check.failed(failedCheckId,
                "Could not run the check.", ErrorKind.PERMISSION)), List.of(), List.of());
        when(aws.checkEligibility(any(), any(), any(), any(), any())).thenReturn(eligibility);
        when(aws.createPlan(any(), any())).thenReturn(new PlanBody(null, null, null, null, eligibility, null,
                List.of(), null, null, null));
        GroupStatus status = mock(GroupStatus.class);
        when(status.liveFingerprint()).thenReturn("fp");
        when(aws.getStatus(any(), any())).thenReturn(status);
        return row;
    }

    private void createEnablePlan() {
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        account.setProvider("AWS");
        service().createPlan(account, null, new PlanService.CreateCommand(OperationKind.ENABLE, null,
                "us-east-1/web", "aggressive", false, "k", "h", "u", null));
    }

    @Test
    void enablePlanWithACommitmentUtilizationReadFailureInsertsTheRowAndReachesPlanned() {
        SpotGroup row = stubFirstPlan("b-CHECK_FAILED-COMMITMENT_UTILIZATION");
        createEnablePlan();
        verify(groups).insertUnmanagedIfAbsent(any(), eq("AWS"), eq(7L), any(), eq("us-east-1/web"), any(),
                eq("plan"), any());
        ArgumentCaptor<SpotPlan> saved = ArgumentCaptor.forClass(SpotPlan.class);
        verify(plans).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getGroupId()).isEqualTo(row.getId());
        ArgumentCaptor<GroupLifecycleService.TransitionRequest> move =
                ArgumentCaptor.forClass(GroupLifecycleService.TransitionRequest.class);
        verify(lifecycle).transitionUnderRowLock(eq(row), move.capture());
        assertThat(move.getValue().to()).isEqualTo(GroupState.PLANNED);
    }

    @Test
    void warningIdsComeFromTheSameEvaluationAsTheSerializedWarnings() {
        // The first read yields a warning, createPlan's second read yields none: no opaque warning id is stored.
        stubFirstPlan("b-CHECK_FAILED-COMMITMENT_UTILIZATION");
        EligibilityResult firstRead = EligibilityResult.eligible(List.of(EligibilityResult.Check.of(
                "w-COMMITMENT_UTILIZATION_UNREAD", "COMMITMENT_UTILIZATION_UNREAD", "Could not read.")), List.of());
        EligibilityResult secondRead = EligibilityResult.eligible(List.of(), List.of());
        when(aws.checkEligibility(any(), any(), any(), any(), any())).thenReturn(firstRead);
        when(aws.createPlan(any(), any())).thenReturn(new PlanBody(null, null, null, null, secondRead, null,
                List.of(), null, null, null));
        createEnablePlan();
        ArgumentCaptor<SpotPlan> saved = ArgumentCaptor.forClass(SpotPlan.class);
        verify(plans).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getWarningIds()).isEqualTo("[]");
    }

    @Test
    void anUnreadableGroupStillInsertsNoRow() {
        stubFirstPlan("b-CHECK_FAILED-GROUP_READ");
        createEnablePlan();
        verify(groups, never()).insertUnmanagedIfAbsent(any(), any(), any(), any(), any(), any(), any(), any());
        verify(lifecycle, never()).transitionUnderRowLock(any(), any());
    }
}
