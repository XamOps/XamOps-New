package com.xammer.cloud.service.autospotting.aws.connection;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Builds the CloudFormation quick-create link and the console links (design 5.8, 10). Pure: no I/O. The host is a
 * fixed string; every value is encoded.
 */
public final class AsQuickCreateLinkBuilder {
    static final String CONSOLE = "https://console.aws.amazon.com/cloudformation/home";
    static final String STACK_PREFIX = "XamOps-AutoSpotting-";
    static final int MAX_STACK_NAME = 128;

    private AsQuickCreateLinkBuilder() {
    }

    /** Everything the link carries. {@code failureBusArn} and {@code roleNameSuffix} may be blank. */
    public record Params(String stackRegion, String templateUrl, String accountName, String awsAccountId,
                         String principalRoleArn, String externalId, String roleNameSuffix, String resourceSuffix,
                         String queueUrl, String eventsTemplateUrl, String failureBusArn) {
    }

    /** {@code XamOps-AutoSpotting-<name>}: the account name reduced to {@code [A-Za-z0-9-]}, at most 128 chars. */
    public static String stackName(String accountName, String awsAccountId) {
        String clean = accountName == null ? "" : accountName.replaceAll("[^A-Za-z0-9-]", "");
        if (clean.isEmpty()) {
            clean = awsAccountId == null ? "" : awsAccountId.replaceAll("[^A-Za-z0-9-]", "");
        }
        int room = MAX_STACK_NAME - STACK_PREFIX.length();
        if (clean.length() > room) {
            clean = clean.substring(0, room);
        }
        return STACK_PREFIX + clean;
    }

    public static String url(Params p) {
        StringBuilder sb = new StringBuilder(CONSOLE);
        sb.append("?region=").append(enc(p.stackRegion())).append("#/stacks/create/review");
        sb.append("?templateURL=").append(enc(p.templateUrl()));
        sb.append("&stackName=").append(enc(stackName(p.accountName(), p.awsAccountId())));
        sb.append("&param_XamOpsPrincipalRoleArn=").append(enc(p.principalRoleArn()));
        sb.append("&param_ExternalId=").append(enc(p.externalId()));
        sb.append("&param_RoleNameSuffix=").append(enc(nullToEmpty(p.roleNameSuffix())));
        sb.append("&param_ResourceSuffix=").append(enc(nullToEmpty(p.resourceSuffix())));
        sb.append("&param_XamOpsAutoSpottingQueueUrl=").append(enc(p.queueUrl()));
        sb.append("&param_XamOpsAutoSpottingTemplateUrl=").append(enc(p.eventsTemplateUrl()));
        if (p.failureBusArn() != null && !p.failureBusArn().isBlank()) {
            sb.append("&param_XamOpsFailureBusArn=").append(enc(p.failureBusArn()));
        }
        return sb.toString();
    }

    /** The console link that deletes the stack after a disconnect (design 10). */
    public static String deleteStackUrl(String stackRegion, String stackName) {
        return CONSOLE + "?region=" + enc(stackRegion) + "#/stacks?filteringText=" + enc(stackName)
                + "&filteringStatus=active";
    }

    /** The console link that opens "update stack" for the guided update (OQ-24). */
    public static String updateStackUrl(String stackRegion, String stackId) {
        return CONSOLE + "?region=" + enc(stackRegion) + "#/stacks/update?stackId=" + enc(nullToEmpty(stackId));
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
