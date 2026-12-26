package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.service.autospotting.aws.AwsPlanReader.PermissionCheck;
import com.xammer.cloud.service.autospotting.aws.AwsPlanReader.RevertPermissions;
import com.xammer.cloud.service.autospotting.aws.AwsPlanReader.SimulationScope;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.iam.model.ContextEntry;
import software.amazon.awssdk.services.iam.model.EvaluationResult;
import software.amazon.awssdk.services.iam.model.SimulatePrincipalPolicyRequest;
import software.amazon.awssdk.services.iam.model.SimulatePrincipalPolicyResponse;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The scoped simulation (design 5.7, AC-33) and the {@code unavailable} contract (OQ-41). */
class AwsPlanReaderScopeTest {
    private static final String ROLE = "arn:aws:iam::111122223333:role/XamOpsAutoSpottingRole";
    private static final String GROUP = "arn:aws:autoscaling:eu-west-1:111122223333:autoScalingGroup:x:autoScalingGroupName/web";
    private final FakeAws aws = new FakeAws();
    private final AwsPlanReader reader = new AwsPlanReader(null);

    private static SimulationScope scope(Map<String, String> tags) {
        return new SimulationScope(GROUP, "eu-west-1", tags);
    }

    private static SimulatePrincipalPolicyResponse results(String... denied) {
        List<EvaluationResult> list = new java.util.ArrayList<>();
        for (String a : List.of("autoscaling:UpdateAutoScalingGroup", "autoscaling:CreateOrUpdateTags",
                "autoscaling:DeleteTags")) {
            boolean deny = List.of(denied).contains(a);
            list.add(EvaluationResult.builder().evalActionName(a).evalDecision(deny ? "implicitDeny" : "allowed")
                    .build());
        }
        return SimulatePrincipalPolicyResponse.builder().evaluationResults(list).build();
    }

    private static AwsServiceException http(int status) {
        return (AwsServiceException) AwsServiceException.builder().statusCode(status)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDenied").build()).build();
    }

    @Test
    void theScopedSimulateCarriesTheGroupArnAndEveryContextEntry() {
        when(aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class))).thenReturn(results());
        PermissionCheck check = reader.checkPermissions(aws.view(), ROLE, null,
                scope(Map.of("xamops:autospotting", "enabled", "eks:cluster-name", "c1", "xamops:never-touch", "x")));
        assertThat(check.missing()).isEmpty();
        assertThat(check.unavailable()).isFalse();
        ArgumentCaptor<SimulatePrincipalPolicyRequest> req = ArgumentCaptor.forClass(SimulatePrincipalPolicyRequest.class);
        verify(aws.iam).simulatePrincipalPolicy(req.capture());
        assertThat(req.getValue().resourceArns()).containsExactly(GROUP);
        Map<String, List<String>> ctx = new java.util.HashMap<>();
        for (ContextEntry e : req.getValue().contextEntries()) {
            ctx.put(e.contextKeyName(), e.contextKeyValues());
        }
        assertThat(ctx).containsEntry("aws:RequestedRegion", List.of("eu-west-1"))
                .containsEntry("autoscaling:ResourceTag/xamops:autospotting", List.of("enabled"))
                .containsEntry("aws:ResourceTag/eks:cluster-name", List.of("c1"))
                .containsEntry("aws:ResourceTag/xamops:never-touch", List.of("x"))
                .containsEntry("aws:TagKeys", List.of("xamops:autospotting:group-id", "spot-enabled"));
        assertThat(ctx).doesNotContainKey("aws:ResourceTag/karpenter.sh/discovery");
    }

    @Test
    void aNullScopeKeepsTheUnscopedRequest() {
        when(aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class))).thenReturn(results());
        reader.checkPermissions(aws.view(), ROLE, null, null);
        ArgumentCaptor<SimulatePrincipalPolicyRequest> req = ArgumentCaptor.forClass(SimulatePrincipalPolicyRequest.class);
        verify(aws.iam).simulatePrincipalPolicy(req.capture());
        assertThat(req.getValue().resourceArns()).containsExactly("*");
        assertThat(req.getValue().hasContextEntries()).isFalse();
    }

    @Test
    void deniedActionsAreReportedMissing() {
        when(aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class)))
                .thenReturn(results("autoscaling:DeleteTags"));
        PermissionCheck check = reader.checkPermissions(aws.view(), ROLE, null, scope(Map.of()));
        assertThat(check.missing()).containsExactly("autoscaling:DeleteTags");
    }

    @Test
    void aPermissionFailureIsUnavailableForAScopedIdentity() {
        when(aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class))).thenThrow(http(403));
        PermissionCheck check = reader.checkPermissions(aws.view(), ROLE, null, scope(Map.of()));
        assertThat(check.unavailable()).isTrue();
        assertThat(check.missing()).isEmpty();
    }

    @Test
    void aPermissionFailureStillThrowsForFull() {
        when(aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class))).thenThrow(http(403));
        assertThatThrownBy(() -> reader.checkPermissions(aws.view(), ROLE, null, null))
                .isInstanceOf(AwsReadException.class);
        assertThatThrownBy(() -> reader.missingPermissions(aws.view(), ROLE, null))
                .isInstanceOf(AwsReadException.class);
    }

    @Test
    void throttlingStillThrowsForBothIdentities() {
        AwsServiceException throttled = (AwsServiceException) AwsServiceException.builder().statusCode(400)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("Throttling").build()).build();
        when(aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class))).thenThrow(throttled);
        assertThatThrownBy(() -> reader.checkPermissions(aws.view(), ROLE, null, scope(Map.of())))
                .isInstanceOf(AwsReadException.class);
        assertThatThrownBy(() -> reader.checkPermissions(aws.view(), ROLE, null, null))
                .isInstanceOf(AwsReadException.class);
    }

    @Test
    void theRevertCheckIsUnavailableForAScopedIdentityAndFailedForFull() {
        when(aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class))).thenThrow(http(403));
        RevertPermissions scoped = reader.revertPermissions(aws.view(), ROLE, GROUP, null, scope(Map.of()));
        assertThat(scoped.unavailable()).isTrue();
        assertThat(scoped.checkFailed()).isFalse();
        assertThat(scoped.missing()).isEmpty();
        RevertPermissions full = reader.revertPermissions(aws.view(), ROLE, GROUP, null);
        assertThat(full.checkFailed()).isTrue();
        assertThat(full.unavailable()).isFalse();
    }
}
