package com.xammer.cloud.service.security;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pulls the host, the acting principal and the remote address out of a finding's source JSON.
 *
 * <p>
 * Pure and null-safe: every method returns {@link Context#EMPTY} (or null) for missing or
 * malformed input and never throws. Values are clipped to the widths of the
 * {@code cloud_security_finding} columns they land in. These are provider- or attacker-supplied
 * strings and are stored as data only.
 */
public final class SecurityFindingContext {

    static final int INSTANCE_MAX = 128;
    static final int PRINCIPAL_MAX = 1024;
    static final int SOURCE_IP_MAX = 64;

    private static final Pattern BARE_INSTANCE = Pattern.compile("^i-[0-9a-f]{8,17}$");
    private static final Pattern INSTANCE_ARN = Pattern.compile(":instance/(i-[0-9a-f]{8,17})$");

    /** What a finding says about where it happened and who did it; any part may be null. */
    public record Context(String instanceId, String principal, String sourceIp) {
        public static final Context EMPTY = new Context(null, null, null);
    }

    private SecurityFindingContext() {
    }

    /**
     * GuardDuty {@code detail}: {@code resource.instanceDetails.instanceId};
     * {@code resource.accessKeyDetails.userName}, else {@code principalId}; the first
     * {@code remoteIpDetails.ipAddressV4} under {@code service.action}. The access key id is
     * not stored as the principal.
     */
    public static Context fromGuardDuty(JsonNode detail) {
        if (detail == null || detail.isMissingNode() || !detail.isObject()) {
            return Context.EMPTY;
        }
        JsonNode resource = detail.path("resource");
        String instance = text(resource.path("instanceDetails").path("instanceId"));
        JsonNode key = resource.path("accessKeyDetails");
        String principal = firstNonBlank(text(key.path("userName")), text(key.path("principalId")));
        JsonNode action = detail.path("service").path("action");
        String ip = firstNonBlank(
                text(action.path("networkConnectionAction").path("remoteIpDetails").path("ipAddressV4")),
                text(action.path("awsApiCallAction").path("remoteIpDetails").path("ipAddressV4")),
                text(action.path("portProbeAction").path("portProbeDetails").path(0)
                        .path("remoteIpDetails").path("ipAddressV4")),
                text(action.path("dnsRequestAction").path("remoteIpDetails").path("ipAddressV4")));
        return context(instance, principal, ip);
    }

    /**
     * Security Hub ASFF finding: the first {@code AwsEc2Instance} resource's instance id, the first
     * {@code AwsIamUser}/{@code AwsIamRole}/{@code AwsIamAccessKey} resource id as the principal,
     * and {@code Network.SourceIpV4}.
     */
    public static Context fromSecurityHub(JsonNode finding) {
        if (finding == null || finding.isMissingNode() || !finding.isObject()) {
            return Context.EMPTY;
        }
        String instance = null;
        String principal = null;
        JsonNode resources = finding.path("Resources");
        if (resources.isArray()) {
            for (JsonNode r : resources) {
                String type = text(r.path("Type"));
                String id = text(r.path("Id"));
                if (type == null || id == null) {
                    continue;
                }
                if (instance == null && "AwsEc2Instance".equals(type)) {
                    instance = instanceFromResource(id);
                } else if (principal == null && ("AwsIamUser".equals(type) || "AwsIamRole".equals(type)
                        || "AwsIamAccessKey".equals(type))) {
                    principal = id;
                }
            }
        }
        String ip = text(finding.path("Network").path("SourceIpV4"));
        return context(instance, principal, ip);
    }

    /** XamOps detector {@code detail}: {@code actor.arn}, else {@code actor.userName}; {@code sourceIPAddress}. */
    public static Context fromDetector(JsonNode detail) {
        if (detail == null || detail.isMissingNode() || !detail.isObject()) {
            return Context.EMPTY;
        }
        JsonNode actor = detail.path("actor");
        String principal = firstNonBlank(text(actor.path("arn")), text(actor.path("userName")));
        String ip = text(detail.path("sourceIPAddress"));
        return context(null, principal, ip);
    }

    /** The instance id when the resource is a bare {@code i-…} id or an EC2 instance ARN; else null. */
    public static String instanceFromResource(String resourceArn) {
        if (resourceArn == null) {
            return null;
        }
        String v = resourceArn.trim();
        if (BARE_INSTANCE.matcher(v).matches()) {
            return v;
        }
        Matcher m = INSTANCE_ARN.matcher(v);
        return m.find() ? m.group(1) : null;
    }

    private static Context context(String instance, String principal, String ip) {
        if (instance == null && principal == null && ip == null) {
            return Context.EMPTY;
        }
        return new Context(clip(instance, INSTANCE_MAX), clip(principal, PRINCIPAL_MAX), clip(ip, SOURCE_IP_MAX));
    }

    private static String text(JsonNode node) {
        if (node == null || !node.isValueNode()) {
            return null;
        }
        String v = node.asText(null);
        if (v == null) {
            return null;
        }
        v = v.trim();
        return v.isEmpty() || "null".equals(v) ? null : v;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    private static String clip(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }
}
