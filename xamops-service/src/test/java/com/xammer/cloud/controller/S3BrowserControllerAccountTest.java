package com.xammer.cloud.controller;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.AwsClientProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import software.amazon.awssdk.services.sts.StsClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * MO-TR-2 / MO-TR-13: the MediaOps S3 picker must only reach S3 for an AWS account the caller
 * holds. /browse, /files and /presign checked no provider, and presign fell back to XamOps' own
 * credentials; a duplicated id made the single-result lookup throw.
 */
class S3BrowserControllerAccountTest {

    private static final String SUB = "4d5d91d7-1399-4ba0-aab0-e727a408c1ee";
    private static final String AWS_ID = "123456789012";

    private CloudAccountRepository repo;
    private AwsClientProvider aws;
    private CloudAccountAccessService access;
    private S3BrowserController controller;
    private final ClientUserDetails user = mock(ClientUserDetails.class);

    @BeforeEach
    void setUp() {
        repo = mock(CloudAccountRepository.class);
        aws = mock(AwsClientProvider.class);
        access = mock(CloudAccountAccessService.class);
        controller = new S3BrowserController(repo, aws, mock(StsClient.class), access);
        when(repo.findByAwsAccountId(any())).thenReturn(List.of());
        when(repo.findAllByGcpProjectId(any())).thenReturn(List.of());
        when(repo.findAllByAzureSubscriptionId(any())).thenReturn(List.of());
    }

    private static CloudAccount account(String provider, String roleArn) {
        CloudAccount a = new CloudAccount();
        a.setProvider(provider);
        a.setRoleArn(roleArn);
        return a;
    }

    @Test
    void azureSubscriptionIsRefusedOnEveryRouteWithoutTouchingS3() {
        CloudAccount az = account("Azure", null);
        when(repo.findAllByAzureSubscriptionId(SUB)).thenReturn(List.of(az));
        when(access.canAccess(user, az)).thenReturn(true);

        assertThat(controller.browse(SUB, "b", "", user).getStatusCode().value()).isEqualTo(400);
        assertThat(controller.listFiles(SUB, "b", "", user).getStatusCode().value()).isEqualTo(400);
        assertThat(controller.presign(Map.of("accountId", SUB, "bucket", "b", "key", "k"), user)
                .getStatusCode().value()).isEqualTo(400);
        assertThat(controller.listBuckets(SUB, user).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(aws);
    }

    @Test
    void anotherTenantsAccountIsNotFound() {
        CloudAccount theirs = account("AWS", "arn:aws:iam::123456789012:role/x");
        when(repo.findByAwsAccountId(AWS_ID)).thenReturn(List.of(theirs));
        when(access.canAccess(user, theirs)).thenReturn(false);

        ResponseEntity<?> r = controller.browse(AWS_ID, "b", "", user);
        assertThat(r.getStatusCode().value()).isEqualTo(404);
        verifyNoInteractions(aws);
    }

    @Test
    void presignRefusesAnAccountWithNoRoleInsteadOfUsingHostCredentials() {
        CloudAccount noRole = account("AWS", null);
        when(repo.findByAwsAccountId(AWS_ID)).thenReturn(List.of(noRole));
        when(access.canAccess(eq(user), any())).thenReturn(true);

        ResponseEntity<?> r = controller.presign(
                Map.of("accountId", AWS_ID, "bucket", "b", "key", "k", "region", "ap-south-1"), user);
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat(String.valueOf(r.getBody())).contains("no IAM role");
    }
}
