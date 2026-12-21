package com.xammer.cloud.onboarding;

import com.xammer.cloud.onboarding.CfnTemplate.Statement;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xammer.cloud.onboarding.CfnTemplate.asMap;
import static com.xammer.cloud.onboarding.CfnTemplate.canonical;
import static com.xammer.cloud.onboarding.CfnTemplate.flatten;
import static com.xammer.cloud.onboarding.CfnTemplate.statementsOf;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * D-23e-01: the bootstrap queue policies in {@code cloudformation/xamops-autospotting-queue.yaml}. Without them
 * the backend cannot install the customer-authorising policy, so every customer forwarder {@code SendMessage} is
 * denied and the pipeline never starts (see prod-readiness.md B6, report autospotting-uat-events-queue-2026-12).
 *
 * <p>Pins: the required no-default {@code BackendPrincipalArn} parameter, the events-queue bootstrap grant and its
 * Sid/Principal compatibility with what {@code AutoSpottingQueueAuthorizer} emits (so a sync is idempotent when the
 * backend principal is configured), the DLQ replay grant, and the least-privilege split (no {@code SetQueueAttributes}
 * on the DLQ, no {@code ListMessageMoveTasks} on the events queue, no {@code ChangeMessageVisibility} anywhere).
 * Static: the template is parsed from {@code cloudformation/}, no AWS call, so this runs in CI.
 */
class AutoSpottingQueueTemplateContractTest {

    private static final Path CLOUDFORMATION = Path.of("..", "cloudformation");
    private static final String TEMPLATE = "xamops-autospotting-queue.yaml";

    /** Must equal AutoSpottingQueueAuthorizer.SID_BACKEND_CONSUME; that class is in another package. */
    private static final String SID_BACKEND_CONSUME = "XamOpsAutoSpottingBackendConsume";
    private static final String SID_BACKEND_DLQ = "XamOpsAutoSpottingBackendDlq";

    /** Exactly what AutoSpottingEventListener (receive/delete) and AutoSpottingQueueAuthorizer (get/set) use. */
    private static final List<String> EVENTS_ACTIONS = List.of(
            "sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:GetQueueAttributes", "sqs:SetQueueAttributes",
            "sqs:GetQueueUrl");
    /** Exactly what AwsEventDlqService uses for the D-23d-06 replay; ListMessageMoveTasks guards concurrency. */
    private static final List<String> DLQ_ACTIONS = List.of(
            "sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:GetQueueAttributes", "sqs:GetQueueUrl",
            "sqs:ListMessageMoveTasks");

    private static CfnTemplate template() {
        return CfnTemplate.load(CLOUDFORMATION.resolve(TEMPLATE));
    }

    @Test
    void theBackendPrincipalParameterIsRequiredWithNoDefault() {
        Map<String, Object> param = asMap(template().section("Parameters").get("BackendPrincipalArn"));
        assertThat(param).as("BackendPrincipalArn must exist").isNotEmpty();
        assertThat(param.get("Type")).isEqualTo("String");
        // No Default on purpose: a default pointing at a production role would let a UAT deploy grant the prod principal.
        assertThat(param).as("BackendPrincipalArn must have no Default").doesNotContainKey("Default");
        assertThat(param).as("BackendPrincipalArn must constrain the value to an IAM ARN").containsKey("AllowedPattern");
    }

    @Test
    void theEventsQueuePolicyGrantsExactlyTheBackendConsumeActions() {
        CfnTemplate template = template();
        assertThat(template.type("EventsQueuePolicy")).isEqualTo("AWS::SQS::QueuePolicy");
        assertThat(flatten(template.properties("EventsQueuePolicy").get("Queues")))
                .containsExactly(Map.of("Ref", "EventsQueue"));

        Statement statement = onlyStatement("EventsQueuePolicy");
        // Sid and Principal shape match AutoSpottingQueueAuthorizer's backend-consume statement, so a sync with a
        // configured backend principal is idempotent rather than a churn of replacements.
        assertThat(statement.sid()).isEqualTo(SID_BACKEND_CONSUME);
        assertThat(statement.isAllow()).isTrue();
        assertBackendPrincipal(statement);
        assertThat(statement.actions()).containsExactlyInAnyOrderElementsOf(EVENTS_ACTIONS);
        // No ChangeMessageVisibility: no AutoSpotting event path calls it.
        assertThat(statement.actions()).doesNotContain("sqs:ChangeMessageVisibility");
        assertThat(canonical(statement.body().get("Resource")))
                .isEqualTo(canonical(Map.of("Fn::GetAtt", "EventsQueue.Arn")));
    }

    @Test
    void theDlqPolicyGrantsExactlyTheReplayActionsAndNoPolicyAdministration() {
        CfnTemplate template = template();
        assertThat(template.type("EventsDlqPolicy")).isEqualTo("AWS::SQS::QueuePolicy");
        assertThat(flatten(template.properties("EventsDlqPolicy").get("Queues")))
                .containsExactly(Map.of("Ref", "EventsDlq"));

        Statement statement = onlyStatement("EventsDlqPolicy");
        assertThat(statement.sid()).isEqualTo(SID_BACKEND_DLQ);
        assertThat(statement.isAllow()).isTrue();
        assertBackendPrincipal(statement);
        assertThat(statement.actions()).containsExactlyInAnyOrderElementsOf(DLQ_ACTIONS);
        // The authorizer only ever rewrites the events queue, never the DLQ: no SetQueueAttributes belongs here.
        assertThat(statement.actions()).doesNotContain("sqs:SetQueueAttributes");
        assertThat(canonical(statement.body().get("Resource")))
                .isEqualTo(canonical(Map.of("Fn::GetAtt", "EventsDlq.Arn")));
    }

    private static Statement onlyStatement(String policyLogicalId) {
        List<Statement> statements = statementsOf(
                template().properties(policyLogicalId).get("PolicyDocument"), policyLogicalId);
        assertThat(statements).as(policyLogicalId + " statements").hasSize(1);
        return statements.get(0);
    }

    /** Principal must be {@code {AWS: !Ref BackendPrincipalArn}} so the deployed value is one IAM ARN string. */
    private static void assertBackendPrincipal(Statement statement) {
        assertThat(canonical(statement.body().get("Principal")))
                .isEqualTo(canonical(Map.of("AWS", Map.of("Ref", "BackendPrincipalArn"))));
    }
}
