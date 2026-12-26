package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.FilterAst;
import com.xammer.cloud.xampulse.service.query.FilterDslParser;
import com.xammer.cloud.xampulse.service.query.MetricSpec;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
/**
 * The sentences an application alert adds about its host when it opens an incident: the server is still up (with its
 * CPU busy), and the last error log line from that host since shortly before the problem started. Each part is read
 * on its own; one that cannot be read is left out.
 */
@Service("xpAppAlertContext")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class AppAlertContext {
    private static final Logger log = LoggerFactory.getLogger(AppAlertContext.class);
    static final Duration CPU_WINDOW = Duration.ofMinutes(5);
    /** How far before the start the last error line may be. */
    static final Duration LOG_BEFORE = Duration.ofMinutes(10);
    static final int MAX_LINE = 200;
    private static final FilterAst ERRORS = FilterDslParser.parse("severity:>=error");
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    public AppAlertContext(ClickHouseExecutor executor) {
        this.executor = executor;
    }
    /**
     * " The server is still up and reporting (CPU 12% busy). Last error log line: \"...\"." for one host of one account;
     * {@code around} is when the problem started. Empty when nothing could be read.
     */
    public String hostAndLog(Long accountId, String instanceId, Instant around, Instant now, boolean withLog) {
        if (accountId == null || instanceId == null || instanceId.isBlank() || now == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        try {
            out.append(host(accountId, instanceId, now));
        } catch (RuntimeException e) {
            log.warn("XamPulse alert host context failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        if (withLog) {
            try {
                out.append(lastError(accountId, instanceId, around, now));
            } catch (RuntimeException e) {
                log.warn("XamPulse alert log context failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        return out.toString();
    }
    private String host(Long accountId, String instanceId, Instant now) {
        QueryScope scope = new QueryScope(List.of(accountId), now.minus(CPU_WINDOW), now, List.of(), List.of(instanceId), List.of(), List.of());
        Double idle = null;
        for (Map<String, Object> r : executor.query(builder.alertMetric(scope, new MetricSpec("system.cpu.utilization", "avg", List.of(),
                List.of(new MetricSpec.LabelFilter("state", "=", "idle")))))) {
            if (instanceId.equals(Rows.s(r, "g0"))) {
                idle = Rows.dOrNull(r, "v");
            }
        }
        if (idle == null) {
            return " The server is still up and reporting.";
        }
        long busy = Math.round(Math.max(0, Math.min(1, 1.0 - idle)) * 100.0);
        return String.format(Locale.ROOT, " The server is still up and reporting (CPU %d%% busy).", busy);
    }
    private String lastError(Long accountId, String instanceId, Instant around, Instant now) {
        Instant start = around == null || around.isAfter(now.minus(Duration.ofMinutes(1))) ? now.minus(Duration.ofMinutes(1)) : around;
        QueryScope scope = new QueryScope(List.of(accountId), start.minus(LOG_BEFORE), now, List.of(), List.of(instanceId), List.of(), List.of());
        List<Map<String, Object>> rows = executor.query(builder.search(scope, ERRORS, true, 1, null));
        if (rows.isEmpty()) {
            return "";
        }
        String line = firstLine(Rows.logRow(rows.get(0)).body());
        return line.isEmpty() ? "" : " Last error log line: \"" + line + "\".";
    }
    /** The first non-blank line of a log body, trimmed, at most 200 characters. */
    static String firstLine(String body) {
        if (body == null) {
            return "";
        }
        String line = body.lines().map(String::trim).filter(l -> !l.isEmpty()).findFirst().orElse("");
        return line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line;
    }
}
