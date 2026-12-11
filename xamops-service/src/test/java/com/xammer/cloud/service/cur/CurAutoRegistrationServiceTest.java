package com.xammer.cloud.service.cur;

import com.xammer.cloud.domain.AwsBillingSource;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.CurSource;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.CurSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The parts of CUR auto-registration that decide whether an account's customer gets an
 * "unauthorized API call" alarm: what counts as a role refusal, when the scheduled retry waits
 * on one, what releases the wait, and that a failure's reason survives the transaction.
 */
class CurAutoRegistrationServiceTest {

    private static final String ACCOUNT_ID = "428574582202";
    private static final String BUCKET = "xamops-cur-" + ACCOUNT_ID;

    /** Verbatim from DTPL's 409 on 2026-12-10. */
    private static final String ATHENA_REFUSAL = "You are not authorized to perform: athena:StartQueryExecution "
            + "on the resource. After your AWS administrator or you have updated your permissions, please try "
            + "again. (Service: Athena, Status Code: 400, Request ID: a9d9ee41-7500-4b66-9acc-c996a5f4acfb) "
            + "(SDK Attempt Count: 1)";

    private final CurSourceRepository curSourceRepository = mock(CurSourceRepository.class);
    private final CloudAccountRepository cloudAccountRepository = mock(CloudAccountRepository.class);
    private final CurSourceValidationService validationService = mock(CurSourceValidationService.class);
    private final CurCostDataSource curCostDataSource = mock(CurCostDataSource.class);

    private CurAutoRegistrationService service;

    @BeforeEach
    void setUp() {
        service = new CurAutoRegistrationService(curSourceRepository, cloudAccountRepository,
                validationService, curCostDataSource);
        ReflectionTestUtils.setField(service, "permissionRetryHours", 24L);
        when(curSourceRepository.save(any(CurSource.class))).thenAnswer(inv -> inv.getArgument(0));
        when(curSourceRepository.findActiveByAwsAccountId(anyString())).thenReturn(List.of());
    }

    private static CloudAccount account() {
        CloudAccount account = new CloudAccount("DTPL", "ext-1", "read-only", mock(Client.class));
        account.setAwsAccountId(ACCOUNT_ID);
        account.setAwsBillingSource(AwsBillingSource.COST_EXPLORER_ONLY);
        return account;
    }

    private static CurSource source(String status, String detail, LocalDateTime lastValidatedAt) {
        CurSource source = new CurSource();
        source.setId(7L);
        source.setOwnerAccountId(ACCOUNT_ID);
        source.setS3Bucket(BUCKET);
        source.setReportName("xamops-cur");
        source.setStatus(status);
        source.setStatusDetail(detail);
        source.setLastValidatedAt(lastValidatedAt);
        return source;
    }

    private void conventional(CurSource source) {
        when(curSourceRepository.findByS3BucketAndReportName(BUCKET, "xamops-cur"))
                .thenReturn(Optional.ofNullable(source));
    }

    // ---------------- what counts as a refusal ----------------

    @ParameterizedTest
    @ValueSource(strings = {
            ATHENA_REFUSAL,
            "Athena query 1234 FAILED: AccessDeniedException: User: arn:aws:sts::1:assumed-role/XamOpsReadOnlyRole/s "
                    + "is not authorized to perform: glue:CreateDatabase on resource",
            "Access Denied (Service: S3, Status Code: 403, Request ID: X)",
            "Athena query 1234 FAILED: Access denied when writing output to url: s3://xamops-cur-1/xamops-athena-results/",
            "User is not authorized to perform: kms:Decrypt",
            "Athena query 1 FAILED: Insufficient Lake Formation permission(s) on xamops_cur",
            "software.amazon.awssdk.services.s3.model.S3Exception: AccessDenied",
    })
    void isPermissionDenial_recognisesEveryServiceValidationTouches(String detail) {
        assertThat(CurAutoRegistrationService.isPermissionDenial(detail)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "No billing period folders found under s3://xamops-cur-1/cur/xamops-cur",
            "No readable Manifest.json in 20261201-20270101",
            "Athena query 1 exceeded 120s",
            "The specified bucket does not exist",
            "",
    })
    void isPermissionDenial_ignoresAReportThatIsNotDeliveredYet(String detail) {
        assertThat(CurAutoRegistrationService.isPermissionDenial(detail)).isFalse();
    }

    @Test
    void isPermissionDenial_null_isNotADenial() {
        assertThat(CurAutoRegistrationService.isPermissionDenial(null)).isFalse();
    }

    // ---------------- the scheduled retry's wait ----------------

    @Test
    void waits_afterARecentRefusal() {
        conventional(source("FAILED", ATHENA_REFUSAL, LocalDateTime.now().minusMinutes(30)));
        assertThat(service.isWaitingOnPermission(account())).isTrue();
    }

    @Test
    void retries_onceTheWaitHasPassed() {
        conventional(source("FAILED", ATHENA_REFUSAL, LocalDateTime.now().minusHours(25)));
        assertThat(service.isWaitingOnPermission(account())).isFalse();
    }

    @Test
    void waitLength_followsConfiguration() {
        ReflectionTestUtils.setField(service, "permissionRetryHours", 1L);
        conventional(source("FAILED", ATHENA_REFUSAL, LocalDateTime.now().minusMinutes(90)));
        assertThat(service.isWaitingOnPermission(account())).isFalse();
    }

