package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.service.query.ApmPeers;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * The values APM alert rules judge, shared by live evaluation (ConditionEvaluator) and the backtest (AlertPreviewService)
 * so the two cannot drift apart.
 *
 * <ul>
 *   <li>APM_ERROR_RATE: per service, the percentage of its requests that failed, once it had
 *       {@link RuleCompiler#APM_MIN_CALLS_RATE} requests in the window.</li>
 *   <li>APM_LATENCY: per service, the 95th percentile response time in milliseconds, from
 *       {@link RuleCompiler#APM_MIN_CALLS_LATENCY} requests.</li>
 *   <li>APM_OUTSIDE_ERRORS: per outside service, the percentage of calls to it that failed. Outside means not a database
 *       (those have their own node on the map) and not a private address nobody looked up by name, which is one of the
 *       account's own services: their failures are its error rate. Addresses are folded under the name the hosts looked
 *       them up as (an API behind many addresses is one service), AWS endpoints under "AWS service".</li>
 * </ul>
 * Groups carry a prefix ("service:", "outside:") so incidents and notifications never take them for an instance id.
 */
final class ApmAlertSignals {

    static final String SERVICE = "service:";
    static final String OUTSIDE = "outside:";

    private ApmAlertSignals() {}

    /** Error rate or p95 per service, from rows of g0 (service), n (requests), e (errors), p95. */
    static List<ConditionEvaluator.Observation> services(List<Map<String, Object>> rows, XpCondition cond) {
        boolean latency = "APM_LATENCY".equals(cond.type());
        List<ConditionEvaluator.Observation> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Double v = serviceValue(Rows.l(r, "n"), Rows.l(r, "e"), Rows.dOrNull(r, "p95"), latency);
            if (v == null) {
                continue; // too little traffic to judge: no observation, so the rule's missing-data policy applies
            }
            String detail = latency ? "p95 over " + Rows.l(r, "n") + " requests"
                    : Rows.l(r, "e") + " of " + Rows.l(r, "n") + " requests failed";
            out.add(observation(SERVICE + Rows.s(r, "g0"), v, cond, detail));
        }
        return out;
    }

    static Double serviceValue(long calls, long errors, Double p95, boolean latency) {
        if (latency) {
            return calls >= RuleCompiler.APM_MIN_CALLS_LATENCY && p95 != null && Double.isFinite(p95) ? p95 : null;
        }
        return calls >= RuleCompiler.APM_MIN_CALLS_RATE ? 100.0 * errors / calls : null;
    }

    /** The outside service an address belongs to, or null when it is not one (loopback, an unnamed private address). */
    static String outsideName(String peer, Map<String, String> dnsNames) {
        if (peer == null || peer.isEmpty() || ApmPeers.isLoopback(peer)) {
            return null;
        }
        // By name when the caller's host looked the address up, then AWS endpoints by service: the APM map's reading.
        String callee = ApmPeers.isIp(peer) ? dnsNames.getOrDefault(peer, peer) : peer;
        ApmPeers.AwsApi aws = ApmPeers.awsApi(callee);
        if (aws != null) {
            return "AWS " + aws.service();
        }
        if (!ApmPeers.isIp(callee)) {
            return callee;
        }
        return isPrivate(callee) ? null : callee;
    }

    /** Calls and errors per outside service, from rows of g0 (address), n, e. */
    static Map<String, long[]> foldOutside(List<Map<String, Object>> rows, Map<String, String> dnsNames) {
        Map<String, long[]> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String name = outsideName(Rows.s(r, "g0"), dnsNames);
            if (name != null) {
                long[] ne = out.computeIfAbsent(name, k -> new long[2]);
                ne[0] += Rows.l(r, "n");
                ne[1] += Rows.l(r, "e");
            }
        }
        return out;
    }

    static List<ConditionEvaluator.Observation> outside(Map<String, long[]> folded, XpCondition cond) {
        String target = RuleCompiler.apmTarget(cond);
        List<ConditionEvaluator.Observation> out = new ArrayList<>();
        folded.forEach((name, ne) -> {
            if (target != null && !target.equalsIgnoreCase(name)) {
                return;
            }
            Double v = serviceValue(ne[0], ne[1], null, false);
            if (v != null) {
                out.add(observation(OUTSIDE + name, v, cond, ne[1] + " of " + ne[0] + " calls failed"));
            }
        });
        return out;
    }

    /** The backtest's values: per group, per evaluation minute, from rows that also carry t. */
    static Map<String, NavigableMap<Long, Double>> backtest(List<Map<String, Object>> rows, XpCondition cond, Map<String, String> dnsNames) {
        Map<String, NavigableMap<Long, Double>> out = new HashMap<>();
        if ("APM_OUTSIDE_ERRORS".equals(cond.type())) {
            Map<Long, List<Map<String, Object>>> byMinute = new TreeMap<>();
            rows.forEach(r -> byMinute.computeIfAbsent(Rows.l(r, "t"), k -> new ArrayList<>()).add(r));
            byMinute.forEach((t, minuteRows) -> {
                for (ConditionEvaluator.Observation o : outside(foldOutside(minuteRows, dnsNames), cond)) {
                    out.computeIfAbsent(o.group(), k -> new TreeMap<>()).put(t, o.value());
                }
            });
            return out;
        }
        boolean latency = "APM_LATENCY".equals(cond.type());
        for (Map<String, Object> r : rows) {
            Double v = serviceValue(Rows.l(r, "n"), Rows.l(r, "e"), Rows.dOrNull(r, "p95"), latency);
            if (v != null) {
                out.computeIfAbsent(SERVICE + Rows.s(r, "g0"), k -> new TreeMap<>()).put(Rows.l(r, "t"), v);
            }
        }
        return out;
    }

    /**
     * The names the account's hosts looked these addresses up as, newest first (the same reading as the APM page,
     * ApmQueryService.dnsNames). A failed lookup only loses the names.
     */
    static Map<String, String> dnsNames(ClickHouseExecutor executor, TenantScopedQueryBuilder builder, QueryScope scope, Collection<String> peers) {
        List<String> ips = peers.stream().filter(p -> ApmPeers.isIp(p) && !ApmPeers.isLoopback(p) && ApmPeers.awsApi(p) == null)
                .distinct().limit(500).toList();
        Map<String, String> out = new HashMap<>();
        if (ips.isEmpty()) {
            return out;
        }
        try {
            for (Map<String, Object> r : executor.query(builder.apmDnsNames(scope, ips))) {
                String ip = Rows.s(r, "ip");
                String name = Rows.s(r, "name");
                if (!name.isEmpty() && !ApmPeers.restatesAddress(name, ip)) {
                    out.putIfAbsent(ip, name); // rows come newest first per address
                }
            }
        } catch (RuntimeException e) {
            return out;
        }
        return out;
    }

    /** RFC 1918, carrier-grade NAT, link-local and IPv6 unique-local / link-local addresses. */
    static boolean isPrivate(String ip) {
        String p = ip.toLowerCase(java.util.Locale.ROOT);
        if (p.contains(":")) {
            return p.startsWith("fc") || p.startsWith("fd") || p.startsWith("fe8") || p.startsWith("fe9") || p.startsWith("fea") || p.startsWith("feb");
        }
        String[] o = p.split("\\.");
        if (o.length != 4) {
            return false;
        }
        int a;
        int b;
        try {
            a = Integer.parseInt(o[0]);
            b = Integer.parseInt(o[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 100 && b >= 64 && b <= 127) || (a == 169 && b == 254);
    }

    private static ConditionEvaluator.Observation observation(String group, double value, XpCondition cond, String detail) {
        return new ConditionEvaluator.Observation(group, value, AlertPreviewEngine.compare(value, cond.op(), cond.value()), detail);
    }
}
