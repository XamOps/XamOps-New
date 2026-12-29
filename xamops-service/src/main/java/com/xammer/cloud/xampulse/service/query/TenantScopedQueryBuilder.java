package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpSeverity;
import com.xammer.cloud.xampulse.service.alert.HostAuthPatterns;
import com.xammer.cloud.xampulse.exception.XamPulseException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The single place that writes ClickHouse SQL for XamPulse reads.
 *
 * <p>Security rules, all enforced here and covered by {@code TenantScopedQueryBuilderTest}:
 * <ul>
 *   <li>every statement has {@code WHERE tenant_id IN (?, ...)} first, and the tenant ids are the first parameters;</li>
 *   <li>user-supplied values (filter values, instance ids, regions, label values, cursors) are always bound
 *       parameters, never concatenated;</li>
 *   <li>identifiers come from closed enums, constants, or (for attribute/label keys used as a column expression)
 *       a strict {@code [A-Za-z0-9_.-]{1,64}} whitelist re-checked here;</li>
 *   <li>LIKE patterns are escaped.</li>
 * </ul>
 */
public final class TenantScopedQueryBuilder {

    private static final Pattern SAFE_KEY = Pattern.compile("^[A-Za-z0-9_.\\-]{1,64}$");
    private static final Pattern INSTANCE = Pattern.compile("^[A-Za-z0-9._:\\-]{0,64}$");
    private static final Pattern DIGITS = Pattern.compile("^[0-9]{1,20}$");

    /**
     * Never alias an expression with a column's own name: ClickHouse resolves a name in WHERE to a SELECT alias first,
     * so "toString(severity) AS severity" turned the severity filter into toUInt8('INFO') and every filtered log query
     * failed (seen from ClickHouse 25.8 on).
     */
    /** A container id, full or the 12-character short form; anything else in {@code container:} is a container name. */
    private static final Pattern CONTAINER_ID = Pattern.compile("^[0-9a-f]{12,64}$");
    /** Docker container metrics carry the container's id and name together (docker_stats labels). */
    static final String CONTAINER_METRIC = "container.cpu.utilization";

    static final String LOG_COLUMNS = "tenant_id, toUnixTimestamp64Milli(ts) AS ts_ms, region, instance_id, service, source, "
            + "toString(severity) AS severity_name, body, attrs, trace_id, container_id, "
            + "toString(cityHash64(body)) AS body_hash, toUnixTimestamp64Milli(ingest_ts) AS ingest_ms";

    /** Pattern template used for display. '#' (not '?') so the text never contains a placeholder character. */
    private static final String TEMPLATE_EXPR = "substring(replaceRegexpAll(body, '[0-9a-fA-F-]{8,}|[0-9]+', '#'), 1, 300)";

    /** Rollup table choice for a metric time range. */
    public record MetricPlan(String table, int tableStepSec, int stepSec) {}

    public record LogCursor(long tsMs, long tenantId, String instanceId, String bodyHash) {
        public LogCursor {
            if (tenantId <= 0 || instanceId == null || !INSTANCE.matcher(instanceId).matches()
                    || bodyHash == null || !DIGITS.matcher(bodyHash).matches()) {
                throw XamPulseException.invalid("Invalid cursor.");
            }
        }
    }

    // ---------------------------------------------------------------- logs

    public ScopedSql search(QueryScope scope, FilterAst filter, boolean desc, int limit, LogCursor cursor) {
        Q q = start("SELECT " + LOG_COLUMNS + " FROM xp_logs", scope);
        logWhere(q, scope, filter);
        if (cursor != null) {
            String op = desc ? "<" : ">";
            q.add(" AND (ts, tenant_id, instance_id, cityHash64(body)) " + op
                            + " (fromUnixTimestamp64Milli(?), toUInt64(?), ?, toUInt64(?))",
                    cursor.tsMs(), cursor.tenantId(), cursor.instanceId(), cursor.bodyHash());
        }
        q.add(desc
                ? " ORDER BY ts DESC, tenant_id DESC, instance_id DESC, cityHash64(body) DESC"
                : " ORDER BY ts ASC, tenant_id ASC, instance_id ASC, cityHash64(body) ASC");
        q.add(" LIMIT ?", clampLimit(limit));
        return q.build(scope);
    }

    public ScopedSql histogram(QueryScope scope, FilterAst filter, long bucketSec) {
        if (bucketSec < 1 || bucketSec > 86_400L * 7) {
            throw new IllegalArgumentException("bucketSec out of range");
        }
        Q q = start("SELECT toUnixTimestamp(toStartOfInterval(ts, INTERVAL " + bucketSec
                + " SECOND)) AS t, toString(severity) AS sev, count() AS c FROM xp_logs", scope);
        logWhere(q, scope, filter);
        q.add(" GROUP BY t, sev ORDER BY t ASC");
        return q.build(scope);
    }

    /** Top-N values of one field. {@code attrKey} is only used when {@code field == ATTR}. */
    public ScopedSql facet(QueryScope scope, FilterAst filter, LogField field, String attrKey, int topN) {
        return facetSql(scope, filter, field, attrKey, Math.max(1, Math.min(topN, 50)));
    }

    /** The fields whose values are bounded by the estate (hosts, services, containers...), so all of them can be listed. */
    public static boolean listsAllValues(LogField field) {
        return switch (field) {
            case SERVICE, INSTANCE, SEVERITY, SOURCE, REGION, CONTAINER -> true;
            case TRACE_ID, ATTR -> false;
        };
    }

    /** Every value of one field with its count, busiest first. Trace ids and attributes are refused: they have no bound. */
    public ScopedSql facetAll(QueryScope scope, FilterAst filter, LogField field) {
        if (!listsAllValues(field)) {
            throw XamPulseException.badFilter("Cannot list every value of that field.");
        }
        return facetSql(scope, filter, field, null, null);
    }

    private ScopedSql facetSql(QueryScope scope, FilterAst filter, LogField field, String attrKey, Integer limit) {
        String col = switch (field) {
            case SEVERITY -> "toString(severity)";
            case ATTR -> {
                if (attrKey == null || !SAFE_KEY.matcher(attrKey).matches()) {
                    throw XamPulseException.badFilter("Invalid attribute name.");
                }
                yield "attrs['" + attrKey + "']";
            }
            default -> field.column();
        };
        Q q = start("SELECT " + col + " AS v, count() AS c FROM xp_logs", scope);
        logWhere(q, scope, filter);
        q.add(" AND " + col + " != ''");
        if (limit == null) q.add(" GROUP BY v ORDER BY c DESC");
        else q.add(" GROUP BY v ORDER BY c DESC LIMIT ?", limit);
        return q.build(scope);
    }

    /** Failure words in a line logged at INFO or lower (RE2; the noise detector's Java side uses the same pattern). */
    public static final String FAILURE_WORDS = "(?i)(\\b(failed|failure|refused|timed out|unable to|could not|couldn't|denied|unreachable)\\b|level=(error|fatal)\\b|\"level\":\"(error|fatal)\")";

    /**
     * Per message pattern in the range: lines, bytes, minutes it appeared in, first and last time, highest severity,
     * where most lines come from, and one sample. {@code hiddenFailures} lists only patterns logged at INFO or lower
     * whose text says something failed; otherwise the busiest patterns.
     */
    public ScopedSql noise(QueryScope scope, FilterAst filter, int limit, boolean hiddenFailures) {
        Q q = start("SELECT toString(tpl_hash) AS tpl, count() AS c, sum(length(body)) AS bytes, uniqExact(toStartOfTenMinutes(ts)) AS tens, "
                + "toUnixTimestamp(min(ts)) AS first_s, toUnixTimestamp(max(ts)) AS last_s, any(" + TEMPLATE_EXPR + ") AS template, "
                + "max(toUInt8(severity)) AS sev, topK(1)(service)[1] AS top_service, topK(1)(container_id)[1] AS top_container, "
                + "topK(1)(instance_id)[1] AS top_instance, uniqExact(instance_id) AS hosts, argMin(instance_id, ts) AS s_instance, "
                + "argMin(toString(cityHash64(body)), ts) AS s_hash, argMin(toUnixTimestamp64Milli(ts), ts) AS s_ts FROM xp_logs", scope);
        logWhere(q, scope, filter);
        if (hiddenFailures) {
            q.add(" AND toUInt8(severity) <= 3 AND match(body, ?)", FAILURE_WORDS);
        }
        q.add(" GROUP BY tpl ORDER BY c DESC LIMIT ?", Math.max(1, Math.min(limit, 200)));
        return q.build(scope);
    }

    /**
     * The 10-minute windows in which any log line arrived (the scope's hosts, no filter): a gap in collection (an
     * agent or the ingest path down) must not look like a pattern pausing.
     */
    public ScopedSql noiseCoverage(QueryScope scope) {
        Q q = start("SELECT DISTINCT toUnixTimestamp(toStartOfTenMinutes(ts)) AS w FROM xp_logs", scope);
        logWhere(q, scope, null);
        return q.build(scope);
    }

    /** Each container's id and name from the container metrics (last 30 days), newest name per id. */
    public ScopedSql containerNames(QueryScope scope) {
        Q q = start("SELECT substring(arrayFirst(x -> startsWith(x, 'container.id='), splitByChar(',', labels_key)), 14) AS cid, "
                + "argMax(substring(arrayFirst(x -> startsWith(x, 'container.name='), splitByChar(',', labels_key)), 16), ts) AS cname "
                + "FROM xp_metrics_1h", scope);
        q.add(" AND metric = ? AND ts >= now() - INTERVAL 30 DAY GROUP BY cid HAVING notEmpty(cid) AND notEmpty(cname)", CONTAINER_METRIC);
        return q.build(scope);
    }

    /** All lines and bytes in the range, for shares. */
    public ScopedSql noiseTotals(QueryScope scope, FilterAst filter) {
        Q q = start("SELECT count() AS c, sum(length(body)) AS bytes FROM xp_logs", scope);
        logWhere(q, scope, filter);
        return q.build(scope);
    }

    public ScopedSql patterns(QueryScope scope, FilterAst filter, int limit) {
        Q q = start("SELECT toString(tpl_hash) AS tpl, count() AS c, min(toUnixTimestamp64Milli(ts)) AS first_ms, any("
                + TEMPLATE_EXPR + ") AS template, argMin(instance_id, ts) AS s_instance, "
                + "argMin(toString(cityHash64(body)), ts) AS s_hash, argMin(toUnixTimestamp64Milli(ts), ts) AS s_ts, "
                + "max(toUInt8(severity)) AS sev FROM xp_logs", scope);
        logWhere(q, scope, filter);
        q.add(" GROUP BY tpl ORDER BY c DESC LIMIT ?", Math.max(1, Math.min(limit, 100)));
        return q.build(scope);
    }

    /** Per-pattern counts in a window (used for the previous-period comparison). */
    public ScopedSql patternCounts(QueryScope scope, FilterAst filter, Collection<String> tplHashes) {
        Q q = start("SELECT toString(tpl_hash) AS tpl, count() AS c FROM xp_logs", scope);
        logWhere(q, scope, filter);
        hashIn(q, tplHashes);
        q.add(" GROUP BY tpl");
        return q.build(scope);
    }

    public ScopedSql patternTrend(QueryScope scope, FilterAst filter, Collection<String> tplHashes, long bucketSec) {
        if (bucketSec < 1) {
            throw new IllegalArgumentException("bucketSec out of range");
        }
        Q q = start("SELECT toString(tpl_hash) AS tpl, toUnixTimestamp(toStartOfInterval(ts, INTERVAL " + bucketSec
                + " SECOND)) AS t, count() AS c FROM xp_logs", scope);
        logWhere(q, scope, filter);
        hashIn(q, tplHashes);
        q.add(" GROUP BY tpl, t ORDER BY t ASC");
        return q.build(scope);
    }

    /** Fetches exactly one row identified by a decoded row id. */
    public ScopedSql anchor(long tenantId, long tsMs, String instanceId, String bodyHash) {
        requireHash(bodyHash);
        Q q = new Q("SELECT " + LOG_COLUMNS + " FROM xp_logs WHERE " + ScopedSql.TENANT_MARKER + "?)", List.of(tenantId), tenantId);
        q.add(" AND ts = fromUnixTimestamp64Milli(?) AND instance_id = ? AND cityHash64(body) = toUInt64(?) LIMIT 1",
                tsMs, instanceId, bodyHash);
        return q.buildFor(List.of(tenantId));
    }

    /** Neighbours of an anchor row: {@code before == true} gives older rows (nearest first). */
    public ScopedSql context(long tenantId, long tsMs, String bodyHash, String instanceId, String source,
                             boolean before, boolean sameSource, int limit) {
        requireHash(bodyHash);
        Q q = new Q("SELECT " + LOG_COLUMNS + " FROM xp_logs WHERE " + ScopedSql.TENANT_MARKER + "?)", List.of(tenantId), tenantId);
        long window = 3_600_000L;
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts <= fromUnixTimestamp64Milli(?)", tsMs - window, tsMs + window);
        if (before) {
            q.add(" AND (ts < fromUnixTimestamp64Milli(?) OR (ts = fromUnixTimestamp64Milli(?) AND cityHash64(body) < toUInt64(?)))",
                    tsMs, tsMs, bodyHash);
        } else {
            q.add(" AND (ts > fromUnixTimestamp64Milli(?) OR (ts = fromUnixTimestamp64Milli(?) AND cityHash64(body) > toUInt64(?)))",
                    tsMs, tsMs, bodyHash);
        }
        if (sameSource) {
            q.add(" AND instance_id = ? AND source = ?", instanceId, source);
        }
        q.add(before ? " ORDER BY ts DESC, cityHash64(body) DESC" : " ORDER BY ts ASC, cityHash64(body) ASC");
        q.add(" LIMIT ?", Math.max(1, Math.min(limit, 100)));
        return q.buildFor(List.of(tenantId));
    }

    /** Live-tail poll: rows ingested after the cursor, oldest first. */
    public ScopedSql tailPoll(QueryScope scope, FilterAst filter, long sinceIngestMs, int limit) {
        Q q = start("SELECT " + LOG_COLUMNS + " FROM xp_logs", scope);
        logWhere(q, scope, filter);
        q.add(" AND ingest_ts > fromUnixTimestamp64Milli(?)", sinceIngestMs);
        q.add(" ORDER BY ingest_ts ASC, cityHash64(body) ASC LIMIT ?", Math.max(1, Math.min(limit, 5000)));
        return q.build(scope);
    }

    // ------------------------------------------------------------- metrics

    public static MetricPlan planMetric(QueryScope scope, Integer requestedStepSec) {
        long range = scope.rangeSeconds();
        String table;
        int base;
        if (range <= 6 * 3600L) {
            table = "xp_metrics_1m";
            base = 60;
        } else if (range <= 3 * 86_400L) {
            table = "xp_metrics_5m";
            base = 300;
        } else {
            table = "xp_metrics_1h";
            base = 3600;
        }
        long wanted = Math.max(requestedStepSec == null ? 0 : requestedStepSec, (range + 3999) / 4000);
        long step = Math.max(base, ((wanted + base - 1) / base) * base);
        return new MetricPlan(table, base, (int) step);
    }