    @Test
    void retries_aReportThatWasNotDeliveredYet() {
        // Time does fix this one, and listing an empty bucket raises no alarm.
        conventional(source("FAILED", "No billing period folders found under s3://" + BUCKET + "/cur/xamops-cur",
                LocalDateTime.now().minusMinutes(5)));
        assertThat(service.isWaitingOnPermission(account())).isFalse();
    }

    @Test
    void retries_whenTheWaitWasReleased() {
        conventional(source("FAILED", ATHENA_REFUSAL, null));
        assertThat(service.isWaitingOnPermission(account())).isFalse();
    }

    @Test
    void retries_whenThereIsNoSourceYet() {
        conventional(null);
        assertThat(service.isWaitingOnPermission(account())).isFalse();
    }

    @Test
    void doesNotWait_onAnActiveSource() {
        conventional(source("ACTIVE", null, LocalDateTime.now()));
        assertThat(service.isWaitingOnPermission(account())).isFalse();
    }

    @Test
    void doesNotWait_forAnAccountWithNoAwsId() {
        CloudAccount account = account();
        account.setAwsAccountId(null);
        assertThat(service.isWaitingOnPermission(account)).isFalse();
        verify(curSourceRepository, never()).findByS3BucketAndReportName(anyString(), anyString());
    }

    // ---------------- releasing the wait ----------------

    @Test
    void clearPermissionWait_releasesARefusal_keepingItsReason() {
        CurSource refused = source("FAILED", ATHENA_REFUSAL, LocalDateTime.now().minusMinutes(10));
        conventional(refused);

        service.clearPermissionWait(account());

        assertThat(refused.getLastValidatedAt()).isNull();
        assertThat(refused.getStatus()).isEqualTo("FAILED");
        assertThat(refused.getStatusDetail()).isEqualTo(ATHENA_REFUSAL);
        verify(curSourceRepository).save(refused);
        assertThat(service.isWaitingOnPermission(account())).isFalse();
    }

    @Test
    void clearPermissionWait_leavesOtherFailuresAndActiveSourcesAlone() {
        CurSource notDelivered = source("FAILED", "No readable Manifest.json in x", LocalDateTime.now());
        conventional(notDelivered);
        service.clearPermissionWait(account());
        assertThat(notDelivered.getLastValidatedAt()).isNotNull();

        CurSource active = source("ACTIVE", null, LocalDateTime.now());
        conventional(active);
        service.clearPermissionWait(account());
        assertThat(active.getLastValidatedAt()).isNotNull();

        verify(curSourceRepository, never()).save(any(CurSource.class));
    }

    @Test
    void clearPermissionWait_noSource_isANoOp() {
        conventional(null);
        service.clearPermissionWait(account());
        verify(curSourceRepository, never()).save(any(CurSource.class));
    }

    // ---------------- a failure's reason survives ----------------

    @Test
    void ensureRegistered_doesNotRollBackTheFailedSourceItThrowsFor() throws NoSuchMethodException {
        Transactional tx = CurAutoRegistrationService.class
                .getMethod("ensureRegistered", CloudAccount.class).getAnnotation(Transactional.class);
        assertThat(tx).isNotNull();
        assertThat(tx.noRollbackFor()).contains(IllegalStateException.class);
    }

    @Test
    void ensureRegistered_refusal_namesTheRoleAndTheFix_notAMissingReport() {
        CurSource refused = source("FAILED", ATHENA_REFUSAL, LocalDateTime.now());
        conventional(refused);
        when(validationService.validate(eq(refused), any(CloudAccount.class))).thenReturn(refused);

        assertThatThrownBy(() -> service.ensureRegistered(account()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("connection role was refused")
                .hasMessageContaining("athena:StartQueryExecution")
                .hasMessageContaining("Update stack")
                .hasMessageNotContaining("No Cost and Usage Report found");
    }

    @Test
    void ensureRegistered_reportNotDelivered_keepsTheNotFoundMessage() {
        CurSource empty = source("FAILED", "No billing period folders found under s3://" + BUCKET + "/cur/xamops-cur",
                LocalDateTime.now());
        conventional(empty);
        when(validationService.validate(eq(empty), any(CloudAccount.class))).thenReturn(empty);

        assertThatThrownBy(() -> service.ensureRegistered(account()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No Cost and Usage Report found");
    }

    @Test
    void ensureRegistered_adoptsTheRetainedSource_insteadOfCreatingAnother() {
        CurSource retained = source("FAILED", ATHENA_REFUSAL, null);
        conventional(retained);
        CurSource nowActive = source("ACTIVE", null, LocalDateTime.now());
        when(validationService.validate(eq(retained), any(CloudAccount.class))).thenReturn(nowActive);
        CloudAccount account = account();

        CurSource result = service.ensureRegistered(account);

        assertThat(result).isSameAs(nowActive);
        assertThat(account.getCurSource()).isSameAs(nowActive);
        assertThat(account.getAwsBillingSource()).isEqualTo(AwsBillingSource.OWN_CUR);
        // Only the account is saved; no second source row is created for the same report.
        verify(curSourceRepository, never()).save(any(CurSource.class));
        verify(cloudAccountRepository).save(account);
    }
}
