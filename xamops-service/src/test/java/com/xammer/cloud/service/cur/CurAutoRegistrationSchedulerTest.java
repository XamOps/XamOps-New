package com.xammer.cloud.service.cur;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.domain.AwsBillingSource;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The 30-minute retry: who it tries, and that a refused role is left alone instead of re-queried. */
class CurAutoRegistrationSchedulerTest {

    private final CloudAccountRepository cloudAccountRepository = mock(CloudAccountRepository.class);
    private final CurAutoRegistrationService registration = mock(CurAutoRegistrationService.class);
    private final SchedulingEnvironmentConfig envConfig = mock(SchedulingEnvironmentConfig.class);

    private CurAutoRegistrationScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new CurAutoRegistrationScheduler(cloudAccountRepository, registration, envConfig);
        ReflectionTestUtils.setField(scheduler, "enabled", true);
        when(envConfig.isSchedulingEnabled()).thenReturn(true);
        when(envConfig.getCurrentTenantId()).thenReturn("default");
    }

    private static CloudAccount pending(String awsAccountId) {
        CloudAccount account = new CloudAccount("Acct " + awsAccountId, "ext", "read-only", mock(Client.class));
        account.setAwsAccountId(awsAccountId);
        account.setProvider("AWS");
        account.setStatus("CONNECTED");
        account.setRoleArn("arn:aws:iam::" + awsAccountId + ":role/XamOpsReadOnlyRole");
        account.setAwsBillingSource(AwsBillingSource.COST_EXPLORER_ONLY);
        return account;
    }

    @Test
    void refusedAccount_isNotQueriedAgain_othersStillAre() {
        CloudAccount refused = pending("428574582202");
        CloudAccount fresh = pending("111122223333");
        when(cloudAccountRepository.findByProvider("AWS")).thenReturn(List.of(refused, fresh));
        when(registration.isWaitingOnPermission(refused)).thenReturn(true);
        when(registration.isWaitingOnPermission(fresh)).thenReturn(false);

        scheduler.retryPendingRegistrations();

        verify(registration, never()).ensureRegistered(refused);
        verify(registration).ensureRegistered(fresh);
    }

    @Test
    void aRefusalDuringThePass_doesNotStopTheOtherAccounts() {
        CloudAccount first = pending("428574582202");
        CloudAccount second = pending("111122223333");
        when(cloudAccountRepository.findByProvider("AWS")).thenReturn(List.of(first, second));
        when(registration.ensureRegistered(first)).thenThrow(new IllegalStateException(
                "The connection role was refused — You are not authorized to perform: athena:StartQueryExecution"));

        scheduler.retryPendingRegistrations();

        verify(registration).ensureRegistered(second);
    }

    @Test
    void theWaitCheckFailing_skipsOnlyThatAccount() {
        CloudAccount broken = pending("428574582202");
        CloudAccount fine = pending("111122223333");
        when(cloudAccountRepository.findByProvider("AWS")).thenReturn(List.of(broken, fine));
        when(registration.isWaitingOnPermission(broken)).thenThrow(new RuntimeException("db blip"));

        scheduler.retryPendingRegistrations();

        verify(registration, never()).ensureRegistered(broken);
        verify(registration).ensureRegistered(fine);
    }

    @Test
    void accountsAlreadyOnACur_areNeitherCheckedNorTried() {
        CloudAccount onCur = pending("428574582202");
        onCur.setAwsBillingSource(AwsBillingSource.OWN_CUR);
        CloudAccount underPayer = pending("590184045281");
        underPayer.setAwsBillingSource(AwsBillingSource.XAMMER_MPA_CUR);
        when(cloudAccountRepository.findByProvider("AWS")).thenReturn(List.of(onCur, underPayer));

        scheduler.retryPendingRegistrations();

        verify(registration, never()).isWaitingOnPermission(any());
        verify(registration, never()).ensureRegistered(any());
    }

    @Test
    void disabled_doesNothing() {
        ReflectionTestUtils.setField(scheduler, "enabled", false);

        scheduler.retryPendingRegistrations();

        verify(cloudAccountRepository, never()).findByProvider(any());
    }
}
