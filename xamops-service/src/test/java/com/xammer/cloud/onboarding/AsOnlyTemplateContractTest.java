package com.xammer.cloud.onboarding;
import com.xammer.cloud.onboarding.CfnTemplate.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import static com.xammer.cloud.onboarding.CfnTemplate.asMap;
import static com.xammer.cloud.onboarding.CfnTemplate.canonical;
import static com.xammer.cloud.onboarding.CfnTemplate.flatten;
import static com.xammer.cloud.onboarding.CfnTemplate.minifiedLength;
import static com.xammer.cloud.onboarding.CfnTemplate.statementsOf;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * Contract for {@code xamops-autospotting-only-role.yml} at template version as-2026.12.1: the role
 * grants exactly the listed actions and nothing else. Static: the template is parsed from
 * {@code cloudformation/}, no AWS call is made. Adding or removing an action in the template fails
 * this test, so a permission change is always a reviewed change here too.
 *
 * <p>The write policy depends on parameters, so the test renders it for each of the four scope
 * combinations (region limit, opt-in tag) with a small resolver for the intrinsics the template uses.
 */
class AsOnlyTemplateContractTest {
    private static final Path CLOUDFORMATION = Path.of("..", "cloudformation");
    private static final String VERSION = "as-2026.12.1";
    private static final String ROLE = "AutoSpottingRole";
    private static final String POLICY = "AutoSpottingWritePolicy";
    private static final String NESTED_SHA256 = "e033ae7fdb3e58fc60005669a07dd1f0266b5653969e1d44bd60e0a482cc5b7a";
    /** The allowed actions with every scope off and no PassRole list. */
    private static final Set<String> BASE_ACTIONS = Set.of(
            "autoscaling:UpdateAutoScalingGroup", "autoscaling:CreateOrUpdateTags", "autoscaling:DeleteTags",
            "ec2:RunInstances", "ec2:CreateTags",
            "ec2:DescribeLaunchTemplates", "ec2:DescribeLaunchTemplateVersions", "ec2:DescribeInstanceTypes",
            "ec2:DescribeImages", "ec2:DescribeSubnets", "ssm:GetParameters");
    private static final String PASS_ROLE = "iam:PassRole";
    private static final Set<String> DENIED_ACTIONS = Set.of(
            "autoscaling:UpdateAutoScalingGroup", "autoscaling:CreateOrUpdateTags", "autoscaling:DeleteTags");
    private static final List<String> MARKER_TAG_KEYS = List.of("spot-enabled", "xamops:autospotting:group-id");
    /** Resource-tag keys of the Deny statements: the session policy's three plus ECS and the customer's. */
    private static final List<String> DENY_TAG_KEYS = List.of("eks:cluster-name",
            "elasticbeanstalk:environment-name", "karpenter.sh/discovery", "AmazonECSManaged", "xamops:never-touch");
    private static final String ASG_ARN = "arn:aws:autoscaling:*:123456789012:autoScalingGroup:*:autoScalingGroupName/*";
    /** One rendering: region limit, opt-in tag, PassRole list. */
    record Scope(String name, List<String> regions, boolean optIn, List<String> passRoles) {
        @Override
        public String toString() {
            return name;
        }
    }
    static Stream<Scope> scopes() {
        List<String> roles = List.of("arn:aws:iam::123456789012:role/app-instance-role");
        List<String> regions = List.of("eu-west-1", "us-east-1");
        return Stream.of(
                new Scope("none", List.of(), false, List.of()),
                new Scope("region", regions, false, List.of()),
                new Scope("optIn", List.of(), true, List.of()),
                new Scope("regionAndOptIn", regions, true, List.of()),
                new Scope("regionAndOptInAndPassRole", regions, true, roles));
    }
    private static CfnTemplate template() {
        return CfnTemplate.load(CLOUDFORMATION.resolve("xamops-autospotting-only-role.yml"));
    }
    // ------------------------------------------------------------------ 1. identity and trust
    @Test
    void theTemplateIsVersionedAndNamedLikeItsFamily() {
        CfnTemplate t = template();
        assertThat(asMap(t.section("Metadata").get("XamOps")))
                .containsEntry("TemplateVersion", VERSION).containsEntry("Family", "autospotting-only");
        assertThat(asMap(t.section("Outputs").get("TemplateVersion")).get("Value")).isEqualTo(VERSION);
        assertThat(t.type(ROLE)).isEqualTo("AWS::IAM::Role");
        assertThat(t.properties(ROLE).get("RoleName")).isEqualTo(Map.of("Fn::Sub", "XamOpsAutoSpottingRole${RoleNameSuffix}"));
        assertThat(t.properties(ROLE).get("Path")).isEqualTo("/");
        assertThat(t.properties(ROLE)).doesNotContainKeys("ManagedPolicyArns", "Policies", "PermissionsBoundary");
    }
    @Test
    void onlyTheOneBackendRoleMayAssumeTheRoleWithTheExternalIdAndTheFixedSessionName() {
        Map<String, Object> trust = asMap(template().properties(ROLE).get("AssumeRolePolicyDocument"));
        List<Object> statements = flatten(trust.get("Statement"));
        assertThat(statements).hasSize(1);
        Map<String, Object> statement = asMap(statements.get(0));
        assertThat(statement.get("Effect")).isEqualTo("Allow");
        assertThat(statement.get("Action")).isEqualTo("sts:AssumeRole");
        assertThat(statement.get("Principal")).isEqualTo(Map.of("AWS", Map.of("Ref", "XamOpsPrincipalRoleArn")));
        assertThat(statement.get("Condition")).isEqualTo(Map.of("StringEquals", Map.of(
                "sts:ExternalId", Map.of("Ref", "ExternalId"),
                "sts:RoleSessionName", "xamops-autospotting")));
        assertThat(asMap(template().section("Parameters").get("XamOpsPrincipalRoleArn"))).doesNotContainKey("Default");
        assertThat(asMap(template().section("Parameters").get("ExternalId"))).doesNotContainKey("Default")
                .containsEntry("NoEcho", true).containsEntry("MinLength", 32);
    }
    @Test
    void theSessionNameMatchesTheBackend() {
        assertThat("xamops-autospotting").isEqualTo(
                com.xammer.cloud.service.autospotting.aws.AwsSessionPolicies.SESSION_NAME);
    }
    @Test
    void theRoleIsReachedOnlyByTheOneAutoSpottingPolicy() {
        CfnTemplate t = template();
        assertThat(t.type(POLICY)).isEqualTo("AWS::IAM::Policy");
        assertThat(t.properties(POLICY).get("PolicyName")).isEqualTo("xamops-autospotting-only");
        assertThat(flatten(t.properties(POLICY).get("Roles"))).containsExactly(Map.of("Ref", ROLE));
        assertThat(t.roleStatements(ROLE)).allMatch(s -> s.source().equals("policy:" + POLICY));
    }
    // ------------------------------------------------------------------ 2. the exact permission list
    @ParameterizedTest
    @MethodSource("scopes")
    void theRenderedPolicyAllowsExactlyTheListedActions(Scope scope) {
        List<Statement> allows = render(scope).stream().filter(s -> "Allow".equals(s.body().get("Effect"))).toList();
        Set<String> granted = new TreeSet<>();
        allows.forEach(s -> granted.addAll(s.actions()));
        Set<String> expected = new TreeSet<>(BASE_ACTIONS);
        if (!scope.passRoles().isEmpty()) {
            expected.add(PASS_ROLE);
        }
        assertThat(granted).isEqualTo(expected);
        assertThat(allows).allMatch(s -> !s.body().containsKey("NotAction") && !s.body().containsKey("NotResource"));
    }
    @ParameterizedTest
    @MethodSource("scopes")
    void noActionIsAWildcardAndEveryWriteNamesAResource(Scope scope) {
        for (Statement s : render(scope)) {
            assertThat(s.actions()).as(s.toString()).noneMatch(a -> a.contains("*"));
            if (s.actions().stream().anyMatch(a -> !a.contains(":Describe") && !a.equals("ssm:GetParameters"))) {
                if (s.actions().contains("ec2:RunInstances")) {
                    // Resource '*' is the only form RunInstances takes here; the launch template ARN condition scopes it.
                    assertThat(asMap(s.condition())).as(s.toString()).containsKey("ArnLike");
                } else {
                    assertThat(s.resources()).as(s.toString()).doesNotContain("*").isNotEmpty();
                }
            }
            if (s.condition() != null) {
                assertThat(asMap(s.condition())).as(s.toString()).isNotEmpty();
            }
        }
        assertThat(render(scope)).noneMatch(s -> s.actions().stream().anyMatch(a ->
                a.equals("autoscaling:StartInstanceRefresh") || a.startsWith("autoscaling:Describe")
                        || a.equals("ec2:TerminateInstances") || a.equals("iam:CreateServiceLinkedRole")));
    }
    @ParameterizedTest
    @MethodSource("scopes")
    void exactlyOneVariantOfEachScopedGroupRenders(Scope scope) {
        List<Statement> statements = render(scope);
        assertThat(sidsStartingWith(statements, "AsUpdateGroups")).hasSize(1);
        assertThat(sidsStartingWith(statements, "AsMarkerTags")).hasSize(1);
        assertThat(sidsStartingWith(statements, "AsLaunchTemplateUse")).hasSize(1);
        assertThat(sidsStartingWith(statements, "AsPassRoleToEc2")).hasSize(scope.passRoles().isEmpty() ? 0 : 1);
        assertThat(statements).extracting(Statement::sid).doesNotHaveDuplicates();
        String suffix = (scope.regions().isEmpty() ? "" : "Region") + (scope.optIn() ? "OptIn" : "");
        assertThat(sidsStartingWith(statements, "AsUpdateGroups")).containsExactly("AsUpdateGroups" + suffix);
        assertThat(sidsStartingWith(statements, "AsMarkerTags")).containsExactly("AsMarkerTags" + suffix);
    }
    @ParameterizedTest
    @MethodSource("scopes")
    void scopesNarrowTheGroupChangingStatementsAndNeverWidenThem(Scope scope) {
        for (Statement s : render(scope)) {
            if (s.sid().startsWith("AsUpdateGroups") || s.sid().startsWith("AsMarkerTags")) {
                assertThat(s.resources()).containsExactly(ASG_ARN);
                Map<String, Object> condition = s.condition() == null ? Map.of() : asMap(s.condition());
                Map<String, Object> equals = condition.containsKey("StringEquals")
                        ? asMap(condition.get("StringEquals")) : Map.of();
                assertThat(equals.containsKey("aws:RequestedRegion")).as(s.sid()).isEqualTo(!scope.regions().isEmpty());
                assertThat(equals.containsKey("autoscaling:ResourceTag/xamops:autospotting")).as(s.sid())
                        .isEqualTo(scope.optIn());
                if (!scope.regions().isEmpty()) {
                    assertThat(equals.get("aws:RequestedRegion")).isEqualTo(scope.regions());
                }
                if (s.sid().startsWith("AsMarkerTags")) {
                    assertThat(condition.get("ForAllValues:StringEquals")).isEqualTo(
                            Map.of("aws:TagKeys", MARKER_TAG_KEYS));
                    assertThat(s.actions()).containsExactlyInAnyOrder(
                            "autoscaling:CreateOrUpdateTags", "autoscaling:DeleteTags");
                } else {
                    assertThat(s.actions()).containsExactly("autoscaling:UpdateAutoScalingGroup");
                }
            }
            if (s.sid().startsWith("AsLaunchTemplateUse")) {
                assertThat(s.sid().endsWith("Region")).isEqualTo(!scope.regions().isEmpty());
            }
        }
    }
    @ParameterizedTest
    @MethodSource("scopes")
    void passRoleGoesToEc2OnlyAndOnlyToTheNamedRoles(Scope scope) {
        List<Statement> passRole = render(scope).stream().filter(s -> s.actions().contains(PASS_ROLE)).toList();
        if (scope.passRoles().isEmpty()) {
            assertThat(passRole).isEmpty();
            return;
        }
        assertThat(passRole).hasSize(1);
        assertThat(passRole.get(0).resources()).isEqualTo(new ArrayList<Object>(scope.passRoles()));
        assertThat(passRole.get(0).condition()).isEqualTo(
                Map.of("StringEquals", Map.of("iam:PassedToService", "ec2.amazonaws.com")));
    }
    @ParameterizedTest
    @MethodSource("scopes")
    void theLaunchAndTaggingGrantsAreBoundToThisAccount(Scope scope) {
        List<Statement> statements = render(scope);
        Statement runInstances = only(statements, s -> s.actions().contains("ec2:RunInstances"));
        assertThat(asMap(asMap(runInstances.condition()).get("ArnLike")).get("ec2:LaunchTemplate"))
                .isEqualTo("arn:aws:ec2:*:123456789012:launch-template/*");
        Statement createTags = only(statements, s -> s.actions().contains("ec2:CreateTags"));
        assertThat(createTags.resources()).containsExactly("arn:aws:ec2:*:123456789012:*/*");
        assertThat(createTags.condition()).isEqualTo(Map.of("StringEquals", Map.of("ec2:CreateAction", "RunInstances")));
        Statement ssm = only(statements, s -> s.actions().contains("ssm:GetParameters"));
        assertThat(ssm.resources()).containsExactly("arn:aws:ssm:*::parameter/aws/service/*");
        Statement describes = only(statements, s -> s.sid().equals("AsLaunchValidationReads"));
        assertThat(describes.actions()).containsExactlyInAnyOrder("ec2:DescribeLaunchTemplates",
                "ec2:DescribeLaunchTemplateVersions", "ec2:DescribeInstanceTypes", "ec2:DescribeImages",
                "ec2:DescribeSubnets");
    }
    // ------------------------------------------------------------------ 3. Deny statements
    @ParameterizedTest
    @MethodSource("scopes")
    void groupsOwnedByOtherServicesOrMarkedByTheCustomerAreNeverChanged(Scope scope) {
        List<Statement> denies = render(scope).stream().filter(s -> "Deny".equals(s.body().get("Effect"))).toList();
        assertThat(denies).hasSize(DENY_TAG_KEYS.size());
        List<String> keys = new ArrayList<>();
        for (Statement deny : denies) {
            assertThat(deny.actions()).containsExactlyInAnyOrderElementsOf(DENIED_ACTIONS);
            assertThat(deny.resources()).containsExactly(ASG_ARN);
            Map<String, Object> nulls = asMap(asMap(deny.condition()).get("Null"));
            assertThat(asMap(deny.condition())).containsOnlyKeys("Null");
            assertThat(nulls).hasSize(1);
            String key = nulls.keySet().iterator().next();
            assertThat(key).startsWith("aws:ResourceTag/");
            assertThat(nulls.get(key)).isEqualTo("false");
            keys.add(key.substring("aws:ResourceTag/".length()));
        }
        assertThat(keys).containsExactlyInAnyOrderElementsOf(DENY_TAG_KEYS);
    }
    @Test
    void theDenyListCoversEveryKeyTheSessionPolicyProtects() throws ReflectiveOperationException {
        assertThat(DENY_TAG_KEYS).containsAll(sessionPolicyKeys("denyManagedTagKeys"));
        assertThat(MARKER_TAG_KEYS).containsExactlyInAnyOrderElementsOf(sessionPolicyKeys("markerTagKeys"));
    }
    /** The session policy's key lists are package-private; read them rather than widen main code. */
    @SuppressWarnings("unchecked")
    private static List<String> sessionPolicyKeys(String method) throws ReflectiveOperationException {
        java.lang.reflect.Method m = com.xammer.cloud.service.autospotting.aws.AwsSessionPolicies.class
                .getDeclaredMethod(method);
        m.setAccessible(true);
        return (List<String>) m.invoke(null);
    }
    // ------------------------------------------------------------------ 4. size
    @ParameterizedTest
    @MethodSource("scopes")
    void theRenderedPolicyLeavesRoomInTheInlinePolicyLimit(Scope scope) {
        Map<String, Object> document = Map.of("Version", "2012-10-17", "Statement",
                render(scope).stream().map(Statement::body).toList());
        assertThat(minifiedLength(document)).isLessThan(5000);
        assertThat(minifiedLength(document)).isLessThan(10240);
    }
    // ------------------------------------------------------------------ 5. events and outputs
    @Test
    void theEventsStackIsAlwaysDeployedAndTheNestedTemplateIsUnchanged() throws IOException {
        CfnTemplate t = template();
        assertThat(t.type("AutoSpottingEventsStack")).isEqualTo("AWS::CloudFormation::Stack");
        assertThat(t.resource("AutoSpottingEventsStack")).doesNotContainKey("Condition");
        assertThat(t.section("Parameters")).doesNotContainKey("EnableAutoSpottingEvents");
        assertThat(t.properties("AutoSpottingEventsStack")).containsEntry("TimeoutInMinutes", 20);
        assertThat(asMap(t.properties("AutoSpottingEventsStack").get("Parameters"))).containsOnlyKeys(
                "XamOpsAutoSpottingQueueUrl", "XamOpsFailureBusArn", "ResourceSuffix");
        assertThat(t.section("Outputs")).containsKeys("TemplateVersion", "AutoSpottingRoleArn", "AutoSpottingRoleName",
                "AutoSpottingStatus", "AutoSpottingForwarderRoleId", "AutoSpottingEventRegions",
                "AutoSpottingEventRegionsSkipped");
        byte[] nested = Files.readAllBytes(CLOUDFORMATION.resolve("xamops-autospotting-events-nested.yaml"));
        try {
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(nested)))
                    .as("the nested events template is not edited by this change").isEqualTo(NESTED_SHA256);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
    // ------------------------------------------------------------------ rendering
    private static List<Statement> render(Scope scope) {
        CfnTemplate t = template();
        Map<String, Object> params = Map.of(
                "AllowedRegions", scope.regions(),
                "RequireOptInTag", scope.optIn() ? "true" : "false",
                "AutoSpottingPassRoleArns", scope.passRoles());
        Resolver resolver = new Resolver(t.section("Conditions"), params);
        Object document = resolver.resolve(t.properties(POLICY).get("PolicyDocument"));
        return statementsOf(document, "policy:" + POLICY);
    }
    private static List<String> sidsStartingWith(List<Statement> statements, String prefix) {
        return statements.stream().map(Statement::sid).filter(sid -> sid.startsWith(prefix)).toList();
    }
    private static Statement only(List<Statement> statements, java.util.function.Predicate<Statement> test) {
        List<Statement> found = statements.stream().filter(test).toList();
        assertThat(found).hasSize(1);
        return found.get(0);
    }
    /** Evaluates the intrinsics the template's policy uses, for one set of parameter values. */
    private static final class Resolver {
        private final Map<String, Object> conditions;
        private final Map<String, Object> params;
        Resolver(Map<String, Object> conditions, Map<String, Object> params) {
            this.conditions = conditions;
            this.params = params;
        }
        private static final Object NO_VALUE = new Object();
        Object resolve(Object value) {
            Object out = eval(value);
            return out == NO_VALUE ? null : out;
        }
        private Object eval(Object value) {
            if (value instanceof List<?> list) {
                List<Object> out = new ArrayList<>();
                for (Object element : list) {
                    Object resolved = eval(element);
                    if (resolved == NO_VALUE) {
                        continue;
                    }
                    if (resolved instanceof List<?> inner && element instanceof Map<?, ?> m && m.containsKey("Ref")) {
                        out.addAll(inner);
                    } else {
                        out.add(resolved);
                    }
                }
                return out;
            }
            if (!(value instanceof Map<?, ?> raw)) {
                return value;
            }
            Map<String, Object> map = asMap(raw);
            if (map.size() == 1) {
                String key = map.keySet().iterator().next();
                Object arg = map.get(key);
                switch (key) {
                    case "Ref":
                        if ("AWS::NoValue".equals(arg)) {
                            return NO_VALUE;
                        }
                        assertThat(params).as("parameter " + arg).containsKey(String.valueOf(arg));
                        return params.get(String.valueOf(arg));
                    case "Fn::If": {
                        List<?> args = (List<?>) arg;
                        return eval(condition(String.valueOf(args.get(0))) ? args.get(1) : args.get(2));
                    }
                    case "Fn::Sub":
                        return String.valueOf(arg).replace("${AWS::Partition}", "aws")
                                .replace("${AWS::AccountId}", "123456789012");
                    default:
                        // other intrinsics are not used inside the policy document
                }
            }
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, Object> e : map.entrySet()) {
                Object resolved = eval(e.getValue());
                if (resolved != NO_VALUE) {
                    out.put(e.getKey(), resolved);
                }
            }
            return out;
        }
        private boolean condition(String name) {
            return test(conditions.get(name));
        }
        private boolean test(Object expression) {
            Map<String, Object> map = asMap(expression);
            String key = map.keySet().iterator().next();
            Object arg = map.get(key);
            return switch (key) {
                case "Condition" -> condition(String.valueOf(arg));
                case "Fn::Not" -> !test(((List<?>) arg).get(0));
                case "Fn::And" -> ((List<?>) arg).stream().allMatch(this::test);
                case "Fn::Or" -> ((List<?>) arg).stream().anyMatch(this::test);
                case "Fn::Equals" -> {
                    List<?> args = (List<?>) arg;
                    yield canonical(operand(args.get(0))).equals(canonical(operand(args.get(1))));
                }
                default -> throw new AssertionError("Unsupported condition function " + key);
            };
        }
        private Object operand(Object value) {
            if (value instanceof Map<?, ?> raw && raw.size() == 1) {
                Map<String, Object> map = asMap(raw);
                if (map.containsKey("Ref")) {
                    return params.get(String.valueOf(map.get("Ref")));
                }
                if (map.containsKey("Fn::Join")) {
                    List<?> args = (List<?>) map.get("Fn::Join");
                    Object list = operand(args.get(1));
                    return String.join(String.valueOf(args.get(0)),
                            ((List<?>) list).stream().map(String::valueOf).toList());
                }
            }
            return value;
        }
    }
}