    public ScopedSql metricSeries(QueryScope scope, MetricSpec spec, MetricPlan plan) {
        if ("rate".equals(spec.agg())) {
            return counterRateSeries(scope, spec, plan);
        }
        StringBuilder sel = new StringBuilder("SELECT toUnixTimestamp(toStartOfInterval(ts, INTERVAL " + plan.stepSec()
                + " SECOND)) AS t");
        StringBuilder grp = new StringBuilder("t");
        int i = 0;
        for (String g : spec.groupBy()) {
            sel.append(", ").append(groupExpr(g)).append(" AS g").append(i);
            grp.append(", g").append(i);
            i++;
        }
        sel.append(", ").append(aggExpr(spec.agg())).append(" AS v FROM ").append(plan.table());
        Q q = start(sel.toString(), scope);
        q.add(" AND metric = ?", spec.metric());
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, spec.filters());
        q.add(" GROUP BY " + grp + " ORDER BY t ASC");
        return q.build(scope);
    }

    /**
     * Per-second rate of a cumulative counter (disk bytes, network bytes, packets, CPU time).
     *
     * <p>A counter only means something per series, so the rate is worked out for each (instance, label set) before
     * anything is added up: the last value in each step bucket minus the last value of that series' previous bucket,
     * divided by the time between the two. The per-series rates are then summed per group, which gives the total
     * across the selected devices. One bucket before the range is read so the first bucket has a predecessor; a
     * series' first bucket has none and is left out rather than guessed.
     *
     * <p>A smaller value than before means the counter restarted (host reboot, container or process restart). How
     * much was counted before the restart, and when it happened, is unknown: after a reboot with a gap, "new value /
     * elapsed time" read 14 KB/s for a host doing 150 KB/s. So such a bucket is left out, and so is the group's
     * bucket, because a total without one of its members is too low. Every value returned is an exactly measured
     * increase; a restart shows as one missing point, never as a spike, a dip or a negative rate.
     *
     * <p>The previous formula, {@code (max - min) / step} over the whole group, mixed different devices' lifetime
     * counters (a bridge's total minus an idle interface's zero) and missed the increase between buckets.
     */
    private ScopedSql counterRateSeries(QueryScope scope, MetricSpec spec, MetricPlan plan) {
        int step = plan.stepSec();
        long firstBucket = Math.floorDiv(scope.from().getEpochSecond(), step) * step;
        StringBuilder sel = new StringBuilder("SELECT t");
        StringBuilder grp = new StringBuilder("t");
        int i = 0;
        for (String g : spec.groupBy()) {
            sel.append(", ").append(groupExpr(g)).append(" AS g").append(i);
            grp.append(", g").append(i);
            i++;
        }
        sel.append(", sum(r) AS v FROM (SELECT t, instance_id, labels_key, lv < prev_lv AS restarted, ")
                .append("if(restarted, 0, (lv - prev_lv) / (toInt64(t) - toInt64(prev_t))) AS r FROM (")
                .append(PREVIOUS_BUCKET)
                .append("SELECT toUnixTimestamp(toStartOfInterval(ts, INTERVAL ").append(step)
                .append(" SECOND)) AS t, instance_id, labels_key, argMaxMerge(last_state) AS lv FROM ").append(plan.table());
        Q q = start(sel.toString(), scope);
        q.add(" AND metric = ?", spec.metric());
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", firstBucket - step, scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, spec.filters());
        q.add(" GROUP BY t, instance_id, labels_key)" + SERIES_WINDOW + ") WHERE prev_t > 0 AND t >= ?)", firstBucket);
        q.add(" GROUP BY " + grp + " HAVING max(restarted) = 0 ORDER BY t ASC");
        return q.build(scope);
    }

    /** Adds the previous bucket's value and time to each row of one series (first row: 0, filtered out by callers). */
    private static final String PREVIOUS_BUCKET = "SELECT t, instance_id, labels_key, lv, "
            + "lagInFrame(lv, 1, toFloat64(0)) OVER w AS prev_lv, lagInFrame(t, 1, toUInt32(0)) OVER w AS prev_t FROM (";

    private static final String SERIES_WINDOW =
            " WINDOW w AS (PARTITION BY instance_id, labels_key ORDER BY t ASC ROWS BETWEEN 1 PRECEDING AND CURRENT ROW)";

    private static void labelFilters(Q q, List<MetricSpec.LabelFilter> filters) {
        for (MetricSpec.LabelFilter f : filters) {
            switch (f.op()) {
                case "=" -> q.add(" AND has(splitByChar(',', labels_key), ?)", f.key() + "=" + f.value());
                case "!=" -> q.add(" AND NOT has(splitByChar(',', labels_key), ?)", f.key() + "=" + f.value());
                default -> q.add(" AND arrayExists(x -> match(x, ?), splitByChar(',', labels_key))",
                        "^" + escapeRegex(f.key()) + "=(?:" + f.value() + ")$");
            }
        }
    }

    /** Latest value of each (instance, metric, label set) since {@code sinceEpochSec}; used by host and container views. */
    public ScopedSql latestMetrics(QueryScope scope, long sinceEpochSec, Collection<String> metrics) {
        Q q = start("SELECT instance_id, metric, labels_key, argMaxMerge(last_state) AS v, toUnixTimestamp(max(ts)) AS last_ts "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND ts >= toDateTime(?, 'UTC')", sinceEpochSec);
        inList(q, "metric", new ArrayList<>(metrics));
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, metric, labels_key");
        return q.build(scope);
    }

    /**
     * Like {@link #latestMetrics}, bounded at both ends: the latest value of each series in {@code [since, until]}, so a
     * range that ended in the past reads what was true then, not what came after it.
     */
    public ScopedSql latestMetricsBetween(QueryScope scope, long sinceEpochSec, long untilEpochSec, Collection<String> metrics) {
        Q q = start("SELECT instance_id, metric, labels_key, argMaxMerge(last_state) AS v, toUnixTimestamp(max(ts)) AS last_ts "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts <= toDateTime(?, 'UTC')", sinceEpochSec, untilEpochSec);
        inList(q, "metric", new ArrayList<>(metrics));
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, metric, labels_key");
        return q.build(scope);
    }

    /** Metric names seen for the tenant in the window (custom and canonical), for the catalog. */
    public ScopedSql metricNames(QueryScope scope) {
        Q q = start("SELECT metric, any(labels_key) AS sample_labels FROM xp_metrics_1h", scope);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        q.add(" GROUP BY metric ORDER BY metric ASC LIMIT 1000");
        return q.build(scope);
    }

    public ScopedSql baseline(QueryScope scope, String metric, Collection<String> instanceIds) {
        Q q = start("SELECT instance_id, hour_of_week, med, mad FROM xp_baseline FINAL", scope);
        q.add(" AND metric = ?", metric);
        inList(q, "instance_id", new ArrayList<>(instanceIds));
        return q.build(scope);
    }

    /**
     * Hourly samples of one metric per instance over the last {@code windowDays}, used by the baseline writer to
     * recompute median/MAD per hour-of-week. Each hour is the host-level value of {@link BaselineSignal} (CPU busy =
     * 1 - idle, memory used, the fullest filesystem, load), never the average of the metric's label series. A metric
     * without a definition is averaged across its series, which is only meaningful for single-series metrics.
     * Tenant predicate first; {@code metric}, the label filter and the window start are bound.
     */
    public ScopedSql baselineSamples(QueryScope scope, String metric, int windowDays) {
        if (windowDays < 1 || windowDays > 400) {
            throw new IllegalArgumentException("windowDays out of range");
        }
        long startEpoch = scope.to().getEpochSecond() - (long) windowDays * 86_400L;
        BaselineSignal signal = BaselineSignal.of(metric).orElse(null);
        String combine = signal != null && signal.maxOfSeries() ? "max(v)" : "avg(v)";
        String value = signal != null && signal.invert() ? "1 - " + combine : combine;
        Q q = start("SELECT instance_id, t, " + value + " AS v FROM ("
                + "SELECT instance_id, toUnixTimestamp(ts) AS t, labels_key, avgMerge(avg_state) AS v FROM xp_metrics_1h", scope);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= toDateTime(?, 'UTC')", startEpoch);
        labelFilters(q, signal == null ? List.of() : signal.filters());
        q.add(" GROUP BY instance_id, ts, labels_key) GROUP BY instance_id, t ORDER BY instance_id, t");
        return q.build(scope);
    }

    /**
     * Latest value of the two process metrics for one instance at (or nearest before) {@code atEpochSec}, keyed by
     * the process identity labels. Reads raw {@code xp_metric_points} (process metrics live only at collection
     * level T2) and keeps, per {@code (metric, pid)}, the most recent point that is not after the timestamp.
     *
     * <p>hostmetrics reports {@code process.cpu.utilization} as one series per CPU state (user, system, wait), all
     * stamped with the scrape's time, and each a fraction of the whole host. The states of one scrape are added up
     * first, then the latest scrape wins; picking one series' latest value would show a single state (often "wait",
     * near zero) for a process that is busy.
     *
     * <p>Tenant predicate first; {@code instanceId} and the timestamp are bound parameters. The process identity
     * labels are read out of the {@code labels} map by constant key names, never from user text. Returns one row
     * per {@code (metric, pid)} with columns {@code metric, pid, name, user, threads, v}.
     */
    public ScopedSql processLatest(QueryScope scope, String instanceId, long atEpochSec) {
        Q q = start("SELECT metric, pid, argMax(name, t) AS name, argMax(user, t) AS user, argMax(cg, t) AS cgroup, '' AS threads, argMax(v, t) AS v FROM ("
                + "SELECT metric, labels['process.pid'] AS pid, ts AS t, any(labels['process.executable.name']) AS name, "
                + "any(labels['process.owner']) AS user, any(labels['process.cgroup']) AS cg, sum(value) AS v FROM xp_metric_points", scope);
        q.add(" AND instance_id = ?", instanceId);
        q.add(" AND metric IN ('process.cpu.utilization', 'process.memory.utilization')");
        q.add(" AND ts <= fromUnixTimestamp64Milli(?)", atEpochSec * 1000L);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?)", (atEpochSec - PROCESS_LOOKBACK_SEC) * 1000L);
        q.add(" AND labels['process.pid'] != ''");
        q.add(" GROUP BY metric, pid, t) GROUP BY metric, pid ORDER BY v DESC");
        return q.build(scope);
    }

    /**
     * One instance's processes at a moment: per {@code (metric, pid)} the value of its most recent scrape at or before
     * {@code atEpochSec} and no older than {@code lookbackSec}, the CPU states of one scrape added up first as in
     * {@link #processLatest}, and that scrape's time. A pid that ended, or fell under the T1 filter, keeps an older
     * {@code last_t}; the caller keeps only the latest scrape. Columns {@code metric, pid, name, user, cgroup, v, last_t}.
     */
    public ScopedSql processAt(QueryScope scope, String instanceId, long atEpochSec, long lookbackSec) {
        Q q = start("SELECT metric, pid, argMax(name, t) AS name, argMax(user, t) AS user, argMax(cg, t) AS cgroup, argMax(v, t) AS v, "
                + "max(t) AS last_t FROM (SELECT metric, labels['process.pid'] AS pid, toUnixTimestamp(ts) AS t, "
                + "any(labels['process.executable.name']) AS name, any(labels['process.owner']) AS user, any(labels['process.cgroup']) AS cg, "
                + "sum(value) AS v FROM xp_metric_points", scope);
        q.add(" AND instance_id = ?", instanceId);
        q.add(" AND metric IN ('process.cpu.utilization', 'process.memory.utilization')");
        q.add(" AND ts <= fromUnixTimestamp64Milli(?)", atEpochSec * 1000L);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?)", (atEpochSec - Math.max(60L, lookbackSec)) * 1000L);
        q.add(" AND labels['process.pid'] != ''");
        q.add(" GROUP BY metric, pid, t) GROUP BY metric, pid");
        return q.build(scope);
    }

    /**
     * Every host's processes since {@code sinceEpochSec} (the Infrastructure layers): per {@code (instance, metric, pid)}
     * the value of its most recent scrape, the CPU states of one scrape added up first as in {@link #processLatest},
     * and that scrape's time. A pid that ended, or fell under the T1 filter, keeps an older {@code t}; the caller keeps
     * only each host's latest scrape. Columns {@code instance_id, metric, pid, name, user, v, last_t} (epoch seconds).
     */
    public ScopedSql processLatestAll(QueryScope scope, long sinceEpochSec) {
        Q q = start("SELECT instance_id, metric, pid, argMax(name, t) AS name, argMax(user, t) AS user, argMax(cg, t) AS cgroup, argMax(v, t) AS v, "
                + "max(t) AS last_t FROM (SELECT instance_id, metric, labels['process.pid'] AS pid, toUnixTimestamp(ts) AS t, "
                + "any(labels['process.executable.name']) AS name, any(labels['process.owner']) AS user, any(labels['process.cgroup']) AS cg, "
                + "sum(value) AS v FROM xp_metric_points", scope);
        q.add(" AND metric IN ('process.cpu.utilization', 'process.memory.utilization')");
        q.add(" AND ts >= fromUnixTimestamp64Milli(?)", sinceEpochSec * 1000L);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" AND labels['process.pid'] != ''");
        q.add(" GROUP BY instance_id, metric, pid, t) GROUP BY instance_id, metric, pid");
        return q.build(scope);
    }

    /**
     * One instance's processes per minute between two times (Explain, and the "usually" of Top processes): per process
     * name and cgroup, the processes of that name added up (the CPU states of one scrape first), averaged over the
     * minute's scrapes. Raw points: process metrics are kept only there. Columns name, cgroup, m (epoch s), v, pids.
     */
    public ScopedSql processMinutes(QueryScope scope, String instanceId, String metric, long fromSec, long toSec) {
        Q q = start("SELECT name, cgroup, m, avg(sv) AS v, max(np) AS pids FROM (SELECT labels['process.executable.name'] AS name, "
                + "labels['process.cgroup'] AS cgroup, toUnixTimestamp(toStartOfMinute(ts)) AS m, ts AS st, sum(value) AS sv, "
                + "uniqExact(labels['process.pid']) AS np FROM xp_metric_points", scope);
        q.add(" AND instance_id = ?", instanceId);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)", fromSec * 1000L, toSec * 1000L);
        q.add(" AND labels['process.pid'] != ''");
        q.add(" GROUP BY name, cgroup, m, st) GROUP BY name, cgroup, m");
        return q.build(scope);
    }

    /** How far back {@link #processLatest} looks for the nearest point before the timestamp. */
    static final long PROCESS_LOOKBACK_SEC = 3600L;

    /**
     * Stored CloudWatch datapoints for one instance (fetched earlier by a Refresh). FINAL collapses overlapping
     * refreshes of the same window to one point per (metric, dimension, ts).
     */
    public ScopedSql cloudWatchPoints(QueryScope scope, String instanceId) {
        Q q = start("SELECT metric, dimension, toUnixTimestamp64Milli(ts) AS t_ms, value, "
                + "toUnixTimestamp64Milli(fetched_at) AS fetched_ms FROM xp_cloudwatch_points FINAL", scope);
        q.add(" AND instance_id = ?", instanceId);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        q.add(" ORDER BY metric, dimension, ts LIMIT 200000");
        return q.build(scope);
    }

    // ------------------------------------------------- events, usage, health

    public ScopedSql events(QueryScope scope, Collection<String> kinds, int limit) {
        Q q = start("SELECT toUnixTimestamp64Milli(ts) AS ts_ms, kind, resource, title, detail FROM xp_events", scope);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        inList(q, "kind", new ArrayList<>(kinds));
        q.add(" ORDER BY ts DESC LIMIT ?", Math.max(1, Math.min(limit, 500)));
        return q.build(scope);
    }

    // ------------------------------------------------- deploys and configuration changes (xp_changes)

    /**
     * Stored changes in the range, newest first. FINAL plus LIMIT 1 BY change_id keep one row per change when a
     * pipeline posted the same change again (a status update). Resources come back newline-joined in resources_txt.
     * At most 500.
     */
    public ScopedSql changes(QueryScope scope, int limit) {
        Q q = start("SELECT change_id, toUnixTimestamp64Milli(ts) AS ts_ms, source, category, status, title, service, "
                + "environment, version, commit_sha, repo, actor, region, arrayStringConcat(resources, '\\n') AS resources_txt, "
                + "url, detail FROM xp_changes FINAL", scope);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        inList(q, "region", scope.regions());
        q.add(" ORDER BY ts DESC LIMIT 1 BY change_id LIMIT ?", Math.max(1, Math.min(limit, 500)));
        return q.build(scope);
    }

    /** The few columns change ranking compares with earlier incidents, for the given categories. At most 2000. */
    public ScopedSql changeHistory(QueryScope scope, Collection<String> categories, int limit) {
        Q q = start("SELECT change_id, toUnixTimestamp64Milli(ts) AS ts_ms, category, service, "
                + "arrayStringConcat(resources, '\\n') AS resources_txt FROM xp_changes FINAL", scope);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        inList(q, "category", categories == null ? List.of() : new ArrayList<>(categories));
        q.add(" ORDER BY ts DESC LIMIT 1 BY change_id LIMIT ?", Math.max(1, Math.min(limit, 2000)));
        return q.build(scope);
    }

    public ScopedSql usageByDay(QueryScope scope) {
        Q q = start("SELECT toString(toDate(minute)) AS d, sum(bytes) AS b, sum(rows) AS r FROM xp_log_volume_1m", scope);
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')",
                scope.from().getEpochSecond(), scope.to().getEpochSecond());
        q.add(" GROUP BY d ORDER BY d ASC");
        return q.build(scope);
    }

    /**
     * Per-day, per-source ingested bytes and row counts from the minute rollup. Backs the usage metering writer
     * ({@code XpUsageRollupJob}), which upserts one {@code xp_usage_daily} row per {@code (day, source)}. Tenant
     * predicate first; the window bounds are bound parameters.
     */
    public ScopedSql usageDailyBySource(QueryScope scope) {
        Q q = start("SELECT toString(toDate(minute)) AS d, service AS s, sum(bytes) AS b, sum(rows) AS r "
                + "FROM xp_log_volume_1m", scope);
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')",
                scope.from().getEpochSecond(), scope.to().getEpochSecond());
        q.add(" GROUP BY d, s");
        return q.build(scope);
    }

    public ScopedSql usageBySource(QueryScope scope) {
        Q q = start("SELECT service AS s, sum(bytes) AS b FROM xp_log_volume_1m", scope);
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')",
                scope.from().getEpochSecond(), scope.to().getEpochSecond());
        q.add(" GROUP BY s ORDER BY b DESC LIMIT 20");
        return q.build(scope);
    }

    /** Error rows and total bytes per instance in the window, from the minute rollup. */
    /**
     * Each container's CPU counter ({@code container.cpu.usage.total}, nanoseconds of CPU since it started) at its first
     * and last point since {@code sinceEpochSec}, from the raw points, with the milliseconds between them: the caller
     * turns the increase into CPU used. Docker's {@code container.cpu.utilization} gauge cannot be used: on real hosts it
     * stays on one value whatever the container does. Columns instance_id, cid, cname, first_v, last_v, span_ms.
     */
    public ScopedSql containerCpuCounters(QueryScope scope, long sinceEpochSec) {
        Q q = start("SELECT instance_id, labels['container.id'] AS cid, any(labels['container.name']) AS cname, argMin(value, ts) AS first_v, "
                + "argMax(value, ts) AS last_v, toUnixTimestamp64Milli(max(ts)) - toUnixTimestamp64Milli(min(ts)) AS span_ms FROM xp_metric_points", scope);
        q.add(" AND metric = ? AND ts >= fromUnixTimestamp64Milli(?)", ContainerCpu.COUNTER, sinceEpochSec * 1000L);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, cid HAVING count() >= 2");
        return q.build(scope);
    }

    /** ERROR and FATAL lines per container in the window (container logs carry the full 64-character container id). */
    public ScopedSql containerErrors(QueryScope scope) {
        Q q = start("SELECT instance_id, container_id, count() AS errors FROM xp_logs", scope);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        q.add(" AND container_id != '' AND severity IN ('ERROR', 'FATAL')");
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, container_id");
        return q.build(scope);
    }

    public ScopedSql errorVolume(QueryScope scope) {
        Q q = start("SELECT instance_id, sumIf(rows, severity IN ('ERROR', 'FATAL')) AS errors, sum(rows) AS total, "
                + "sum(bytes) AS b FROM xp_log_volume_1m", scope);
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')",
                scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id");
        return q.build(scope);
    }

    public ScopedSql lastDataAt(QueryScope scope) {
        Q q = start("SELECT toUnixTimestamp(max(ts)) AS last_ts FROM xp_metrics_1m", scope);
        q.add(" AND ts >= toDateTime(?, 'UTC')", scope.from().getEpochSecond());
        return q.build(scope);
    }

    // ------------------------------------------------------------ alerting

    /** Aggregate of one metric over the scope window, grouped by instance; used by METRIC_THRESHOLD rules. */
    public ScopedSql alertMetric(QueryScope scope, MetricSpec spec) {
        if ("rate".equals(spec.agg())) {
            return alertCounterRate(scope, spec);
        }
        Q q = start("SELECT instance_id AS g0, " + aggExpr(spec.agg()) + " AS v FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", spec.metric());
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, spec.filters());
        q.add(" GROUP BY g0");
        return q.build(scope);
    }

    /**
     * Average per-second rate of a counter over the rule window, per instance: for each series the summed increase
     * divided by the summed time it covers, then added up across the instance's series. An interval in which the
     * counter restarted is left out of both sums (its increase is unknown, see {@link #counterRateSeries}). Dividing
     * by the covered time, not the nominal window, keeps a window that only partly has data from reading low.
     */
    private ScopedSql alertCounterRate(QueryScope scope, MetricSpec spec) {
        long firstBucket = Math.floorDiv(scope.from().getEpochSecond(), 60L) * 60L;
        Q q = start("SELECT instance_id AS g0, sum(series_rate) AS v FROM ("
                + "SELECT instance_id, labels_key, sum(lv - prev_lv) / sum(toInt64(t) - toInt64(prev_t)) AS series_rate FROM ("
                + PREVIOUS_BUCKET
                + "SELECT toUnixTimestamp(toStartOfMinute(ts)) AS t, instance_id, labels_key, argMaxMerge(last_state) AS lv "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", spec.metric());
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", firstBucket - 60L, scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, spec.filters());
        q.add(" GROUP BY t, instance_id, labels_key)" + SERIES_WINDOW + ") WHERE prev_t > 0 AND lv >= prev_lv AND t >= ?"
                + " GROUP BY instance_id, labels_key) GROUP BY g0", firstBucket);
        return q.build(scope);
    }

    /**
     * Requests, errors and response time per service over an alert rule's window, counted as the APM page counts a
     * service's requests (entry spans; requests held open by design left out).
     */
    public ScopedSql alertApmServices(QueryScope scope, String service) {
        Q q = start("SELECT service AS g0, sum(calls) AS n, sum(errors) AS e, quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[2] AS p95"
                + " FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0");
        statsWindow(q, scope);
        if (service != null) {
            q.add(" AND service = ?", apmName(service, "service"));
        }
        q.add(" GROUP BY g0");
        return q.build(scope);
    }

    /** Calls out to anything but a database, per address, over an alert rule's window (named and folded by the caller). */
    public ScopedSql alertApmOutside(QueryScope scope) {
        Q q = start("SELECT peer AS g0, sum(calls) AS n, sum(errors) AS e FROM xp_span_stats_1m", scope);
        q.add(" AND kind IN ('CLIENT', 'PRODUCER') AND db_system = '' AND peer != ''");
        statsWindow(q, scope);
        q.add(" GROUP BY g0 ORDER BY n DESC LIMIT 2000");
        return q.build(scope);
    }

    // ------------------------------------------------------------ alert backtest
    //
    // Replays the live evaluator once a minute over a past range. The evaluator at `now` reads the minute buckets in
    // [now - W, now); replayed at each complete minute m (now = m + 60) that is the buckets m - W + 60 .. m. So each
    // bucket b is fanned out to the evaluation minutes b .. b + W - 60 (ARRAY JOIN range(b, b + W, 60)) and merged
    // there with the same aggregate states the evaluator merges: the value at each minute is the one the rule would
    // have compared with its threshold. Output: g0 (instance), t (evaluation minute m), v.

    private static void backtestArgs(long fromMin, long lastMin, long windowSec) {
        if (windowSec < 60 || windowSec % 60 != 0 || windowSec > 6 * 3600 || fromMin % 60 != 0 || lastMin % 60 != 0 || lastMin < fromMin) {
            throw new IllegalArgumentException("Bad backtest range");
        }
    }

    private static final String FANOUT = " ARRAY JOIN range(toUInt64(b), toUInt64(b) + toUInt64(?), toUInt64(60)) AS m"
            + " WHERE m >= toUInt64(?) AND m <= toUInt64(?)";

    /** {@link #alertApmServices} at every evaluation minute: requests, errors and p95 per service. */
    public ScopedSql backtestApmServices(QueryScope scope, String service, long fromMin, long lastMin, long windowSec, int limit) {
        backtestArgs(fromMin, lastMin, windowSec);
        Q q = start("SELECT g0, toUInt64(m) AS t, sum(cn) AS n, sum(ce) AS e, quantilesTDigestMerge(0.5, 0.95, 0.99)(st)[2] AS p95"
                + " FROM (SELECT service AS g0, toUnixTimestamp(minute) AS b, sum(calls) AS cn, sum(errors) AS ce,"
                + " quantilesTDigestMergeState(0.5, 0.95, 0.99)(q_state) AS st FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0");
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')", fromMin - windowSec + 60, lastMin + 60);
        inList(q, "instance_id", scope.instanceIds());
        if (service != null) {
            q.add(" AND service = ?", apmName(service, "service"));
        }
        q.add(" GROUP BY g0, b)" + FANOUT, windowSec, fromMin, lastMin);
        q.add(" GROUP BY g0, t ORDER BY g0, t LIMIT ?", clampBacktest(limit));
        return q.build(scope);
    }

    /** {@link #alertApmOutside} at every evaluation minute: calls and errors per address. */
    public ScopedSql backtestApmOutside(QueryScope scope, long fromMin, long lastMin, long windowSec, int limit) {
        backtestArgs(fromMin, lastMin, windowSec);
        Q q = start("SELECT g0, toUInt64(m) AS t, sum(cn) AS n, sum(ce) AS e FROM (SELECT peer AS g0, toUnixTimestamp(minute) AS b,"
                + " sum(calls) AS cn, sum(errors) AS ce FROM xp_span_stats_1m", scope);
        q.add(" AND kind IN ('CLIENT', 'PRODUCER') AND db_system = '' AND peer != ''");
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')", fromMin - windowSec + 60, lastMin + 60);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY g0, b)" + FANOUT, windowSec, fromMin, lastMin);
        q.add(" GROUP BY g0, t ORDER BY g0, t LIMIT ?", clampBacktest(limit));
        return q.build(scope);
    }

    /** Window aggregate (avg, min, max, sum, p95) of a gauge per instance at every evaluation minute. */
    public ScopedSql backtestMetric(QueryScope scope, MetricSpec spec, long fromMin, long lastMin, long windowSec, int limit) {
        backtestArgs(fromMin, lastMin, windowSec);
        String agg = spec.agg().toLowerCase(Locale.ROOT);
        String[] fn = switch (agg) {
            case "avg" -> new String[] {"avgMergeState(avg_state)", "avgMerge(st)"};
            case "min" -> new String[] {"minMergeState(min_state)", "minMerge(st)"};
            case "max" -> new String[] {"maxMergeState(max_state)", "maxMerge(st)"};
            case "sum" -> new String[] {"sumMergeState(sum_state)", "sumMerge(st)"};
            case "p95" -> new String[] {"quantilesTDigestMergeState(0.5, 0.95, 0.99)(q_state)", "quantilesTDigestMerge(0.5, 0.95, 0.99)(st)[2]"};
            default -> throw new IllegalArgumentException("Unsupported aggregation");
        };
        Q q = start("SELECT g0, toUInt64(m) AS t, " + fn[1] + " AS v FROM (SELECT instance_id AS g0, toUnixTimestamp(ts) AS b, "
                + fn[0] + " AS st FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", spec.metric());
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", fromMin - windowSec + 60, lastMin + 60);
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, spec.filters());
        q.add(" GROUP BY g0, b)" + FANOUT, windowSec, fromMin, lastMin);
        q.add(" GROUP BY g0, t ORDER BY g0, t LIMIT ?", clampBacktest(limit));
        return q.build(scope);
    }

    /**
     * Counter rate per instance at every evaluation minute, exactly as {@link #alertCounterRate}: per series the summed
     * increase over the summed seconds of the steps inside the window, a step counted only when its predecessor is
     * inside what the evaluator reads (from one bucket before the window) and the counter did not go down.
     */
    public ScopedSql backtestCounterRate(QueryScope scope, MetricSpec spec, long fromMin, long lastMin, long windowSec, int limit) {
        backtestArgs(fromMin, lastMin, windowSec);
        Q q = start("SELECT g0, t, sum(series_rate) AS v FROM ("
                + "SELECT instance_id AS g0, labels_key, toUInt64(m) AS t, sum(inc) / sum(secs) AS series_rate FROM ("
                + "SELECT instance_id, labels_key, t AS b, lv - prev_lv AS inc, toInt64(t) - toInt64(prev_t) AS secs, prev_t FROM ("
                + PREVIOUS_BUCKET
                + "SELECT toUnixTimestamp(toStartOfMinute(ts)) AS t, instance_id, labels_key, argMaxMerge(last_state) AS lv "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", spec.metric());
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", fromMin - windowSec, lastMin + 60);
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, spec.filters());
        q.add(" GROUP BY t, instance_id, labels_key)" + SERIES_WINDOW + ") WHERE prev_t > 0 AND lv >= prev_lv)" + FANOUT,
                windowSec, fromMin, lastMin);
        q.add(" AND toInt64(prev_t) >= toInt64(m) - ?", windowSec);
        q.add(" GROUP BY g0, labels_key, t) GROUP BY g0, t ORDER BY g0, t LIMIT ?", clampBacktest(limit));
        return q.build(scope);
    }

    /** Matching log lines per instance in the window at every evaluation minute (minutes with none are absent). */
    public ScopedSql backtestLogCount(QueryScope scope, FilterAst filter, long fromMin, long lastMin, long windowSec, int limit) {
        backtestArgs(fromMin, lastMin, windowSec);
        QueryScope read = new QueryScope(scope.accountIds(), Instant.ofEpochSecond(fromMin - windowSec + 60), Instant.ofEpochSecond(lastMin + 60),
                scope.regions(), scope.instanceIds(), scope.services(), scope.containers());
        Q q = start("SELECT g0, toUInt64(m) AS t, sum(c) AS v FROM (SELECT instance_id AS g0, "
                + "toUnixTimestamp(toStartOfMinute(ts)) AS b, count() AS c FROM xp_logs", read);
        logWhere(q, read, filter);
        q.add(" GROUP BY g0, b)" + FANOUT, windowSec, fromMin, lastMin);
        q.add(" GROUP BY g0, t ORDER BY g0, t LIMIT ?", clampBacktest(limit));
        return q.build(read);
    }

    /** Minutes in which each instance delivered any metric, for replaying HEARTBEAT_MISSING: {@code g0, t}. */
    public ScopedSql backtestPresence(QueryScope scope, long fromSec, long toSec, int limit) {
        Q q = start("SELECT instance_id AS g0, toUnixTimestamp(ts) AS t FROM xp_metrics_1m", scope);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", fromSec, toSec);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY g0, t ORDER BY g0, t LIMIT ?", clampBacktest(limit));
        return q.build(scope);
    }

    private static int clampBacktest(int limit) {
        return Math.max(1, Math.min(limit, 300_000));
    }

    /** Matching log rows per instance; used by LOG_COUNT rules. */
    public ScopedSql alertLogCount(QueryScope scope, FilterAst filter) {
        Q q = start("SELECT instance_id AS g0, count() AS v FROM xp_logs", scope);
        logWhere(q, scope, filter);
        q.add(" GROUP BY g0");
        return q.build(scope);
    }

    /**
     * Last minute in which each instance delivered any metric; used by HEARTBEAT_MISSING rules. The agent's own
     * heartbeat goes to the control plane over HTTP and is never a metric (no {@code xp.agent.heartbeat} series
     * exists), so "data stopped arriving" is the signal: it also catches a collector that died while the agent
     * process kept heartbeating.
     */
    public ScopedSql lastHeartbeat(QueryScope scope) {
        Q q = start("SELECT instance_id AS g0, toUnixTimestamp(max(ts)) AS v FROM xp_metrics_1m", scope);
        q.add(" AND ts >= toDateTime(?, 'UTC')", scope.from().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY g0");
        return q.build(scope);
    }

    /**
     * Measured increase of a counter over the scope window, per value of one label (or per instance), with the
     * seconds it covers: {@code g0, inc, secs}. Built like {@link #alertCounterRate}: per series, minute by minute,
     * restart intervals left out of both columns, so {@code inc / secs} is an exact average rate and {@code inc} an
     * exact count (packets dropped by an ENA allowance, seconds stalled under pressure, throttled CPU periods).
     */
    public ScopedSql counterIncrease(QueryScope scope, String metric, List<MetricSpec.LabelFilter> filters, String groupKey) {
        if (!MetricSpec.METRIC_NAME.matcher(metric).matches()) {
            throw new IllegalArgumentException("Invalid metric name");
        }
        long firstBucket = Math.floorDiv(scope.from().getEpochSecond(), 60L) * 60L;
        Q q = start("SELECT g0, sum(lv - prev_lv) AS inc, sum(toInt64(t) - toInt64(prev_t)) AS secs FROM ("
                + "SELECT " + groupExpr(groupKey) + " AS g0, t, lv, prev_lv, prev_t FROM ("
                + PREVIOUS_BUCKET
                + "SELECT toUnixTimestamp(toStartOfMinute(ts)) AS t, instance_id, labels_key, argMaxMerge(last_state) AS lv "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", firstBucket - 60L, scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, filters);
        q.add(" GROUP BY t, instance_id, labels_key)" + SERIES_WINDOW + ") WHERE prev_t > 0 AND lv >= prev_lv AND t >= ?)"
                + " GROUP BY g0", firstBucket);
        return q.build(scope);
    }

    /**
     * One value per (instance, value of one label) over the whole scope window, from the 1-minute rollup: {@code g0}
     * the instance, {@code g1} the label's value, {@code v} the aggregate and {@code minutes} the minutes with data. For
     * a host that runs several of a thing (JVMs), where each must be judged on its own and not averaged with the rest.
     */
    public ScopedSql labelWindowAgg(QueryScope scope, String metric, String agg, String label) {
        if (!MetricSpec.METRIC_NAME.matcher(metric).matches() || "rate".equals(agg) || !MetricSpec.AGGS.contains(agg) || "last".equals(agg)) {
            throw new IllegalArgumentException("Invalid metric or aggregation");
        }
        Q q = start("SELECT instance_id AS g0, " + groupExpr(label) + " AS g1, " + aggExpr(agg) + " AS v, uniqExact(ts) AS minutes"
                + " FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY g0, g1");
        return q.build(scope);
    }

    /**
     * A counter's exact increase per (instance, value of one label) over the scope window, and the seconds it covers:
     * {@code g0, g1, inc, secs}. Worked out like {@link #counterIncrease}, per series and minute by minute with restart
     * intervals left out. The increases of a label's series are added up (a JVM's collectors) and the time is the longest
     * any of them covers, so for a counter of seconds {@code inc / secs} is the share of time it measures.
     */
    public ScopedSql counterIncreaseByLabel(QueryScope scope, String metric, String label) {
        if (!MetricSpec.METRIC_NAME.matcher(metric).matches()) {
            throw new IllegalArgumentException("Invalid metric name");
        }
        long firstBucket = Math.floorDiv(scope.from().getEpochSecond(), 60L) * 60L;
        Q q = start("SELECT g0, g1, sum(inc) AS inc, max(secs) AS secs FROM ("
                + "SELECT instance_id AS g0, " + groupExpr(label) + " AS g1, labels_key, sum(lv - prev_lv) AS inc,"
                + " sum(toInt64(t) - toInt64(prev_t)) AS secs FROM ("
                + PREVIOUS_BUCKET
                + "SELECT toUnixTimestamp(toStartOfMinute(ts)) AS t, instance_id, labels_key, argMaxMerge(last_state) AS lv "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", firstBucket - 60L, scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY t, instance_id, labels_key)" + SERIES_WINDOW + ") WHERE prev_t > 0 AND lv >= prev_lv AND t >= ?"
                + " GROUP BY g0, g1, labels_key) GROUP BY g0, g1", firstBucket);
        return q.build(scope);
    }

    /**
     * The first value of each (instance, label set) of one metric in the scope window: {@code instance_id, labels_key,
     * first_ts, v}, the last value within the earliest bucket of {@code plan}'s table that has one. "How big was it when
     * the range began" without reading every bucket of a long range.
     */
    public ScopedSql firstInWindow(QueryScope scope, String metric, MetricPlan plan) {
        if (!MetricSpec.METRIC_NAME.matcher(metric).matches()) {
            throw new IllegalArgumentException("Invalid metric name");
        }
        Q q = start("SELECT instance_id, labels_key, min(t) AS first_ts, argMin(v, t) AS v FROM ("
                + "SELECT instance_id, labels_key, toUnixTimestamp(ts) AS t, argMaxMerge(last_state) AS v FROM " + plan.table(), scope);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, labels_key, ts) GROUP BY instance_id, labels_key");
        return q.build(scope);
    }

    /**
     * First and last minute each (instance, label set) of a metric was seen in the scope window:
     * {@code instance_id, labels_key, first_ts, last_ts}. Used to see a container's id or image change (a deploy).
     */
    public ScopedSql seriesSpans(QueryScope scope, String metric, List<MetricSpec.LabelFilter> filters) {
        if (!MetricSpec.METRIC_NAME.matcher(metric).matches()) {
            throw new IllegalArgumentException("Invalid metric name");
        }
        Q q = start("SELECT instance_id, labels_key, toUnixTimestamp(min(ts)) AS first_ts, toUnixTimestamp(max(ts)) AS last_ts "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, filters);
        q.add(" GROUP BY instance_id, labels_key ORDER BY first_ts ASC LIMIT 5000");
        return q.build(scope);
    }

    /**
     * The minutes in which a counter series did something: rose ({@code inc > 0}), dropped (a restart of whatever
     * counts it: a reboot for kernel counters, a new container for Docker's), or resumed after more than
     * {@code gapSec} without data: {@code instance_id, labels_key, t, inc, restarted, gap_secs}. Quiet minutes are
     * not returned.
     */
    public ScopedSql counterSteps(QueryScope scope, String metric, List<MetricSpec.LabelFilter> filters, long gapSec) {
        if (!MetricSpec.METRIC_NAME.matcher(metric).matches()) {
            throw new IllegalArgumentException("Invalid metric name");
        }
        long firstBucket = Math.floorDiv(scope.from().getEpochSecond(), 60L) * 60L;
        Q q = start("SELECT instance_id, labels_key, t, if(lv >= prev_lv, lv - prev_lv, 0) AS inc, lv < prev_lv AS restarted, "
                + "toInt64(t) - toInt64(prev_t) AS gap_secs FROM ("
                + PREVIOUS_BUCKET
                + "SELECT toUnixTimestamp(toStartOfMinute(ts)) AS t, instance_id, labels_key, argMaxMerge(last_state) AS lv "
                + "FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", metric);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", firstBucket - 60L, scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, filters);
        q.add(" GROUP BY t, instance_id, labels_key)" + SERIES_WINDOW + ") WHERE prev_t > 0 AND t >= ?"
                + " AND (lv != prev_lv OR toInt64(t) - toInt64(prev_t) > ?) ORDER BY t ASC LIMIT 5000", firstBucket, gapSec);
        return q.build(scope);
    }

    /** Error and fatal log lines per minute for one instance: {@code t, v}. Minutes without log rows are absent. */
    public ScopedSql errorsPerMinute(QueryScope scope, String instanceId) {
        Q q = start("SELECT toUnixTimestamp(minute) AS t, sumIf(rows, severity IN ('ERROR', 'FATAL')) AS v FROM xp_log_volume_1m", scope);
        q.add(" AND instance_id = ?", instanceId);
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        q.add(" GROUP BY t ORDER BY t ASC");
        return q.build(scope);
    }

    /** Log rows landed per region in the scope's time range; used by the setup checklist ("first logs"). */
    public ScopedSql landedLogRegions(QueryScope scope) {
        Q q = start("SELECT region AS g0, count() AS v FROM xp_logs", scope);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        q.add(" GROUP BY g0");
        return q.build(scope);
    }

    /** Metric points landed per instance in the scope's time range ("first metrics"; points carry no region). */
    public ScopedSql landedMetricInstances(QueryScope scope) {
        Q q = start("SELECT instance_id AS g0, count() AS v FROM xp_metric_points", scope);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        q.add(" AND metric != 'xp.agent.heartbeat' GROUP BY g0");
        return q.build(scope);
    }

    // ------------------------------------------------------------ app-down alerts
    /** The agent's listening-socket gauge (protocol, port, bind, address, process), one series per socket. */
    public static final String LISTENING_METRIC = "xp.net.listening";
    /** A process metric every scraped process has; its points say which processes ran at each scrape. */
    public static final String PROCESS_PRESENCE_METRIC = "process.memory.utilization";
    private static final List<MetricSpec.LabelFilter> TCP_ONLY = List.of(new MetricSpec.LabelFilter("protocol", "=", "tcp"));
    /*
     * The label values (port, bind, process) are read in the SELECT list, which comes before the tenant predicate:
     * a placeholder there would break "the tenant ids are the first parameters", so they are the constant
     * label-key expressions of groupExpr. Every value in WHERE is bound.
     */
    /**
     * Per host and TCP port (and bind class: all, loopback, address) over the scope, from the 5-minute rollup: the
     * buckets it was listening in and the process last seen holding it. Columns instance_id, port, bind, buckets, process.
     */
    public ScopedSql listeningCoverage(QueryScope scope) {
        Q q = start("SELECT instance_id, " + groupExpr("port") + " AS port, " + groupExpr("bind") + " AS bind, uniqExact(ts) AS buckets, argMax("
                + groupExpr("process") + ", ts) AS process FROM xp_metrics_5m", scope);
        listeningWhere(q, scope, true);
        q.add(" GROUP BY instance_id, port, bind");
        return q.build(scope);
    }
    /** Per host, the 5-minute buckets in which it reported any listening socket. Columns instance_id, buckets. */
    public ScopedSql listeningHostCoverage(QueryScope scope) {
        Q q = start("SELECT instance_id, uniqExact(ts) AS buckets FROM xp_metrics_5m", scope);
        listeningWhere(q, scope, false);
        q.add(" GROUP BY instance_id");
        return q.build(scope);
    }
    /**
     * Per host and TCP port (and bind class) over the scope, from the 1-minute rollup: its last minute (epoch seconds),
     * the minutes it was listening in and the process last seen holding it. Columns instance_id, port, bind, last_ts,
     * minutes, process.
     */
    public ScopedSql listeningRecent(QueryScope scope) {
        Q q = start("SELECT instance_id, " + groupExpr("port") + " AS port, " + groupExpr("bind") + " AS bind, toUnixTimestamp(max(ts)) AS last_ts, "
                + "uniqExact(ts) AS minutes, argMax(" + groupExpr("process") + ", ts) AS process FROM xp_metrics_1m", scope);
        listeningWhere(q, scope, true);
        q.add(" GROUP BY instance_id, port, bind");
        return q.build(scope);
    }
    /** Per host, every minute (epoch seconds, ascending, comma-joined) it reported listening sockets. Columns instance_id, minutes. */
    public ScopedSql listeningHostMinutes(QueryScope scope) {
        Q q = start("SELECT instance_id, arrayStringConcat(arrayMap(x -> toString(x), arraySort(groupUniqArray(toUnixTimestamp(ts)))), ',') AS minutes"
                + " FROM xp_metrics_1m", scope);
        listeningWhere(q, scope, false);
        q.add(" GROUP BY instance_id");
        return q.build(scope);
    }
    private static void listeningWhere(Q q, QueryScope scope, boolean tcpOnly) {
        q.add(" AND metric = ?", LISTENING_METRIC);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        if (tcpOnly) {
            labelFilters(q, TCP_ONLY);
        }
    }
    /** Two process samples this far apart (seconds) or more are a gap: as long as the service-down alert waits. */
    public static final int PROCESS_GAP_SEC = 300;
    /** How many gaps of {@link #PROCESS_GAP_SEC} or more there are between the sorted epoch-second times of {@code times}. */
    private static String gaps(String times) {
        return "length(arrayFilter(d -> d >= " + PROCESS_GAP_SEC + ", arrayDifference(arraySort(" + times + "))))";
    }
    /**
     * Per host, cgroup and executable over the scope (raw process points): the 5-minute buckets any of its processes
     * ran in, the longest any one pid lived (seconds) and the gaps of 5 minutes or more between its samples. Columns
     * instance_id, cg, name, buckets, longest_life, gaps.
     */
    public ScopedSql processCoverage(QueryScope scope) {
        Q q = start("SELECT instance_id, cg, name, length(groupUniqArrayArray(bs)) AS buckets, max(life) AS longest_life, "
                + gaps("groupUniqArrayArray(tss)") + " AS gaps FROM ("
                + "SELECT instance_id, labels['process.cgroup'] AS cg, labels['process.executable.name'] AS name, labels['process.pid'] AS pid, "
                + "toUnixTimestamp(max(ts)) - toUnixTimestamp(min(ts)) AS life, groupUniqArray(toUnixTimestamp(toStartOfFiveMinutes(ts))) AS bs, "
                + "groupUniqArray(toUnixTimestamp(ts)) AS tss FROM xp_metric_points", scope);
        processWhere(q, scope);
        q.add(" GROUP BY instance_id, cg, name, pid) GROUP BY instance_id, cg, name");
        return q.build(scope);
    }
    /**
     * Per host, the 5-minute buckets in which it reported any process and the gaps of 5 minutes or more between its
     * process samples (the host itself not reporting). Columns instance_id, buckets, gaps.
     */
    public ScopedSql processHostCoverage(QueryScope scope) {
        Q q = start("SELECT instance_id, uniqExact(toStartOfFiveMinutes(ts)) AS buckets, " + gaps("groupUniqArray(toUnixTimestamp(ts))")
                + " AS gaps FROM xp_metric_points", scope);
        processWhere(q, scope);
        q.add(" GROUP BY instance_id");
        return q.build(scope);
    }
    /** Hard cap of {@link #processScrapes}; a result this long is incomplete. */
    public static final int PROCESS_SCRAPES_LIMIT = 200_000;
    /**
     * Every process scrape over the scope: per host, cgroup, executable and scrape time (epoch seconds) the pids seen,
     * sorted and comma-joined. Columns instance_id, cg, name, t, pids; ordered by host and time.
     */
    public ScopedSql processScrapes(QueryScope scope) {
        return processScrapes(scope, List.of());
    }
    /** As {@link #processScrapes(QueryScope)}, only for the executables named (every one when empty). */
    public ScopedSql processScrapes(QueryScope scope, Collection<String> names) {
        Q q = start("SELECT instance_id, labels['process.cgroup'] AS cg, labels['process.executable.name'] AS name, toUnixTimestamp(ts) AS t, "
                + "arrayStringConcat(arraySort(groupUniqArray(labels['process.pid'])), ',') AS pids FROM xp_metric_points", scope);
        processWhere(q, scope);
        inList(q, "labels['process.executable.name']", names);
        q.add(" GROUP BY instance_id, cg, name, t ORDER BY instance_id, t LIMIT ?", PROCESS_SCRAPES_LIMIT);
        return q.build(scope);
    }
    /** Per host, every process scrape time over the scope (epoch seconds, ascending, comma-joined). Columns instance_id, scrapes. */
    public ScopedSql processHostScrapes(QueryScope scope) {
        Q q = start("SELECT instance_id, arrayStringConcat(arrayMap(x -> toString(x), arraySort(groupUniqArray(toUnixTimestamp(ts)))), ',') AS scrapes"
                + " FROM xp_metric_points", scope);
        processWhere(q, scope);
        q.add(" GROUP BY instance_id");
        return q.build(scope);
    }
    private static void processWhere(Q q, QueryScope scope) {
        q.add(" AND metric = ?", PROCESS_PRESENCE_METRIC);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)", scope.from().toEpochMilli(), scope.to().toEpochMilli());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" AND labels['process.pid'] != ''");
    }
    /**
     * Per service over the scope, counted as the APM page counts requests (entry spans, held requests left out): requests,
     * errors, p95 (ms), the minutes it had requests in, the host with its busiest minute and every host it ran on
     * (sorted, comma-joined). Columns service, n, e, p95, minutes, top_instance, instances.
     */
    public ScopedSql apmServiceWindow(QueryScope scope) {
        Q q = start("SELECT service, sum(cn) AS n, sum(ce) AS e, quantilesTDigestMerge(0.5, 0.95, 0.99)(st)[2] AS p95, uniqExact(minute) AS minutes, "
                + "argMax(instance_id, cn) AS top_instance, arrayStringConcat(arraySort(groupUniqArray(instance_id)), ',') AS instances FROM ("
                + "SELECT service, minute, instance_id, sum(calls) AS cn, sum(errors) AS ce, quantilesTDigestMergeState(0.5, 0.95, 0.99)(q_state) AS st "
                + "FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0");
        statsWindow(q, scope);
        q.add(" GROUP BY service, minute, instance_id) GROUP BY service");
        return q.build(scope);
    }
    /*
     * The severity names of the error-line count are constants in the SELECT list (as errorVolume writes them): a
     * placeholder there would come before the tenant predicate.
     */
    /** ERROR and FATAL lines per host and service over the scope, from the minute rollup; every host and service with any line. Columns instance_id, service, errors. */
    public ScopedSql errorLinesByHostService(QueryScope scope) {
        Q q = start("SELECT instance_id, service, sumIf(rows, severity IN ('ERROR', 'FATAL')) AS errors FROM xp_log_volume_1m", scope);
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, service");
        return q.build(scope);
    }
    /**
     * ERROR and FATAL lines per host, service and message pattern over the scope, patterns with at least
     * {@code minLines} lines, busiest first. Columns instance_id, service, tpl, c, first_ms, template.
     */
    public ScopedSql errorPatternsByHostService(QueryScope scope, int minLines, int limit) {
        Q q = start("SELECT instance_id, service, toString(tpl_hash) AS tpl, count() AS c, min(toUnixTimestamp64Milli(ts)) AS first_ms, any("
                + TEMPLATE_EXPR + ") AS template FROM xp_logs", scope);
        logWhere(q, scope, null);
        q.add(" AND severity IN (?, ?)", "ERROR", "FATAL");
        q.add(" GROUP BY instance_id, service, tpl HAVING c >= ? ORDER BY c DESC LIMIT ?", Math.max(1, minLines), Math.max(1, Math.min(limit, 200)));
        return q.build(scope);
    }
    // ------------------------------------------------------------ host security rules
    /*
     * The auth-line guards: a journald line under the exact program, or a file line from a collected auth file with no
     * service and no container. Regexes, programs and paths are HostAuthPatterns constants, all bound. The IP and port
     * are extracted in WHERE (an alias there is visible to SELECT): a placeholder in the SELECT list would come before
     * the tenant predicate.
     */
    /**
     * Failed SSH logins per host, source (file or journald), IP and minute over the scope: one per distinct port (one
     * connection), lines without a port once each. Newest minute first. Columns instance_id, source, ip, minute_ms, c.
     */
    public ScopedSql hostSshFailures(QueryScope scope, int limit) {
        List<String> paths = HostAuthPatterns.FILE_PATHS;
        List<String> ssh = HostAuthPatterns.SSH_PROGRAMS;
        Q q = start("SELECT instance_id, source, ip, toUnixTimestamp(toStartOfMinute(ts)) * 1000 AS minute_ms, "
                + "uniqExactIf(port, port != '') + countIf(port = '') AS c FROM (SELECT instance_id, source, ts, arr[1] AS ip, "
                + "arr[2] AS port FROM xp_logs", scope);
        logWhere(q, scope, null);
        q.add(" AND service IN ('', 'sshd', 'sshd-session') AND source IN ('file', 'journald')");
        q.add(" AND arrayElement(multiIf(source = 'journald' AND service IN (?, ?), extractGroups(body, ?), "
                        + "source = 'file' AND service = '' AND container_id = '' AND attrs['log.file.path'] IN (?, ?, ?, ?), "
                        + "extractGroups(body, ?), []) AS arr, 1) != '')",
                ssh.get(0), ssh.get(1), HostAuthPatterns.FAILURE_JOURNALD,
                paths.get(0), paths.get(1), paths.get(2), paths.get(3), HostAuthPatterns.FAILURE_FILE);
        q.add(" WHERE ip != '' GROUP BY instance_id, source, ip, minute_ms ORDER BY minute_ms DESC, c DESC LIMIT ?",
                Math.max(1, Math.min(limit, 10_000)));
        return q.build(scope);
    }
    /**
     * Raw lines that may be auth events (logins, new users, group changes, crontab replaces) over the scope, newest
     * first; the rules parse them in Java. Columns instance_id, source, service, ts_ms, body, container_id, log_path.
     */
    public ScopedSql hostAuthEvents(QueryScope scope, int limit) {
        Q q = start("SELECT instance_id, source, service, toUnixTimestamp64Milli(ts) AS ts_ms, body, container_id, "
                + "attrs['log.file.path'] AS log_path FROM xp_logs", scope);
        logWhere(q, scope, null);
        authSources(q, HostAuthPatterns.EVENT_PROGRAMS);
        q.add("))");
        q.add(" AND match(body, ?)", HostAuthPatterns.EVENT_PREFILTER);
        q.add(" ORDER BY ts DESC LIMIT ?", Math.max(1, Math.min(limit, 2_000)));
        return q.build(scope);
    }
    /**
     * Per host, the auth lines (sshd, sudo, cron, user changes) over the scope (the coverage check reads 24 hours): a
     * host with none does not send its auth logs. At most 1000 hosts. Columns instance_id, c.
     */
    public ScopedSql hostAuthPresence(QueryScope scope) {
        Q q = start("SELECT instance_id, count() AS c FROM xp_logs", scope);
        logWhere(q, scope, null);
        authSources(q, HostAuthPatterns.PRESENCE_PROGRAMS);
        q.add(" AND match(body, ?)))", HostAuthPatterns.PRESENCE_FILE);
        q.add(" GROUP BY instance_id LIMIT ?", 1000);
        return q.build(scope);
    }
    /** Opens {@code AND ((journald line of these programs) OR (collected file line}; the caller extends the file branch and closes both. */
    private static void authSources(Q q, List<String> programs) {
        StringBuilder ph = new StringBuilder();
        for (int i = 0; i < programs.size(); i++) {
            ph.append(i == 0 ? "?" : ", ?");
        }
        List<String> paths = HostAuthPatterns.FILE_PATHS;
        q.add(" AND ((source = 'journald' AND service IN (" + ph + "))", programs.toArray());
        q.add(" OR (source = 'file' AND service = '' AND container_id = '' AND attrs['log.file.path'] IN (?, ?, ?, ?)",
                paths.get(0), paths.get(1), paths.get(2), paths.get(3));
    }
    // ------------------------------------------------------------ crypto-mining alert
    /** Per-process CPU, one point per pid and CPU state per scrape, each a fraction of the whole host. */
    public static final String PROCESS_CPU_METRIC = "process.cpu.utilization";
    /** The agent's TCP connection gauge (direction, process, peer, port, ...). */
    public static final String CONNECTIONS_METRIC = "xp.net.connections";
    /** Hard cap of {@link #processCpuMinutes}; a result this long is incomplete. */
    public static final int PROCESS_CPU_MINUTES_LIMIT = 20_000;
    /** Most hosts one {@link #processCpuMinutes} statement may carry a floor for. */
    public static final int PROCESS_CPU_MINUTES_HOSTS = 50;
    private static final Pattern DNS_SUFFIX = Pattern.compile("^[a-z0-9][a-z0-9.\\-]{0,252}$");
    /**
     * Per host, cgroup, executable and minute over the scope (raw process points): the CPU of all its pids, the states of
     * one scrape added up first, averaged over the minute's scrapes, as a fraction of the whole host; only minutes at the
     * host's own floor in {@code minFractionByHost} or more (1 to 50 hosts, each bound; a host not in it needs the highest
     * floor given). Columns instance_id, cg, name, m (epoch seconds), v; ordered by host, cgroup, name, minute.
     */
    public ScopedSql processCpuMinutes(QueryScope scope, Map<String, Double> minFractionByHost, int limit) {
        if (minFractionByHost == null || minFractionByHost.isEmpty() || minFractionByHost.size() > PROCESS_CPU_MINUTES_HOSTS) {
            throw new IllegalArgumentException("minFractionByHost");
        }
        StringBuilder floor = new StringBuilder("multiIf(");
        List<Object> floors = new ArrayList<>();
        double highest = 0;
        for (Map.Entry<String, Double> e : new java.util.TreeMap<>(minFractionByHost).entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null || !Double.isFinite(e.getValue())) {
                throw new IllegalArgumentException("minFraction");
            }
            floor.append("instance_id = ?, ?, ");
            floors.add(e.getKey());
            floors.add(e.getValue());
            highest = Math.max(highest, e.getValue());
        }
        floor.append("?)");
        floors.add(highest);
        floors.add(Math.max(1, Math.min(limit, PROCESS_CPU_MINUTES_LIMIT)));
        Q q = start("SELECT instance_id, cg, name, m, avg(sv) AS v FROM (SELECT instance_id, labels['process.cgroup'] AS cg, "
                + "labels['process.executable.name'] AS name, toUnixTimestamp(toStartOfMinute(ts)) AS m, ts AS st, sum(value) AS sv "
                + "FROM xp_metric_points", scope);
        q.add(" AND metric = ?", PROCESS_CPU_METRIC);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)", scope.from().toEpochMilli(), scope.to().toEpochMilli());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" AND labels['process.pid'] != ''");
        q.add(" GROUP BY instance_id, cg, name, m, st) GROUP BY instance_id, cg, name, m HAVING v >= " + floor
                + " ORDER BY instance_id, cg, name, m LIMIT ?", floors.toArray());
        return q.build(scope);
    }
    /**
     * Per host, cgroup and executable, the processes whose lower-cased executable name matches {@code regex} (bound, RE2)
     * in the scope, with their last sample (epoch seconds). Columns instance_id, cg, name, last_ts.
     */
    public ScopedSql processNamesMatching(QueryScope scope, String regex) {
        if (regex == null || regex.isEmpty() || regex.length() > 1000) {
            throw new IllegalArgumentException("regex");
        }
        Q q = start("SELECT instance_id, labels['process.cgroup'] AS cg, labels['process.executable.name'] AS name, "
                + "toUnixTimestamp(max(ts)) AS last_ts FROM xp_metric_points", scope);
        q.add(" AND metric IN (?, ?)", PROCESS_CPU_METRIC, PROCESS_PRESENCE_METRIC);
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)", scope.from().toEpochMilli(), scope.to().toEpochMilli());
        inList(q, "instance_id", scope.instanceIds());
        q.add(" AND labels['process.pid'] != ''");
        q.add(" AND match(lower(labels['process.executable.name']), ?)", regex);
        q.add(" GROUP BY instance_id, cg, name LIMIT 500");
        return q.build(scope);
    }
    /**
     * Per host, cgroup and executable (only the names given, 1 to 50), the distinct hours it had process samples in over
     * the scope. Columns instance_id, cg, name, hours.
     */
    public ScopedSql processHistoryHours(QueryScope scope, Collection<String> names) {
        if (names == null || names.isEmpty() || names.size() > 50) {
            throw new IllegalArgumentException("names");
        }
        Q q = start("SELECT instance_id, labels['process.cgroup'] AS cg, labels['process.executable.name'] AS name, "
                + "uniqExact(toStartOfHour(ts)) AS hours FROM xp_metric_points", scope);
        processWhere(q, scope);
        inList(q, "labels['process.executable.name']", names);
        q.add(" GROUP BY instance_id, cg, name LIMIT 1000");
        return q.build(scope);
    }
    /**
     * Per host and connection series, the minutes (epoch seconds, ascending, comma-joined) of outbound connections to a
     * public address on one of {@code ports} over the scope. Columns instance_id, labels_key, minutes.
     */
    public ScopedSql poolConnectionMinutes(QueryScope scope, Collection<Integer> ports) {
        if (ports == null || ports.isEmpty() || ports.size() > 50) {
            throw new IllegalArgumentException("ports");
        }
        StringBuilder alt = new StringBuilder();
        for (Integer p : ports) {
            if (p == null || p <= 0 || p > 65535) {
                throw new IllegalArgumentException("port");
            }
            alt.append(alt.length() == 0 ? "" : "|").append(p.intValue());
        }
        Q q = start("SELECT instance_id, labels_key, arrayStringConcat(arrayMap(x -> toString(x), arraySort(groupUniqArray(toUnixTimestamp(ts)))), ',')"
                + " AS minutes FROM xp_metrics_1m", scope);
        q.add(" AND metric = ?", CONNECTIONS_METRIC);
        q.add(" AND ts >= toDateTime(?, 'UTC') AND ts < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
        labelFilters(q, List.of(new MetricSpec.LabelFilter("direction", "=", "out"), new MetricSpec.LabelFilter("peer", "=", "public"),
                new MetricSpec.LabelFilter("port", "=~", alt.toString())));
        q.add(" GROUP BY instance_id, labels_key LIMIT 2000");
        return q.build(scope);
    }
    /**
     * Per host, the names it looked up that equal one of {@code suffixes} or end with "." and one (1 to 30), with the latest
     * lookup in the scope (milliseconds). Columns instance_id, name, seen_ms; the most recent first.
     */
    public ScopedSql poolDnsLookups(QueryScope scope, Collection<String> suffixes) {
        if (suffixes == null || suffixes.isEmpty() || suffixes.size() > 30) {
            throw new IllegalArgumentException("suffixes");
        }
        Q q = start("SELECT instance_id, name, toUnixTimestamp64Milli(max(last_seen)) AS seen_ms FROM xp_dns_names", scope);
        q.add(" AND last_seen >= fromUnixTimestamp64Milli(?) AND last_seen < fromUnixTimestamp64Milli(?)", scope.from().toEpochMilli(),
                scope.to().toEpochMilli());
        inList(q, "instance_id", scope.instanceIds());
        StringBuilder or = new StringBuilder();
        List<Object> ps = new ArrayList<>();
        for (String suffix : suffixes) {
            if (suffix == null || !DNS_SUFFIX.matcher(suffix).matches()) {
                throw new IllegalArgumentException("suffix");
            }
            or.append(ps.isEmpty() ? "" : " OR ").append("name = ? OR endsWith(name, ?)");
            ps.add(suffix);
            ps.add("." + suffix);
        }
        q.add(" AND (" + or + ")", ps.toArray());
        q.add(" GROUP BY instance_id, name ORDER BY seen_ms DESC LIMIT 200");
        return q.build(scope);
    }
    /** Requests per host over the scope, counted as the APM page counts them (entry spans, held requests left out). Columns instance_id, n. */
    public ScopedSql apmHostRequests(QueryScope scope) {
        Q q = start("SELECT instance_id, sum(calls) AS n FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0");
        statsWindow(q, scope);
        q.add(" GROUP BY instance_id");
        return q.build(scope);
    }
    // ------------------------------------------------------------ internals

    // ---- APM: spans (xp_spans) and their per-minute rollup (xp_span_stats_1m), V013 ----

    /** Trace ids as OpenTelemetry writes them: 32 lower-case hex characters. */
    private static final Pattern TRACE_ID = Pattern.compile("^[0-9a-f]{32}$");
    /** Service and operation names are bound values; this only bounds their length and rejects control characters. */
    private static final int MAX_NAME = 256;
    /** A trace is read whole up to this many spans (one more is fetched to say it was cut). */
    public static final int TRACE_SPAN_LIMIT = 5000;
    /** Steps the APM charts may use (seconds); anything else is refused, so the step can be written into the SQL. */
    private static final java.util.Set<Integer> APM_STEPS = java.util.Set.of(60, 120, 300, 600, 900, 1800, 3600, 10800, 21600, 43200, 86400);
    private static final String APM_QUANTILES = "quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[1] AS p50, "
            + "quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[2] AS p95, quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[3] AS p99";
    static final String SPAN_COLUMNS = "trace_id, span_id, parent_span_id, service, name, kind, toUnixTimestamp64Micro(ts) AS ts_us, duration_ns, "
            + "status, status_message, instance_id, container_id, http_method, http_route, http_status, url_path, peer, db_system, db_name, "
            + "db_statement, messaging_system, exception_type, exception_message, exception_stack, attrs, resource";

    /** How a trace list is ordered. */
    public enum TraceSort { SLOWEST, RECENT }

    /** A trace search over entry spans (a request or job starting in a service). Every value is bound. */
    public record TraceFilter(String service, String operation, boolean errorsOnly, Long minDurationMs, String instanceId) {}

    public static boolean isTraceId(String id) {
        return id != null && TRACE_ID.matcher(id).matches();
    }

    private static String apmName(String v, String what) {
        if (v == null || v.isEmpty() || v.length() > MAX_NAME || v.chars().anyMatch(Character::isISOControl)) {
            throw XamPulseException.invalid("Invalid " + what + ".");
        }
        return v;
    }

    private static void statsWindow(Q q, QueryScope scope) {
        q.add(" AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')", scope.from().getEpochSecond(), scope.to().getEpochSecond());
        inList(q, "instance_id", scope.instanceIds());
    }

    private static void spanWindow(Q q, QueryScope scope, long extraEndMs) {
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)", scope.from().toEpochMilli(), scope.to().toEpochMilli() + extraEndMs);
    }

    /**
     * The hosts that sent spans in the range, busiest first: each one's requests and the services that served them, as
     * the service list counts them (system processes too: the caller leaves those out). A host whose spans are all
     * calls out (a job runner) is listed with none. What the APM page's host filter offers; at most {@link #APM_MAX_HOSTS}.
     */
    public ScopedSql apmTracedHosts(QueryScope scope) {
        Q q = start("SELECT instance_id, groupUniqArrayIf(200)(service, entry = 1 AND held = 0) AS svcs, "
                + "sumIf(calls, entry = 1 AND held = 0) AS n_calls FROM xp_span_stats_1m", scope);
        q.add(" AND instance_id != ''");
        statsWindow(q, scope);
        q.add(" GROUP BY instance_id ORDER BY n_calls DESC, instance_id LIMIT " + APM_MAX_HOSTS);
        return q.build(scope);
    }

    public static final int APM_MAX_HOSTS = 500;

    /** Services with requests in the range: their entry spans, errors, latency and hosts. */
    public ScopedSql apmServices(QueryScope scope) {
        Q q = start("SELECT service, sum(calls) AS n_calls, sum(errors) AS n_errors, sum(time_ms) AS t_ms, max(max_ms) AS mx_ms, "
                + APM_QUANTILES + ", uniqExact(instance_id) AS n_hosts, toUnixTimestamp(max(minute)) AS last_min FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0");
        statsWindow(q, scope);
        q.add(" GROUP BY service ORDER BY n_calls DESC LIMIT 500");
        return q.build(scope);
    }

    /** What traced each service (telemetry.sdk.name and .language of its entry spans): an OpenTelemetry SDK, or Beyla. */
    public ScopedSql apmServiceSdks(QueryScope scope) {
        Q q = start("SELECT service, any(resource['telemetry.sdk.name']) AS sdk, any(resource['telemetry.sdk.language']) AS lang FROM xp_spans", scope);
        q.add(" AND entry = 1");
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY service LIMIT 500");
        return q.build(scope);
    }

    /** The hosts one service ran on in the range, busiest first. */
    public ScopedSql apmServiceHosts(QueryScope scope, String service) {
        Q q = start("SELECT instance_id, sum(calls) AS n_calls, sum(errors) AS n_errors FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0 AND service = ?", apmName(service, "service"));
        statsWindow(q, scope);
        q.add(" GROUP BY instance_id ORDER BY n_calls DESC LIMIT 200");
        return q.build(scope);
    }

    /** Endpoints, calls out and inner operations kept one by one per service page; the rest are folded into one row each. */
    public static final int APM_MAX_OPERATIONS = 100;
    /**
     * Destinations kept one by one per service for the map; the rest are folded into one row per service. High enough
     * for an app that scans AWS (every service in every region, each endpoint at several addresses).
     */
    public static final int APM_MAX_PEERS = 1000;
    private static final String APM_MERGED_QUANTILES = "quantilesTDigestMerge(0.5, 0.95, 0.99)(qs)[1] AS p50, "
            + "quantilesTDigestMerge(0.5, 0.95, 0.99)(qs)[2] AS p95, quantilesTDigestMerge(0.5, 0.95, 0.99)(qs)[3] AS p99";

    /**
     * One service's operations: its endpoints and jobs (entry spans), its calls out and its inner work, most time first.
     * Each of the three keeps its {@link #APM_MAX_OPERATIONS} busiest (by time) one by one; the rest of each come back
     * as one row with other = 1, n_folded operations, their exact calls, errors and time, and percentiles over all of
     * them. Unbounded names (an app putting ids in its span names) can then never drop calls silently.
     */
    public ScopedSql apmOperations(QueryScope scope, String service) {
        Q q = start("SELECT entry, held, kind, f_name AS name, f_db AS db_system, f_peer AS peer, other, sum(c) AS n_calls, sum(e) AS n_errors, "
                + "sum(tm) AS t_ms, max(mx) AS mx_ms, count() AS n_folded, " + APM_MERGED_QUANTILES + " FROM (SELECT entry, held, kind, "
                + "toUInt8(rk > " + APM_MAX_OPERATIONS + ") AS other, if(other = 1, '', name) AS f_name, if(other = 1, '', db_system) AS f_db, "
                + "if(other = 1, '', peer) AS f_peer, c, e, tm, mx, qs FROM (SELECT entry, held, kind, name, db_system, peer, sum(calls) AS c, "
                + "sum(errors) AS e, sum(time_ms) AS tm, max(max_ms) AS mx, quantilesTDigestMergeState(0.5, 0.95, 0.99)(q_state) AS qs, "
                + "row_number() OVER (PARTITION BY entry, kind IN ('CLIENT', 'PRODUCER') ORDER BY sum(time_ms) DESC, name, peer) AS rk "
                + "FROM xp_span_stats_1m", scope);
        q.add(" AND service = ?", apmName(service, "service"));
        statsWindow(q, scope);
        q.add(" GROUP BY entry, held, kind, name, db_system, peer)) GROUP BY entry, held, kind, f_name, f_db, f_peer, other "
                + "ORDER BY other, t_ms DESC LIMIT " + (3 * APM_MAX_OPERATIONS + 30));
        return q.build(scope);
    }

    /**
     * One operation of a service, as a row of its page lists it: its span kind and name, and whether it is held open by
     * design (1), a call the service made to itself (2) or neither (0). An endpoint or job (any kind but CLIENT and
     * PRODUCER) has no destination; a call out (CLIENT or PRODUCER) is also keyed by its database system and peer as
     * the tracer recorded them, either of which may be empty: the same SQL sent to two databases is two calls.
     */
    public record OperationKey(String kind, String name, int held, String dbSystem, String peer) {
        public OperationKey {
            if (kind == null || !kind.matches("^[A-Z_]{1,32}$")) {
                throw XamPulseException.invalid("Invalid operation kind.");
            }
            apmName(name, "operation");
            if (held < 0 || held > 2) {
                throw XamPulseException.invalid("Invalid held.");
            }
            if ("CLIENT".equals(kind) || "PRODUCER".equals(kind)) {
                dbSystem = destination(dbSystem, "database system");
                peer = destination(peer, "address");
            } else if ((dbSystem != null && !dbSystem.isEmpty()) || (peer != null && !peer.isEmpty())) {
                throw XamPulseException.invalid("An endpoint or job has no destination.");
            } else {
                dbSystem = null;
                peer = null;
            }
        }

        /** An endpoint or job. */
        public OperationKey(String kind, String name, int held) {
            this(kind, name, held, null, null);
        }

        /** A call out: a client or producer span, keyed by its destination too. */
        public boolean callOut() {
            return "CLIENT".equals(kind) || "PRODUCER".equals(kind);
        }
    }

    /** A call's database system or peer: empty when the tracer recorded none; bounded, no control characters. */
    private static String destination(String v, String what) {
        if (v == null) {
            return "";
        }
        if (v.length() > MAX_NAME || v.chars().anyMatch(Character::isISOControl)) {
            throw XamPulseException.invalid("Invalid " + what + ".");
        }
        return v;
    }

    /** Variable parts of a failure message (hex ids and uuids, then numbers) as '#', so messages group like log patterns. */
    private static final String ERROR_TEXT = "if(exception_message != '', exception_message, status_message)";
    private static final String ERROR_TEMPLATE = "replaceRegexpAll(replaceRegexpAll(substring(" + ERROR_TEXT
            + ", 1, 300), '[0-9a-fA-F]{8,}(-[0-9a-fA-F]{4,})*', '#'), '[0-9]+', '#')";

    private static void operationOf(Q q, String service, OperationKey key) {
        if (key.callOut()) {
            q.add(" AND entry = 0 AND service = ? AND kind = ? AND name = ? AND held = ? AND db_system = ? AND peer = ?",
                    apmName(service, "service"), key.kind(), key.name(), key.held(), key.dbSystem(), key.peer());
        } else {
            q.add(" AND entry = 1 AND service = ? AND kind = ? AND name = ? AND held = ?", apmName(service, "service"), key.kind(), key.name(), key.held());
        }
    }

    private static OperationKey requireCallOut(OperationKey key) {
        if (key == null || !key.callOut()) {
            throw new IllegalArgumentException("not a call out");
        }
        return key;
    }

    /** A request this long before the range can still make calls in it: its calls are matched to it. */
    static final long CALLER_LOOKBACK_MS = 5 * 60_000L;

    /** A call out's spans, one per trace: the slowest, or the latest; only failed ones when asked. Same columns as a trace search. */
    public ScopedSql apmCallSearch(QueryScope scope, String service, OperationKey key, boolean errorsOnly, TraceSort sort, int limit) {
        Q q = start("SELECT trace_id, span_id, toUnixTimestamp64Micro(ts) AS ts_us, service, name, duration_ns, status, http_status, "
                + "instance_id, container_id, exception_type FROM xp_spans", scope);
        operationOf(q, service, requireCallOut(key));
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        if (errorsOnly) {
            q.add(" AND status = 'ERROR'");
        }
        q.add(sort == TraceSort.RECENT ? " ORDER BY ts DESC" : " ORDER BY duration_ns DESC");
        q.add(" LIMIT 1 BY trace_id LIMIT ?", Math.max(1, Math.min(limit, 200)));
        return q.build(scope);
    }

    /** What a call out sent, from its latest span in the scope: the SQL, the request path (no query string), the database and messaging system. */
    public ScopedSql apmCallSample(QueryScope scope, String service, OperationKey key) {
        Q q = start("SELECT substring(db_statement, 1, 2000) AS statement, substring(" + PEER_REQUEST_PATH + ", 1, 300) AS path, db_name, "
                + "messaging_system FROM xp_spans", scope);
        operationOf(q, service, requireCallOut(key));
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" ORDER BY ts DESC LIMIT 1");
        return q.build(scope);
    }

    /**
     * A call out's calls whose answer the tracer could not read: an HTTP call left with no status and not failed, that
     * the ingest view marked attrs['xp.outcome']. The cheap conditions come first, so no other call's attributes are read.
     */
    public ScopedSql apmCallNoResponse(QueryScope scope, String service, OperationKey key) {
        Q q = start("SELECT count() AS n FROM xp_spans", scope);
        operationOf(q, service, requireCallOut(key));
        q.add(" AND status = 'UNSET' AND http_status = 0 AND http_method NOT IN ('', 'CONNECT') AND attrs['xp.outcome'] != ''");
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        return q.build(scope);
    }

    /**
     * The endpoints and jobs a call out was made in: each call joined to the latest request or job of the same service
     * in the same trace that started at or before it (ASOF), up to {@link #CALLER_LOOKBACK_MS} before the range. A call
     * with none around it (background work) comes back with an empty kind and name. {@code sample} &gt; 1 keeps one trace
     * in that many on both sides (as the map does on long ranges); the caller multiplies the counts back.
     */
    public ScopedSql apmCallCallers(QueryScope scope, String service, OperationKey key, int sample) {
        if (sample < 1 || sample > 1000) {
            throw new IllegalArgumentException("sample " + sample);
        }
        Q q = start("SELECT s.kind AS e_kind, s.name AS e_name, s.held AS e_held, count() AS n_calls, countIf(c.status = 'ERROR') AS n_errors, "
                + "quantile(0.95)(c.duration_ns / 1e6) AS p95 FROM (SELECT trace_id, service, ts, status, duration_ns FROM xp_spans", scope);
        operationOf(q, service, requireCallOut(key));
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        if (sample > 1) {
            q.add(" AND cityHash64(trace_id) % ? = 0", sample);
        }
        StringBuilder ph = new StringBuilder();
        for (int i = 0; i < q.tenants.size(); i++) {
            ph.append(i == 0 ? "?" : ", ?");
        }
        q.add(") AS c ASOF LEFT JOIN (SELECT trace_id, service, ts, kind, name, held FROM xp_spans WHERE " + ScopedSql.TENANT_MARKER + ph + ")");
        q.params.addAll(q.tenants);
        q.add(" AND entry = 1 AND service = ?", apmName(service, "service"));
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)", scope.from().toEpochMilli() - CALLER_LOOKBACK_MS, scope.to().toEpochMilli());
        if (sample > 1) {
            q.add(" AND cityHash64(trace_id) % ? = 0", sample);
        }
        q.add(") AS s ON c.trace_id = s.trace_id AND c.service = s.service AND c.ts >= s.ts GROUP BY e_kind, e_name, e_held ORDER BY n_calls DESC LIMIT 20");
        return q.build(scope);
    }

    /** One endpoint or job in the range, from the rollup: calls, errors, time, latency, hosts and its last minute. */
    public ScopedSql apmOperationSummary(QueryScope scope, String service, OperationKey key) {
        Q q = start("SELECT sum(calls) AS n_calls, sum(errors) AS n_errors, sum(time_ms) AS t_ms, max(max_ms) AS mx_ms, " + APM_QUANTILES
                + ", uniqExact(instance_id) AS n_hosts, toUnixTimestamp(max(minute)) AS last_min FROM xp_span_stats_1m", scope);
        operationOf(q, service, key);
        statsWindow(q, scope);
        return q.build(scope);
    }

    /** One endpoint or job's requests, errors and latency per step. */
    public ScopedSql apmOperationSeries(QueryScope scope, String service, OperationKey key, int stepSec) {
        if (!APM_STEPS.contains(stepSec)) {
            throw new IllegalArgumentException("step " + stepSec);
        }
        Q q = start("SELECT intDiv(toUnixTimestamp(minute), " + stepSec + ") * " + stepSec + " AS t, sum(calls) AS n_calls, "
                + "sum(errors) AS n_errors, " + APM_QUANTILES + " FROM xp_span_stats_1m", scope);
        operationOf(q, service, key);
        statsWindow(q, scope);
        q.add(" GROUP BY t ORDER BY t");
        return q.build(scope);
    }

    /**
     * One endpoint or job's failures, grouped by exception type, message (its variable parts as '#') and HTTP status:
     * how many, on how many hosts and mostly where, first and last, the latest one's trace and raw message. Most first.
     */
    public ScopedSql apmOperationErrors(QueryScope scope, String service, OperationKey key, int limit) {
        Q q = start("SELECT exception_type AS ex_type, " + ERROR_TEMPLATE + " AS template, http_status, count() AS n, "
                + "uniqExact(instance_id) AS n_hosts, topK(1)(instance_id)[1] AS top_instance, topK(1)(container_id)[1] AS top_container, "
                + "toUnixTimestamp64Milli(min(ts)) AS first_ms, toUnixTimestamp64Milli(max(ts)) AS last_ms, argMax(trace_id, ts) AS ex_trace, "
                + "substring(argMax(" + ERROR_TEXT + ", ts), 1, 300) AS sample FROM xp_spans", scope);
        q.add(" AND status = 'ERROR'");
        operationOf(q, service, key);
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY ex_type, template, http_status ORDER BY n DESC LIMIT ?", Math.max(1, Math.min(limit, 50)));
        return q.build(scope);
    }

    /** Where one endpoint or job ran: each host and container with its calls, errors and p95, most failures first. */
    public ScopedSql apmOperationPlaces(QueryScope scope, String service, OperationKey key) {
        Q q = start("SELECT instance_id, container_id, count() AS n_calls, countIf(status = 'ERROR') AS n_errors, "
                + "quantile(0.95)(duration_ns / 1e6) AS p95 FROM xp_spans", scope);
        operationOf(q, service, key);
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, container_id ORDER BY n_errors DESC, n_calls DESC LIMIT 50");
        return q.build(scope);
    }

    /** One service's requests in the range (the services list's row for it): calls, errors, latency and hosts. */
    public ScopedSql apmServiceSummary(QueryScope scope, String service) {
        Q q = start("SELECT service, sum(calls) AS n_calls, sum(errors) AS n_errors, sum(time_ms) AS t_ms, max(max_ms) AS mx_ms, "
                + APM_QUANTILES + ", uniqExact(instance_id) AS n_hosts, toUnixTimestamp(max(minute)) AS last_min FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0 AND service = ?", apmName(service, "service"));
        statsWindow(q, scope);
        q.add(" GROUP BY service");
        return q.build(scope);
    }

    /**
     * Where one service's requests ran: the hosts and containers of its entry spans in the range (for the changes on
     * its charts). At most 200.
     */
    public ScopedSql apmServicePlaces(QueryScope scope, String service) {
        Q q = start("SELECT instance_id, container_id, count() AS n FROM xp_spans", scope);
        q.add(" AND service = ? AND entry = 1", apmName(service, "service"));
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        q.add(" GROUP BY instance_id, container_id ORDER BY n DESC LIMIT 200");
        return q.build(scope);
    }

    /** Requests, errors and latency of a service (or one of its operations) per step. */
    public ScopedSql apmSeries(QueryScope scope, String service, String operation, int stepSec) {
        if (!APM_STEPS.contains(stepSec)) {
            throw new IllegalArgumentException("step " + stepSec);
        }
        Q q = start("SELECT intDiv(toUnixTimestamp(minute), " + stepSec + ") * " + stepSec + " AS t, sum(calls) AS n_calls, "
                + "sum(errors) AS n_errors, " + APM_QUANTILES + " FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0 AND service = ?", apmName(service, "service"));
        if (operation != null) {
            q.add(" AND name = ?", apmName(operation, "operation"));
        }
        statsWindow(q, scope);
        q.add(" GROUP BY t ORDER BY t");
        return q.build(scope);
    }

    /**
     * Calls out of each service (client and producer spans): to a database, a queue, another service or a remote host.
     * Each service keeps its {@link #APM_MAX_PEERS} busiest destinations one by one; the rest come back as one row per
     * service with other = 1, n_folded destinations and their exact calls and errors (rotating addresses of a CDN, a
     * scanner's thousand targets), so one service can never push the others' calls off the map.
     */
    public ScopedSql apmCallsOut(QueryScope scope) {
        Q q = start("SELECT service, f_kind AS kind, f_db AS db_system, f_peer AS peer, other, sum(c) AS n_calls, sum(e) AS n_errors, "
                + "count() AS n_folded, " + APM_MERGED_QUANTILES + " FROM (SELECT service, toUInt8(rk > " + APM_MAX_PEERS + ") AS other, "
                + "if(other = 1, '', kind) AS f_kind, if(other = 1, '', db_system) AS f_db, if(other = 1, '', peer) AS f_peer, c, e, qs "
                + "FROM (SELECT service, kind, db_system, peer, sum(calls) AS c, sum(errors) AS e, "
                + "quantilesTDigestMergeState(0.5, 0.95, 0.99)(q_state) AS qs, row_number() OVER (PARTITION BY service ORDER BY sum(calls) DESC, peer, kind, db_system) AS rk "
                + "FROM xp_span_stats_1m", scope);
        q.add(" AND kind IN ('CLIENT', 'PRODUCER')");
        statsWindow(q, scope);
        q.add(" GROUP BY service, kind, db_system, peer)) GROUP BY service, f_kind, f_db, f_peer, other ORDER BY other, n_calls DESC LIMIT 5000");
        return q.build(scope);
    }

    /**
     * Who sent each service the requests that no traced service made (xp_span_callers_1m, V015): a private address, or
     * internet, job, queue:SYSTEM, or empty when the tracer recorded no caller. The busiest first, at most
     * {@link #APM_MAX_CALLERS} rows.
     */
    public ScopedSql apmCallers(QueryScope scope) {
        Q q = start("SELECT service, caller, sum(calls) AS n_calls, sum(errors) AS n_errors, "
                + "quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[2] AS p95 FROM xp_span_callers_1m", scope);
        statsWindow(q, scope);
        q.add(" GROUP BY service, caller ORDER BY n_calls DESC, service, caller LIMIT " + APM_MAX_CALLERS);
        return q.build(scope);
    }

    /** The first minute the callers table holds, as epoch seconds (0 when it holds nothing yet). */
    public ScopedSql apmCallersSince(QueryScope scope) {
        return start("SELECT toUnixTimestamp(min(minute)) AS first_min, count() AS n_rows FROM xp_span_callers_1m", scope).build(scope);
    }

    /** Callers read for the map, busiest first; beyond them a service's untraced callers are not drawn one by one. */
    public static final int APM_MAX_CALLERS = 2000;

    /**
     * Service to service calls: a client or producer span whose child is a server or consumer span of another service in
     * the same trace. {@code sample} > 1 keeps one trace in that many (the same traces on both sides) for long ranges;
     * the caller multiplies the counts back.
     */
    public ScopedSql apmEdges(QueryScope scope, int sample) {
        if (sample < 1 || sample > 1000) {
            throw new IllegalArgumentException("sample " + sample);
        }
        // Narrowed to some hosts: a call between services counts when either end ran on one of them (a caller elsewhere
        // sent requests into the view, a callee elsewhere answered calls out of it), and each end says where it ran.
        List<String> hosts = scope.instanceIds();
        boolean narrowed = !hosts.isEmpty();
        Q q = start("SELECT c.service AS caller, s.service AS callee, c.peer AS via, c.port AS via_port, "
                + (narrowed ? "c.instance_id AS caller_host, s.instance_id AS callee_host, " : "")
                + "count() AS n_calls, countIf(s.status = 'ERROR') AS n_errors, quantileTDigestIf(0.95)(s.duration_ns / 1e6, s.held = 0) AS p95 "
                + "FROM (SELECT trace_id, span_id, service, peer, attrs['server.port'] AS port" + (narrowed ? ", instance_id" : "") + " FROM xp_spans", scope);
        q.add(" AND kind IN ('CLIENT', 'PRODUCER')");
        spanWindow(q, scope, 0);
        if (sample > 1) {
            q.add(" AND cityHash64(trace_id) % ? = 0", sample);
        }
        StringBuilder ph = new StringBuilder();
        for (int i = 0; i < q.tenants.size(); i++) {
            ph.append(i == 0 ? "?" : ", ?");
        }
        q.add(") AS c INNER JOIN (SELECT trace_id, parent_span_id, service, status, duration_ns, held" + (narrowed ? ", instance_id" : "")
                + " FROM xp_spans WHERE " + ScopedSql.TENANT_MARKER + ph + ")");
        q.params.addAll(q.tenants);
        q.add(" AND kind IN ('SERVER', 'CONSUMER')");
        spanWindow(q, scope, 60_000L);
        if (sample > 1) {
            q.add(" AND cityHash64(trace_id) % ? = 0", sample);
        }
        q.add(") AS s ON c.trace_id = s.trace_id AND c.span_id = s.parent_span_id");
        eitherEndOn(q, hosts);
        q.add(narrowed ? " AND c.service != s.service" : " WHERE c.service != s.service");
        q.add(" GROUP BY caller, callee, via, via_port" + (narrowed ? ", caller_host, callee_host" : "") + " ORDER BY n_calls DESC LIMIT 500");
        return q.build(scope);
    }

    /**
     * The server port each caller used for some remote addresses (for calls nothing answered, such as connections that
     * were refused: the map matches them to the service the caller reaches on that port).
     */
    public ScopedSql apmPeerPorts(QueryScope scope, Collection<String> peers) {
        if (peers == null || peers.isEmpty() || peers.size() > 500) {
            throw new IllegalArgumentException("peers");
        }
        Q q = start("SELECT service, peer, any(attrs['server.port']) AS port FROM xp_spans", scope);
        q.add(" AND kind = 'CLIENT'");
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        StringBuilder ph = new StringBuilder();
        List<Object> ps = new ArrayList<>();
        for (String p : peers) {
            ph.append(ps.isEmpty() ? "?" : ", ?");
            ps.add(apmName(p, "address"));
        }
        q.add(" AND peer IN (" + ph + ") GROUP BY service, peer LIMIT 1000", ps.toArray());
        return q.build(scope);
    }

    /** A call's request in words: method and path (ids as {id}, no query string), or the span's name when it has no path. */
    // char(63) is '?': a literal question mark would be counted as a bound parameter.
    private static final String PEER_REQUEST_PATH = "if(url_path != '', url_path, if(startsWith(attrs['url.full'], '/'), "
            + "splitByChar(char(63), attrs['url.full'])[1], path(attrs['url.full'])))";
    private static final String PEER_REQUEST = "if(" + PEER_REQUEST_PATH + " != '', concat(if(http_method != '', concat(http_method, ' '), ''), "
            + "arrayStringConcat(arrayMap(x -> multiIf(match(x, '^[0-9]+$'), '{id}', match(x, '^[0-9a-fA-F-]{16,}$'), '{id}', "
            + "length(x) >= 6 AND match(x, '[0-9]') AND match(x, '[A-Za-z]'), '{id}', x), arraySlice(splitByChar('/', " + PEER_REQUEST_PATH
            + "), 1, 9)), '/')), name)";

    /**
     * What was called on some remote addresses, by caller and request: calls, failed, no response seen, the HTTP
     * statuses, latency, when last, and one example trace (a failed one if there is one).
     */
    public ScopedSql apmPeerCalls(QueryScope scope, Collection<String> peers) {
        return apmPeerCalls(scope, peers, null);
    }

    /** The remote calls, optionally limited to the selected caller on one map edge. */
    public ScopedSql apmPeerCalls(QueryScope scope, Collection<String> peers, String caller) {
        return apmPeerCalls(scope, peers, caller, false);
    }

    /**
     * As {@link #apmPeerCalls(QueryScope, Collection, String)}, with {@code byPeer} one row per address as well (an AWS
     * service's calls region by region). Each row also carries the latest failure's message (ex_msg: the exception's,
     * else the span status's; empty when the tracer saw none, as for a bare HTTP status).
     */
    public ScopedSql apmPeerCalls(QueryScope scope, Collection<String> peers, String caller, boolean byPeer) {
        if (peers == null || peers.isEmpty() || peers.size() > 50) {
            throw XamPulseException.invalid("Name between 1 and 50 addresses.");
        }
        Q q = start("SELECT service, " + (byPeer ? "peer, " : "") + PEER_REQUEST + " AS request, count() AS n_calls, countIf(status = 'ERROR') AS n_failed, "
                + "countIf(attrs['xp.outcome'] != '') AS n_noresp, arraySort(groupUniqArray(8)(http_status)) AS codes, "
                + "quantile(0.5)(duration_ns / 1e6) AS p50, quantile(0.95)(duration_ns / 1e6) AS p95, toUnixTimestamp64Milli(max(ts)) AS last_ms, "
                + "argMax(trace_id, (status = 'ERROR', ts)) AS ex_trace, toUnixTimestamp64Milli(argMax(ts, (status = 'ERROR', ts))) AS ex_ms, "
                + "max(status = 'ERROR') AS ex_failed, "
                + "substring(argMaxIf(if(exception_message != '', exception_message, status_message), ts, status = 'ERROR'), 1, 300) AS ex_msg FROM xp_spans", scope);
        q.add(" AND kind IN ('CLIENT', 'PRODUCER')");
        if (caller != null) {
            q.add(" AND service = ?", apmName(caller, "caller"));
        }
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        peerIn(q, peers);
        q.add(byPeer ? " GROUP BY service, peer, request ORDER BY n_failed DESC, n_calls DESC LIMIT 200"
                : " GROUP BY service, request ORDER BY n_calls DESC LIMIT 100");
        return q.build(scope);
    }

    /**
     * Endpoints and operations on one traced service-to-service connection. A client/producer span is joined to the
     * server/consumer span that names the work performed by the selected callee.
     */
    public ScopedSql apmServiceCalls(QueryScope scope, String caller, String callee) {
        // Narrowed to some hosts: the calls with either end on one of them, as the map counts the line between the two.
        List<String> hosts = scope.instanceIds();
        boolean narrowed = !hosts.isEmpty();
        Q q = start("SELECT s.name AS request, count() AS n_calls, countIf(s.status = 'ERROR') AS n_errors, "
                + "arraySort(groupUniqArray(8)(s.http_status)) AS codes, quantile(0.5)(s.duration_ns / 1e6) AS p50, "
                + "quantile(0.95)(s.duration_ns / 1e6) AS p95, toUnixTimestamp64Milli(max(s.ts)) AS last_ms, "
                + "argMax(s.trace_id, (s.status = 'ERROR', s.ts)) AS ex_trace, "
                + "toUnixTimestamp64Milli(argMax(s.ts, (s.status = 'ERROR', s.ts))) AS ex_ms, "
                + "max(s.status = 'ERROR') AS ex_failed FROM (SELECT trace_id, span_id" + (narrowed ? ", instance_id" : "") + " FROM xp_spans", scope);
        q.add(" AND service = ? AND kind IN ('CLIENT', 'PRODUCER')", apmName(caller, "caller"));
        spanWindow(q, scope, 0);
        StringBuilder ph = new StringBuilder();
        for (int i = 0; i < q.tenants.size(); i++) {
            ph.append(i == 0 ? "?" : ", ?");
        }
        q.add(") AS c INNER JOIN (SELECT trace_id, parent_span_id, name, status, http_status, duration_ns, ts" + (narrowed ? ", instance_id" : "")
                + " FROM xp_spans WHERE " + ScopedSql.TENANT_MARKER + ph + ")");
        q.params.addAll(q.tenants);
        q.add(" AND service = ? AND kind IN ('SERVER', 'CONSUMER')", apmName(callee, "callee"));
        spanWindow(q, scope, 60_000L);
        q.add(") AS s ON c.trace_id = s.trace_id AND c.span_id = s.parent_span_id");
        eitherEndOn(q, hosts);
        q.add(" GROUP BY request ORDER BY n_calls DESC LIMIT 100");
        return q.build(scope);
    }

    /** After a join of calls (c) to the spans that answered them (s): only those with either end on one of the hosts. */
    private static void eitherEndOn(Q q, List<String> hosts) {
        if (hosts.isEmpty()) {
            return;
        }
        if (hosts.size() > 500) {
            throw XamPulseException.invalid("Too many values for instance_id.");
        }
        String in = String.join(", ", java.util.Collections.nCopies(hosts.size(), "?"));
        q.add(" WHERE (c.instance_id IN (" + in + ") OR s.instance_id IN (" + in + "))");
        q.params.addAll(hosts);
        q.params.addAll(hosts);
    }

    /** A few request paths per remote address, to recognise a well-known API behind a bare IP. */
    public ScopedSql apmPeerSamples(QueryScope scope, Collection<String> peers) {
        if (peers == null || peers.isEmpty() || peers.size() > 500) {
            throw new IllegalArgumentException("peers");
        }
        Q q = start("SELECT peer, groupUniqArray(5)(" + PEER_REQUEST_PATH + ") AS paths FROM xp_spans", scope);
        q.add(" AND kind = 'CLIENT'");
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        peerIn(q, peers);
        q.add(" GROUP BY peer");
        return q.build(scope);
    }

    /**
     * How far before the range a DNS answer still names an address: a pooled HTTPS connection can outlive the one
     * lookup that opened it by days.
     */
    static final java.time.Duration DNS_LOOKBACK = java.time.Duration.ofDays(7);

    /**
     * The names each address was looked up as (DNS answers the agents saw), the most recently seen first, at most 3 an
     * address. Also how many hosts looked each one up.
     */
    public ScopedSql apmDnsNames(QueryScope scope, Collection<String> ips) {
        if (ips == null || ips.isEmpty() || ips.size() > 500) {
            throw new IllegalArgumentException("ips");
        }
        Q q = start("SELECT ip, name, toUnixTimestamp64Milli(max(last_seen)) AS seen_ms, uniqExact(instance_id) AS n_hosts FROM xp_dns_names", scope);
        dnsWindow(q, scope);
        inList(q, "ip", ips.stream().map(v -> apmName(v, "address")).toList());
        q.add(" GROUP BY ip, name ORDER BY ip, seen_ms DESC, name LIMIT 3 BY ip");
        return q.build(scope);
    }

    /** The addresses each name was looked up to, the most recently seen first, at most 20 a name. */
    public ScopedSql apmDnsAddresses(QueryScope scope, Collection<String> names) {
        if (names == null || names.isEmpty() || names.size() > 50) {
            throw new IllegalArgumentException("names");
        }
        Q q = start("SELECT name, ip, toUnixTimestamp64Milli(max(last_seen)) AS seen_ms FROM xp_dns_names", scope);
        dnsWindow(q, scope);
        inList(q, "name", names.stream().map(v -> apmName(v, "name")).toList());
        q.add(" GROUP BY name, ip ORDER BY name, seen_ms DESC, ip LIMIT 20 BY name");
        return q.build(scope);
    }

    private static void dnsWindow(Q q, QueryScope scope) {
        q.add(" AND last_seen >= fromUnixTimestamp64Milli(?) AND last_seen < fromUnixTimestamp64Milli(?)",
                scope.from().minus(DNS_LOOKBACK).toEpochMilli(), scope.to().plus(java.time.Duration.ofMinutes(10)).toEpochMilli());
    }

    private static void peerIn(Q q, Collection<String> peers) {
        StringBuilder ph = new StringBuilder();
        List<Object> ps = new ArrayList<>();
        for (String p : peers) {
            ph.append(ps.isEmpty() ? "?" : ", ?");
            ps.add(apmName(p, "address"));
        }
        q.add(" AND peer IN (" + ph + ")", ps.toArray());
    }

    /** Entry spans matching a search, one per trace: the slowest or the most recent. */
    public ScopedSql traceSearch(QueryScope scope, TraceFilter f, TraceSort sort, int limit) {
        Q q = start("SELECT trace_id, span_id, toUnixTimestamp64Micro(ts) AS ts_us, service, name, duration_ns, status, http_status, "
                + "instance_id, container_id, exception_type FROM xp_spans", scope);
        q.add(" AND entry = 1");
        spanWindow(q, scope, 0);
        inList(q, "instance_id", scope.instanceIds());
        if (f != null) {
            if (f.service() != null) {
                q.add(" AND service = ?", apmName(f.service(), "service"));
            }
            if (f.operation() != null) {
                q.add(" AND name = ?", apmName(f.operation(), "operation"));
            }
            if (f.errorsOnly()) {
                q.add(" AND status = 'ERROR'");
            }
            if (f.minDurationMs() != null && f.minDurationMs() > 0) {
                q.add(" AND duration_ns >= ?", f.minDurationMs() * 1_000_000L);
            }
            if (f.instanceId() != null) {
                if (!INSTANCE.matcher(f.instanceId()).matches()) {
                    throw XamPulseException.invalid("Invalid instance.");
                }
                q.add(" AND instance_id = ?", f.instanceId());
            }
        }
        // A request held open by design (SockJS polling, a WebSocket) is the slowest by construction and says nothing.
        q.add(sort == TraceSort.RECENT ? " ORDER BY ts DESC" : " AND held = 0 ORDER BY duration_ns DESC");
        q.add(" LIMIT 1 BY trace_id LIMIT ?", Math.max(1, Math.min(limit, 200)));
        return q.build(scope);
    }

    /** How many spans and services each listed trace has. */
    public ScopedSql traceSummaries(QueryScope scope, Collection<String> traceIds) {
        if (traceIds == null || traceIds.isEmpty() || traceIds.size() > 200) {
            throw new IllegalArgumentException("trace ids");
        }
        Q q = start("SELECT trace_id, count() AS n_spans, uniqExact(service) AS n_services FROM xp_spans", scope);
        spanWindow(q, scope, 0);
        StringBuilder ph = new StringBuilder();
        List<Object> ps = new ArrayList<>();
        for (String id : traceIds) {
            if (!isTraceId(id)) {
                throw XamPulseException.invalid("Invalid trace id.");
            }
            ph.append(ps.isEmpty() ? "?" : ", ?");
            ps.add(id);
        }
        q.add(" AND trace_id IN (" + ph + ") GROUP BY trace_id", ps.toArray());
        return q.build(scope);
    }

    /** Every span of one trace in the window, in start order (one over the limit, to tell a cut trace). */
    public ScopedSql trace(QueryScope scope, String traceId) {
        if (!isTraceId(traceId)) {
            throw XamPulseException.invalid("Invalid trace id.");
        }
        Q q = start("SELECT " + SPAN_COLUMNS + " FROM xp_spans", scope);
        spanWindow(q, scope, 0);
        q.add(" AND trace_id = ? ORDER BY ts LIMIT ?", traceId, TRACE_SPAN_LIMIT + 1);
        return q.build(scope);
    }

    // ---- APM per container: raw spans (the per-minute rollup has no container) ----

    /** Operations listed per container, busiest by time first. */
    public static final int CONTAINER_OPERATIONS = 10;

    /**
     * One container's requests and jobs per step: the entry spans that started in it (not held open by design, not a
     * loopback health check, as on the APM pages), their errors and p95 in milliseconds. Columns {@code t, n_calls,
     * n_errors, p95}. The step is a whole number of seconds written into the SQL; every other value is bound.
     */
    public ScopedSql containerRequestSeries(QueryScope scope, String instanceId, Collection<String> containerIds, int stepSec) {
        if (stepSec <= 0) {
            throw new IllegalArgumentException("step " + stepSec);
        }
        Q q = start("SELECT intDiv(toUnixTimestamp(ts), " + stepSec + ") * " + stepSec + " AS t, count() AS n_calls, "
                + "countIf(status = 'ERROR') AS n_errors, quantileTDigest(0.95)(duration_ns / 1e6) AS p95 FROM xp_spans", scope);
        containerSpans(q, scope, instanceId, containerIds);
        q.add(" GROUP BY t ORDER BY t");
        return q.build(scope);
    }

    /**
     * The same requests per service, and (service '') all of them together: {@code service, n_calls, n_errors, t_ms,
     * p50, p95, p99}. A real service is never named '' (spans without one are 'unknown_service').
     */
    public ScopedSql containerRequestServices(QueryScope scope, String instanceId, Collection<String> containerIds) {
        Q q = start("SELECT service, count() AS n_calls, countIf(status = 'ERROR') AS n_errors, sum(duration_ns) / 1e6 AS t_ms, "
                + "quantilesTDigest(0.5, 0.95, 0.99)(duration_ns / 1e6)[1] AS p50, quantilesTDigest(0.5, 0.95, 0.99)(duration_ns / 1e6)[2] AS p95, "
                + "quantilesTDigest(0.5, 0.95, 0.99)(duration_ns / 1e6)[3] AS p99 FROM xp_spans", scope);
        containerSpans(q, scope, instanceId, containerIds);
        q.add(" GROUP BY service WITH ROLLUP ORDER BY n_calls DESC LIMIT 51");
        return q.build(scope);
    }

    /** Its {@link #CONTAINER_OPERATIONS} busiest operations by time: {@code service, name, n_calls, n_errors, t_ms, p95}. */
    public ScopedSql containerRequestOperations(QueryScope scope, String instanceId, Collection<String> containerIds) {
        Q q = start("SELECT service, name, count() AS n_calls, countIf(status = 'ERROR') AS n_errors, sum(duration_ns) / 1e6 AS t_ms, "
                + "quantileTDigest(0.95)(duration_ns / 1e6) AS p95 FROM xp_spans", scope);
        containerSpans(q, scope, instanceId, containerIds);
        q.add(" GROUP BY service, name ORDER BY t_ms DESC, n_calls DESC, service, name LIMIT " + CONTAINER_OPERATIONS);
        return q.build(scope);
    }

    /**
     * One host's requests in the range by whether their spans name a container: {@code tagged, untagged}. Tells "this
     * container served none" from "this host's tracer does not say which container served a request".
     */
    public ScopedSql hostRequestContainers(QueryScope scope, String instanceId) {
        requireInstance(instanceId);
        Q q = start("SELECT countIf(container_id != '') AS tagged, countIf(container_id = '') AS untagged FROM xp_spans", scope);
        q.add(" AND entry = 1 AND held = 0");
        spanWindow(q, scope, 0);
        q.add(" AND instance_id = ?", instanceId);
        return q.build(scope);
    }

    /**
     * Entry spans of one container on one host in the range. A span's container id is matched on its first 12
     * characters (Docker's short id), so a tracer that sends the short form matches as well as one that sends the full.
     */
    private static void containerSpans(Q q, QueryScope scope, String instanceId, Collection<String> containerIds) {
        requireInstance(instanceId);
        List<String> shortIds = new ArrayList<>();
        for (String id : containerIds == null ? List.<String>of() : containerIds) {
            if (id == null || !CONTAINER_ID.matcher(id).matches()) {
                throw XamPulseException.invalid("Invalid container.");
            }
            if (!shortIds.contains(id.substring(0, 12))) {
                shortIds.add(id.substring(0, 12));
            }
        }
        if (shortIds.isEmpty()) {
            throw new IllegalArgumentException("container ids required");
        }
        q.add(" AND entry = 1 AND held = 0");
        spanWindow(q, scope, 0);
        q.add(" AND instance_id = ?", instanceId);
        inList(q, "substring(container_id, 1, 12)", shortIds);
    }

    private static void requireInstance(String instanceId) {
        if (instanceId == null || instanceId.isEmpty() || !INSTANCE.matcher(instanceId).matches()) {
            throw XamPulseException.invalid("Invalid instance.");
        }
    }

    /** Per minute, the requests and jobs that started on one host, by service and operation (Explain the peak). */
    public ScopedSql apmHostOperations(QueryScope scope, String instanceId, long fromSec, long toSec) {
        if (instanceId == null || !INSTANCE.matcher(instanceId).matches()) {
            throw XamPulseException.invalid("Invalid instance.");
        }
        Q q = start("SELECT service, name, toUnixTimestamp(minute) AS m, sum(calls) AS n_calls, sum(time_ms) AS t_ms FROM xp_span_stats_1m", scope);
        q.add(" AND entry = 1 AND held = 0 AND instance_id = ? AND minute >= toDateTime(?, 'UTC') AND minute < toDateTime(?, 'UTC')", instanceId, fromSec, toSec);
        q.add(" GROUP BY service, name, m");
        return q.build(scope);
    }

    private static Q start(String selectFrom, QueryScope scope) {
        List<Long> ids = scope.accountIds();
        StringBuilder ph = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            ph.append(i == 0 ? "?" : ", ?");
        }
        return new Q(selectFrom + " WHERE " + ScopedSql.TENANT_MARKER + ph + ")", new ArrayList<>(ids), ids);
    }

    private static void logWhere(Q q, QueryScope scope, FilterAst filter) {
        q.add(" AND ts >= fromUnixTimestamp64Milli(?) AND ts < fromUnixTimestamp64Milli(?)",
                scope.from().toEpochMilli(), scope.to().toEpochMilli());
        inList(q, "region", scope.regions());
        inList(q, "instance_id", scope.instanceIds());
        inList(q, "service", scope.services());
        inList(q, "container_id", scope.containers());
        if (filter != null && !(filter instanceof FilterAst.MatchAll)) {
            q.add(" AND ");
            compile(q, filter);
        }
    }

    private static void inList(Q q, String column, Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        if (values.size() > 500) {
            throw XamPulseException.invalid("Too many values for " + column + ".");
        }
        StringBuilder ph = new StringBuilder();
        List<Object> ps = new ArrayList<>();
        for (String v : values) {
            ph.append(ps.isEmpty() ? "?" : ", ?");
            ps.add(v);
        }
        q.add(" AND " + column + " IN (" + ph + ")", ps.toArray());
    }

    private static void hashIn(Q q, Collection<String> hashes) {
        if (hashes == null || hashes.isEmpty()) {
            throw new IllegalArgumentException("hashes required");
        }
        StringBuilder ph = new StringBuilder();
        List<Object> ps = new ArrayList<>();
        for (String h : hashes) {
            requireHash(h);
            ph.append(ps.isEmpty() ? "toUInt64(?)" : ", toUInt64(?)");
            ps.add(h);
        }
        q.add(" AND tpl_hash IN (" + ph + ")", ps.toArray());
    }

    private static void requireHash(String h) {
        if (h == null || !DIGITS.matcher(h).matches()) {
            throw XamPulseException.invalid("Invalid log reference.");
        }
    }

    private static void compile(Q q, FilterAst node) {
        switch (node) {
            case FilterAst.MatchAll m -> q.add("1");
            case FilterAst.Text t -> q.add("positionCaseInsensitive(body, ?) > 0", t.value());
            case FilterAst.Not n -> {
                q.add("NOT (");
                compile(q, n.child());
                q.add(")");
            }
            case FilterAst.And a -> join(q, a.children(), " AND ");
            case FilterAst.Or o -> join(q, o.children(), " OR ");
            case FilterAst.Field f -> compileField(q, f);
        }
    }

    private static void join(Q q, List<FilterAst> children, String op) {
        q.add("(");
        for (int i = 0; i < children.size(); i++) {
            if (i > 0) {
                q.add(op);
            }
            compile(q, children.get(i));
        }
        q.add(")");
    }

    private static void compileField(Q q, FilterAst.Field f) {
        if (f.field() == LogField.SEVERITY) {
            if (!"=".equals(f.cmp())) {
                int level = XpSeverity.valueOf(f.values().get(0)).ordinal() + 1;
                q.add("toUInt8(severity) " + f.cmp() + " ?", level);
                return;
            }
            q.add("(");
            for (int i = 0; i < f.values().size(); i++) {
                q.add((i > 0 ? " OR " : "") + "severity = ?", f.values().get(i));
            }
            q.add(")");
            return;
        }
        q.add("(");
        for (int i = 0; i < f.values().size(); i++) {
            String v = f.values().get(i);
            String sep = i > 0 ? " OR " : "";
            if (f.field() == LogField.CONTAINER) {
                // An id (full or the 12-character short form) matches by prefix; anything else is a container name.
                if (CONTAINER_ID.matcher(v).matches()) {
                    q.add(sep + "startsWith(container_id, ?)", v);
                } else {
                    // The ids the container metrics give that name (last 30 days); every value is a parameter.
                    StringBuilder tenants = new StringBuilder();
                    for (int t = 0; t < q.tenants.size(); t++) {
                        tenants.append(t == 0 ? "?" : ", ?");
                    }
                    q.add(sep + "container_id IN (SELECT substring(arrayFirst(x -> startsWith(x, ?), splitByChar(?, labels_key)), ?) FROM xp_metrics_1h WHERE "
                            + "tenant_id IN (" + tenants + ")", "container.id=", ",", "container.id=".length() + 1);
                    q.params.addAll(q.tenants);
                    if (v.contains("*")) {
                        q.add(" AND metric = ? AND ts >= now() - INTERVAL 30 DAY AND arrayExists(x -> x LIKE ?, splitByChar(?, labels_key)))",
                                CONTAINER_METRIC, "container.name=" + likePattern(v), ",");
                    } else {
                        q.add(" AND metric = ? AND ts >= now() - INTERVAL 30 DAY AND has(splitByChar(?, labels_key), ?))",
                                CONTAINER_METRIC, ",", "container.name=" + v);
                    }
                }
            } else if (f.field() == LogField.ATTR) {
                if (v.contains("*")) {
                    q.add(sep + "attrs[?] LIKE ?", f.attrKey(), likePattern(v));
                } else {
                    q.add(sep + "attrs[?] = ?", f.attrKey(), v);
                }
            } else if (v.contains("*")) {
                q.add(sep + f.field().column() + " LIKE ?", likePattern(v));
            } else {
                q.add(sep + f.field().column() + " = ?", v);
            }
        }
        q.add(")");
    }

    /** Escapes LIKE metacharacters, then turns the DSL wildcard {@code *} into {@code %}. */
    static String likePattern(String v) {
        return v.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_").replace("*", "%");
    }

    private static String escapeRegex(String s) {
        return s.replaceAll("([\\\\.\\[\\]{}()*+?^$|])", "\\\\$1");
    }

    private static String groupExpr(String g) {
        if ("instance_id".equals(g)) {
            return "instance_id";
        }
        if (!SAFE_KEY.matcher(g).matches()) {
            throw XamPulseException.invalid("Invalid group-by key.");
        }
        return "substring(arrayFirst(x -> startsWith(x, '" + g + "='), splitByChar(',', labels_key)), "
                + (g.length() + 2) + ")";
    }

    /** Aggregations that merge rollup states directly. "rate" is not one: it needs per-series ordering (see above). */
    private static String aggExpr(String agg) {
        return switch (agg.toLowerCase(Locale.ROOT)) {
            case "avg" -> "avgMerge(avg_state)";
            case "min" -> "minMerge(min_state)";
            case "max" -> "maxMerge(max_state)";
            case "sum" -> "sumMerge(sum_state)";
            case "p50" -> "quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[1]";
            case "p95" -> "quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[2]";
            case "p99" -> "quantilesTDigestMerge(0.5, 0.95, 0.99)(q_state)[3]";
            case "last" -> "argMaxMerge(last_state)";
            default -> throw new IllegalArgumentException("Unsupported aggregation");
        };
    }

    private static int clampLimit(int limit) {
        return Math.max(1, Math.min(limit, 1000));
    }

    /** Statement accumulator. Every placeholder is added together with its value, in order. */
    private static final class Q {
        private final StringBuilder sql;
        private final List<Object> params;
        private final List<Long> tenants;

        Q(String head, List<Object> initialParams, long tenant) {
            this(head, initialParams, List.of(tenant));
        }

        Q(String head, List<?> initialParams, List<Long> tenants) {
            this.sql = new StringBuilder(head);
            this.params = new ArrayList<>(initialParams);
            this.tenants = tenants;
        }

        void add(String text, Object... ps) {
            sql.append(text);
            for (Object p : ps) {
                params.add(p);
            }
        }

        ScopedSql build(QueryScope scope) {
            return new ScopedSql(sql.toString(), params, scope.accountIds());
        }

        ScopedSql buildFor(List<Long> ids) {
            return new ScopedSql(sql.toString(), params, ids);
        }
    }
}
