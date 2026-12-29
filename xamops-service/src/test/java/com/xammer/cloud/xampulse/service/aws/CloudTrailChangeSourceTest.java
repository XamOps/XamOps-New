package com.xammer.cloud.xampulse.service.aws;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityEvent;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityPage;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityQuery;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.FilterKind;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.Status;
import com.xammer.cloud.xampulse.service.change.ChangeSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.CloudTrailException;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;
import software.amazon.awssdk.services.cloudtrail.model.Resource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
/**
 * CloudTrailChangeSource: the mutating-event allowlist, mapping per event family, secrets never kept, CloudTrail
 * failures as missing data, and the lookup bound to the one account asked for. Mapping tests mock the shared lookup;
 * end-to-end tests run the real {@link CloudTrailLookupService} over a mocked CloudTrail client.
 */
class CloudTrailChangeSourceTest {
    private static final Instant FROM = Instant.parse("2026-12-24T08:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-24T10:05:00Z");
    private static final Instant AT = Instant.parse("2026-12-24T09:40:00Z");
    private static final String ALICE = "arn:aws:iam::123456789012:user/alice";
    private final CloudActivityLookup lookup = mock(CloudActivityLookup.class);
    private final CloudTrailChangeSource source = new CloudTrailChangeSource(lookup);
    private static ActivityEvent ev(String id, String source, String name, boolean readOnly, String errorCode,
                                    List<String> resources, Map<String, String> params) {
        return new ActivityEvent(AT, "us-east-1", id, name, source + ".amazonaws.com", ALICE, "IAMUser", "203.0.113.9",
                "aws-cli", errorCode, readOnly, resources, params);
    }
    private static ActivityEvent write(String id, String source, String name, Map<String, String> params, String... resources) {
        return ev(id, source, name, false, null, List.of(resources), params);
    }
    private ChangeSource.Read answer(Status status, boolean truncated, ActivityEvent... events) {
        when(lookup.lookup(any())).thenReturn(new ActivityPage(status, List.of(events), truncated, "note"));
        return source.changes(42L, List.of("us-east-1"), FROM, TO);
    }
    private static ChangeEvent only(ChangeSource.Read r) {
        assertThat(r.changes()).hasSize(1);
        return r.changes().getFirst();
    }
    // ------------------------------------------------- mapping per family
    @Test
    void aSecurityGroupChangeIsANetworkChangeOnTheGroupAndInstance() {
        ChangeEvent c = only(answer(Status.OK, false, write("ev-1", "ec2", "AuthorizeSecurityGroupIngress",
                Map.of("groupId", "sg-0123", "cidrIp", "0.0.0.0/0", "fromPort", "22"), "sg-0123")));
        assertThat(c.changeId()).isEqualTo("ev-1");
        assertThat(c.accountId()).isEqualTo(42L);
        assertThat(c.ts()).isEqualTo(AT);
        assertThat(c.source()).isEqualTo("CLOUDTRAIL");
        assertThat(c.category()).isEqualTo("NETWORK");
        assertThat(c.status()).isEqualTo("SUCCEEDED");
        assertThat(c.title()).isEqualTo("Security group sg-0123 ingress changed");
        assertThat(c.actor()).isEqualTo(ALICE);
        assertThat(c.region()).isEqualTo("us-east-1");
        assertThat(c.resources()).containsExactly("sg-0123");
        assertThat(c.url()).isNull();
        assertThat(c.detail()).contains("AuthorizeSecurityGroupIngress").contains("sg-0123");
    }
    @Test
    void computeAndScalingEvents() {
        Map<String, String[]> cases = new LinkedHashMap<>();
        cases.put("ec2|ModifyInstanceAttribute|instanceId|i-0abc", new String[]{"INFRA", "Instance i-0abc attribute changed"});
        cases.put("ec2|StopInstances|instanceId|i-0abc,i-0def", new String[]{"INFRA", "Instance i-0abc stopped"});
        cases.put("ec2|CreateLaunchTemplateVersion|launchTemplateId|lt-01", new String[]{"INFRA", "Launch template lt-01 new version"});
        cases.put("ec2|ModifyVolume|volumeId|vol-01", new String[]{"INFRA", "Volume vol-01 modified"});
        cases.put("autoscaling|UpdateAutoScalingGroup|autoScalingGroupName|web-asg", new String[]{"SCALING", "Auto Scaling group web-asg updated"});
        cases.put("autoscaling|SetDesiredCapacity|autoScalingGroupName|web-asg", new String[]{"SCALING", "Auto Scaling group web-asg desired capacity set"});
        cases.put("autoscaling|PutScalingPolicy|autoScalingGroupName|web-asg", new String[]{"SCALING", "Scaling policy changed on web-asg"});
        cases.put("autoscaling|StartInstanceRefresh|autoScalingGroupName|web-asg", new String[]{"DEPLOY", "Instance refresh started on web-asg"});
        assertMapped(cases);
        ChangeEvent stop = only(answer(Status.OK, false, write("s", "ec2", "StopInstances", Map.of("instanceId", "i-0abc,i-0def"))));
        assertThat(stop.resources()).containsExactly("i-0abc", "i-0def");
        ChangeEvent asg = only(answer(Status.OK, false, write("a", "autoscaling", "UpdateAutoScalingGroup", Map.of("autoScalingGroupName", "web-asg"))));
        assertThat(asg.resources()).containsExactly("web-asg");
    }
    @Test
    void networkEvents() {
        Map<String, String[]> cases = new LinkedHashMap<>();
        cases.put("ec2|RevokeSecurityGroupIngress|groupId|sg-1", new String[]{"NETWORK", "Security group sg-1 ingress changed"});
        cases.put("ec2|AuthorizeSecurityGroupEgress|groupId|sg-1", new String[]{"NETWORK", "Security group sg-1 egress changed"});
        cases.put("ec2|RevokeSecurityGroupEgress|groupId|sg-1", new String[]{"NETWORK", "Security group sg-1 egress changed"});
        cases.put("ec2|ModifySecurityGroupRules|groupId|sg-1", new String[]{"NETWORK", "Security group sg-1 rules changed"});
        cases.put("ec2|CreateRoute|routeTableId|rtb-1", new String[]{"NETWORK", "Route added to rtb-1"});
        cases.put("ec2|ReplaceRoute|routeTableId|rtb-1", new String[]{"NETWORK", "Route replaced in rtb-1"});
        cases.put("ec2|DeleteRoute|routeTableId|rtb-1", new String[]{"NETWORK", "Route deleted from rtb-1"});
        cases.put("elasticloadbalancing|ModifyListener|listenerArn|arn:aws:elasticloadbalancing:us-east-1:123456789012:listener/app/shop-lb/50dc6c495c0c9188/f2f7dc8efc522ab2",
                new String[]{"NETWORK", "Load balancer listener changed on shop-lb"});
        cases.put("elasticloadbalancing|ModifyRule|ruleArn|arn:aws:elasticloadbalancing:us-east-1:123456789012:listener-rule/app/shop-lb/50dc/f2f7/9683",
                new String[]{"NETWORK", "Load balancer rule changed on shop-lb"});
        cases.put("elasticloadbalancing|ModifyTargetGroup|targetGroupArn|arn:aws:elasticloadbalancing:us-east-1:123456789012:targetgroup/web-tg/73e2d6bc24d8a067",
                new String[]{"NETWORK", "Target group web-tg changed"});
        cases.put("route53|ChangeResourceRecordSets|hostedZoneId|Z123", new String[]{"NETWORK", "DNS records changed in hosted zone Z123"});
        assertMapped(cases);
    }
    @Test
    void deployEventsIncludingLambdasVersionedNames() {
        Map<String, String[]> cases = new LinkedHashMap<>();
        cases.put("ecs|UpdateService|service|checkout", new String[]{"DEPLOY", "ECS service checkout updated"});
        cases.put("lambda|UpdateFunctionCode20150331v2|functionName|resize", new String[]{"DEPLOY", "Lambda function resize code updated"});
        cases.put("lambda|UpdateFunctionConfiguration20150331v2|functionName|arn:aws:lambda:us-east-1:123456789012:function:resize",
                new String[]{"CONFIG", "Lambda function resize configuration changed"});
        cases.put("lambda|UpdateAlias20150331|functionName|resize", new String[]{"DEPLOY", "Lambda alias of resize updated"});
        cases.put("codedeploy|CreateDeployment|deploymentGroupName|web-dg", new String[]{"DEPLOY", "CodeDeploy deployment started for web-dg"});
        cases.put("elasticbeanstalk|UpdateEnvironment|environmentName|shop-prod", new String[]{"DEPLOY", "Elastic Beanstalk environment shop-prod updated"});
        cases.put("cloudformation|UpdateStack|stackName|shop", new String[]{"DEPLOY", "CloudFormation stack shop update started"});
        cases.put("cloudformation|ExecuteChangeSet|stackName|shop", new String[]{"DEPLOY", "CloudFormation change set executed on shop"});
        cases.put("eks|UpdateNodegroupConfig|nodegroupName|ng-1", new String[]{"SCALING", "EKS node group ng-1 configuration updated"});
        cases.put("eks|UpdateNodegroupVersion|nodegroupName|ng-1", new String[]{"DEPLOY", "EKS node group ng-1 version update started"});
        cases.put("eks|UpdateClusterConfig|clusterName|prod", new String[]{"CONFIG", "EKS cluster prod configuration updated"});
        assertMapped(cases);
        ChangeEvent ecs = only(answer(Status.OK, false, write("e", "ecs", "UpdateService", Map.of("cluster", "prod", "service", "checkout",
                "taskDefinition", "arn:aws:ecs:us-east-1:123456789012:task-definition/checkout:42"))));
        assertThat(ecs.version()).isEqualTo("checkout:42");
        assertThat(ecs.resources()).containsExactly("prod", "checkout");
        ChangeEvent cfn = only(answer(Status.OK, false, write("c", "cloudformation", "UpdateStack", Map.of("stackName", "shop"))));
        assertThat(cfn.status()).isEqualTo("STARTED");
    }
    @Test
    void dataAndConfigEvents() {
        Map<String, String[]> cases = new LinkedHashMap<>();
        cases.put("rds|ModifyDBInstance|dBInstanceIdentifier|orders-db", new String[]{"DATABASE", "Database orders-db modified"});
        cases.put("rds|RebootDBInstance|dBInstanceIdentifier|orders-db", new String[]{"DATABASE", "Database orders-db rebooted"});
        cases.put("rds|ModifyDBParameterGroup|dBParameterGroupName|pg-orders", new String[]{"DATABASE", "DB parameter group pg-orders changed"});
        cases.put("elasticache|ModifyCacheCluster|cacheClusterId|sessions", new String[]{"DATABASE", "Cache cluster sessions modified"});
        cases.put("ssm|SendCommand|documentName|AWS-RunShellScript", new String[]{"CONFIG", "SSM command AWS-RunShellScript sent"});
        cases.put("secretsmanager|UpdateSecret|secretId|prod/db", new String[]{"CONFIG", "Secret prod/db updated (value not shown)"});
        cases.put("secretsmanager|PutSecretValue|secretId|prod/db", new String[]{"CONFIG", "Secret prod/db value changed (value not shown)"});
        assertMapped(cases);
        ChangeEvent ssm = only(answer(Status.OK, false, write("p", "ssm", "PutParameter", Map.of(),
                "arn:aws:ssm:us-east-1:123456789012:parameter/app/db-url")));
        assertThat(ssm.title()).isEqualTo("SSM parameter db-url changed (value not shown)");
        ChangeEvent bare = only(answer(Status.OK, false, write("p2", "ssm", "PutParameter", Map.of())));
        assertThat(bare.title()).isEqualTo("SSM parameter changed (value not shown)");
        ChangeEvent cmd = only(answer(Status.OK, false, write("c", "ssm", "SendCommand",
                Map.of("documentName", "AWS-RunShellScript", "instanceIds", "i-0abc,i-0def"))));
        assertThat(cmd.resources()).containsExactly("i-0abc", "i-0def");
    }
    private void assertMapped(Map<String, String[]> cases) {
        int i = 0;
        for (var e : cases.entrySet()) {
            String[] k = e.getKey().split("\\|", 4);
            ChangeEvent c = only(answer(Status.OK, false, write("ev-" + i++, k[0], k[1], Map.of(k[2], k[3]))));
            assertThat(c.category()).as(e.getKey()).isEqualTo(e.getValue()[0]);
            assertThat(c.title()).as(e.getKey()).isEqualTo(e.getValue()[1]);
            assertThat(c.source()).isEqualTo("CLOUDTRAIL");
        }
    }
    // ------------------------------------------------- allowlist
    @Test
    void readsTagsFailedCallsAndUnlistedEventsAreDropped() {
        ChangeSource.Read r = answer(Status.OK, false,
                ev("r1", "ec2", "DescribeInstances", true, null, List.of(), Map.of()),
                ev("r2", "lambda", "GetFunction20150331v2", true, null, List.of(), Map.of()),
                ev("r3", "s3", "ListBuckets", true, null, List.of(), Map.of()),
                // A read even when CloudTrail did not flag it read-only.
                write("r4", "ec2", "DescribeSecurityGroups", Map.of()),
                write("t1", "ec2", "CreateTags", Map.of("instanceId", "i-0abc")),
                write("t2", "lambda", "TagResource20170331v2", Map.of()),
                write("x1", "signin", "ConsoleLogin", Map.of()),
                // Same event name, other service: not ECS.
                write("x2", "servicediscovery", "UpdateService", Map.of()),
                // A write flagged read-only is not trusted as a change.
                ev("x3", "ec2", "AuthorizeSecurityGroupIngress", true, null, List.of(), Map.of()),
                // A call that failed changed nothing.
                ev("f1", "ec2", "AuthorizeSecurityGroupIngress", false, "Client.UnauthorizedOperation", List.of(), Map.of("groupId", "sg-1")),
                write("ok", "ecs", "UpdateService", Map.of("service", "checkout")));
        assertThat(r.changes()).extracting(ChangeEvent::changeId).containsExactly("ok");
        assertThat(r.missing()).isNull();
    }
    @Test
    void noAllowlistedEventIsAReadOrTagCall() {
        assertThat(CloudTrailChangeSource.SPECS.keySet()).allSatisfy(k -> {
            String name = k.substring(k.indexOf('|') + 1);
            assertThat(name).doesNotStartWith("Get").doesNotStartWith("List").doesNotStartWith("Describe")
                    .doesNotContain("Tag");
        });
    }
    @Test
    void theVersionSuffixIsRemovedBeforeMatching() {
        assertThat(CloudTrailChangeSource.baseName("UpdateFunctionCode20150331v2")).isEqualTo("UpdateFunctionCode");
        assertThat(CloudTrailChangeSource.baseName("UpdateAlias20150331")).isEqualTo("UpdateAlias");
        assertThat(CloudTrailChangeSource.baseName("PutFunctionConcurrency20171031")).isEqualTo("PutFunctionConcurrency");
        assertThat(CloudTrailChangeSource.baseName("UpdateService")).isEqualTo("UpdateService");
        assertThat(CloudTrailChangeSource.baseName(null)).isEmpty();
    }
    // ------------------------------------------------- query, budget and failures
    @Test
    void oneLookupAsksForWriteEventsOfTheAccountInAtMostThreeRegions() {
        when(lookup.lookup(any())).thenReturn(new ActivityPage(Status.OK, List.of(), false, null));
        source.changes(42L, List.of("us-east-1", "eu-west-1", "us-east-1", "ap-south-1", "sa-east-1"), FROM, TO);
        ArgumentCaptor<ActivityQuery> q = ArgumentCaptor.forClass(ActivityQuery.class);
        verify(lookup).lookup(q.capture());
        assertThat(q.getValue().cloudAccountId()).isEqualTo(42L);
        assertThat(q.getValue().regions()).containsExactly("us-east-1", "eu-west-1", "ap-south-1");
        assertThat(q.getValue().from()).isEqualTo(FROM);
        assertThat(q.getValue().to()).isEqualTo(TO);
        assertThat(q.getValue().filter().kind()).isEqualTo(FilterKind.READ_ONLY);
        assertThat(q.getValue().filter().value()).isEqualTo("false");
        assertThat(q.getValue().writesOnly()).isTrue();
        assertThat(q.getValue().maxEvents()).isEqualTo(CloudActivityLookup.HARD_CAP);
        assertThat(q.getValue().cacheScope()).isNotNull();
    }
    private static ActivityEvent in(String region, String id, String source, String name, Map<String, String> params) {
        return new ActivityEvent(AT, region, id, name, source + ".amazonaws.com", ALICE, "IAMUser", "203.0.113.9",
                "aws-cli", null, false, List.of(), params);
    }
    @Test
    void usEast1TakesARegionSlotForRoute53WhenTheHostsAreElsewhere() {
        when(lookup.lookup(any())).thenReturn(new ActivityPage(Status.OK, List.of(
                in("us-east-1", "dns", "route53", "ChangeResourceRecordSets", Map.of("hostedZoneId", "Z123")),
                in("us-east-1", "sg-use1", "ec2", "AuthorizeSecurityGroupIngress", Map.of("groupId", "sg-1")),
                in("eu-west-1", "sg-euw1", "ec2", "AuthorizeSecurityGroupIngress", Map.of("groupId", "sg-2"))), false, null));
        ChangeSource.Read r = source.changes(42L, List.of("eu-west-1", "ap-south-1", "sa-east-1"), FROM, TO);
        ArgumentCaptor<ActivityQuery> q = ArgumentCaptor.forClass(ActivityQuery.class);
        verify(lookup).lookup(q.capture());
        // Still 3 regions (at most 9 calls): us-east-1 takes the last slot.
        assertThat(q.getValue().regions()).containsExactly("eu-west-1", "ap-south-1", "us-east-1");
        // From that slot only global-service events are kept; a DNS change carries no region.
        assertThat(r.changes()).extracting(ChangeEvent::changeId).containsExactly("dns", "sg-euw1");
        assertThat(r.changes().getFirst().title()).isEqualTo("DNS records changed in hosted zone Z123");
        assertThat(r.changes().getFirst().region()).isNull();
    }
    @Test
    void withUsEast1AmongTheHostRegionsEveryEventOfItIsKept() {
        when(lookup.lookup(any())).thenReturn(new ActivityPage(Status.OK, List.of(
                in("us-east-1", "dns", "route53", "ChangeResourceRecordSets", Map.of("hostedZoneId", "Z123")),
                in("us-east-1", "sg-use1", "ec2", "AuthorizeSecurityGroupIngress", Map.of("groupId", "sg-1"))), false, null));
        ChangeSource.Read r = source.changes(42L, List.of("eu-west-1", "us-east-1"), FROM, TO);
        ArgumentCaptor<ActivityQuery> q = ArgumentCaptor.forClass(ActivityQuery.class);
        verify(lookup).lookup(q.capture());
        assertThat(q.getValue().regions()).containsExactly("eu-west-1", "us-east-1");
        assertThat(r.changes()).extracting(ChangeEvent::changeId).containsExactly("dns", "sg-use1");
        // A host region with fewer than 3 regions gains us-east-1 without losing one.
        source.changes(42L, List.of("eu-west-1"), FROM, TO.plusSeconds(60));
        ArgumentCaptor<ActivityQuery> q2 = ArgumentCaptor.forClass(ActivityQuery.class);
        verify(lookup, org.mockito.Mockito.times(2)).lookup(q2.capture());
        assertThat(q2.getAllValues().get(1).regions()).containsExactly("eu-west-1", "us-east-1");
    }
    @Test
    void cloudTrailFailuresComeBackAsMissingData() {
        assertThat(answer(Status.THROTTLED, false).missing()).isEqualTo(CloudTrailChangeSource.MISSING_THROTTLED);
        assertThat(answer(Status.ACCESS_DENIED, false).missing()).isEqualTo(CloudTrailChangeSource.MISSING_ACCESS_DENIED);
        assertThat(answer(Status.ERROR, false).missing()).isEqualTo(CloudTrailChangeSource.MISSING_ERROR);
        assertThat(answer(Status.OK, true).missing()).isEqualTo(CloudTrailChangeSource.MISSING_TRUNCATED);
        ChangeSource.Read partial = answer(Status.PARTIAL, true, write("p", "ecs", "UpdateService", Map.of("service", "checkout")));
        assertThat(partial.missing()).isEqualTo(CloudTrailChangeSource.MISSING_PARTIAL);
        assertThat(partial.changes()).hasSize(1);
        ChangeSource.Read azure = answer(Status.NOT_SUPPORTED, false);
        assertThat(azure.missing()).isNull();
        assertThat(azure.changes()).isEmpty();
        when(lookup.lookup(any())).thenReturn(null);
        assertThat(source.changes(42L, List.of(), FROM, TO).missing()).isEqualTo(CloudTrailChangeSource.MISSING_ERROR);
    }
    @Test
    void anEmptyWindowIsNotLookedUp() {
        assertThat(source.changes(42L, List.of(), TO, FROM).changes()).isEmpty();
        assertThat(source.changes(null, List.of(), FROM, TO).changes()).isEmpty();
        verify(lookup, never()).lookup(any());
    }
    // ------------------------------------------------- end to end through the shared CloudTrail adapter
    private static CloudAccount account(Long id, String awsId) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setAwsAccountId(awsId);
        a.setProvider("AWS");
        return a;
    }
    private static Event cloudTrail(String id, String source, String name, String requestParameters, String... resources) {
        List<Resource> rs = new ArrayList<>();
        for (String r : resources) {
            rs.add(Resource.builder().resourceName(r).build());
        }
        String detail = """
                {"awsRegion":"us-east-1","userIdentity":{"type":"AssumedRole","arn":"arn:aws:sts::123456789012:assumed-role/Deployer/ci"},
                 "requestParameters":%s,
                 "responseElements":{"version":"7","tier":"Standard","secretString":"resp-secret"}}
                """.formatted(requestParameters);
        return Event.builder().eventId(id).eventName(name).eventSource(source + ".amazonaws.com").eventTime(AT)
                .readOnly("false").resources(rs).cloudTrailEvent(detail).build();
    }
    private record Wired(CloudTrailChangeSource source, CloudTrailClient client, AwsClientProvider aws) {}
    private static Wired wired() {
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        AwsClientProvider aws = mock(AwsClientProvider.class);
        CloudTrailClient client = mock(CloudTrailClient.class);
        when(accounts.findById(42L)).thenReturn(Optional.of(account(42L, "123456789012")));
        when(accounts.findById(43L)).thenReturn(Optional.of(account(43L, "210987654321")));
        CloudAccount azure = new CloudAccount();
        azure.setId(44L);
        azure.setProvider("Azure");
        azure.setAzureSubscriptionId("904f8213-cabb-4591-b6e4-2cb80ac93158");
        when(accounts.findById(44L)).thenReturn(Optional.of(azure));
        when(aws.getCloudTrailClient(any(), anyString())).thenReturn(client);
        CloudTrailLookupServiceTest.MutableClock clock = new CloudTrailLookupServiceTest.MutableClock();
        CloudTrailLookupService adapter = new CloudTrailLookupService(accounts, aws, clock, d -> clock.now = clock.now.plus(d));
        return new Wired(new CloudTrailChangeSource(adapter), client, aws);
    }
    private static CloudTrailException awsError(int status, String code) {
        return (CloudTrailException) CloudTrailException.builder().statusCode(status).message("secret-host internal text")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage("secret-host internal text").build())
                .build();
    }
    @Test
    void secretValuesNeverLeaveTheAdapter() {
        Wired w = wired();
        when(w.client().lookupEvents(any(LookupEventsRequest.class))).thenReturn(LookupEventsResponse.builder().events(
                cloudTrail("e1", "ssm", "PutParameter",
                        "{\"name\":\"/app/db-password\",\"value\":\"ssm-secret-value\",\"type\":\"SecureString\",\"overwrite\":true}",
                        "/app/db-password"),
                cloudTrail("e2", "secretsmanager", "PutSecretValue",
                        "{\"secretId\":\"prod/db\",\"secretString\":\"sm-secret-value\",\"clientRequestToken\":\"tok-1\"}"),
                cloudTrail("e3", "lambda", "UpdateFunctionConfiguration20150331v2",
                        "{\"functionName\":\"resize\",\"environment\":{\"variables\":{\"DB_PASSWORD\":\"env-secret-value\"}},\"timeout\":30}"),
                cloudTrail("e4", "ec2", "ModifyInstanceAttribute",
                        "{\"instanceId\":\"i-0abc\",\"userData\":{\"value\":\"user-data-secret\"}}"))
                .build());
        ChangeSource.Read r = w.source().changes(42L, List.of("us-east-1"), FROM, TO);
        assertThat(r.changes()).extracting(ChangeEvent::changeId).containsExactly("e1", "e2", "e3", "e4");
        String all = r.toString();
        assertThat(all).doesNotContain("ssm-secret-value").doesNotContain("sm-secret-value").doesNotContain("env-secret-value")
                .doesNotContain("user-data-secret").doesNotContain("resp-secret").doesNotContain("tok-1")
                .doesNotContain("DB_PASSWORD");
        assertThat(r.changes()).extracting(ChangeEvent::title).containsExactly(
                "SSM parameter /app/db-password changed (value not shown)", "Secret prod/db value changed (value not shown)",
                "Lambda function resize configuration changed", "Instance i-0abc attribute changed");
        assertThat(r.changes()).extracting(ChangeEvent::actor).containsOnly("arn:aws:sts::123456789012:assumed-role/Deployer/ci");
        assertThat(r.changes().get(3).resources()).contains("i-0abc");
        ArgumentCaptor<LookupEventsRequest> req = ArgumentCaptor.forClass(LookupEventsRequest.class);
        verify(w.client()).lookupEvents(req.capture());
        assertThat(req.getValue().lookupAttributes()).singleElement().satisfies(a -> {
            assertThat(a.attributeKeyAsString()).isEqualTo("ReadOnly");
            assertThat(a.attributeValue()).isEqualTo("false");
        });
    }
    @Test
    void theEksClusterIsReadFromTheLoggedNameOrTheResourceArn() {
        // EKS API Reference: the cluster is the {name} URI parameter of these actions; the EKS User Guide CloudTrail
        // example logs clusterName. Both are read, then the CloudTrail resource ARN.
        Wired w = wired();
        when(w.client().lookupEvents(any(LookupEventsRequest.class))).thenReturn(LookupEventsResponse.builder().events(
                cloudTrail("k1", "eks", "UpdateClusterConfig",
                        "{\"name\":\"prod\",\"logging\":{\"clusterLogging\":[{\"types\":[\"api\"],\"enabled\":true}]}}"),
                cloudTrail("k2", "eks", "UpdateNodegroupVersion",
                        "{\"name\":\"prod\",\"nodegroupName\":\"ng-1\",\"launchTemplate\":{\"name\":\"lt-web\",\"version\":\"3\"}}"),
                cloudTrail("k3", "eks", "UpdateNodegroupConfig", "{\"name\":\"prod\",\"nodegroupName\":\"ng-2\"}"),
                cloudTrail("k4", "eks", "UpdateClusterConfig", "{\"clusterName\":\"stage\"}"),
                cloudTrail("k5", "eks", "UpdateClusterConfig", "{}", "arn:aws:eks:us-east-1:123456789012:cluster/dev"),
                cloudTrail("k6", "ssm", "PutParameter", "{\"name\":\"/app/db-url\",\"type\":\"String\"}"))
                .build());
        ChangeSource.Read r = w.source().changes(42L, List.of("us-east-1"), FROM, TO);
        assertThat(r.changes()).extracting(ChangeEvent::changeId).containsExactly("k1", "k2", "k3", "k4", "k5", "k6");
        assertThat(r.changes()).extracting(ChangeEvent::title).containsExactly(
                "EKS cluster prod configuration updated", "EKS node group ng-1 version update started",
                "EKS node group ng-2 configuration updated", "EKS cluster stage configuration updated",
                "EKS cluster dev configuration updated", "SSM parameter changed (value not shown)");
        assertThat(r.changes().get(1).resources()).containsExactly("prod", "ng-1");
        assertThat(r.changes().get(2).resources()).containsExactly("prod", "ng-2");
        // name stays off the allowlist outside EKS.
        assertThat(r.changes().get(5).detail()).doesNotContain("clusterName").doesNotContain("db-url");
    }
    @Test
    void throttlingAccessDeniedAndNoEventHistoryAreMissingDataNeverErrors() {
        Wired w = wired();
        when(w.client().lookupEvents(any(LookupEventsRequest.class)))
                .thenThrow(awsError(400, "ThrottlingException"))
                .thenThrow(awsError(400, "AccessDeniedException"))
                .thenThrow(awsError(400, "TrailNotFoundException"))
                .thenThrow(new IllegalStateException("connection reset"));
        ChangeSource.Read throttled = w.source().changes(42L, List.of("us-east-1"), FROM, TO);
        ChangeSource.Read denied = w.source().changes(42L, List.of("us-east-1"), FROM, TO);
        ChangeSource.Read noTrail = w.source().changes(42L, List.of("us-east-1"), FROM, TO);
        ChangeSource.Read broken = w.source().changes(42L, List.of("us-east-1"), FROM, TO);
        assertThat(throttled.missing()).isEqualTo(CloudTrailChangeSource.MISSING_THROTTLED);
        assertThat(denied.missing()).isEqualTo(CloudTrailChangeSource.MISSING_ACCESS_DENIED);
        assertThat(noTrail.missing()).isEqualTo(CloudTrailChangeSource.MISSING_ERROR);
        assertThat(broken.missing()).isEqualTo(CloudTrailChangeSource.MISSING_ERROR);
        for (ChangeSource.Read r : List.of(throttled, denied, noTrail, broken)) {
            assertThat(r.changes()).isEmpty();
            assertThat(r.missing()).doesNotContain("secret-host");
        }
    }
    @Test
    void theLookupUsesOnlyTheAccountAskedFor() {
        Wired w = wired();
        when(w.client().lookupEvents(any(LookupEventsRequest.class))).thenReturn(LookupEventsResponse.builder()
                .events(cloudTrail("e1", "ecs", "UpdateService", "{\"service\":\"checkout\"}")).build());
        ChangeSource.Read r = w.source().changes(42L, List.of("us-east-1"), FROM, TO);
        assertThat(r.changes()).extracting(ChangeEvent::accountId).containsOnly(42L);
        verify(w.aws()).getCloudTrailClient(argThat(a -> a != null && a.getId() == 42L), anyString());
        verify(w.aws(), never()).getCloudTrailClient(argThat(a -> a != null && a.getId() != 42L), anyString());
        // Another account's identical window is read with that account's own role, never from the first one's cache.
        w.source().changes(43L, List.of("us-east-1"), FROM, TO);
        verify(w.aws()).getCloudTrailClient(argThat(a -> a != null && a.getId() == 43L), anyString());
    }
    @Test
    void anAzureAccountIsNeverLookedUp() {
        Wired w = wired();
        ChangeSource.Read r = w.source().changes(44L, List.of("us-east-1"), FROM, TO);
        assertThat(r.changes()).isEmpty();
        assertThat(r.missing()).isNull();
        verify(w.aws(), never()).getCloudTrailClient(any(), anyString());
    }
}
