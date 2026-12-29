package com.xammer.cloud.service.autospotting.aws;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/**
 * The inline STS session policies AutoSpotting passes on {@code AssumeRole} (design-aws.md §2.2,
 * §8.2, §8.3). The effective permission of an AutoSpotting session is the intersection of the
 * customer role's policy and the session policy, so a session can never use the role's broader
 * grants even when the customer role is broad.
 *
 * <ul>
 *   <li>{@link Mode#READ} — exactly the §8.2 read actions (groups, EC2, "other", quota reads,
 *       {@code iam:SimulatePrincipalPolicy}, the forwarder-role IAM reads). No write action is
 *       ever present, so a planning-path bug fails with AccessDenied rather than mutating
 *       (defense in depth for AC-PLN-01).</li>
 *   <li>{@link Mode#WRITE} — the read set plus {@code autoscaling:UpdateAutoScalingGroup},
 *       {@code CreateOrUpdateTags}, {@code DeleteTags}, {@code iam:PassRole} (to EC2), and the
 *       three Deny statements of §8.3 (never touch Kubernetes or Beanstalk groups).</li>
 * </ul>
 *
 * <p><strong>Size limit (DR-17).</strong> STS caps an inline session policy at 2,048 plaintext
 * characters. Policies are serialized minified (no whitespace, actions sorted, statements merged per
 * effect/condition). {@link #serialize(Mode)} prefers the exact action lists and, if a policy would
 * exceed the cap, falls back to the per-service {@code Describe*} form of §2.2 (read-only by AWS
 * naming) plus the exact non-describe reads, so the serialized document always fits and still denies
 * every write. {@link #usesDescribeFallback(Mode)} reports which form a policy ships, so the unit
 * test can pin it.
 */
public final class AwsSessionPolicies {

    /** The STS inline session-policy character limit (DR-17). */
    public static final int MAX_POLICY_CHARS = 2048;

    /** The fixed session name every AutoSpotting session uses (§2.2). */
    public static final String SESSION_NAME = "xamops-autospotting";

    private static final String SERVICE_EC2 = "ec2.amazonaws.com";
    /** Public AWS-published SSM parameters only, the same scope the AutoSpotting-only role template grants. */
    static final String SSM_PUBLIC_PARAMETERS = "arn:aws:ssm:*::parameter/aws/service/*";

    /** The read/write session-policy modes (§2.2). */
    public enum Mode {
        READ,
        WRITE,
        /** Stateful data preservation (design.md 8.5): detection reads. */
        STATEFUL_READ,
        /** Stateful: group tag and the two lifecycle hooks of an opted-in group. */
        HOOKS,
        /** Stateful: complete and heartbeat a lifecycle action. */
        HANDOFF_ASG,
        /** Stateful: attach, detach and label a slot volume. */
        HANDOFF_VOLUME,
        /** Stateful: run the shipped SSM document on the group's instances. */
        HANDOFF_SSM;

        /** True for the five stateful modes, which need a {@link StatefulScope}. */
        public boolean stateful() {
            return this.ordinal() >= STATEFUL_READ.ordinal();
        }
    }

    /**
     * What a stateful session is limited to (carryover finding 8): one group's own Auto Scaling group,
     * instances and slot volumes. Instances are matched by the tag {@code aws:autoscaling:groupName} that Auto
     * Scaling puts on every instance it launches, volumes by the customer's {@code xamops:slot-group} tag, so
     * the policy stays inside the 2,048-character cap whatever the number of slots.
     */
    public record StatefulScope(String groupName, String documentNamePrefix, java.util.List<String> targetGroupArns) {
        /** Most target groups a HANDOFF_ASG session may drain; more do not fit the policy cap (none are then writable). */
        public static final int MAX_TARGET_GROUPS = 5;
        private static final java.util.regex.Pattern TG_ARN = java.util.regex.Pattern.compile(
                "arn:aws[a-z-]*:elasticloadbalancing:[a-z0-9-]+:[0-9]{12}:targetgroup/[A-Za-z0-9-]{1,32}/[0-9a-f]{16}");
        public StatefulScope {
            if (groupName == null || !groupName.matches("[\\u0020-\\u007E&&[^\"\\\\*?$]]{1,255}")) {
                throw new IllegalArgumentException("group name is not valid for a session policy");
            }
            documentNamePrefix = documentNamePrefix == null ? "XamOps-StatefulHandoff" : documentNamePrefix;
            targetGroupArns = targetGroupArns == null ? java.util.List.of()
                    : targetGroupArns.stream().filter(a -> a != null && TG_ARN.matcher(a).matches()).sorted().distinct().toList();
            if (targetGroupArns.size() > MAX_TARGET_GROUPS) {
                targetGroupArns = java.util.List.of();
            }
        }
        /** The group's scope with no target group (no ELB write in HANDOFF_ASG). */
        public StatefulScope(String groupName, String documentNamePrefix) {
            this(groupName, documentNamePrefix, java.util.List.of());
        }
    }

