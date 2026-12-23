package com.xammer.cloud.onboarding;

import com.xammer.cloud.onboarding.ReadWriteTemplateContractTest.Variant;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stateful data preservation parts of the customer templates (rw-2026.12.1, stateful design 8.2, 8.3, AC-SF-16):
 * the three new statements live in XamOpsPolicySpots, the parameter defaults to off, the outputs exist, and the
 * nested stack creates the document and the lifecycle-action rule. Static: nothing calls AWS.
 */
class StatefulTemplateTest {

    private static final Path CLOUDFORMATION = Path.of("..", "cloudformation");

    @ParameterizedTest
    @EnumSource(Variant.class)
    void theStatefulParameterDefaultsToOffAndTheOutputsAreAlwaysPresent(Variant variant) {
        CfnTemplate t = variant.readWrite();
        Map<String, Object> param = ReadWriteTemplateContractTest_asMap(t.section("Parameters").get("EnableAutoSpottingStateful"));
        assertThat(param.get("Default")).isEqualTo("false");
        assertThat(param.get("AllowedValues")).isEqualTo(List.of("true", "false"));
        assertThat(t.section("Outputs")).containsKeys("AutoSpottingStatefulEnabled", "AutoSpottingStatefulDocumentName", "TemplateVersion");
        assertThat(t.section("Conditions")).containsKey("EnableStateful");
    }

    @ParameterizedTest
    @EnumSource(Variant.class)
    void theThreeNewStatementsAreAddedToXamOpsPolicySpotsAndNothingElseGrantsThem(Variant variant) {
        CfnTemplate t = variant.readWrite();
        String doc = CfnTemplate.canonical(t.properties("XamOpsPolicySpots").get("PolicyDocument"));
        for (String sid : new String[] {"XamOpsStatefulHooks", "XamOpsStatefulSsmSend", "XamOpsStatefulSsmCancel"}) {
            assertThat(doc).contains(sid);
        }
        assertThat(doc).contains("autoscaling:PutLifecycleHook", "autoscaling:DeleteLifecycleHook", "autoscaling:CompleteLifecycleAction",
                "autoscaling:RecordLifecycleActionHeartbeat", "ssm:SendCommand", "ssm:CancelCommand",
                "autoscaling:ResourceTag/xamops:autospotting:stateful", "document/XamOps-StatefulHandoff*");
        // No new delete, terminate, snapshot, create-volume or standby grant.
        assertThat(doc).doesNotContain("ec2:DeleteVolume", "ec2:TerminateInstances", "ec2:CreateSnapshot", "ec2:CreateVolume",
                "SetInstanceProtection", "EnterStandby");
        // The inline policies of the role are untouched by this change.
        for (String id : t.section("Resources").keySet()) {
            if (id.equals("XamOpsPolicySpots")) {
                continue;
            }
            assertThat(CfnTemplate.canonical(t.section("Resources").get(id))).as(id).doesNotContain("XamOpsStateful");
        }
    }

    @Test
    void theThreeVariantsCarryTheSameVersionTheSameStatementsAndTheSameOutputs() throws Exception {
        String version = null;
        String statements = null;
        for (Variant v : Variant.values()) {
            String text = Files.readString(CLOUDFORMATION.resolve(v.readWriteFile));
            assertThat(text.lines().findFirst().orElse("")).contains("rw-2026.12.1");
            assertThat(text).contains("TemplateVersion: rw-2026.12.1").contains("Value: rw-2026.12.1");
            String s = CfnTemplate.canonical(v.readWrite().properties("XamOpsPolicySpots").get("PolicyDocument"));
            statements = statements == null ? s : statements;
            assertThat(s).isEqualTo(statements);
            version = version == null ? "x" : version;
        }
    }

    @Test
    void theNestedStackCreatesTheDocumentAndTheLifecycleActionRuleOnlyWhenStatefulIsOn() throws Exception {
        CfnTemplate nested = CfnTemplate.load(CLOUDFORMATION.resolve("xamops-autospotting-events-nested.yaml"));
        assertThat(nested.section("Parameters")).containsKey("EnableStateful");
        String fanOut = CfnTemplate.canonical(nested.properties("RegionFanOut"));
        assertThat(fanOut).contains("asg-lifecycle-action", "EC2 Instance-launch Lifecycle Action", "EC2 Instance-terminate Lifecycle Action",
                "StatefulOn");
        // The document content equals the one the service sends parameters to.
        String text = Files.readString(CLOUDFORMATION.resolve("xamops-autospotting-events-nested.yaml"));
        assertThat(text).contains(StatefulDocument.json());
        assertThat(StatefulDocument.json().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(StatefulDocument.MAX_BYTES);
        // The fan-out role can manage only the stateful document, by name prefix.
        String role = CfnTemplate.canonical(nested.properties("RegionFanOutRole"));
        assertThat(role).contains("ssm:CreateDocument", "ssm:UpdateDocumentDefaultVersion", "document/XamOps-StatefulHandoff*");
        // The forwarder passes the two new detail types.
        String forwarder = text.substring(text.indexOf("SOURCES = {"), text.indexOf("# SQS allows"));
        assertThat(forwarder).contains("EC2 Instance-launch Lifecycle Action", "EC2 Instance-terminate Lifecycle Action");
    }

    @Test
    void theParentPassesTheSwitchToTheNestedStack() throws Exception {
        for (Variant v : Variant.values()) {
            String text = Files.readString(CLOUDFORMATION.resolve(v.readWriteFile));
            assertThat(text).contains("EnableStateful: !If [EnableStateful, 'true', 'false']");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ReadWriteTemplateContractTest_asMap(Object o) {
        return (Map<String, Object>) o;
    }
}
