package com.xammer.cloud.xamai.core;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpHostRow;
import com.xammer.cloud.xampulse.dto.XpLogPatternsRequest;
import com.xammer.cloud.xampulse.dto.XpLogRow;
import com.xammer.cloud.xampulse.dto.XpLogSearchRequest;
import com.xammer.cloud.xampulse.dto.XpLogSearchResponse;
import com.xammer.cloud.xampulse.dto.XpPattern;
import com.xammer.cloud.xampulse.dto.XpScope;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.query.HostQueryService;
import com.xammer.cloud.xampulse.service.query.LogPatternService;
import com.xammer.cloud.xampulse.service.query.LogQueryService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only XamPulse log and host lookups for the assistant. Every call goes through the XamPulse services as the
 * signed-in user, so XamPulse authorises the account again; the account was already checked by the registry.
 *
 * <p>Bounded: at most {@link #MAX_MINUTES} minutes back, {@link #MAX_ROWS} lines, bodies clipped. The query is the
 * XamPulse log filter language, which the XamPulse parser validates (closed field set, no SQL).
 */
@Component("xamaiLogTools")
public class LogTools {

    static final int DEFAULT_MINUTES = 60;
    static final int MAX_MINUTES = 24 * 60;
    static final int MAX_ROWS = 30;
    static final int MAX_BODY = 300;
    static final int MAX_PATTERNS = 10;
    static final int MAX_HOSTS = 50;

    /** How the model is told to write a query. Kept in one place so the assistant and the Logs page agree. */
    public static final String QUERY_LANGUAGE = "XamPulse log filter language: terms separated by spaces are ANDed; "
            + "fields are service:<name>, host:<instance id>, severity:<level> or severity:>=<level> (levels TRACE, DEBUG, "
            + "INFO, WARN, ERROR, FATAL; always write the colon, e.g. severity:>=ERROR), source:<name>, region:<name>, "
            + "container:<id>, trace_id:<id>, attr.<key>:<value>; a bare word or a \"quoted phrase\" matches the log text; "
            + "OR, NOT and parentheses combine terms; a field takes several values as field:(a OR b). Host names are not "
            + "instance ids: use list_hosts to find the instance id.";

    private final ObjectProvider<LogQueryService> logs;
    private final ObjectProvider<LogPatternService> patterns;
    private final ObjectProvider<HostQueryService> hosts;

    public LogTools(ObjectProvider<LogQueryService> logs, ObjectProvider<LogPatternService> patterns,
                    ObjectProvider<HostQueryService> hosts) {
        this.logs = logs;
        this.patterns = patterns;
        this.hosts = hosts;
    }

    Map<String, Object> searchLogs(ClientUserDetails user, CloudAccount account, String query, Object minutesArg) {
        LogQueryService service = required(logs.getIfAvailable());
        int minutes = minutes(minutesArg);
        Instant to = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant from = to.minus(minutes, ChronoUnit.MINUTES);
        String q = query == null ? "" : query.trim();
        XpLogSearchResponse res;
        try {
            res = service.search(user, new XpLogSearchRequest(scope(account, from, to), q, "TS_DESC", MAX_ROWS, null));
        } catch (XamPulseException e) {
            // A bad query or a refused account comes back as text the model can act on.
            throw new IllegalArgumentException(e.getMessage());
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (XpLogRow r : res.rows()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ts", String.valueOf(r.ts()));
            m.put("host", r.instanceId());
            m.put("service", r.service());
            m.put("severity", r.severity() == null ? null : r.severity().name());
            m.put("body", clip(r.body()));
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", q);
        out.put("window", Map.of("from", from.toString(), "to", to.toString(), "minutes", minutes));
        out.put("rows", rows);
        out.put("shown", rows.size());
        out.put("moreLines", res.truncated());
        if (rows.isEmpty()) {
            out.put("note", "no log lines matched this query in the window");
        }
        return out;
    }

    Map<String, Object> logPatterns(ClientUserDetails user, CloudAccount account, String query, Object minutesArg) {
        LogPatternService service = required(patterns.getIfAvailable());
        int minutes = minutes(minutesArg);
        Instant to = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant from = to.minus(minutes, ChronoUnit.MINUTES);
        String q = query == null ? "" : query.trim();
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (XpPattern p : service.patterns(user, new XpLogPatternsRequest(scope(account, from, to), q, true, MAX_PATTERNS)).patterns()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("template", clip(p.template()));
                m.put("count", p.count());
                m.put("changeVsPreviousPct", p.deltaPct());
                m.put("new", p.isNew());
                m.put("severity", p.severity() == null ? null : p.severity().name());
                out.add(m);
            }
        } catch (XamPulseException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", q);
        result.put("window", Map.of("from", from.toString(), "to", to.toString(), "minutes", minutes));
        result.put("patterns", out);
        return result;
    }

    List<Map<String, Object>> listHosts(ClientUserDetails user, CloudAccount account) {
        HostQueryService service = required(hosts.getIfAvailable());
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (XpHostRow h : service.list(user, List.of(account.getId()), null, null, 0, MAX_HOSTS, null).items()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("instanceId", h.instanceId());
                m.put("name", h.name());
                m.put("state", h.state());
                m.put("health", h.health() == null ? null : h.health().toString());
                m.put("cpuPct", h.cpuPct());
                m.put("memPct", h.memPct());
                m.put("diskPct", h.diskPct());
                m.put("lastSeenAt", h.lastSeenAt() == null ? null : h.lastSeenAt().toString());
                out.add(m);
            }
        } catch (XamPulseException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        return out;
    }

    // ─── Helpers ──────────────────────────────────────────────────

    private static XpScope scope(CloudAccount account, Instant from, Instant to) {
        return new XpScope(List.of(account.getId()), null, from, to, null);
    }

    private static <T> T required(T service) {
        if (service == null) {
            throw new IllegalArgumentException("XamPulse logs are not enabled on this environment");
        }
        return service;
    }

    static int minutes(Object arg) {
        int m = DEFAULT_MINUTES;
        if (arg instanceof Number n) {
            m = n.intValue();
        } else if (arg != null) {
            try {
                m = Integer.parseInt(arg.toString().trim());
            } catch (NumberFormatException ignored) {
                // keep the default
            }
        }
        return Math.max(1, Math.min(m, MAX_MINUTES));
    }

    private static String clip(String s) {
        if (s == null) return null;
        return s.length() <= MAX_BODY ? s : s.substring(0, MAX_BODY) + "...";
    }
}