    private final String roleArn;

    /**
     * @param roleArn the customer connection role ARN — the resource of the
     *                {@code iam:SimulatePrincipalPolicy} statement (§8.2, §8.3 self-simulate)
     */
    public AwsSessionPolicies(String roleArn) {
        this.roleArn = Objects.requireNonNull(roleArn, "roleArn");
    }

    // ---- §8.2 action sets (exact lists, sorted deterministically in the output) ----

    /** The exact read actions AutoSpotting needs on {@code *} (§8.2 "Read groups"/"Read EC2"/"Read other"/"Quota reads"). */
    static List<String> readActionsOnStar() {
        List<String> a = new ArrayList<>();
        // Read groups
        a.add("autoscaling:DescribeAutoScalingGroups");
        a.add("autoscaling:DescribeAutoScalingInstances");
        a.add("autoscaling:DescribeScalingActivities");
        a.add("autoscaling:DescribeInstanceRefreshes");
        a.add("autoscaling:DescribeLifecycleHooks");
        a.add("autoscaling:DescribeWarmPool");
        a.add("autoscaling:DescribePolicies");
        a.add("autoscaling:DescribeScheduledActions");
        a.add("autoscaling:DescribeTags");
        a.add("autoscaling:DescribeTrafficSources");
        // Read EC2
        a.add("ec2:DescribeLaunchTemplates");
        a.add("ec2:DescribeLaunchTemplateVersions");
        a.add("ec2:DescribeImages");
        a.add("ec2:DescribeInstanceTypes");
        a.add("ec2:DescribeInstanceTypeOfferings");
        a.add("ec2:DescribeInstances");
        a.add("ec2:DescribeSubnets");
        a.add("ec2:DescribeTags");
        a.add("ec2:DescribeSpotPriceHistory");
        a.add("ec2:DescribeCapacityReservations");
        a.add("ec2:GetSpotPlacementScores");
        a.add("ec2:DescribeRegions");
        // Read other
        a.add("elasticloadbalancing:DescribeTargetGroupAttributes");
        a.add("elasticloadbalancing:DescribeTargetHealth");
        a.add("elasticloadbalancing:DescribeInstanceHealth");
        a.add("ecs:DescribeCapacityProviders");
        a.add("events:DescribeRule");
        a.add("cloudformation:DescribeStacks");
        // DescribeStacks without a stack name (the stack-lookup listing fallback) is authorised as ListStacks.
        a.add("cloudformation:ListStacks");
        a.add("iam:GetInstanceProfile");
        // Quota reads
        a.add("servicequotas:GetServiceQuota");
        a.add("cloudwatch:GetMetricData");
        return a;
    }

    /** The write actions on {@code *} added in WRITE mode (§8.2 "Convert, fallback, revert"/"Marker"). */
    static List<String> writeActionsOnStar() {
        List<String> a = new ArrayList<>();
        a.add("autoscaling:UpdateAutoScalingGroup");
        a.add("autoscaling:CreateOrUpdateTags");
        a.add("autoscaling:DeleteTags");
        // Auto Scaling checks the caller may launch from the template (§8.2 "Launch-template use").
        a.add("ec2:RunInstances");
        a.add("ec2:CreateTags");
        return a;
    }

    /** The per-service {@code Describe*} fallback actions on {@code *} (§2.2 DR-17 fallback (1)). */
    static List<String> describeFallbackActionsOnStar() {
        List<String> a = new ArrayList<>();
        a.add("autoscaling:Describe*");
        a.add("ec2:Describe*");
        a.add("ec2:GetSpotPlacementScores");
        a.add("elasticloadbalancing:Describe*");
        a.add("ecs:DescribeCapacityProviders");
        a.add("events:DescribeRule");
        a.add("cloudformation:DescribeStacks");
        // DescribeStacks without a stack name (the stack-lookup listing fallback) is authorised as ListStacks.
        a.add("cloudformation:ListStacks");
        a.add("iam:GetInstanceProfile");
        a.add("servicequotas:GetServiceQuota");
        a.add("cloudwatch:GetMetricData");
        return a;
    }

