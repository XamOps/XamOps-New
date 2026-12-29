package com.xammer.cloud.xampulse.service.aws;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityEvent;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityPage;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityQuery;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.Filter;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.FilterKind;
import com.xammer.cloud.xampulse.service.change.ChangeSanitizer;
import com.xammer.cloud.xampulse.service.change.ChangeSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
/**
 * AWS CloudTrail management events as changes, read on demand through the shared {@link CloudTrailLookupService}
 * (its rate limit, page cap, cache and deny-by-default request parameters). One lookup asks CloudTrail for write
 * events only ({@code ReadOnly=false}) of the stored account in the window, then keeps only the mutating change events
 * in {@link #SPECS}, matched on event source and event name. Lambda's event names carry an API version suffix
 * ({@code UpdateFunctionCode20150331v2}); the suffix is removed before matching. A call that failed (an error code)
 * changed nothing and is dropped. Tag-only and every other event are dropped.
 *
 * <p>No secret value is read or kept: the lookup keeps only identifier keys of the request parameters (never SSM
 * parameter values, Secrets Manager values or Lambda environment variables, which CloudTrail also omits), and the
 * detail is passed again through {@link ChangeSanitizer}.
 */
@Service("xpCloudTrailChangeSource")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class CloudTrailChangeSource implements ChangeSource {
    /** Regions read per lookup: with at most 3 pages each, at most 9 LookupEvents calls per incident. */
    static final int MAX_REGIONS = 3;
    static final int MAX_RESOURCES = 20;
    static final int MAX_TITLE = 200;
    static final String CACHE_SCOPE = "changes";
    /** The region CloudTrail logs global-service events in. */
    static final String GLOBAL_REGION = "us-east-1";
    /**
     * Services whose events CloudTrail logs in us-east-1 whatever the resource's region (event source without
     * ".amazonaws.com"). Their changes carry no region, as they apply to every region of the account.
     */
    static final Set<String> GLOBAL_SERVICES = Set.of("route53", "iam", "cloudfront");
    /** An API version suffix CloudTrail adds to some event names (Lambda: 20150331, 20150331v2, 20171031). */
    private static final Pattern VERSION_SUFFIX = Pattern.compile("\\d{8}(v\\d+)?$");
    /** Request parameter keys whose values name the resources a change touched. */
    static final List<String> RESOURCE_KEYS = List.of("instanceId", "instanceIds", "groupId", "autoScalingGroupName",
            "launchTemplateId", "launchTemplateName", "volumeId", "routeTableId", "listenerArn", "ruleArn",
            "targetGroupArn", "hostedZoneId", "cluster", "service", "functionName", "deploymentGroupName",
            "applicationName", "environmentName", "stackName", "clusterName", "nodegroupName", "dBInstanceIdentifier",
            "dBParameterGroupName", "cacheClusterId", "secretId");
    /**
     * How one change event maps: category, status, title with and without its subject, and the parameter keys whose
     * first value is the subject (falling back to the first CloudTrail resource name).
     */
    record Spec(String category, String status, String title, String bare, List<String> subjectKeys) {}
    private static Spec s(String category, String title, String bare, String... keys) {
        return new Spec(category, "SUCCEEDED", title, bare, List.of(keys));
    }
    private static Spec started(String category, String title, String bare, String... keys) {
        return new Spec(category, "STARTED", title, bare, List.of(keys));
    }
    /**
     * The allowlist, keyed by "service|EventName" (service = the event source without ".amazonaws.com"). Every name
     * is the API action name; Lambda's versioned spellings are documented in the Lambda developer guide.
     */
    static final Map<String, Spec> SPECS = Map.ofEntries(
            // Compute and scaling
            Map.entry("ec2|ModifyInstanceAttribute", s("INFRA", "Instance %s attribute changed", "Instance attribute changed", "instanceId")),
            Map.entry("ec2|StopInstances", s("INFRA", "Instance %s stopped", "Instance stopped", "instanceId")),
            Map.entry("ec2|TerminateInstances", s("INFRA", "Instance %s terminated", "Instance terminated", "instanceId")),
            Map.entry("ec2|CreateLaunchTemplateVersion", s("INFRA", "Launch template %s new version", "Launch template new version", "launchTemplateName", "launchTemplateId")),
            Map.entry("ec2|ModifyLaunchTemplate", s("INFRA", "Launch template %s default version changed", "Launch template default version changed", "launchTemplateName", "launchTemplateId")),
            Map.entry("ec2|ModifyVolume", s("INFRA", "Volume %s modified", "Volume modified", "volumeId")),
            Map.entry("autoscaling|UpdateAutoScalingGroup", s("SCALING", "Auto Scaling group %s updated", "Auto Scaling group updated", "autoScalingGroupName")),
            Map.entry("autoscaling|SetDesiredCapacity", s("SCALING", "Auto Scaling group %s desired capacity set", "Auto Scaling group desired capacity set", "autoScalingGroupName")),
            Map.entry("autoscaling|PutScalingPolicy", s("SCALING", "Scaling policy changed on %s", "Scaling policy changed", "autoScalingGroupName")),
            Map.entry("autoscaling|StartInstanceRefresh", started("DEPLOY", "Instance refresh started on %s", "Instance refresh started", "autoScalingGroupName")),
            // Network
            Map.entry("ec2|AuthorizeSecurityGroupIngress", s("NETWORK", "Security group %s ingress changed", "Security group ingress changed", "groupId", "groupName")),
            Map.entry("ec2|RevokeSecurityGroupIngress", s("NETWORK", "Security group %s ingress changed", "Security group ingress changed", "groupId", "groupName")),
            Map.entry("ec2|AuthorizeSecurityGroupEgress", s("NETWORK", "Security group %s egress changed", "Security group egress changed", "groupId", "groupName")),
            Map.entry("ec2|RevokeSecurityGroupEgress", s("NETWORK", "Security group %s egress changed", "Security group egress changed", "groupId", "groupName")),
            Map.entry("ec2|ModifySecurityGroupRules", s("NETWORK", "Security group %s rules changed", "Security group rules changed", "groupId")),
            Map.entry("ec2|CreateRoute", s("NETWORK", "Route added to %s", "Route added", "routeTableId")),
            Map.entry("ec2|ReplaceRoute", s("NETWORK", "Route replaced in %s", "Route replaced", "routeTableId")),
            Map.entry("ec2|DeleteRoute", s("NETWORK", "Route deleted from %s", "Route deleted", "routeTableId")),
            Map.entry("elasticloadbalancing|ModifyListener", s("NETWORK", "Load balancer listener changed on %s", "Load balancer listener changed", "listenerArn")),
            Map.entry("elasticloadbalancing|ModifyRule", s("NETWORK", "Load balancer rule changed on %s", "Load balancer rule changed", "ruleArn")),
            Map.entry("elasticloadbalancing|ModifyTargetGroup", s("NETWORK", "Target group %s changed", "Target group changed", "targetGroupArn")),
            Map.entry("route53|ChangeResourceRecordSets", s("NETWORK", "DNS records changed in hosted zone %s", "DNS records changed", "hostedZoneId")),
            // Deploys
            Map.entry("ecs|UpdateService", s("DEPLOY", "ECS service %s updated", "ECS service updated", "service")),
            Map.entry("lambda|UpdateFunctionCode", s("DEPLOY", "Lambda function %s code updated", "Lambda function code updated", "functionName")),
            Map.entry("lambda|UpdateFunctionConfiguration", s("CONFIG", "Lambda function %s configuration changed", "Lambda function configuration changed", "functionName")),
            Map.entry("lambda|UpdateAlias", s("DEPLOY", "Lambda alias of %s updated", "Lambda alias updated", "functionName")),
            Map.entry("codedeploy|CreateDeployment", started("DEPLOY", "CodeDeploy deployment started for %s", "CodeDeploy deployment started", "deploymentGroupName", "applicationName")),
            Map.entry("elasticbeanstalk|UpdateEnvironment", s("DEPLOY", "Elastic Beanstalk environment %s updated", "Elastic Beanstalk environment updated", "environmentName")),
            Map.entry("cloudformation|UpdateStack", started("DEPLOY", "CloudFormation stack %s update started", "CloudFormation stack update started", "stackName")),
            Map.entry("cloudformation|ExecuteChangeSet", started("DEPLOY", "CloudFormation change set executed on %s", "CloudFormation change set executed", "stackName")),
            Map.entry("eks|UpdateNodegroupConfig", s("SCALING", "EKS node group %s configuration updated", "EKS node group configuration updated", "nodegroupName")),
            Map.entry("eks|UpdateNodegroupVersion", started("DEPLOY", "EKS node group %s version update started", "EKS node group version update started", "nodegroupName")),
            Map.entry("eks|UpdateClusterConfig", s("CONFIG", "EKS cluster %s configuration updated", "EKS cluster configuration updated", "clusterName")),
            // Data and config
            Map.entry("rds|ModifyDBInstance", s("DATABASE", "Database %s modified", "Database modified", "dBInstanceIdentifier")),
            Map.entry("rds|RebootDBInstance", s("DATABASE", "Database %s rebooted", "Database rebooted", "dBInstanceIdentifier")),
            Map.entry("rds|ModifyDBParameterGroup", s("DATABASE", "DB parameter group %s changed", "DB parameter group changed", "dBParameterGroupName")),
            Map.entry("elasticache|ModifyCacheCluster", s("DATABASE", "Cache cluster %s modified", "Cache cluster modified", "cacheClusterId")),
            Map.entry("ssm|PutParameter", s("CONFIG", "SSM parameter %s changed (value not shown)", "SSM parameter changed (value not shown)")),
            Map.entry("ssm|SendCommand", s("CONFIG", "SSM command %s sent", "SSM command sent", "documentName")),
            Map.entry("secretsmanager|UpdateSecret", s("CONFIG", "Secret %s updated (value not shown)", "Secret updated (value not shown)", "secretId")),
            Map.entry("secretsmanager|PutSecretValue", s("CONFIG", "Secret %s value changed (value not shown)", "Secret value changed (value not shown)", "secretId")));
    static final String MISSING_THROTTLED = "CloudTrail is rate-limiting lookups for this account right now";
    static final String MISSING_ACCESS_DENIED = "the XamOps role is not allowed to call cloudtrail:LookupEvents in this account";
    static final String MISSING_ERROR = "CloudTrail did not answer (the region may not be enabled or may have no event history)";
    static final String MISSING_PARTIAL = "CloudTrail stopped answering, so only part of the window was read";
    static final String MISSING_TRUNCATED = "more AWS activity happened in this window than one lookup reads, so only the newest was read";
    private final CloudActivityLookup lookup;
    public CloudTrailChangeSource(@Qualifier("xpCloudTrailLookupService") CloudActivityLookup lookup) {
        this.lookup = lookup;
    }
    @Override
    public String label() {
        return "AWS";
    }
    @Override
    public Read changes(Long accountId, List<String> regions, Instant from, Instant to) {
        if (accountId == null || from == null || to == null || !to.isAfter(from)) {
            return new Read(List.of(), null);
        }
        List<String> asked = new ArrayList<>(regions == null ? List.of()
                : regions.stream().filter(r -> r != null && !r.isBlank()).distinct().limit(MAX_REGIONS).toList());
        // Global services (Route 53 DNS changes) are logged in us-east-1 only. When the hosts are elsewhere, us-east-1
        // takes the last region slot (still at most MAX_REGIONS regions, so at most 9 calls) and only global-service
        // events are kept from it. With no region asked the lookup reads us-east-1 anyway.
        boolean globalOnlySlot = !asked.isEmpty() && !asked.contains(GLOBAL_REGION);
        if (globalOnlySlot) {
            if (asked.size() >= MAX_REGIONS) {
                asked.remove(asked.size() - 1);
            }
            asked.add(GLOBAL_REGION);
        }
        ActivityPage page = lookup.lookup(new ActivityQuery(accountId, List.copyOf(asked), from, to,
                new Filter(FilterKind.READ_ONLY, "false"), true, CloudActivityLookup.HARD_CAP, CACHE_SCOPE));
        if (page == null) {
            return new Read(List.of(), MISSING_ERROR);
        }
        List<ChangeEvent> out = new ArrayList<>();
        for (ActivityEvent e : page.events() == null ? List.<ActivityEvent>of() : page.events()) {
            if (globalOnlySlot && e != null && GLOBAL_REGION.equals(e.region()) && !GLOBAL_SERVICES.contains(service(e.eventSource()))) {
                continue;
            }
            ChangeEvent c = toChange(accountId, e);
            if (c != null) {
                out.add(c);
            }
        }
        String missing = switch (page.status() == null ? CloudActivityLookup.Status.ERROR : page.status()) {
            case OK -> page.truncated() ? MISSING_TRUNCATED : null;
            case NOT_SUPPORTED -> null;
            case PARTIAL -> MISSING_PARTIAL;
            case THROTTLED -> MISSING_THROTTLED;
            case ACCESS_DENIED -> MISSING_ACCESS_DENIED;
            case ERROR -> MISSING_ERROR;
        };
        return new Read(out, missing);
    }
    /** The allowlisted name of a change event without CloudTrail's API version suffix. */
    static String baseName(String eventName) {
        return eventName == null ? "" : VERSION_SUFFIX.matcher(eventName).replaceFirst("");
    }
    static String service(String eventSource) {
        if (eventSource == null) {
            return "";
        }
        String s = eventSource.toLowerCase(Locale.ROOT);
        return s.endsWith(".amazonaws.com") ? s.substring(0, s.length() - ".amazonaws.com".length()) : s;
    }
    /** The change for one event of the account, or null when it is not an allowlisted, successful write. */
    static ChangeEvent toChange(Long accountId, ActivityEvent e) {
        if (e == null || e.readOnly() || e.eventId() == null || e.eventId().isBlank() || e.time() == null
                || (e.errorCode() != null && !e.errorCode().isBlank())) {
            return null;
        }
        String base = baseName(e.eventName());
        Spec spec = SPECS.get(service(e.eventSource()) + "|" + base);
        if (spec == null) {
            return null;
        }
        Map<String, String> params = e.requestParameters() == null ? Map.of() : e.requestParameters();
        Set<String> resources = new LinkedHashSet<>();
        for (String r : e.resources() == null ? List.<String>of() : e.resources()) {
            add(resources, r);
        }
        for (String key : RESOURCE_KEYS) {
            String v = params.get(key);
            if (v != null) {
                for (String part : v.split(",")) {
                    add(resources, part);
                }
            }
        }
        String subject = null;
        for (String key : spec.subjectKeys()) {
            String v = params.get(key);
            if (v != null && !v.isBlank()) {
                subject = v.split(",")[0].strip();
                break;
            }
        }
        if (subject == null && e.resources() != null) {
            subject = e.resources().stream().filter(r -> r != null && !r.isBlank()).findFirst().orElse(null);
        }
        String title = subject == null || subject.isBlank() ? spec.bare() : String.format(spec.title(), shortName(subject));
        return new ChangeEvent(e.eventId(), accountId, e.time(), "CLOUDTRAIL", spec.category(), spec.status(),
                clip(ChangeSanitizer.scrub(title), MAX_TITLE), null, null, version(base, params), null, null,
                ChangeSanitizer.scrub(e.principal()), GLOBAL_SERVICES.contains(service(e.eventSource())) ? null : e.region(),
                List.copyOf(resources), null, detail(e, params));
    }
    /** An ECS task definition (family:revision) is the version an UpdateService deployed. */
    private static String version(String base, Map<String, String> params) {
        if (!"UpdateService".equals(base)) {
            return null;
        }
        String td = params.get("taskDefinition");
        if (td == null || td.isBlank()) {
            return null;
        }
        int slash = td.lastIndexOf('/');
        return clip(slash >= 0 ? td.substring(slash + 1) : td, 120);
    }
    private static String detail(ActivityEvent e, Map<String, String> params) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        ObjectNode root = f.objectNode();
        root.put("eventName", e.eventName());
        root.put("eventSource", e.eventSource());
        ObjectNode p = root.putObject("requestParameters");
        params.forEach(p::put);
        return ChangeSanitizer.sanitizeDetail(root);
    }
    /** The readable end of an ARN (a load balancer, target group or function name); anything else as given. */
    static String shortName(String s) {
        if (s == null || !s.startsWith("arn:")) {
            return s;
        }
        String[] parts = s.split(":", 6);
        if (parts.length < 6) {
            return s;
        }
        String resource = parts[5];
        String[] path = resource.split("/");
        if (path.length >= 3 && ("listener".equals(path[0]) || "listener-rule".equals(path[0]))) {
            return path[2];
        }
        if (path.length >= 2 && "targetgroup".equals(path[0])) {
            return path[1];
        }
        int slash = resource.lastIndexOf('/');
        int colon = resource.lastIndexOf(':');
        int cut = Math.max(slash, colon);
        return cut >= 0 && cut < resource.length() - 1 ? resource.substring(cut + 1) : resource;
    }
    private static void add(Set<String> resources, String r) {
        if (r != null && !r.isBlank() && resources.size() < MAX_RESOURCES) {
            resources.add(clip(r.strip(), 256));
        }
    }
    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
