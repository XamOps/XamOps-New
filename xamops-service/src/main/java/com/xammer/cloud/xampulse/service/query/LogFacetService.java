package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.*;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Value counts for whitelisted fields (and attribute keys): the top N, or every value when the request asks for all. */
@Service("xpLogFacetService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class LogFacetService {

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public LogFacetService(QueryScopeFactory scopes, ClickHouseExecutor executor) {
        this.scopes = scopes;
        this.executor = executor;
    }

    /** Optional: names the Docker container of each line (log lines carry only its id). */
    private ContainerNameService containerNames;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setContainerNames(ContainerNameService containerNames) {
        this.containerNames = containerNames;
    }

    public XpLogFacetsResponse facets(ClientUserDetails user, XpLogFacetsRequest req) {
        QueryScope scope = scopes.build(user, req.scope());
        FilterAst filter = FilterDslParser.parse(req.query());
        int topN = req.topN() == null ? 10 : req.topN();
        List<XpFacet> facets = new ArrayList<>();
        for (String name : req.fields()) {
            LogField field;
            String attrKey = null;
            if (name != null && name.startsWith("attr.")) {
                field = LogField.ATTR;
                attrKey = name.substring(5);
            } else {
                field = LogField.fromName(name == null ? "" : name)
                        .orElseThrow(() -> XamPulseException.badFilter("Cannot facet on that field."));
            }
            final LogField f = field;
            final String key = attrKey;
            Map<String, Long> totals = new LinkedHashMap<>();
            // "all" lists every value of the fields bounded by the estate; trace ids and attributes keep the top N.
            final boolean every = Boolean.TRUE.equals(req.all()) && TenantScopedQueryBuilder.listsAllValues(f);
            // Containers are counted by id, then shown by name (several ids can share one, after a redeploy), so a
            // click filters by name; the query asks for more ids than shown for that merge.
            int fetch = f == LogField.CONTAINER ? Math.min(50, topN * 3) : topN;
            for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope,
                    s -> every ? builder.facetAll(s, filter, f) : builder.facet(s, filter, f, key, fetch))) {
                for (Map<String, Object> r : tr.rows()) {
                    String v = Rows.s(r, "v");
                    if (f == LogField.CONTAINER) {
                        v = containerNames == null ? v.substring(0, Math.min(12, v.length())) : containerNames.label(tr.tenantId(), v);
                    }
                    totals.merge(v, Rows.l(r, "c"), Long::sum);
                }
            }
            List<XpFacetValue> values = totals.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(every ? Long.MAX_VALUE : topN)
                    .map(e -> new XpFacetValue(e.getKey(), e.getValue()))
                    .toList();
            facets.add(new XpFacet(name, values));
        }
        // Counts come from a full aggregation (not a sample), so approx is false.
        return new XpLogFacetsResponse(false, facets);
    }
}
