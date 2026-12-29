package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * The Setup card's view of the built-in host security rules for one account. While the rules flag is off only
 * {@code enabled=false} is sent.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpHostSecurity(boolean enabled, Boolean notificationsEnabled, List<Rule> rules, XpHostSecurityAllowList allowList,
                             Coverage coverage) {

    public static XpHostSecurity disabled() {
        return new XpHostSecurity(false, null, null, null, null);
    }

    public record Rule(String key, String title, String severity) {}

    /**
     * Account coverage. {@code status}: COVERED (every host judged), PARTIAL, NOT_COVERED, NO_HOSTS or UNKNOWN.
     * {@code ipRules}: JUDGED, CANNOT_JUDGE (a redaction rule masks IP addresses) or UNKNOWN.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Coverage(String status, String ipRules, String ipRulesMessage, int hostCount, int coveredCount, int notCoveredCount,
                           int unknownCount, String message, Instant checkedAt, List<Host> hosts) {}

    /**
     * One host. {@code status}: COVERED, NO_AUTH_LOGS, NOT_COVERED_T0, AGENT_NOT_REPORTING, NOT_AWS or UNKNOWN.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Host(String instanceId, String region, String status, String message) {}
}
