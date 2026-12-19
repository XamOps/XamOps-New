package com.xammer.cloud.controller;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.VerifyAccountRequest;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.AwsAccountService;
import com.xammer.cloud.service.stack.StackDiagnosisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
/**
 * D-23d-03: every connect path records the stack's TemplateVersion. The manual verify-account form never did
 * (the read-write templates send no callback), so a current stack showed "version not recorded".
 */
class AccountManagerControllerStackVersionTest {
    private final AwsAccountService awsAccountService = mock(AwsAccountService.class);
    private final StackDiagnosisService diagnosis = mock(StackDiagnosisService.class);
    private final CloudAccountRepository repository = mock(CloudAccountRepository.class);
    private AccountManagerController controller;
    private CloudAccount connected(String version) {
        CloudAccount a = new CloudAccount("Acme", "ext-1", "read-write", mock(Client.class));
        a.setProvider("AWS");
        a.setAwsAccountId("315335024497");
        a.setStatus("CONNECTED");
        a.setStackTemplateVersion(version);
        return a;
    }
    @BeforeEach
    void setUp() {
        controller = new AccountManagerController();
        ReflectionTestUtils.setField(controller, "awsAccountService", awsAccountService);
        ReflectionTestUtils.setField(controller, "stackDiagnosisService", diagnosis);
        ReflectionTestUtils.setField(controller, "cloudAccountRepository", repository);
        doAnswer(inv -> {
            ((CloudAccount) inv.getArgument(0)).setStackTemplateVersion("rw-2026.11.2");
            return null;
        }).when(diagnosis).diagnose(any(CloudAccount.class));
    }
    @Test
    void verifyAccountReadsTheVersionFromTheStack() {
        CloudAccount account = connected(null);
        when(awsAccountService.verifyAccount(any(VerifyAccountRequest.class))).thenReturn(account);
        controller.verifyAccount(new VerifyAccountRequest(), null);
        verify(diagnosis).diagnose(account);
        assertThat(account.getStackTemplateVersion()).isEqualTo("rw-2026.11.2");
    }
    @Test
    void aCallbackWithoutAVersionReadsItFromTheStack() {
        CloudAccount account = connected(null);
        when(awsAccountService.connectViaCallback(eq("ext-1"), anyString(), anyString(), any())).thenReturn(account);
        controller.eventBridgeCallback(Map.of("externalId", "ext-1", "awsAccountId", "315335024497",
                "roleArn", "arn:aws:iam::315335024497:role/R"));
        verify(diagnosis).diagnose(account);
    }
    @Test
    void aManualReconnectReplacesAnOldStoredVersion() {
        CloudAccount account = connected("rw-2026.10.1");
        when(awsAccountService.verifyAccount(any(VerifyAccountRequest.class))).thenReturn(account);
        controller.verifyAccount(new VerifyAccountRequest(), null);
        verify(diagnosis).diagnose(account);
        assertThat(account.getStackTemplateVersion()).isEqualTo("rw-2026.11.2");
    }

    @Test
    void aCallbackWithoutAVersionReplacesAnOldStoredVersion() {
        CloudAccount account = connected("rw-2026.10.1");
        when(awsAccountService.connectViaCallback(eq("ext-1"), anyString(), anyString(), any())).thenReturn(account);
        controller.eventBridgeCallback(Map.of("externalId", "ext-1", "awsAccountId", "315335024497",
                "roleArn", "arn:aws:iam::315335024497:role/R", "templateVersion", "garbage"));
        verify(diagnosis).diagnose(account);
        assertThat(account.getStackTemplateVersion()).isEqualTo("rw-2026.11.2");
    }

    @Test
    void aForgedCallbackVersionNeverReachesTheStoredVersionOrSkipsDiagnosis() {
        // The callback is public (permitAll): a caller who knows the externalId must not be able to stamp a version.
        CloudAccount account = connected(null);
        doAnswer(inv -> {
            ((CloudAccount) inv.getArgument(0)).setStackTemplateVersion("rw-2026.10.1");
            return null;
        }).when(diagnosis).diagnose(any(CloudAccount.class));
        when(awsAccountService.connectViaCallback(eq("ext-1"), anyString(), anyString(), any())).thenReturn(account);
        controller.eventBridgeCallback(Map.of("externalId", "ext-1", "awsAccountId", "315335024497",
                "roleArn", "arn:aws:iam::315335024497:role/R", "templateVersion", "rw-9999.99.999"));
        verify(diagnosis).diagnose(account);
        assertThat(account.getStackTemplateVersion()).isEqualTo("rw-2026.10.1");
    }
    @Test
    void aCallbackCarryingTheCurrentVersionStillReadsTheStack() {
        CloudAccount account = connected("rw-2026.11.2");
        when(awsAccountService.connectViaCallback(eq("ext-1"), anyString(), anyString(), any())).thenReturn(account);
        controller.eventBridgeCallback(Map.of("externalId", "ext-1", "awsAccountId", "315335024497",
                "roleArn", "arn:aws:iam::315335024497:role/R", "templateVersion", "rw-2026.11.2"));
        verify(diagnosis).diagnose(account);
    }
    @Test
    void aReconnectToAStackWithNoVersionOutputClearsTheOldVersion() {
        CloudAccount account = connected("rw-2026.10.1");
        doAnswer(inv -> null).when(diagnosis).diagnose(any(CloudAccount.class));
        when(awsAccountService.verifyAccount(any(VerifyAccountRequest.class))).thenReturn(account);
        controller.verifyAccount(new VerifyAccountRequest(), null);
        assertThat(account.getStackTemplateVersion()).isNull();
    }
    @Test
    void aReconnectWhoseStackCannotBeReadClearsTheOldVersion() {
        CloudAccount account = connected("rw-2026.10.1");
        doAnswer(inv -> { throw new IllegalStateException("denied"); }).when(diagnosis).diagnose(any(CloudAccount.class));
        when(awsAccountService.verifyAccount(any(VerifyAccountRequest.class))).thenReturn(account);
        controller.verifyAccount(new VerifyAccountRequest(), null);
        assertThat(account.getStackTemplateVersion()).isNull();
    }
}
