package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * Where the customer approves a stack in the AWS console.
 * <ul>
 *   <li>{@code action=CREATE}: the stack does not exist yet; {@code quickCreateUrl} opens quick-create with every
 *       parameter filled in.</li>
 *   <li>{@code action=UPDATE}: the stack already exists (quick-create would fail with "already exists");
 *       {@code updateUrl} opens the console's Update stack flow for it, and {@code parameters} lists only the
 *       parameters whose value must change (the console keeps every other parameter's previous value). An empty
 *       string means "clear this value". {@code templateUrl} is the template this environment deploys now: the
 *       customer replaces the stack's template with it, because a stack created from an older template can ignore
 *       parameters it did not use yet (instance ids added next to a tag rule).</li>
 * </ul>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpStackLink(String region, String kind, String stackName, String quickCreateUrl,
                          String action, String updateUrl, Map<String, String> parameters, String templateUrl) {

    public static XpStackLink create(String region, String kind, String stackName, String quickCreateUrl) {
        return new XpStackLink(region, kind, stackName, quickCreateUrl, "CREATE", null, null, null);
    }

    public static XpStackLink update(String region, String kind, String stackName, String updateUrl, Map<String, String> parameters) {
        return update(region, kind, stackName, updateUrl, parameters, null);
    }

    public static XpStackLink update(String region, String kind, String stackName, String updateUrl, Map<String, String> parameters,
                                     String templateUrl) {
        return new XpStackLink(region, kind, stackName, null, "UPDATE", updateUrl,
                java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(parameters)), templateUrl);
    }
}
