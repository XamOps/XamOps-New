package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.FilterAst;
import com.xammer.cloud.xampulse.service.query.FilterDslParser;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
/**
 * A burst of ERROR and FATAL log lines from one service on one host: many more than it usually logs, or an error
 * message it has not logged before. Read each minute over the last 10 minutes; the usual volume is the 24 hours ending
 * 10 minutes ago, kept in memory per account for 15 minutes (nothing is stored). "New" is the Logs page's new-pattern
 * rule: the same message template ({@code tpl_hash}) had no error line in the previous 24 hours. Every hit goes
 * through the 3-sightings-in-15-minutes state machine.
 */
@Service("xpLogBurstSignals")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class LogBurstSignals {
    static final Duration WINDOW = Duration.ofMinutes(10);
    static final Duration BASELINE = Duration.ofHours(24);
    static final Duration CACHE_FOR = Duration.ofMinutes(15);
    /** Windows of 10 minutes in the baseline. */
    static final long BASELINE_WINDOWS = BASELINE.toMinutes() / WINDOW.toMinutes();
    static final long MIN_LINES = 50;
    static final double TIMES_USUAL = 5.0;
    /** A new error message needs this many lines in the 10 minutes. */
    static final int NEW_MIN_LINES = 5;
    static final int PATTERN_LIMIT = 50;
    private static final FilterAst ERRORS = FilterDslParser.parse("severity:>=error");
    /** One new error message from one service on one host. */
    record NewError(String template, long lines, Instant firstAt) {}
    private record Baseline(Instant at, List<Map<String, Object>> rows) {}
    private final ClickHouseExecutor executor;
    private final Clock clock;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private final Map<Long, Baseline> baselines = new ConcurrentHashMap<>();
    /**
     * Per account, host and service: the error messages flagged as new and when. Once its first lines are older than
     * the 10-minute window a message is no longer new; while it keeps coming (5 lines in 10 minutes) the resource is
     * not back to normal. Forgotten when the resource is back to normal or after a day.
     */
    private final Map<Long, Map<String, Map<String, Instant>>> flagged = new ConcurrentHashMap<>();
    /** Per account, when each burst was first seen (for the text). */
    private final Map<Long, Map<String, AppSignals.Seen>> seen = new ConcurrentHashMap<>();
    @Autowired
    public LogBurstSignals(ClickHouseExecutor executor) {
        this(executor, Clock.systemUTC());
    }
    LogBurstSignals(ClickHouseExecutor executor, Clock clock) {
        this.executor = executor;
        this.clock = clock;
    }
    /** The account's error-burst hits now with the host and service pairs judged healthy; nothing is read while it is off. */
    AppSignals.Reading read(Long accountId, Instant now, Function<String, Boolean> on) {
        if (!Boolean.TRUE.equals(on.apply(PredefinedAlertCatalog.LOG_ERROR_BURST))) {
            return new AppSignals.Reading(List.of(), Map.of(), Set.of());
        }
        Instant prevTo = now.minus(WINDOW);
        Instant prevFrom = prevTo.minus(BASELINE);
        List<Map<String, Object>> baseline = baseline(accountId, prevFrom, prevTo);
        QueryScope current = scope(accountId, prevTo, now);
        List<Map<String, Object>> lines = executor.query(builder.errorLinesByHostService(current));
        List<Map<String, Object>> patterns = executor.query(builder.errorPatternsByHostService(current, NEW_MIN_LINES, PATTERN_LIMIT));
        Set<String> hashes = new LinkedHashSet<>();
        for (Map<String, Object> r : patterns) {
            String tpl = Rows.s(r, "tpl");
            if (tpl.matches("[0-9]{1,20}")) {
                hashes.add(tpl);
            }
        }
        Set<String> known = new HashSet<>();
        if (!hashes.isEmpty()) {
            for (Map<String, Object> r : executor.query(builder.patternCounts(scope(accountId, prevFrom, prevTo), ERRORS, hashes))) {
                if (Rows.l(r, "c") > 0) {
                    known.add(Rows.s(r, "tpl"));
                }
            }
        }
        Map<String, Map<String, Instant>> mine = flagged.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>());
        Instant forget = now.minus(BASELINE);
        mine.values().forEach(m -> m.values().removeIf(at -> at.isBefore(forget)));
        mine.values().removeIf(Map::isEmpty);
        Map<String, Set<String>> stillNew = new LinkedHashMap<>();
        mine.forEach((resource, m) -> stillNew.put(resource, Set.copyOf(m.keySet())));
        AppSignals.Reading reading = judge(baseline, lines, patterns, known, stillNew, now);
        for (Map<String, Object> r : patterns) {
            if (!Rows.s(r, "instance_id").isBlank() && Rows.l(r, "c") >= NEW_MIN_LINES && !known.contains(Rows.s(r, "tpl"))) {
                mine.computeIfAbsent(resourceKey(Rows.s(r, "instance_id"), Rows.s(r, "service")), k -> new ConcurrentHashMap<>())
                        .putIfAbsent(Rows.s(r, "tpl"), now);
            }
        }
        for (String key : reading.healthy().keySet()) {
            mine.remove(key.substring(key.indexOf('\u0000') + 1));
        }
        return AppSignals.firstSeen(seen.computeIfAbsent(accountId, k -> new ConcurrentHashMap<>()), reading, now);
    }
    private static QueryScope scope(Long accountId, Instant from, Instant to) {
        return new QueryScope(List.of(accountId), from, to, List.of(), List.of(), List.of(), List.of());
    }
    /** The account's 24-hour error lines per host and service, read again when older than 15 minutes; a failed read is not cached. */
    private List<Map<String, Object>> baseline(Long accountId, Instant from, Instant to) {
        Instant at = clock.instant();
        Baseline b = baselines.get(accountId);
        if (b != null && Duration.between(b.at(), at).compareTo(CACHE_FOR) < 0) {
            return b.rows();
        }
        List<Map<String, Object>> rows = List.copyOf(executor.query(builder.errorLinesByHostService(scope(accountId, from, to))));
        baselines.put(accountId, new Baseline(at, rows));
        return rows;
    }
    // ---- judging (static, over rows, so tests feed rows directly) ----
    static String resourceKey(String instanceId, String service) {
        return instanceId + "|logs:" + (service == null || service.isBlank() ? "-" : service);
    }
    private static Map<String, Long> errors(List<Map<String, Object>> rows) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            if (!Rows.s(r, "instance_id").isBlank()) {
                out.merge(resourceKey(Rows.s(r, "instance_id"), Rows.s(r, "service")), Rows.l(r, "errors"), Long::sum);
            }
        }
        return out;
    }
    /**
     * Hits over rows of errorLinesByHostService (baseline and current) and errorPatternsByHostService (current), with
     * {@code knownTemplates} the patterns that had error lines in the previous 24 hours. One hit per host and service;
     * healthy: every other host and service seen now or in the baseline.
     */
    static AppSignals.Reading judge(List<Map<String, Object>> baselineRows, List<Map<String, Object>> currentRows,
                                    List<Map<String, Object>> patternRows, Set<String> knownTemplates, Instant now) {
        return judge(baselineRows, currentRows, patternRows, knownTemplates, Map.of(), now);
    }
    /**
     * As above; {@code flaggedNew}: per resource, the messages flagged as new before. A resource still logging one of
     * them (5 lines in the 10 minutes) is neither hit (it is no longer new) nor back to normal.
     */
    static AppSignals.Reading judge(List<Map<String, Object>> baselineRows, List<Map<String, Object>> currentRows,
                                    List<Map<String, Object>> patternRows, Set<String> knownTemplates,
                                    Map<String, Set<String>> flaggedNew, Instant now) {
        Map<String, Long> usual = errors(baselineRows);
        Map<String, Long> current = errors(currentRows);
        Map<String, String[]> who = new LinkedHashMap<>(); // resource -> instance, service
        for (List<Map<String, Object>> rows : List.of(currentRows, baselineRows, patternRows)) {
            for (Map<String, Object> r : rows) {
                String instance = Rows.s(r, "instance_id");
                if (!instance.isBlank()) {
                    who.putIfAbsent(resourceKey(instance, Rows.s(r, "service")), new String[] {instance, Rows.s(r, "service")});
                }
            }
        }
        Map<String, List<NewError>> fresh = new LinkedHashMap<>();
        Set<String> stillLogging = new HashSet<>();
        for (Map<String, Object> r : patternRows) {
            String res = resourceKey(Rows.s(r, "instance_id"), Rows.s(r, "service"));
            if (!Rows.s(r, "instance_id").isBlank() && Rows.l(r, "c") >= NEW_MIN_LINES
                    && flaggedNew.getOrDefault(res, Set.of()).contains(Rows.s(r, "tpl"))) {
                stillLogging.add(res);
            }
        }
        for (Map<String, Object> r : patternRows) {
            if (Rows.s(r, "instance_id").isBlank() || Rows.l(r, "c") < NEW_MIN_LINES || knownTemplates.contains(Rows.s(r, "tpl"))) {
                continue;
            }
            long firstMs = Rows.l(r, "first_ms");
            fresh.computeIfAbsent(resourceKey(Rows.s(r, "instance_id"), Rows.s(r, "service")), k -> new ArrayList<>())
                    .add(new NewError(AppAlertContext.firstLine(Rows.s(r, "template")), Rows.l(r, "c"), firstMs > 0 ? Instant.ofEpochMilli(firstMs) : null));
        }
        List<AppSignals.Hit> hits = new ArrayList<>();
        Map<String, String> healthy = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : who.entrySet()) {
            String resource = e.getKey();
            String instance = e.getValue()[0];
            String from = e.getValue()[1].isBlank() ? "the host's logs" : e.getValue()[1];
            long now10 = current.getOrDefault(resource, 0L);
            double perWindow = (double) usual.getOrDefault(resource, 0L) / BASELINE_WINDOWS;
            double alertAt = Math.max(MIN_LINES, TIMES_USUAL * perWindow);
            boolean jump = now10 >= alertAt;
            List<NewError> newErrors = fresh.getOrDefault(resource, List.of());
            if (!jump && newErrors.isEmpty()) {
                if (stillLogging.contains(resource)) {
                    continue; // the error flagged as new is still coming: not back to normal
                }
                healthy.put(AppSignals.healthKey(PredefinedAlertCatalog.LOG_ERROR_BURST, resource), String.format(Locale.ROOT,
                        "Error lines from %s are back to normal (%d in the last 10 minutes).", from, now10));
                continue;
            }
            StringBuilder text = new StringBuilder();
            if (jump) {
                text.append(String.format(Locale.ROOT, "%d error lines from %s in the last 10 minutes (usually about %s per 10 minutes over the"
                        + " last 24 hours; alert at %d: at least 50 and 5 times usual).", now10, from, ApmBaselineSignals.num(perWindow), (long) Math.ceil(alertAt)));
            }
            if (!newErrors.isEmpty()) {
                NewError top = newErrors.get(0); // rows come busiest first
                String first = top.firstAt() == null ? "" : ", first at " + AppSignals.hhmm(top.firstAt());
                if (jump) {
                    text.append(String.format(Locale.ROOT, " New error: \"%s\" (%d lines%s; none in the previous 24 hours).", top.template(), top.lines(), first));
                } else {
                    text.append(String.format(Locale.ROOT, "New error from %s: \"%s\" (%d lines in the last 10 minutes%s; none in the previous 24 hours;"
                            + " alert at 5 lines of a new error).", from, top.template(), top.lines(), first));
                }
                if (newErrors.size() > 1) {
                    text.append(String.format(Locale.ROOT, " %d more new error%s.", newErrors.size() - 1, newErrors.size() > 2 ? "s" : ""));
                }
            }
            hits.add(new AppSignals.Hit(PredefinedAlertCatalog.LOG_ERROR_BURST, resource, instance, text.toString(), now, false));
        }
        return new AppSignals.Reading(hits, healthy, Set.of(PredefinedAlertCatalog.LOG_ERROR_BURST));
    }
}
