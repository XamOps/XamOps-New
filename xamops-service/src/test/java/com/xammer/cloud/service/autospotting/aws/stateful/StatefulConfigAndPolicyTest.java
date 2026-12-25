package com.xammer.cloud.service.autospotting.aws.stateful;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.service.autospotting.aws.AwsMutatingClient;
import com.xammer.cloud.service.autospotting.aws.AwsSessionPolicies;
import com.xammer.cloud.service.autospotting.aws.AwsSessionPolicies.Mode;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.StackCapabilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Properties (AC-SF-24), the five session policies (AC-SF-23), the client surface (PD-10), the document and the capability (AC-SF-01). */
class StatefulConfigAndPolicyTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Mode> STATEFUL = List.of(Mode.STATEFUL_READ, Mode.HOOKS, Mode.HANDOFF_ASG, Mode.HANDOFF_VOLUME, Mode.HANDOFF_SSM);

    // ---- properties ------------------------------------------------------------------------

    @Test
    void theApprovedDefaultsValidate() {
        StatefulPropertiesValidator.validate(StatefulProperties.approvedDefaults());
    }

    @Test
    void aFlagOffBuildStartsWithAnyConfiguration() {
        StatefulProperties off = StatefulProperties.approvedDefaults(false);
        assertThat(off.enabled()).isFalse();
        StatefulPropertiesValidator.validate(off);
    }

    @Test
    void aHookTimeoutOutsideTheAwsRangeNamesTheProperty() {
        StatefulProperties p = new StatefulProperties(true, StatefulProperties.Severity.BLOCKER, StatefulProperties.Severity.BLOCKER,
                StatefulProperties.Severity.BLOCKER, StatefulProperties.Severity.BLOCKER, StatefulProperties.Severity.BLOCKER,
                StatefulProperties.Severity.ACKNOWLEDGED_WARNING, StatefulProperties.Severity.BLOCKER, StatefulProperties.Severity.INFO,
                StatefulProperties.Severity.BLOCKER, StatefulProperties.Severity.BLOCKER, StatefulProperties.NoSlotOutcome.ABANDON,
                StatefulProperties.NoSlotOutcome.ABANDON, StatefulProperties.HookDefault.ABANDON,
                StatefulProperties.EngagedHook.HANDLE_NORMALLY, StatefulProperties.EngagedBackground.RUN, 10, 300, 300, 60, 30, 10, 30,
                60, 60, 30, StatefulProperties.FallbackHooks.KEEP, StatefulProperties.FailedHandoffAction.PAUSE_GROUP, 2, 2,
                java.time.Duration.ofMinutes(5), java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(10), 20, 1, 65536L, 8,
                java.time.Duration.ofSeconds(2), java.time.Duration.ofHours(24), java.time.Duration.ofMinutes(15), "XamOps-StatefulHandoff");
        assertThatThrownBy(() -> StatefulPropertiesValidator.validate(p)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("launch-hook-timeout");
    }

    @Test
    void hooksDuringFallbackRemoveIsRefusedBecausePd40KeepsThem() {
        StatefulProperties d = StatefulProperties.approvedDefaults();
        StatefulProperties p = new StatefulProperties(true, d.suspectedSeverity(), d.unpreparedSeverity(), d.noPreservableVolumeSeverity(),
                d.noSsmSeverity(), d.multiattachSeverity(), d.healthContractSeverity(), d.slotCountSeverity(), d.volumeAzSeverity(),
                d.hookScriptSeverity(), d.instanceStoreSeverity(), d.slotlessLaunch(), d.plannedLaunchNoSlot(), d.launchHookDefault(),
                d.engagedHookBehavior(), d.engagedBackgroundBehavior(), 600, 300, 300, 60, 30, 10, 30, 60, 60, 30,
                StatefulProperties.FallbackHooks.REMOVE, d.failedHandoffGroupAction(), 2, 2, d.reconcileInterval(), d.strandedAfter(),
                d.eventLookback(), 20, 1, 65536L, 8, d.ssmPollInterval(), d.leaseRowRetention(), d.waitNoHandoffTimeout(), "XamOps-StatefulHandoff");
        assertThatThrownBy(() -> StatefulPropertiesValidator.validate(p)).hasMessageContaining("hooks-during-fallback");
    }

    @Test
    void theAllowlistIsEnforcedByDefaultAndAnEmptyListAllowsNobody() {
        StatefulProperties p = StatefulProperties.approvedDefaults();
        assertThat(p.accountAllowed(7L)).isFalse();
        assertThat(p.withAllowlist("7, 9", true).accountAllowed(7L)).isTrue();
        assertThat(p.accountAllowed(8L)).isFalse();
        assertThat(p.withAllowlist("", false).accountAllowed(8L)).isTrue();
        assertThat(StatefulProperties.approvedDefaults(false).withAllowlist("", false).accountAllowed(8L)).isFalse();
    }

    // ---- session policies ----------------------------------------------------------------------

    private static AwsSessionPolicies policies(String partition) {
        return new AwsSessionPolicies("arn:" + partition + ":iam::111122223333:role/XamOpsReadWrite");
    }

    @ParameterizedTest
    @ValueSource(strings = {"aws", "aws-cn", "aws-us-gov"})
    void everyStatefulPolicyFitsTheCapInEachPartitionWithTheLongestGroupName(String partition) {
        String longest = "g".repeat(255);
        for (Mode mode : STATEFUL) {
            String p = policies(partition).serialize(mode, new AwsSessionPolicies.StatefulScope("web-asg", "XamOps-StatefulHandoff"));
            assertThat(p.length()).as(partition + " " + mode).isLessThanOrEqualTo(AwsSessionPolicies.MAX_POLICY_CHARS);
        }
        // A 255-character group name is the AWS maximum: the modes that carry it must still fit or fail loudly.
        for (Mode mode : STATEFUL) {
            try {
                String p = policies(partition).serialize(mode, new AwsSessionPolicies.StatefulScope(longest, null));
                assertThat(p.length()).isLessThanOrEqualTo(AwsSessionPolicies.MAX_POLICY_CHARS);
            } catch (IllegalStateException tooLong) {
                assertThat(tooLong.getMessage()).contains("exceeds");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Mode.class, names = {"STATEFUL_READ", "HOOKS", "HANDOFF_ASG", "HANDOFF_VOLUME", "HANDOFF_SSM"})
    void noStatefulPolicyDeletesTerminatesLaunchesOrChangesGroupConfiguration(Mode mode) throws Exception {
        String doc = policies("aws").serialize(mode, new AwsSessionPolicies.StatefulScope("web-asg", null));
        JsonNode root = JSON.readTree(doc);
        for (JsonNode st : root.get("Statement")) {
            if (!"Allow".equals(st.get("Effect").asText())) {
                continue;
            }
            for (String action : actions(st)) {
                assertThat(action).doesNotContain("DeleteVolume", "DeleteSnapshot", "TerminateInstances", "CreateSnapshot",
                        "UpdateAutoScalingGroup", "RunInstances", "CreateVolume", "SetInstanceProtection", "EnterStandby",
                        "SimulatePrincipalPolicy", "iam:GetRole");
            }
        }
        assertThat(doc).doesNotContain("Describe*");
    }

    @Test
    void everyStatefulPolicyIsScopedToOneGroupNotAWildcardOnWrites() throws Exception {
        String hooks = policies("aws").serialize(Mode.HOOKS, new AwsSessionPolicies.StatefulScope("web-asg", null));
        assertThat(hooks).contains("autoScalingGroupName/web-asg").contains("\"aws:TagKeys\":[\"xamops:autospotting:stateful\"]")
                .contains("aws:ResourceTag/eks:cluster-name", "aws:ResourceTag/elasticbeanstalk:environment-name",
                        "aws:ResourceTag/karpenter.sh/discovery");
        String vol = policies("aws").serialize(Mode.HANDOFF_VOLUME, new AwsSessionPolicies.StatefulScope("web-asg", null));
        assertThat(vol).contains("\"ec2:ResourceTag/xamops:slot-group\":\"web-asg\"")
                .contains("\"ec2:ResourceTag/aws:autoscaling:groupName\":\"web-asg\"")
                .contains("\"aws:TagKeys\":[\"xamops:first-use\",\"xamops:slot-owner\",\"xamops:slot-state\"]");
        String ssm = policies("aws").serialize(Mode.HANDOFF_SSM, new AwsSessionPolicies.StatefulScope("web-asg", null));
        assertThat(ssm).contains("document/XamOps-StatefulHandoff*").contains("\"ssm:resourceTag/aws:autoscaling:groupName\":\"web-asg\"");
        String asg = policies("aws").serialize(Mode.HANDOFF_ASG, new AwsSessionPolicies.StatefulScope("web-asg", null));
        assertThat(asg).contains("autoScalingGroupName/web-asg");
    }

    private static final String TG1 = "arn:aws:elasticloadbalancing:ap-south-1:123456789012:targetgroup/web/0123456789abcdef";
    private static final String TG2 = "arn:aws:elasticloadbalancing:ap-south-1:123456789012:targetgroup/api/fedcba9876543210";

    @Test
    void theHandoffAsgSessionDrainsOnlyTheGroupsOwnTargetGroups() throws Exception {
        // Review #4: never targetgroup/*; the exact ARNs of the group's target groups (so the region is pinned too).
        String none = policies("aws").serialize(Mode.HANDOFF_ASG, new AwsSessionPolicies.StatefulScope("web-asg", null));
        assertThat(none).doesNotContain("targetgroup/").doesNotContain("DeregisterTargets").doesNotContain("RegisterTargets");
        String two = policies("aws").serialize(Mode.HANDOFF_ASG,
                new AwsSessionPolicies.StatefulScope("web-asg", null, List.of(TG2, TG1, "arn:aws:elasticloadbalancing:*:1:targetgroup/*")));
        assertThat(two).doesNotContain("targetgroup/*");
        JsonNode root = JSON.readTree(two);
        for (JsonNode st : root.get("Statement")) {
            List<String> acts = actions(st);
            if (acts.contains("elasticloadbalancing:DeregisterTargets") || acts.contains("elasticloadbalancing:RegisterTargets")) {
                List<String> res = new java.util.ArrayList<>();
                st.get("Resource").forEach(r -> res.add(r.asText()));
                assertThat(res).containsExactly(TG2, TG1);
            }
        }
        // Too many target groups do not fit the cap: none is writable (DRAIN_DONOR then records a refused drain).
        List<String> many = java.util.stream.IntStream.range(0, AwsSessionPolicies.StatefulScope.MAX_TARGET_GROUPS + 1)
                .mapToObj(i -> "arn:aws:elasticloadbalancing:ap-south-1:123456789012:targetgroup/t" + i + "/0123456789abcdef").toList();
        assertThat(new AwsSessionPolicies.StatefulScope("web-asg", null, many).targetGroupArns()).isEmpty();
    }

    @Test
    void theHandoffAsgSessionFitsThePolicyCapAndDropsTheTargetGroupsWhenTheyDoNotFit() {
        List<String> five = java.util.stream.IntStream.range(0, AwsSessionPolicies.StatefulScope.MAX_TARGET_GROUPS)
                .mapToObj(i -> "arn:aws-us-gov:elasticloadbalancing:us-gov-west-1:123456789012:targetgroup/"
                        + "t".repeat(30) + i + "/0123456789abcdef").toList();
        for (String partition : List.of("aws", "aws-cn", "aws-us-gov")) {
            // a usual group name: all five target groups fit
            var usual = policies(partition).fitted(new AwsSessionPolicies.StatefulScope("web-asg-production-01", null, five));
            assertThat(usual.targetGroupArns()).hasSize(5);
            assertThat(policies(partition).serialize(Mode.HANDOFF_ASG, usual).length()).isLessThanOrEqualTo(AwsSessionPolicies.MAX_POLICY_CHARS);
            // the longest names: the target groups are dropped rather than the session failing
            var longest = policies(partition).fitted(new AwsSessionPolicies.StatefulScope("g".repeat(255), null, five));
            assertThat(longest.targetGroupArns()).isEmpty();
            assertThat(policies(partition).serialize(Mode.HANDOFF_ASG, longest).length()).isLessThanOrEqualTo(AwsSessionPolicies.MAX_POLICY_CHARS);
        }
    }

    @Test
    void aGroupNameThatCouldWidenAScopeIsRefused() {
        for (String bad : new String[] {"a*b", "a?b", "${aws:username}", "a\"b", "a\\b", ""}) {
            assertThatThrownBy(() -> new AwsSessionPolicies.StatefulScope(bad, null)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aStatefulModeNeedsAScopeAndTheOldModesAreUnchanged() {
        assertThatThrownBy(() -> policies("aws").serialize(Mode.HOOKS)).isInstanceOf(IllegalArgumentException.class);
        assertThat(policies("aws").serialize(Mode.WRITE)).contains("autoscaling:UpdateAutoScalingGroup");
    }

    // ---- client surface ------------------------------------------------------------------------

    @Test
    void theStatefulClientHasNoDeleteVolumeSnapshotTerminateOrGroupConfigurationMethod() {
        List<String> names = new ArrayList<>();
        for (Method m : AwsStatefulClient.class.getDeclaredMethods()) {
            names.add(m.getName().toLowerCase());
        }
        assertThat(names).noneMatch(n -> n.contains("deletevolume") || n.contains("deletesnapshot") || n.contains("terminate")
                || n.contains("updateautoscalinggroup") || n.contains("runinstances") || n.contains("createvolume")
                || n.contains("createsnapshot") || n.contains("forcedetach"));
    }

    @Test
    void aForcedDetachIsRefusedByTheClient() {
        AwsStatefulClient client = new AwsStatefulClient("ap-south-1", new AwsStatefulClient.Sessions(
                org.mockito.Mockito.mock(software.amazon.awssdk.services.autoscaling.AutoScalingClient.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.ec2.Ec2Client.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.ssm.SsmClient.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.eventbridge.EventBridgeClient.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.autoscaling.AutoScalingClient.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.autoscaling.AutoScalingClient.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.ec2.Ec2Client.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.ssm.SsmClient.class),
                org.mockito.Mockito.mock(software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client.class)));
        assertThatThrownBy(() -> client.detachVolume(software.amazon.awssdk.services.ec2.model.DetachVolumeRequest.builder()
                .volumeId("vol-0123456789abcdef0").force(true).build())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theMutatingClientKeepsExactlyItsThreeWrites() {
        List<String> writes = Stream.of(AwsMutatingClient.class.getDeclaredMethods())
                .filter(m -> java.lang.reflect.Modifier.isPublic(m.getModifiers()))
                .map(Method::getName).filter(n -> !n.equals("region") && !n.equals("close")).sorted().toList();
        assertThat(writes).containsExactly("createOrUpdateTags", "deleteTags", "updateAutoScalingGroup");
    }

    // ---- document ------------------------------------------------------------------------------

    @Test
    void theDocumentFitsEightKilobytesAndCarriesTheVersionMarkerAndPatterns() throws Exception {
        String json = StatefulDocument.json();
        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(StatefulDocument.MAX_BYTES);
        JsonNode doc = JSON.readTree(json);
        assertThat(doc.get("description").asText()).startsWith(StatefulDocument.VERSION);
        for (String p : new String[] {"Action", "Token", "SlotOwner", "SlotId", "Generation", "MountPath", "VolumeIds", "Devices",
                "FormatIfBlank", "ScriptTimeout"}) {
            assertThat(doc.get("parameters").get(p).has("allowedPattern")).as(p).isTrue();
        }
        String script = String.join("\n", JSON.convertValue(doc.get("mainSteps").get(0).get("inputs").get("runCommand"), String[].class));
        assertThat(script).contains("chattr +i", "umount \"$M\"", "sync", "flock", "latest/api/token", "X-aws-ec2-metadata-token",
                "exit 3", "exit 4", "exit 6", "exit 8").doesNotContain("umount -l", "umount -f", "fsck -y");
    }

    @Test
    void theMountPathParameterRejectsTraversalAndShellMetacharacters() throws Exception {
        JsonNode doc = JSON.readTree(StatefulDocument.json());
        String pattern = doc.get("parameters").get("MountPath").get("allowedPattern").asText();
        assertThat("/data".matches(pattern)).isTrue();
        assertThat("/data;rm -rf /".matches(pattern)).isFalse();
        assertThat("data".matches(pattern)).isFalse();
        assertThat("/data$(id)".matches(pattern)).isFalse();
    }

    // ---- capability and update prompt ----------------------------------------------------------

    @Test
    void anAccountWithoutAStatefulGroupSeesNothingNewAndAStatefulAccountSeesTheCapability() {
        assertThat(StackCapabilities.missingForUpdate("rw-2026.11.2")).doesNotContain(StackCapabilities.AS_STATEFUL_HANDOFF);
        assertThat(StackCapabilities.latestVersion()).isEqualTo("rw-2026.11.2");
        assertThat(StackCapabilities.missingForUpdate("rw-2026.11.2", true)).contains(StackCapabilities.AS_STATEFUL_HANDOFF);
        assertThat(StackCapabilities.latestVersion(true)).isEqualTo("rw-2026.12.1");
        assertThat(StackCapabilities.missingForUpdate("rw-2026.12.1", true)).isEmpty();
        assertThat(StackCapabilities.AS_STATEFUL_HANDOFF.requiredForConversion()).isFalse();
        assertThat(StackCapabilities.AS_STATEFUL_HANDOFF.satisfiedByPreflight()).isFalse();
        assertThat(StackCapabilities.missingForConversion("rw-2026.11.2")).doesNotContain(StackCapabilities.AS_STATEFUL_HANDOFF);
    }

    private static List<String> actions(JsonNode st) {
        List<String> out = new ArrayList<>();
        JsonNode a = st.get("Action");
        if (a.isArray()) {
            a.forEach(n -> out.add(n.asText()));
        } else {
            out.add(a.asText());
        }
        return out;
    }
}
