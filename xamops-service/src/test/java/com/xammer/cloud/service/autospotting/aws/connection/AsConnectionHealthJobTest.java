package com.xammer.cloud.service.autospotting.aws.connection;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.config.multitenancy.TenantContext;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.autospotting.core.JobRunner;
import com.xammer.cloud.service.autospotting.core.lease.LeaseProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AsConnectionHealthJobTest {
    private final AsConnectionService service = mock(AsConnectionService.class);
    private final SchedulingEnvironmentConfig environment = mock(SchedulingEnvironmentConfig.class);

    private AsConnectionHealthJob job(boolean enabled) {
        return new AsConnectionHealthJob(service, AsConnectionServiceTest.props(enabled, "*"),
                mock(CloudAccountRepository.class), environment, mock(JobRunner.class), mock(LeaseProperties.class));
    }

    @Test
    void stillProbesExistingConnectionsWhileTheFlagIsOff() {
        when(environment.getCurrentTenantId()).thenReturn("public");
        when(service.runHealthPass(any(), anyInt())).thenReturn(2);
        assertThat(job(false).runOnce()).isEqualTo(2);
        verify(service).runHealthPass(any(), anyInt());
    }

    @Test
    void runsABoundedPassAndClearsTheTenant() {
        when(environment.getCurrentTenantId()).thenReturn("public");
        when(service.runHealthPass(any(), anyInt())).thenAnswer(inv -> {
            assertThat(TenantContext.getCurrentTenant()).isEqualTo("public");
            return 3;
        });
        assertThat(job(true).runOnce()).isEqualTo(3);
        verify(service).runHealthPass(any(), org.mockito.ArgumentMatchers.eq(AsConnectionHealthJob.BATCH));
        assertThat(TenantContext.getCurrentTenant()).isNotEqualTo("public");
    }

    @Test
    void aFailingPassIsSwallowedAndTheTenantIsStillCleared() {
        when(environment.getCurrentTenantId()).thenReturn("public");
        when(service.runHealthPass(any(), anyInt())).thenThrow(new IllegalStateException("boom"));
        assertThat(job(true).runOnce()).isZero();
        assertThat(TenantContext.getCurrentTenant()).isNotEqualTo("public");
    }

    @Test
    void theScheduledTickRunsThroughTheJobLease() {
        JobRunner runner = mock(JobRunner.class);
        LeaseProperties lease = mock(LeaseProperties.class);
        new AsConnectionHealthJob(service, AsConnectionServiceTest.props(true, "*"),
                mock(CloudAccountRepository.class), environment, runner, lease).scheduledTick();
        verify(runner).runLeased(org.mockito.ArgumentMatchers.eq(AsConnectionHealthJob.JOB), any(), any(), any(), any(),
                any(java.lang.Runnable.class));
    }
}
