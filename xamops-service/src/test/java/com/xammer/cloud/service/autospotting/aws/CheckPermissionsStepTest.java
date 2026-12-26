package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentityResolver;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import com.xammer.cloud.service.autospotting.spi.StepProgram;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.iam.model.SimulatePrincipalPolicyRequest;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Step 1 with the {@code unavailable} contract (design 5.7, OQ-41): the read-only role may not be allowed to simulate
 * the AutoSpotting role. That is a pass for an AutoSpotting-only identity and a failure for a read-write account.
 */
class CheckPermissionsStepTest {
    private static AwsConversionFixture fixture() {
        return new AwsConversionFixture(FakeAws.asg("web-asg").build(), true);
    }

    private static void simulateDenied(AwsConversionFixture f) {
        doThrow((AwsServiceException) AwsServiceException.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDenied").build()).build())
                .when(f.aws.iam).simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class));
    }

    private static void identity(AwsConversionFixture f, AutoSpottingIdentity.Kind kind) {
        AutoSpottingIdentityResolver resolver = mock(AutoSpottingIdentityResolver.class);
        when(resolver.resolve(any())).thenReturn(new AutoSpottingIdentity(kind,
                "arn:aws:iam::111122223333:role/XamOpsAutoSpottingRole", null, "as-2026.12.1",
                kind == AutoSpottingIdentity.Kind.FULL ? "rw" : "as"));
        f.services.setIdentityResolver(resolver);
    }

    @Test
    void anUnavailableCheckPassesForAnAutoSpottingOnlyIdentity() throws IOException {
        AwsConversionFixture f = fixture();
        String target = f.plan("conservative").targetJson();
        identity(f, AutoSpottingIdentity.Kind.AUTOSPOTTING_ONLY);
        simulateDenied(f);
        StepProgram p = f.library.program(f.context(OperationKind.ENABLE, target, null));
        StepOutcome out = p.at(1).execute(f.stepContext(1));
        assertThat(out).isInstanceOf(StepOutcome.Done.class);
        assertThat(((StepOutcome.Done) out).outputJson()).contains("\"unavailable\":true");
        assertThat(f.writeCalls()).isEmpty();
    }

    @Test
    void theSameDeniedSimulateFailsForAReadWriteAccount() throws IOException {
        AwsConversionFixture f = fixture();
        String target = f.plan("conservative").targetJson();
        identity(f, AutoSpottingIdentity.Kind.FULL);
        simulateDenied(f);
        StepProgram p = f.library.program(f.context(OperationKind.ENABLE, target, null));
        StepOutcome out;
        try {
            out = p.at(1).execute(f.stepContext(1));
        } catch (AwsReadException e) {
            assertThat(e.kind()).isEqualTo(ErrorKind.PERMISSION);
            return;
        }
        assertThat(out).isInstanceOfSatisfying(StepOutcome.Failed.class,
                x -> assertThat(x.kind()).isEqualTo(ErrorKind.PERMISSION));
    }

    @Test
    void anAutoSpottingOnlyIdentitySimulatesTheAutoSpottingRoleWithTheGroupScope() throws IOException {
        AwsConversionFixture f = fixture();
        String target = f.plan("conservative").targetJson();
        identity(f, AutoSpottingIdentity.Kind.AUTOSPOTTING_ONLY);
        when(f.aws.iam.simulatePrincipalPolicy(any(SimulatePrincipalPolicyRequest.class))).thenAnswer(inv -> {
            SimulatePrincipalPolicyRequest r = inv.getArgument(0);
            assertThat(r.policySourceArn()).endsWith("role/XamOpsAutoSpottingRole");
            assertThat(r.resourceArns()).allMatch(a -> a.startsWith("arn:aws:autoscaling:"));
            assertThat(r.contextEntries()).extracting("contextKeyName").contains("aws:RequestedRegion", "aws:TagKeys");
            return software.amazon.awssdk.services.iam.model.SimulatePrincipalPolicyResponse.builder()
                    .evaluationResults(r.actionNames().stream().map(a ->
                            software.amazon.awssdk.services.iam.model.EvaluationResult.builder().evalActionName(a)
                                    .evalDecision("allowed").build()).toList()).build();
        });
        StepProgram p = f.library.program(f.context(OperationKind.ENABLE, target, null));
        assertThat(p.at(1).execute(f.stepContext(1))).isInstanceOf(StepOutcome.Done.class);
    }
}
