package com.xammer.cloud.service.autospotting.aws.connection;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code autospotting.only.*}: the AutoSpotting-only connection (design 5.1, amended by design section 17).
 * One {@code @Value} constructor with a default on every field, like the other AutoSpotting property holders.
 * Startup fails when the feature is on and a template URL is missing or not https.
 */
@Component
public class AsConnectionProperties {
    /** Matches the template parameter pattern: empty, or a dash and 1 to 20 lowercase letters, digits or dashes. */
    static final Pattern SUFFIX = Pattern.compile("^$|^-[a-z0-9-]{1,20}$");
    /** Allowlist entry that admits every client. */
    public static final String ALL_CLIENTS = "*";

    private final boolean enabled;
    private final Set<String> allowlist;
    private final String templateUrl;
    private final String eventsTemplateUrl;
    private final String stackRegion;
    private final String principalRoleArn;
    private final String roleName;
    private final String roleNameSuffix;
    private final String failureBusArn;
    private final Duration pendingTtl;
    private final Duration pendingCleanupAfter;
    private final Duration roleMissingTtl;
    private final Duration probeMinInterval;
    private final int failureThreshold;
    private final int quickCreateLimitPerHour;

    public AsConnectionProperties(
            @Value("${autospotting.only.enabled:false}") boolean enabled,
            @Value("${autospotting.only.allowlist:}") String allowlist,
            @Value("${autospotting.only.template-url:}") String templateUrl,
            @Value("${autospotting.only.events-template-url:}") String eventsTemplateUrl,
            @Value("${autospotting.only.stack-region:ap-south-1}") String stackRegion,
            @Value("${autospotting.only.principal-role-arn:}") String principalRoleArn,
            @Value("${autospotting.only.role-name:XamOpsAutoSpottingRole}") String roleName,
            @Value("${autospotting.only.role-name-suffix:}") String roleNameSuffix,
            @Value("${autospotting.only.failure-bus-arn:}") String failureBusArn,
            @Value("${autospotting.only.pending-ttl:PT24H}") Duration pendingTtl,
            @Value("${autospotting.only.pending-cleanup-after:P7D}") Duration pendingCleanupAfter,
            @Value("${autospotting.only.role-missing-ttl:P30D}") Duration roleMissingTtl,
            @Value("${autospotting.only.probe-min-interval:PT10S}") Duration probeMinInterval,
            @Value("${autospotting.only.failure-threshold:3}") int failureThreshold,
            @Value("${autospotting.only.quick-create-limit-per-hour:10}") int quickCreateLimitPerHour) {
        this.enabled = enabled;
        this.allowlist = parse(allowlist);
        this.templateUrl = trim(templateUrl);
        this.eventsTemplateUrl = trim(eventsTemplateUrl);
        this.stackRegion = trim(stackRegion).isEmpty() ? "ap-south-1" : trim(stackRegion);
        this.principalRoleArn = trim(principalRoleArn);
        this.roleName = trim(roleName).isEmpty() ? "XamOpsAutoSpottingRole" : trim(roleName);
        this.roleNameSuffix = trim(roleNameSuffix);
        this.failureBusArn = trim(failureBusArn);
        this.pendingTtl = pendingTtl;
        this.pendingCleanupAfter = pendingCleanupAfter;
        this.roleMissingTtl = roleMissingTtl;
        this.probeMinInterval = probeMinInterval;
        this.failureThreshold = Math.max(1, failureThreshold);
        this.quickCreateLimitPerHour = Math.max(1, quickCreateLimitPerHour);
        validate();
    }

    private void validate() {
        if (!SUFFIX.matcher(roleNameSuffix).matches()) {
            throw new IllegalStateException("autospotting.only.role-name-suffix must match " + SUFFIX.pattern());
        }
        if (enabled) {
            requireHttps("autospotting.only.template-url", templateUrl);
            requireHttps("autospotting.only.events-template-url", eventsTemplateUrl);
        }
    }

    private static void requireHttps(String name, String value) {
        if (value.isEmpty() || !value.startsWith("https://")) {
            throw new IllegalStateException(name + " must be an https URL when autospotting.only.enabled is true");
        }
    }

    private static Set<String> parse(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw != null) {
            Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(out::add);
        }
        return out;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    public boolean enabled() { return enabled; }
    public String templateUrl() { return templateUrl; }
    public String eventsTemplateUrl() { return eventsTemplateUrl; }
    public String stackRegion() { return stackRegion; }
    public String principalRoleArn() { return principalRoleArn; }
    public String roleName() { return roleName; }
    public String roleNameSuffix() { return roleNameSuffix; }
    public String failureBusArn() { return failureBusArn; }
    public Duration pendingTtl() { return pendingTtl; }
    public Duration pendingCleanupAfter() { return pendingCleanupAfter; }
    public Duration roleMissingTtl() { return roleMissingTtl; }
    public Duration probeMinInterval() { return probeMinInterval; }
    public int failureThreshold() { return failureThreshold; }
    public int quickCreateLimitPerHour() { return quickCreateLimitPerHour; }

    /** The full role name a link asks for: the fixed prefix plus the optional suffix. */
    public String fullRoleName() {
        return roleName + roleNameSuffix;
    }

    /** Whether the client is on the allowlist ({@code *} admits every client). */
    public boolean clientAllowed(Long clientId) {
        return allowlist.contains(ALL_CLIENTS) || (clientId != null && allowlist.contains(String.valueOf(clientId)));
    }
}
