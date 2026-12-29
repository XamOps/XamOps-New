package com.xammer.cloud.controller;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The Kytte read endpoints the Agent Observability console may reach through
 * {@link KytteController#upstream}. Only GET paths that read agent data are listed: nothing that
 * changes Kytte, and nothing about Kytte's own users, keys, settings or audit log. Anything not
 * listed here is a 404 at the proxy and never reaches Kytte. The list covers every read in Kytte's
 * public API reference (v0.4.44) except agent keys, plus the reads the Kytte console itself makes.
 */
final class KytteUpstream {

    private KytteUpstream() {
    }

    /** Kytte ids are UUIDs or slugs such as rule_taskless_compression. */
    private static final String ID = "[A-Za-z0-9_-]{1,80}";

    private static final List<Pattern> PATHS = List.of(
            // Executions
            "/v1/traces", "/v1/traces/bulk", "/v1/traces/" + ID, "/v1/traces/" + ID + "/spans",
            "/v1/spans/trace/" + ID, "/v2/traces/" + ID + "/conversation",
            // Analytics
            "/v1/analytics/dashboard/stats", "/v1/analytics/filter-options", "/v1/analytics/time-series",
            "/v1/analytics/workflows/time-series", "/v1/analytics/verdicts/time-series",
            "/v1/analytics/execution-steps", "/v1/analytics/failure-patterns", "/v1/analytics/verdicts/timeseries",
            "/v1/analytics/latency", "/v1/analytics/errors/summary", "/v1/analytics/cost/(tokens|efficiency)",
            "/v1/analytics/tools/stats", "/v1/analytics/grouped", "/v1/analytics/agents/stats", "/v1/analytics/platform",
            "/v1/analytics/autonomous/overview",
            // Workflows
            "/v1/workflows/stats", "/v1/workflows/definitions", "/v1/workflows/definitions/" + ID,
            "/v1/workflows/definitions/" + ID + "/(executions|projected-success|patterns|inventory)",
            "/v2/workflows/agents", "/v2/workflows/" + ID + "/(map|request-types|tool-calls)",
            // Issues, detectors, evaluations
            "/v2/issues", "/v2/issues/" + ID, "/v2/judges", "/v2/judges/" + ID, "/v2/judges/" + ID + "/versions", "/v2/rules",
            "/v2/evaluations", "/v2/evaluations/(overview|coverage)", "/v2/evaluations/" + ID, "/v2/ask/agent-issues",
            // Remediation
            "/v2/remediation-flows", "/v2/remediation-flows/summary", "/v2/remediation-flows/" + ID,
            "/v2/remediation-flows/by-workflow/" + ID + "/autonomous", "/v2/autonomous-actions/runs",
            // Clustering
            "/v1/request-types", "/v1/request-types/(issues|progress)",
            "/v2/request-types/(across|agents|flagged|versions|clusters)"
    ).stream().map(p -> Pattern.compile("^" + p + "$")).toList();

    /** Query parameters the console sends; anything else is dropped before the call goes out. */
    private static final Set<String> PARAMS = Set.of(
            "hours", "window", "window_hours", "limit", "offset", "page", "page_size", "view", "slim",
            "include_spans", "start_date", "end_date", "workflow_definition_id", "kind", "status", "agent",
            "since", "until", "bucket_hours", "group_by", "days", "result", "flow_id", "trace_id", "outcome");

    private static final Pattern VALUE = Pattern.compile("^[A-Za-z0-9_.:|,-]{1,100}$");

    /**
     * Upper bounds for the parameters that size a response. A larger value is lowered to the bound, so
     * no caller can make the proxy pull an unbounded page from Kytte into memory; a value that is not a
     * whole number is refused. 2160 hours is the console's longest window (90 days).
     */
    private static final Map<String, Long> CAPS = Map.of(
            "limit", 1000L, "page_size", 1000L, "page", 100_000L, "offset", 1_000_000L,
            "hours", 2160L, "window_hours", 2160L, "bucket_hours", 168L, "days", 90L);
    private static final Pattern WHOLE = Pattern.compile("^\\d{1,9}$");

    static boolean allowed(String path) {
        if (path == null || path.contains("..") || path.contains("//")) {
            return false;
        }
        return PATHS.stream().anyMatch(p -> p.matcher(path).matches());
    }

    /**
     * The query string to send on, starting with "?" (or empty), built only from listed parameters.
     * Returns null when a listed parameter carries a value that is not plain (so the proxy answers 400).
     */
    static String query(Map<String, String[]> params) {
        StringJoiner out = new StringJoiner("&", "?", "");
        out.setEmptyValue("");
        for (Map.Entry<String, String[]> e : new TreeMap<>(params).entrySet()) {
            if (!PARAMS.contains(e.getKey())) {
                continue;
            }
            for (String v : e.getValue()) {
                if (v == null || !VALUE.matcher(v).matches()) {
                    return null;
                }
                Long cap = CAPS.get(e.getKey());
                if (cap != null) {
                    if (!WHOLE.matcher(v).matches()) {
                        return null;
                    }
                    v = String.valueOf(Math.min(Long.parseLong(v), cap));
                }
                // Values are plain (see VALUE), and RestTemplate encodes the URL once on its way out.
                out.add(e.getKey() + "=" + v);
            }
        }
        return out.toString();
    }
}