    /** The tag keys the marker statements are conditioned on (§8.3 {@code aws:TagKeys}). */
    static List<String> markerTagKeys() {
        return List.of("xamops:autospotting:group-id", "spot-enabled");
    }

    /** The resource-tag keys the §8.3 Deny statements key on (never touch managed groups). */
    static List<String> denyManagedTagKeys() {
        return List.of("eks:cluster-name", "elasticbeanstalk:environment-name", "karpenter.sh/discovery");
    }

    /**
     * Serialize the minified session policy for {@code mode}. Prefers the exact action lists; falls
     * back to the per-service {@code Describe*} form if the exact document would exceed
     * {@link #MAX_POLICY_CHARS} (DR-17). The returned document is always at most
     * {@link #MAX_POLICY_CHARS}; if even the fallback would exceed it an {@link IllegalStateException}
     * is thrown (it never does with these lists, but the build must fail rather than ship an
     * over-limit policy).
     */
    public String serialize(Mode mode) {
        if (mode.stateful()) {
            throw new IllegalArgumentException(mode + " needs a StatefulScope");
        }
        String exact = build(mode, false);
        if (exact.length() <= MAX_POLICY_CHARS) {
            return exact;
        }
        String fallback = build(mode, true);
        if (fallback.length() > MAX_POLICY_CHARS) {
            throw new IllegalStateException("AutoSpotting " + mode + " session policy exceeds "
                    + MAX_POLICY_CHARS + " chars even with the Describe* fallback (" + fallback.length() + ")");
        }
        return fallback;
    }

    /**
     * The minified session policy of a stateful mode for one group. These modes have their own exact action
     * list: no read base statement, no {@code Describe*} fallback, no simulate or {@code iam:GetRole}
     * statement. A policy over the cap throws (AC-SF-23), it is never trimmed.
     */
    public String serialize(Mode mode, StatefulScope scope) {
        if (!mode.stateful()) {
            return serialize(mode);
        }
        Objects.requireNonNull(scope, "scope");
        String doc = buildStateful(mode, scope);
        if (doc.length() > MAX_POLICY_CHARS) {
            throw new IllegalStateException("AutoSpotting " + mode + " session policy exceeds " + MAX_POLICY_CHARS
                    + " chars (" + doc.length() + ")");
        }
        return doc;
    }

    /**
     * {@code scope} as it can be used: with its target groups when the HANDOFF_ASG policy that names them fits the cap,
     * else with none (no target group is then writable; DRAIN_DONOR records the refused drain and the move goes on).
     */
    public StatefulScope fitted(StatefulScope scope) {
        if (scope.targetGroupArns().isEmpty() || buildStateful(Mode.HANDOFF_ASG, scope).length() <= MAX_POLICY_CHARS) {
            return scope;
        }
        return new StatefulScope(scope.groupName(), scope.documentNamePrefix());
    }

