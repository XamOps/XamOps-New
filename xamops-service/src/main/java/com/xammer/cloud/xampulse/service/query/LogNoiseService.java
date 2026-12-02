package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpLogNoise;
import com.xammer.cloud.xampulse.dto.XpLogNoise.Finding;
import com.xammer.cloud.xampulse.dto.XpSeverity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Loops and noise: which message patterns repeat without pause, which failures are logged at INFO or lower, and which
 * patterns are a large share of all lines. Rules, not guesses: each finding says what was counted.
 */
@Service("xpLogNoiseService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class LogNoiseService {

    /**
     * Steady: at least this many lines, over at least this many minutes, present in at least this share of the
     * 10-minute windows of that span in which any log arrived (so a crash loop every 70 s counts, and a gap in
     * collection, such as an agent or the ingest path down, is not read as the pattern pausing). A steady pattern
     * is a LOOP when it is a warning or worse, a hidden failure, or at least {@link #LOOP_MIN_SHARE} of all lines;
     * steady ordinary traffic (a health check, an access log line) is not listed for repeating.
     */
    static final long LOOP_MIN_LINES = 30;
    static final long LOOP_MIN_MINUTES = 30;
    static final double LOOP_PRESENCE = 0.9;
    static final double LOOP_MIN_SHARE = 0.01;
    /** A heavy pattern: at least this share of all lines. */
    static final double HEAVY_SHARE = 0.05;
    static final long STILL_GOING_SEC = 600;
    /** Words that say something failed (descriptive words like "timeout" or "can't" matched help text, so they are out). */
    static final Pattern FAILURE = Pattern.compile(
            "\\b(failed|failure|refused|timed out|unable to|could not|couldn't|denied|unreachable)\\b|level=(error|fatal)\\b|\"level\":\"(error|fatal)\"",
            Pattern.CASE_INSENSITIVE);

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final ContainerNameService containerNames;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public LogNoiseService(QueryScopeFactory scopes, ClickHouseExecutor executor, ContainerNameService containerNames) {
        this.scopes = scopes;
        this.executor = executor;
        this.containerNames = containerNames;
    }

    /** One pattern's counts, merged across accounts. */
    record Group(String tpl, String template, long lines, long bytes, long tens, long firstS, long lastS, int sev,
                 String service, String container, String instance, long hosts, String sampleId, Long sampleAccountId) {}

    public XpLogNoise noise(ClientUserDetails user, XpLogNoise.Request req) {
        QueryScope scope = scopes.build(user, req.scope());
        FilterAst filter = FilterDslParser.parse(req.query());
        long totalLines = 0;
        long totalBytes = 0;
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope, s -> builder.noiseTotals(s, filter))) {
            for (Map<String, Object> r : tr.rows()) {
                totalLines += Rows.l(r, "c");
                totalBytes += Rows.l(r, "bytes");
            }
        }
        Map<Long, NavigableSet<Long>> coverage = new LinkedHashMap<>();
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope, builder::noiseCoverage)) {
            NavigableSet<Long> w = coverage.computeIfAbsent(tr.tenantId(), k -> new TreeSet<>());
            tr.rows().forEach(r -> w.add(Rows.l(r, "w")));
        }
        Map<String, Group> groups = new LinkedHashMap<>();
        for (boolean hidden : new boolean[] {false, true}) {
            for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope, s -> builder.noise(s, filter, hidden ? 50 : 100, hidden))) {
                for (Map<String, Object> r : tr.rows()) {
                    String key = tr.tenantId() + "/" + Rows.s(r, "tpl");
                    if (groups.containsKey(key)) {
                        continue; // the busiest-patterns query already counted it in full
                    }
                    groups.put(key, new Group(Rows.s(r, "tpl"), Rows.s(r, "template"), Rows.l(r, "c"), Rows.l(r, "bytes"), Rows.l(r, "tens"),
                            Rows.l(r, "first_s"), Rows.l(r, "last_s"), (int) Rows.l(r, "sev"), Rows.s(r, "top_service"), containerNames.label(tr.tenantId(), Rows.s(r, "top_container")),
                            Rows.s(r, "top_instance"), Rows.l(r, "hosts"),
                            LogRowIdCodec.encode(tr.tenantId(), Rows.l(r, "s_ts"), Rows.s(r, "s_instance"), Rows.s(r, "s_hash")), tr.tenantId()));
                }
            }
        }
        return classify(new ArrayList<>(groups.values()), totalLines, totalBytes, scope.from(), scope.to(), coverage);
    }

    /** The rules, pure: which patterns are loops, hidden failures or heavy, and what share of the logs they are. */
    static XpLogNoise classify(List<Group> groups, long totalLines, long totalBytes, Instant from, Instant to,
                               Map<Long, NavigableSet<Long>> coverage) {
        long rangeSec = Math.max(1, to.getEpochSecond() - from.getEpochSecond());
        double perDay = 86_400.0 / rangeSec;
        List<Finding> out = new ArrayList<>();
        long noisyLines = 0;
        long noisyBytes = 0;
        for (Group g : groups) {
            List<String> kinds = new ArrayList<>();
            long spanSec = Math.max(0, g.lastS() - g.firstS());
            long spanMin = spanSec / 60 + 1;
            NavigableSet<Long> covered = coverage.get(g.sampleAccountId());
            long windows = covered == null || covered.isEmpty() ? g.lastS() / 600 - g.firstS() / 600 + 1
                    : Math.max(1, covered.subSet(g.firstS() / 600 * 600, true, g.lastS() / 600 * 600, true).size());
            boolean steady = g.lines() >= LOOP_MIN_LINES && spanMin >= LOOP_MIN_MINUTES && g.tens() >= LOOP_PRESENCE * windows;
            boolean hidden = g.sev() <= 3 && FAILURE.matcher(g.template()).find();
            double share = totalLines == 0 ? 0 : (double) g.lines() / totalLines;
            boolean loop = steady && (g.sev() >= 4 || hidden || share >= LOOP_MIN_SHARE);
            if (loop) {
                kinds.add("LOOP");
            }
            if (hidden) {
                kinds.add("HIDDEN_FAILURE");
            }
            if (share >= HEAVY_SHARE) {
                kinds.add("HEAVY");
            }
            if (kinds.isEmpty()) {
                continue;
            }
            if (loop || share >= HEAVY_SHARE) {
                noisyLines += g.lines();
                noisyBytes += g.bytes();
            }
            // Over the time logs were actually arriving, per host.
            Long everySec = loop ? Math.max(1, Math.round((double) windows * 600 * Math.max(1, g.hosts()) / g.lines())) : null;
            out.add(new Finding(g.tpl(), g.template(), kinds, g.lines(), g.bytes(), round1(100 * share), Math.round(g.lines() * perDay),
                    Math.round(g.bytes() * perDay), everySec, spanMin, Instant.ofEpochSecond(g.firstS()), Instant.ofEpochSecond(g.lastS()),
                    to.getEpochSecond() - g.lastS() <= STILL_GOING_SEC, severity(g.sev()), blankToNull(g.service()), blankToNull(g.container()),
                    blankToNull(g.instance()), g.hosts(), g.sampleId(), g.sampleAccountId()));
        }
        out.sort(Comparator.comparingInt((Finding f) -> f.kinds().contains("LOOP") && f.stillGoing() ? 0 : 1).thenComparing(Finding::lines, Comparator.reverseOrder()));
        return new XpLogNoise(from, to, totalLines, totalBytes, totalLines == 0 ? 0 : round1(100.0 * noisyLines / totalLines),
                Math.round(noisyBytes * perDay), out);
    }

    private static XpSeverity severity(int level) {
        XpSeverity[] all = XpSeverity.values();
        return all[Math.max(1, Math.min(level, all.length)) - 1];
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
