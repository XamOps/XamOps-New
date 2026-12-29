package com.xammer.cloud.xampulse.service.aws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupAttribute;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;
import software.amazon.awssdk.services.cloudtrail.model.Resource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link CloudActivityLookup} over AWS CloudTrail {@code LookupEvents} (management events, free, 90 days).
 *
 * <p>Rate: AWS allows 2 LookupEvents calls per second per account and region. This keeps to half of that with a
 * token bucket per {@code awsAccountId|region} (1 permit a second, burst 2), shared with every other XamOps caller
 * through {@link #acquire(String, String, Duration)}. A permit not obtained within 3 seconds ends the lookup as
 * THROTTLED (or PARTIAL when events were already read).
 *
 * <p>Size: one lookup attribute per request, 50 events a page, at most 3 pages per region, at most
 * {@link CloudActivityLookup#HARD_CAP} events. Request parameters are deny by default (see {@link #ALLOWED_PARAMS});
 * response elements are never read.
 */
@Service("xpCloudTrailLookupService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class CloudTrailLookupService implements CloudActivityLookup {

    private static final Logger log = LoggerFactory.getLogger(CloudTrailLookupService.class);

    static final int PAGE_SIZE = 50;
    static final int MAX_PAGES_PER_REGION = 3;
    static final Duration LOOKUP_WAIT = Duration.ofSeconds(3);
    static final double PERMITS_PER_SECOND = 1.0;
    static final double BURST = 2.0;
    static final Duration CACHE_TTL = Duration.ofMinutes(10);
    static final int CACHE_MAX = 1_000;
    static final int USER_AGENT_MAX = 200;
    static final int PARAM_MAX = 200;
    static final int MAX_RESOURCES = 10;
    static final String DEFAULT_REGION = "us-east-1";

    /** The only request parameter keys that survive, at any depth. Everything else (user data, passwords, policies) is dropped. */
    static final Set<String> ALLOWED_PARAMS = Set.of("groupId", "groupName", "instanceId", "instancesSet", "bucketName",
            "userName", "roleName", "policyArn", "functionName", "dBInstanceIdentifier", "trailName", "detectorId",
            "keyId", "cidrIp", "cidrIpv6", "fromPort", "toPort", "ipProtocol",
            // Resource identifiers of the change events (CloudTrailChangeSource); names and ids only, never values.
            "autoScalingGroupName", "launchTemplateId", "launchTemplateName", "volumeId", "routeTableId",
            "listenerArn", "ruleArn", "targetGroupArn", "hostedZoneId", "cluster", "service", "taskDefinition",
            "deploymentGroupName", "applicationName", "environmentName", "stackName", "clusterName", "nodegroupName",
            "dBParameterGroupName", "cacheClusterId", "instanceIds", "documentName", "secretId");

    static final String NOTE_THROTTLED = "CloudTrail is rate-limiting lookups for this account right now; the activity could not be read.";
    static final String NOTE_ACCESS_DENIED = "The XamOps role is not allowed to call cloudtrail:LookupEvents in this account.";
    static final String NOTE_ERROR = "CloudTrail could not be read just now.";
    static final String NOTE_NOT_SUPPORTED = "CloudTrail activity is available for AWS accounts only.";
    static final String NOTE_PARTIAL = "Only part of the activity could be read before CloudTrail stopped answering.";

    /** Sleeps for a while; a seam so tests do not wait in real time. */
    interface Sleeper {
        void sleep(Duration d) throws InterruptedException;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final CloudAccountRepository accounts;
    private final AwsClientProvider aws;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Cache<String, ActivityPage> cache = Caffeine.newBuilder()
            .expireAfterWrite(CACHE_TTL).maximumSize(CACHE_MAX).build();

    @Autowired
    public CloudTrailLookupService(CloudAccountRepository accounts, AwsClientProvider aws) {
        this(accounts, aws, Clock.systemUTC(), d -> Thread.sleep(Math.max(1, d.toMillis())));
    }

    CloudTrailLookupService(CloudAccountRepository accounts, AwsClientProvider aws, Clock clock, Sleeper sleeper) {
        this.accounts = accounts;
        this.aws = aws;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * Takes one LookupEvents permit for this AWS account and region, waiting up to {@code wait}. Every XamOps caller
     * of LookupEvents shares these buckets.
     *
     * @return true when a permit was taken; false when none came free in time (the caller decides what to do)
     */
    public boolean acquire(String awsAccountId, String region, Duration wait) {
        Bucket bucket = buckets.computeIfAbsent(String.valueOf(awsAccountId) + "|" + String.valueOf(region), k -> new Bucket());
        long budgetMs = wait == null ? 0 : Math.max(0, wait.toMillis());
        long waitedMs = 0;
        while (true) {
            long needMs = bucket.tryTake(clock.millis());
            if (needMs == 0) {
                return true;
            }
            if (waitedMs + needMs > budgetMs) {
                return false;
            }
            try {
                sleeper.sleep(Duration.ofMillis(needMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            waitedMs += needMs;
        }
    }

    @Override
    public ActivityPage lookup(ActivityQuery query) {
        if (query == null || query.cloudAccountId() == null || query.from() == null || query.to() == null
                || !query.to().isAfter(query.from())) {
            return new ActivityPage(Status.ERROR, List.of(), false, NOTE_ERROR);
        }
        String key = query.cacheScope() == null ? null : cacheKey(query);
        if (key != null) {
            ActivityPage hit = cache.getIfPresent(key);
            if (hit != null) {
                return hit;
            }
        }
        ActivityPage page = read(query);
        if (key != null && page.status() == Status.OK) {
            cache.put(key, page);
        }
        return page;
    }

    private ActivityPage read(ActivityQuery query) {
        CloudAccount account = accounts.findById(query.cloudAccountId()).orElse(null);
        if (account == null || !XpClouds.isAws(account) || XpClouds.isAzure(account)) {
            return new ActivityPage(Status.NOT_SUPPORTED, List.of(), false, NOTE_NOT_SUPPORTED);
        }
        int max = Math.max(1, Math.min(query.maxEvents(), HARD_CAP));
        List<String> regions = regions(query.regions());
        LookupAttribute attribute = attribute(query.filter());
        List<ActivityEvent> out = new ArrayList<>();
        boolean truncated = false;
        for (String region : regions) {
            String token = null;
            int pages = 0;
            do {
                if (out.size() >= max) {
                    truncated = true;
                    break;
                }
                if (!acquire(account.getAwsAccountId(), region, LOOKUP_WAIT)) {
                    return stopped(Status.THROTTLED, out, NOTE_THROTTLED);
                }
                LookupEventsResponse res;
                try {
                    CloudTrailClient client = aws.getCloudTrailClient(account, region);
                    LookupEventsRequest.Builder req = LookupEventsRequest.builder()
                            .startTime(query.from()).endTime(query.to()).maxResults(PAGE_SIZE);
                    if (attribute != null) {
                        req.lookupAttributes(attribute);
                    }
                    if (token != null) {
                        req.nextToken(token);
                    }
                    res = client.lookupEvents(req.build());
                } catch (AwsServiceException e) {
                    Status s = classify(e);
                    log.debug("CloudTrail lookup for account {} region {} failed: {}", query.cloudAccountId(), region, s);
                    return stopped(s, out, s == Status.THROTTLED ? NOTE_THROTTLED
                            : s == Status.ACCESS_DENIED ? NOTE_ACCESS_DENIED : NOTE_ERROR);
                } catch (RuntimeException e) {
                    log.debug("CloudTrail lookup for account {} region {} failed: {}", query.cloudAccountId(), region,
                            e.getClass().getSimpleName());
                    return stopped(Status.ERROR, out, NOTE_ERROR);
                }
                pages++;
                for (Event e : res.events() == null ? List.<Event>of() : res.events()) {
                    ActivityEvent ev = toEvent(e, region);
                    if (query.writesOnly() && ev.readOnly()) {
                        continue;
                    }
                    if (out.size() >= max) {
                        truncated = true;
                        break;
                    }
                    out.add(ev);
                }
                token = res.nextToken();
                if (token != null && !token.isBlank() && pages >= MAX_PAGES_PER_REGION) {
                    truncated = true;
                    break;
                }
            } while (token != null && !token.isBlank());
        }
        out.sort((a, b) -> {
            if (a.time() == null || b.time() == null) return a.time() == null ? (b.time() == null ? 0 : 1) : -1;
            return b.time().compareTo(a.time());
        });
        return new ActivityPage(Status.OK, List.copyOf(out), truncated, null);
    }

    private static ActivityPage stopped(Status status, List<ActivityEvent> soFar, String note) {
        if (soFar.isEmpty()) {
            return new ActivityPage(status, List.of(), false, note);
        }
        return new ActivityPage(Status.PARTIAL, List.copyOf(soFar), true, NOTE_PARTIAL);
    }

    static Status classify(AwsServiceException e) {
        String code = e.awsErrorDetails() == null || e.awsErrorDetails().errorCode() == null
                ? "" : e.awsErrorDetails().errorCode();
        String lower = code.toLowerCase(Locale.ROOT);
        if (e.statusCode() == 429 || lower.contains("throttl") || lower.contains("toomanyrequests")
                || lower.contains("ratelimit")) {
            return Status.THROTTLED;
        }
        if (e.statusCode() == 403 || lower.startsWith("accessdenied") || lower.contains("unauthorizedoperation")
                || lower.contains("notauthorized")) {
            return Status.ACCESS_DENIED;
        }
        return Status.ERROR;
    }

    private static List<String> regions(List<String> asked) {
        Set<String> out = new LinkedHashSet<>();
        if (asked != null) {
            for (String r : asked) {
                if (r != null && !r.isBlank() && r.matches("[a-z]{2}(-[a-z]+)+-\\d")) {
                    out.add(r.trim());
                }
            }
        }
        if (out.isEmpty()) {
            out.add(DEFAULT_REGION);
        }
        return new ArrayList<>(out);
    }

    /** One CloudTrail lookup attribute for the filter; null for no filter. */
    static LookupAttribute attribute(Filter filter) {
        if (filter == null || filter.kind() == null || filter.value() == null || filter.value().isBlank()) {
            return null;
        }
        String v = filter.value().trim();
        String key = switch (filter.kind()) {
            case PRINCIPAL -> {
                v = userNameOf(v);
                yield "Username";
            }
            case ACCESS_KEY_ID -> "AccessKeyId";
            case RESOURCE_NAME -> "ResourceName";
            case EVENT_NAME -> "EventName";
            case EVENT_SOURCE -> "EventSource";
            case READ_ONLY -> {
                v = v.toLowerCase(Locale.ROOT);
                yield "ReadOnly";
            }
        };
        return LookupAttribute.builder().attributeKey(key).attributeValue(v).build();
    }

    /**
     * The CloudTrail user name of a principal: the user name of a user ARN, the session name of an assumed-role ARN,
     * the role name of a role ARN, "root" for the root ARN; anything else is used as given.
     */
    static String userNameOf(String principal) {
        if (principal == null || !principal.startsWith("arn:")) {
            return principal;
        }
        String[] parts = principal.split(":", 6);
        if (parts.length < 6) {
            return principal;
        }
        String resource = parts[5];
        if ("root".equals(resource)) {
            return "root";
        }
        int slash = resource.lastIndexOf('/');
        return slash >= 0 && slash < resource.length() - 1 ? resource.substring(slash + 1) : resource;
    }

    private ActivityEvent toEvent(Event e, String region) {
        JsonNode detail = parse(e.cloudTrailEvent());
        JsonNode identity = detail.path("userIdentity");
        String principal = text(identity.path("arn"));
        if (principal == null) {
            principal = e.username();
        }
        String eventRegion = text(detail.path("awsRegion"));
        boolean readOnly;
        if (e.readOnly() != null) {
            readOnly = "true".equalsIgnoreCase(e.readOnly());
        } else {
            readOnly = detail.path("readOnly").asBoolean(false);
        }
        List<String> resources = new ArrayList<>();
        for (Resource r : e.resources() == null ? List.<Resource>of() : e.resources()) {
            if (resources.size() >= MAX_RESOURCES) break;
            if (r.resourceName() != null && !r.resourceName().isBlank()) {
                resources.add(clip(r.resourceName(), PARAM_MAX));
            }
        }
        return new ActivityEvent(e.eventTime(), eventRegion == null ? region : eventRegion, e.eventId(), e.eventName(),
                e.eventSource(), principal, text(identity.path("type")), text(detail.path("sourceIPAddress")),
                clip(text(detail.path("userAgent")), USER_AGENT_MAX), text(detail.path("errorCode")), readOnly,
                List.copyOf(resources), requestParameters(e.eventSource(), detail.path("requestParameters")));
    }
    /**
     * As {@link #requestParameters(JsonNode)}, plus the EKS cluster: the EKS API names the cluster {@code name} (the
     * {@code /clusters/{name}/...} URI parameter of UpdateClusterConfig, UpdateNodegroupConfig and
     * UpdateNodegroupVersion, EKS API Reference), while the CloudTrail example in the EKS User Guide logs
     * {@code clusterName}. Which one these update events carry is not confirmed against a real record, so a top-level
     * {@code name} of an EKS event (only top level: a launch template's {@code name} is nested) is kept as
     * {@code clusterName} when that key is absent. {@code name} stays off the allowlist for every other service.
     */
    static Map<String, String> requestParameters(String eventSource, JsonNode params) {
        Map<String, String> out = requestParameters(params);
        if ("eks.amazonaws.com".equals(eventSource) && !out.containsKey("clusterName") && params != null
                && params.path("name").isTextual() && !params.path("name").asText().isBlank()) {
            out.put("clusterName", clip(params.path("name").asText(), PARAM_MAX));
        }
        return out;
    }

    /** Allowlisted keys only, at any depth, each flattened to one string (values joined by ","), clipped. */
    static Map<String, String> requestParameters(JsonNode params) {
        Map<String, StringBuilder> found = new LinkedHashMap<>();
        collect(params, null, found, 0);
        Map<String, String> out = new LinkedHashMap<>();
        found.forEach((k, v) -> out.put(k, clip(v.toString(), PARAM_MAX)));
        return out;
    }

    private static void collect(JsonNode node, String field, Map<String, StringBuilder> found, int depth) {
        if (node == null || node.isMissingNode() || node.isNull() || depth > 8) {
            return;
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(en -> collect(en.getValue(), en.getKey(), found, depth + 1));
        } else if (node.isArray()) {
            node.forEach(n -> collect(n, field, found, depth + 1));
        } else if (field != null && ALLOWED_PARAMS.contains(field)) {
            StringBuilder sb = found.computeIfAbsent(field, k -> new StringBuilder());
            if (sb.length() <= PARAM_MAX) {
                if (sb.length() > 0) sb.append(',');
                sb.append(node.asText());
            }
        }
    }

    private static JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return JSON.missingNode();
        }
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            return JSON.missingNode();
        }
    }

    private static String text(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() || n.asText().isBlank() ? null : n.asText();
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static String cacheKey(ActivityQuery q) {
        Filter f = q.filter();
        return q.cloudAccountId() + "|" + q.cacheScope() + "|" + q.regions() + "|" + q.from() + "|" + q.to() + "|"
                + (f == null ? "-" : f.kind() + ":" + f.value()) + "|" + q.writesOnly() + "|" + q.maxEvents();
    }

    /** Token bucket: {@link #PERMITS_PER_SECOND} refill, at most {@link #BURST} saved up. */
    private static final class Bucket {
        private double tokens = BURST;
        private long lastMs = Long.MIN_VALUE;

        /** Takes a permit and returns 0, or returns how many milliseconds until one is free. */
        synchronized long tryTake(long nowMs) {
            if (lastMs != Long.MIN_VALUE && nowMs > lastMs) {
                tokens = Math.min(BURST, tokens + (nowMs - lastMs) / 1000.0 * PERMITS_PER_SECOND);
            }
            if (lastMs == Long.MIN_VALUE || nowMs > lastMs) {
                lastMs = nowMs;
            }
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return 0;
            }
            return Math.max(1, (long) Math.ceil((1.0 - tokens) / PERMITS_PER_SECOND * 1000.0));
        }
    }
}