    private String buildStateful(Mode mode, StatefulScope scope) {
        String partition = partition();
        String account = account();
        String asg = "arn:" + partition + ":autoscaling:*:" + account + ":autoScalingGroup:*:autoScalingGroupName/"
                + scope.groupName();
        String volumes = "arn:" + partition + ":ec2:*:" + account + ":volume/*";
        String instances = "arn:" + partition + ":ec2:*:" + account + ":instance/*";
        String document = "arn:" + partition + ":ssm:*:" + account + ":document/" + scope.documentNamePrefix() + "*";
        String group = jsonString(scope.groupName());
        List<String> st = new ArrayList<>();
        switch (mode) {
            case STATEFUL_READ -> st.add(allowStatement(List.of("autoscaling:DescribeLifecycleHooks",
                    "autoscaling:DescribeTags", "ec2:DescribeInstances", "ec2:DescribeVolumes", "events:DescribeRule",
                    "ssm:DescribeDocument", "ssm:DescribeInstanceInformation"), "*"));
            case HOOKS -> {
                st.add(allowStatement(List.of("autoscaling:DescribeAutoScalingGroups",
                        "autoscaling:DescribeLifecycleHooks", "autoscaling:DescribeTags"), "*"));
                st.add(allowStatement(List.of("autoscaling:PutLifecycleHook", "autoscaling:DeleteLifecycleHook"), asg));
                st.add("{\"Effect\":\"Allow\",\"Action\":" + jsonActions(List.of("autoscaling:CreateOrUpdateTags",
                        "autoscaling:DeleteTags")) + ",\"Resource\":" + jsonString(asg)
                        + ",\"Condition\":{\"ForAllValues:StringEquals\":{\"aws:TagKeys\":[\"xamops:autospotting:stateful\"]}}}");
                denyManaged(st, List.of("autoscaling:PutLifecycleHook", "autoscaling:DeleteLifecycleHook"));
            }
            case HANDOFF_ASG -> {
                st.add(allowStatement(List.of("autoscaling:DescribeAutoScalingGroups",
                        "autoscaling:DescribeAutoScalingInstances", "autoscaling:DescribeLifecycleHooks"), "*"));
                st.add(allowStatement(List.of("autoscaling:CompleteLifecycleAction",
                        "autoscaling:RecordLifecycleActionHeartbeat"), asg));
                denyManaged(st, List.of("autoscaling:CompleteLifecycleAction",
                        "autoscaling:RecordLifecycleActionHeartbeat"));
                // F-1: the donor leaves its target groups before a fence and rejoins if the move is undone. Review #4:
                // the writes name only the group's own target groups (exact ARNs, so the region is pinned too). IAM has
                // no condition on the target id; the code names only the donor.
                st.add(allowStatement(List.of("elasticloadbalancing:DescribeTargetHealth",
                        "elasticloadbalancing:DescribeTargetGroupAttributes"), "*"));
                if (!scope.targetGroupArns().isEmpty()) {
                    st.add("{\"Effect\":\"Allow\",\"Action\":" + jsonActions(List.of("elasticloadbalancing:DeregisterTargets",
                            "elasticloadbalancing:RegisterTargets")) + ",\"Resource\":["
                            + scope.targetGroupArns().stream().map(AwsSessionPolicies::jsonString)
                                    .collect(java.util.stream.Collectors.joining(",")) + "]}");
                }
            }
            case HANDOFF_VOLUME -> {
                st.add(allowStatement(List.of("ec2:DescribeInstances", "ec2:DescribeVolumes"), "*"));
                String slotTag = "\"StringEquals\":{\"ec2:ResourceTag/xamops:slot-group\":" + group + "}";
                st.add("{\"Effect\":\"Allow\",\"Action\":[\"ec2:AttachVolume\",\"ec2:DetachVolume\"],\"Resource\":"
                        + jsonString(volumes) + ",\"Condition\":{" + slotTag + "}}");
                st.add("{\"Effect\":\"Allow\",\"Action\":[\"ec2:AttachVolume\",\"ec2:DetachVolume\"],\"Resource\":"
                        + jsonString(instances) + ",\"Condition\":{\"StringEquals\":{"
                        + "\"ec2:ResourceTag/aws:autoscaling:groupName\":" + group + "}}}");
                st.add("{\"Effect\":\"Allow\",\"Action\":[\"ec2:CreateTags\",\"ec2:DeleteTags\"],\"Resource\":"
                        + jsonString(volumes) + ",\"Condition\":{" + slotTag
                        + ",\"ForAllValues:StringEquals\":{\"aws:TagKeys\":[\"xamops:first-use\","
                        + "\"xamops:slot-owner\",\"xamops:slot-state\"]}}}");
            }
            case HANDOFF_SSM -> {
                st.add(allowStatement(List.of("ssm:DescribeInstanceInformation", "ssm:GetCommandInvocation",
                        "ssm:ListCommands", "ec2:DescribeInstances"), "*"));
                st.add(allowStatement(List.of("ssm:SendCommand"), document));
                st.add("{\"Effect\":\"Allow\",\"Action\":\"ssm:SendCommand\",\"Resource\":" + jsonString(instances)
                        + ",\"Condition\":{\"StringEquals\":{\"ssm:resourceTag/aws:autoscaling:groupName\":" + group + "}}}");
                st.add(allowStatement(List.of("ssm:CancelCommand"), "*"));
            }
            default -> throw new IllegalArgumentException(mode + " is not a stateful mode");
        }
        return "{\"Version\":\"2012-10-17\",\"Statement\":[" + String.join(",", st) + "]}";
    }

    /** One Deny per managed-group tag (a Condition block with several keys is an AND), as WRITE does. */
    private static void denyManaged(List<String> st, List<String> actions) {
        for (String tagKey : denyManagedTagKeys()) {
            st.add("{\"Effect\":\"Deny\",\"Action\":" + jsonActions(actions) + ",\"Resource\":\"*\","
                    + "\"Condition\":{\"Null\":{" + jsonString("aws:ResourceTag/" + tagKey) + ":\"false\"}}}");
        }
    }

