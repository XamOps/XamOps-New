package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpLogRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Docker container names for log lines, which carry only the container's id. The names come from the container metrics
 * the agent already sends (docker_stats labels, last 30 days), per tenant, cached for a minute. A container the
 * metrics never named keeps its short id: never a guess.
 */
@Service("xpContainerNameService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ContainerNameService {

    private static final Logger log = LoggerFactory.getLogger(ContainerNameService.class);
    static final Duration TTL = Duration.ofMinutes(1);

    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(Map<String, String> names, Instant at) {}

    public ContainerNameService(ClickHouseExecutor executor) {
        this.executor = executor;
    }

    /** Container id to name for one tenant; empty when the metrics cannot be read. */
    public Map<String, String> names(long tenantId) {
        Instant now = Instant.now();
        Cached c = cache.get(tenantId);
        if (c != null && c.at().plus(TTL).isAfter(now)) {
            return c.names();
        }
        Map<String, String> out = new HashMap<>();
        try {
            QueryScope scope = QueryScope.of(List.of(tenantId), now.minus(Duration.ofDays(30)), now);
            for (Map<String, Object> r : executor.query(builder.containerNames(scope))) {
                out.put(Rows.s(r, "cid"), Rows.s(r, "cname"));
            }
        } catch (RuntimeException e) {
            log.warn("XamPulse container names unavailable for tenant {}: {}", tenantId, e.getClass().getSimpleName());
            return c == null ? Map.of() : c.names();
        }
        Map<String, String> names = Map.copyOf(out);
        cache.put(tenantId, new Cached(names, now));
        return names;
    }

    /** The container's name, else its 12-character short id; null for a line not from a container. */
    public String label(long tenantId, String containerId) {
        if (containerId == null || containerId.isBlank()) {
            return null;
        }
        String n = names(tenantId).get(containerId);
        return n != null ? n : containerId.substring(0, Math.min(12, containerId.length()));
    }

    /** The row with its container's name, when the metrics name it. */
    public XpLogRow enrich(XpLogRow r) {
        if (r == null || r.containerId() == null || r.container() != null || r.accountId() == null) {
            return r;
        }
        String n = names(r.accountId()).get(r.containerId());
        return n == null ? r : new XpLogRow(r.id(), r.ts(), r.accountId(), r.region(), r.instanceId(), r.service(), r.source(), r.severity(),
                r.body(), r.attrs(), r.traceId(), r.containerId(), n);
    }

    public List<XpLogRow> enrich(List<XpLogRow> rows) {
        return rows.stream().map(this::enrich).toList();
    }
}
