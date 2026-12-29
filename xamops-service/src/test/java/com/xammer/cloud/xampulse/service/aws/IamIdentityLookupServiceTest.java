package com.xammer.cloud.xampulse.service.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.security.IamPrivilegeAnalyzer;
import com.xammer.cloud.service.security.PrivilegeAuditOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.iam.IamClient;
import software.amazon.awssdk.services.iam.model.AttachedPolicy;
import software.amazon.awssdk.services.iam.model.GetUserRequest;
import software.amazon.awssdk.services.iam.model.IamException;
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesResponse;
import software.amazon.awssdk.services.iam.model.ListAttachedUserPoliciesResponse;
import software.amazon.awssdk.services.iam.model.ListMfaDevicesResponse;
import software.amazon.awssdk.services.iam.model.ListRolePoliciesResponse;
import software.amazon.awssdk.services.iam.model.ListUserPoliciesResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IamIdentityLookupServiceTest {

    private AwsClientProvider aws;
    private IamClient iam;
    private IamPrivilegeAnalyzer analyzer;
    private IamIdentityLookupService service;
    private CloudAccount account;
    private final List<DashboardData.IamUserDetail> scoredUsers = new ArrayList<>();
    private final List<DashboardData.IamRoleDetail> scoredRoles = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        aws = mock(AwsClientProvider.class);
        iam = mock(IamClient.class);
        analyzer = mock(IamPrivilegeAnalyzer.class);
        account = new CloudAccount();
        account.setId(42L);
        account.setAwsAccountId("123456789012");
        account.setProvider("AWS");
        when(aws.getIamClient(account)).thenReturn(iam);
        doAnswer(a -> {
            List<DashboardData.IamAccessRisk> risks = new ArrayList<>();
            for (int i = 0; i < 15; i++) {
                risks.add(new DashboardData.IamAccessRisk("IAM-EXC-00" + i, "HIGH", "risk " + i, "why " + i, "p", List.of()));
            }
            for (DashboardData.IamUserDetail u : (List<DashboardData.IamUserDetail>) a.getArgument(1)) {
                scoredUsers.add(u);
                u.setRisks(risks);
                u.setRiskLevel("CRITICAL");
                u.setRiskScore(100);
            }
            for (DashboardData.IamRoleDetail r : (List<DashboardData.IamRoleDetail>) a.getArgument(2)) {
                scoredRoles.add(r);
                r.setRisks(risks.subList(0, 2));
                r.setRiskLevel("HIGH");
                r.setRiskScore(40);
            }
            return PrivilegeAuditOutcome.complete();
        }).when(analyzer).analyze(any(), anyList(), anyList());
        service = new IamIdentityLookupService(aws, analyzer);
    }

    private static List<AttachedPolicy> policies(int n) {
        List<AttachedPolicy> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(AttachedPolicy.builder().policyName("P" + i).policyArn("arn:aws:iam::aws:policy/P" + i).build());
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private void userCalls(int attached) {
        when(iam.listAttachedUserPolicies(any(Consumer.class)))
                .thenReturn(ListAttachedUserPoliciesResponse.builder().attachedPolicies(policies(attached)).build());
        when(iam.listUserPolicies(any(Consumer.class)))
                .thenReturn(ListUserPoliciesResponse.builder().policyNames("inline-1").build());
        when(iam.listMFADevices(any(Consumer.class))).thenReturn(ListMfaDevicesResponse.builder().build());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aUserIsDescribedFromListCallsOnlyAndCapped() {
        userCalls(25);

        Map<String, Object> out = service.describe(account, "arn:aws:iam::123456789012:user/ops/alice");

        assertThat(out).doesNotContainKey("missingData");
        assertThat(out.get("kind")).isEqualTo("USER");
        assertThat(out.get("name")).isEqualTo("alice");
        assertThat(out.get("mfaEnabled")).isEqualTo(false);
        assertThat(out.get("policyCount")).isEqualTo(26);
        assertThat((List<?>) out.get("attachedPolicies")).hasSize(IamIdentityLookupService.MAX_POLICIES);
        assertThat((List<?>) out.get("risks")).hasSize(IamIdentityLookupService.MAX_RISKS);
        assertThat(out.get("riskLevel")).isEqualTo("CRITICAL");
        assertThat(new ArrayList<Object>(((Map<?, ?>) ((List<?>) out.get("attachedPolicies")).get(0)).keySet()))
                .containsExactly("name", "arn", "type", "documentAnalyzed");
        // The last sign-in is not read, so the analyzer must not see a "never signed in" user.
        assertThat(scoredUsers.get(0).getPasswordLastUsed()).isEqualTo(IamIdentityLookupService.LAST_USED_NOT_READ);
        verify(iam, never()).getUser(any(GetUserRequest.class));
        verify(iam, never()).getUser(any(Consumer.class));
        assertPlain(out);
    }

    @Test
    void aBareUserNameIsAUser() {
        userCalls(1);
        Map<String, Object> out = service.describe(account, "alice");
        assertThat(out.get("kind")).isEqualTo("USER");
        assertThat(out.get("name")).isEqualTo("alice");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAssumedRoleIsDescribedAsItsRole() {
        when(iam.listAttachedRolePolicies(any(Consumer.class)))
                .thenReturn(ListAttachedRolePoliciesResponse.builder().attachedPolicies(policies(2)).build());
        when(iam.listRolePolicies(any(Consumer.class))).thenReturn(ListRolePoliciesResponse.builder().build());

        Map<String, Object> out = service.describe(account, "arn:aws:sts::123456789012:assumed-role/Admin/bob-session");

        assertThat(out.get("kind")).isEqualTo("ROLE");
        assertThat(out.get("name")).isEqualTo("Admin");
        assertThat(out.get("arn")).isEqualTo("arn:aws:iam::123456789012:role/Admin");
        assertThat(out).doesNotContainKey("mfaEnabled");
        assertThat(scoredRoles).extracting(DashboardData.IamRoleDetail::getRoleName).containsExactly("Admin");
        verify(iam, never()).listAttachedUserPolicies(any(Consumer.class));
        assertPlain(out);
    }

    @Test
    void aPrincipalOfAnotherAwsAccountIsRefused() {
        Map<String, Object> out = service.describe(account, "arn:aws:iam::999999999999:user/eve");

        assertThat(out.keySet().iterator().next()).isEqualTo("missingData");
        assertThat(out.get("missingData")).isEqualTo(true);
        assertThat(out.get("note").toString()).contains("another AWS account");
        verifyNoInteractions(aws, iam, analyzer);
    }

    @Test
    @SuppressWarnings("unchecked")
    void accessDeniedIsMissingData() {
        when(iam.listAttachedUserPolicies(any(Consumer.class))).thenThrow(IamException.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDenied").errorMessage("arn internal").build())
                .build());

        Map<String, Object> out = service.describe(account, "arn:aws:iam::123456789012:user/alice");

        assertThat(out.keySet().iterator().next()).isEqualTo("missingData");
        assertThat(out.get("note").toString()).contains("not allowed").doesNotContain("internal");
        verifyNoInteractions(analyzer);
    }

    @Test
    void idsRootAndNonAwsAccountsAreMissingData() {
        assertThat(service.describe(account, "AIDAABCDEFGHIJKLMNOPQ")).containsEntry("missingData", true);
        assertThat(service.describe(account, "arn:aws:iam::123456789012:root")).containsEntry("missingData", true);
        CloudAccount azure = new CloudAccount();
        azure.setProvider("Azure");
        azure.setAzureSubscriptionId("sub");
        assertThat(service.describe(azure, "alice")).containsEntry("missingData", true);
        verifyNoInteractions(aws);
    }

    /** No AWS SDK type leaves the service: only strings, numbers, booleans, lists and maps. */
    private static void assertPlain(Object v) {
        if (v == null || v instanceof String || v instanceof Number || v instanceof Boolean) return;
        if (v instanceof Map<?, ?> m) {
            m.values().forEach(IamIdentityLookupServiceTest::assertPlain);
            return;
        }
        if (v instanceof List<?> l) {
            l.forEach(IamIdentityLookupServiceTest::assertPlain);
            return;
        }
        throw new AssertionError("not a plain value: " + v.getClass());
    }
}