    /** The partition of the role ARN ({@code aws}, {@code aws-cn}, {@code aws-us-gov}). */
    String partition() {
        String[] p = roleArn.split(":");
        return p.length > 1 && !p[1].isBlank() ? p[1] : "aws";
    }

    /** The 12-digit account id of the role ARN. */
    String account() {
        String[] p = roleArn.split(":");
        return p.length > 4 && !p[4].isBlank() ? p[4] : "*";
    }

    /** True when the serialized {@code mode} policy ships the {@code Describe*} fallback form (DR-17). */
    public boolean usesDescribeFallback(Mode mode) {
        return build(mode, false).length() > MAX_POLICY_CHARS;
    }

    private String build(Mode mode, boolean describeFallback) {
        List<String> statements = new ArrayList<>();

        // Allow the read actions on "*".
        List<String> readStar = describeFallback ? describeFallbackActionsOnStar() : readActionsOnStar();
        statements.add(allowStatement(readStar, "*"));

        // Simulate self only (the connection role's own ARN).
        statements.add(allowStatement(List.of("iam:SimulatePrincipalPolicy"), roleArn));
        // The pre-flight also simulates the AutoSpotting role (XamOpsAutoSpottingRole*) of the same account, and only it.
        statements.add(allowStatement(List.of("iam:SimulatePrincipalPolicy"),
                "arn:" + partition() + ":iam::" + account() + ":role/XamOpsAutoSpottingRole*"));
        // Forwarder-role id fallback (§8.2 "Read other"): GetRole only on the XamOps forwarder roles.
        statements.add(allowStatement(List.of("iam:GetRole"), "arn:aws:iam::*:role/xamops-as-events-fwd-role*"));

        if (mode == Mode.WRITE) {
            // Write actions on "*".
            statements.add(allowStatement(writeActionsOnStar(), "*"));
            // PassRole to EC2 (instance profile in the launch template), §8.2/§8.3.
            statements.add(passRoleToEc2Statement());
            // Auto Scaling resolves a launch template's public AMI parameter (resolve:ssm:/aws/service/...) with
            // the caller's credentials. The session policy narrows the role, so without this the AutoSpotting-only
            // role's ssm:GetParameters grant would be dead on v2 (design review finding 4).
            statements.add(allowStatement(List.of("ssm:GetParameters"), SSM_PUBLIC_PARAMETERS));
            // Three Deny statements (§8.3), one per managed-group tag, session-policy only.
            for (String tagKey : denyManagedTagKeys()) {
                statements.add(denyUpdateWhenTagPresent(tagKey));
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("{\"Version\":\"2012-10-17\",\"Statement\":[");
        for (int i = 0; i < statements.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(statements.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String allowStatement(List<String> actions, String resource) {
        return "{\"Effect\":\"Allow\",\"Action\":" + jsonActions(actions)
                + ",\"Resource\":" + jsonString(resource) + "}";
    }

    private static String passRoleToEc2Statement() {
        return "{\"Effect\":\"Allow\",\"Action\":\"iam:PassRole\",\"Resource\":\"*\","
                + "\"Condition\":{\"StringEquals\":{\"iam:PassedToService\":" + jsonString(SERVICE_EC2) + "}}}";
    }

    private static String denyUpdateWhenTagPresent(String tagKey) {
        // Deny UpdateAutoScalingGroup unless the resource tag is absent (§8.3 Null condition "false").
        return "{\"Effect\":\"Deny\",\"Action\":\"autoscaling:UpdateAutoScalingGroup\",\"Resource\":\"*\","
                + "\"Condition\":{\"Null\":{" + jsonString("aws:ResourceTag/" + tagKey) + ":\"false\"}}}";
    }

    /** Render an action list minified: a single string when size 1, else a sorted JSON array. */
    private static String jsonActions(List<String> actions) {
        // Sort for a deterministic, minimal document (§2.2 "action names sorted").
        TreeSet<String> sorted = new TreeSet<>(actions);
        if (sorted.size() == 1) {
            return jsonString(sorted.first());
        }
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String a : sorted) {
            if (!first) {
                sb.append(',');
            }
            sb.append(jsonString(a));
            first = false;
        }
        sb.append(']');
        return sb.toString();
    }

    private static String jsonString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                default -> sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
