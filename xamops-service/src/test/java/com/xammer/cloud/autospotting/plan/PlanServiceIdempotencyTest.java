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
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService;
import com.xammer.cloud.service.autospotting.core.plan.PlanService;
import com.xammer.cloud.service.autospotting.spi.EligibilityResult;
import com.xammer.cloud.service.autospotting.spi.GroupStatus;
import com.xammer.cloud.service.autospotting.spi.PlanBody;
import com.xammer.cloud.service.autospotting.spi.ProviderRegistry;
import com.xammer.cloud.service.autospotting.spi.SpotProvider;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UAT: a plan slower than the browser's timeout was retried with the same Idempotency-Key, lost the race on
 * ux_spot_plan_idem and came back as a bare 500. The retry now replays the stored plan, or is told 409 retryable
 * while the first request still runs. The plan path also evaluates eligibility once.
 */
class PlanServiceIdempotencyTest {
    private final SpotPlanRepository plans = mock(SpotPlanRepository.class);
    private final SpotGroupRepository groups = mock(SpotGroupRepository.class);
    private final SpotProvider aws = mock(SpotProvider.class);

    private PlanService service() {
        ProviderRegistry providers = mock(ProviderRegistry.class);
        when(providers.find(Provider.AWS)).thenReturn(Optional.of(aws));
        return new PlanService(plans, groups, mock(SpotOperationRepository.class), providers,
                mock(com.xammer.cloud.service.autospotting.core.plan.FeeBasisResolver.class),
                mock(com.xammer.cloud.service.autospotting.core.plan.RevertPreconditions.class),
                mock(com.xammer.cloud.service.autospotting.core.switches.SwitchService.class),
                mock(com.xammer.cloud.service.autospotting.core.switches.AutoSpottingSwitchProperties.class),
                mock(GroupLifecycleService.class), Duration.ofMinutes(15));
    }

    private void stubPlannableGroup(EligibilityResult inBody) {
        SpotGroup row = new SpotGroup();
        row.setId(UUID.randomUUID());
        row.setProvider(Provider.AWS);
        row.setState(GroupState.UNMANAGED);
        row.setGroupKey("ap-south-1/e2e-as-asg-u1");
        when(groups.findByProviderAndCloudAccountIdAndGroupKeyAndStateNot(any(), any(), any(), any()))
                .thenReturn(Optional.of(row));
        when(aws.checkEligibility(any(), any(), any(), any(), any()))
                .thenReturn(EligibilityResult.eligible(List.of(), List.of()));
        when(aws.createPlan(any(), any())).thenReturn(new PlanBody(null, null, null, null, inBody, null,
                List.of(), null, null, null));
        GroupStatus status = mock(GroupStatus.class);
        when(status.liveFingerprint()).thenReturn("fp");
        when(aws.getStatus(any(), any())).thenReturn(status);
    }

    private static CloudAccount account() {
        CloudAccount account = new CloudAccount();
        account.setId(108L);
        account.setProvider("AWS");
        return account;
    }

    private PlanService.CreateCommand enable(String hash) {
        return new PlanService.CreateCommand(OperationKind.ENABLE, null, "ap-south-1/e2e-as-asg-u1", "balanced",
                false, "idem-1", hash, "u", null);
    }

    private static SpotPlan stored(String hash) {
        SpotPlan p = new SpotPlan();
        p.setId(UUID.randomUUID());
        p.setIdempotencyKey("idem-1");
        p.setRequestSha256(hash);
        return p;
    }

    @Test
    void aRetryWhileTheFirstRequestStillPlansIsAnswered409RetryableAndPlansNothing() {
        stubPlannableGroup(EligibilityResult.eligible(List.of(), List.of()));
        when(plans.findByCloudAccountIdAndIdempotencyKey(108L, "idem-1")).thenReturn(Optional.empty());
        when(plans.idempotencyKeyBusy(108L, "idem-1")).thenReturn(true);

        AutoSpottingApiException e = catchThrowableOfType(AutoSpottingApiException.class,
                () -> service().createPlan(account(), null, enable("h")));

        assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.isRetryable()).isTrue();
        assertThat(e.getCode()).isEqualTo("AS_PLAN_IN_PROGRESS");
        verify(aws, never()).createPlan(any(), any());
        verify(plans, never()).saveAndFlush(any());
    }

    @Test
    void aRetryThatWinsTheLockAfterTheFirstCommittedReplaysTheStoredPlan() {
        stubPlannableGroup(EligibilityResult.eligible(List.of(), List.of()));
        SpotPlan first = stored("h");
        when(plans.findByCloudAccountIdAndIdempotencyKey(108L, "idem-1"))
                .thenReturn(Optional.empty(), Optional.of(first)); // not there at the pre-check, committed by the lock
        when(plans.idempotencyKeyBusy(108L, "idem-1")).thenReturn(false);

        SpotPlan replay = service().createPlan(account(), null, enable("h"));

        assertThat(replay).isSameAs(first);
        verify(aws, never()).createPlan(any(), any());
        verify(plans, never()).saveAndFlush(any());
    }

    @Test
    void aDuplicateKeyViolationAtInsertIsA409RetryableNotADataIntegrityViolation() {
        stubPlannableGroup(EligibilityResult.eligible(List.of(), List.of()));
        when(plans.findByCloudAccountIdAndIdempotencyKey(108L, "idem-1")).thenReturn(Optional.empty());
        when(plans.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("ux_spot_plan_idem"));

        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                () -> service().createPlan(account(), null, enable("h")));

        assertThat(thrown).isInstanceOf(AutoSpottingApiException.class);
        AutoSpottingApiException e = (AutoSpottingApiException) thrown;
        assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.isRetryable()).isTrue();
    }

    @Test
    void thePlanPathEvaluatesEligibilityOnce() {
        EligibilityResult fromPlan = EligibilityResult.eligible(List.of(), List.of());
        stubPlannableGroup(fromPlan);
        when(plans.findByCloudAccountIdAndIdempotencyKey(108L, "idem-1")).thenReturn(Optional.empty());

        service().createPlan(account(), null, enable("h"));

        // createPlan's own evaluation is the only one: no separate checkEligibility pass.
        verify(aws, never()).checkEligibility(any(), any(), any(), any(), any());
        verify(aws).createPlan(any(), any());
    }

    @Test
    void aProviderPlanWithoutEligibilityStillGetsOneSeparateEvaluation() {
        stubPlannableGroup(null);
        when(plans.findByCloudAccountIdAndIdempotencyKey(108L, "idem-1")).thenReturn(Optional.empty());

        service().createPlan(account(), null, enable("h"));

        verify(aws).checkEligibility(any(), any(), any(), any(), any());
    }
}
