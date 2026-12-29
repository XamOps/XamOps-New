package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudSecurityFinding;
import com.xammer.cloud.repository.CloudSecurityFindingRepository;
import com.xammer.cloud.xampulse.domain.XpIncident;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Read model of the security findings behind a SECURITY incident, for XamAI tools and the incident page.
 *
 * <p>Reads only the incident's own {@code cloudAccountId} and re-filters every row by it. Rows are plain maps
 * (keys: id, source, severity, title, resource, region, eventTime, remediation, principal, sourceIp, status; a key
 * whose value is null is left out). Finding text is provider- or attacker-written: callers treat it as data.
 */
@Service("xpSecurityIncidentFindings")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class SecurityIncidentFindings {

    static final int TITLE_MAX = 200;
    static final int REMEDIATION_MAX = 500;
    /** {@code IN ()} is not valid SQL: an empty collection is replaced by a value no row has. */
    private static final List<String> NONE = List.of("");

    /** What a SECURITY incident's summary names: its finding rows, principals, resources and hosts. */
    public record SummaryIds(Set<Long> findingIds, Set<String> principals, Set<String> resourceKeys,
                             Set<String> instanceIds) {
        public boolean isEmpty() {
            return findingIds.isEmpty() && principals.isEmpty() && resourceKeys.isEmpty() && instanceIds.isEmpty();
        }
    }

    private final CloudSecurityFindingRepository findings;
    private final ObjectMapper mapper;

    public SecurityIncidentFindings(CloudSecurityFindingRepository findings,
                                    @Qualifier("objectMapper") ObjectMapper mapper) {
        this.findings = findings;
        this.mapper = mapper;
    }

    /** The finding rows linked to the incident (its summary's findingIds), newest first, at most {@code max}. */
    public List<Map<String, Object>> linked(XpIncident incident, int max) {
        return linkedRows(incident, max).stream().map(SecurityIncidentFindings::row).toList();
    }

    /**
     * Other ACTIVE findings of the incident's account seen since {@code since} on the incident's resources, hosts or
     * principals, newest first, at most {@code max}; rows already linked are left out.
     */
    public List<Map<String, Object>> related(XpIncident incident, Instant since, int max) {
        if (incident == null || incident.getCloudAccountId() == null || max <= 0 || since == null) {
            return List.of();
        }
        Long accountId = incident.getCloudAccountId();
        SummaryIds ids = summaryIds(incident);
        if (ids.principals().isEmpty() && ids.resourceKeys().isEmpty() && ids.instanceIds().isEmpty()) {
            return List.of();
        }
        List<CloudSecurityFinding> rows = findings.findRelatedActive(accountId, since, orNone(ids.resourceKeys()),
                orNone(ids.instanceIds()), orNone(ids.principals()), PageRequest.of(0, max));
        List<Map<String, Object>> out = new ArrayList<>();
        for (CloudSecurityFinding f : rows == null ? List.<CloudSecurityFinding>of() : rows) {
            if (accountId.equals(f.getCloudAccountId()) && !ids.findingIds().contains(f.getId()) && out.size() < max) {
                out.add(row(f));
            }
        }
        return out;
    }

    /** The linked finding entities of one incident, scoped by its account, newest first. */
    List<CloudSecurityFinding> linkedRows(XpIncident incident, int max) {
        if (incident == null || incident.getCloudAccountId() == null || max <= 0) {
            return List.of();
        }
        Long accountId = incident.getCloudAccountId();
        Set<Long> ids = summaryIds(incident).findingIds();
        if (ids.isEmpty()) {
            return List.of();
        }
        List<CloudSecurityFinding> rows = findings.findByCloudAccountIdAndIdIn(accountId, ids);
        return (rows == null ? List.<CloudSecurityFinding>of() : rows).stream()
                .filter(f -> accountId.equals(f.getCloudAccountId()))
                .sorted(Comparator.comparing(CloudSecurityFinding::getLastSeenAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(max)
                .toList();
    }

    /** Reads findingIds, principals, resourceKeys and instanceIds from the incident's summary_json; empty sets when absent. */
    public SummaryIds summaryIds(XpIncident incident) {
        Set<Long> findingIds = new LinkedHashSet<>();
        Set<String> principals = new LinkedHashSet<>();
        Set<String> resourceKeys = new LinkedHashSet<>();
        Set<String> instanceIds = new LinkedHashSet<>();
        String json = incident == null ? null : incident.getSummaryJson();
        if (json != null && !json.isBlank()) {
            try {
                JsonNode root = mapper.readTree(json);
                for (JsonNode n : root.path("findingIds")) {
                    if (n.canConvertToLong()) {
                        findingIds.add(n.asLong());
                    }
                }
                strings(root.path("principals"), principals);
                strings(root.path("resourceKeys"), resourceKeys);
                strings(root.path("instanceIds"), instanceIds);
            } catch (Exception e) {
                // An unreadable summary names nothing.
            }
        }
        return new SummaryIds(findingIds, principals, resourceKeys, instanceIds);
    }

    /**
     * Display names of the finding sources (GuardDuty, Security Hub, AWS Config, XamOps detector, XamOps host
     * rules) that ever produced a row for this account, in that order. A source missing here has never reported: it may be off.
     */
    public List<String> sourcesSeen(Long cloudAccountId) {
        List<String> out = new ArrayList<>();
        if (cloudAccountId == null) {
            return out;
        }
        for (String source : List.of(CloudSecurityFinding.SOURCE_GUARDDUTY, CloudSecurityFinding.SOURCE_SECURITY_HUB,
                CloudSecurityFinding.SOURCE_CONFIG, CloudSecurityFinding.SOURCE_XAMOPS_DETECTOR,
                CloudSecurityFinding.SOURCE_XAMOPS_HOST)) {
            if (findings.existsByCloudAccountIdAndSource(cloudAccountId, source)) {
                out.add(sourceLabel(source));
            }
        }
        return out;
    }

    /** Display name of a finding source. */
    public static String sourceLabel(String source) {
        if (source == null) {
            return "Security";
        }
        return switch (source) {
            case CloudSecurityFinding.SOURCE_GUARDDUTY -> "GuardDuty";
            case CloudSecurityFinding.SOURCE_SECURITY_HUB -> "Security Hub";
            case CloudSecurityFinding.SOURCE_CONFIG -> "AWS Config";
            case CloudSecurityFinding.SOURCE_XAMOPS_DETECTOR -> "XamOps detector";
            case CloudSecurityFinding.SOURCE_XAMOPS_HOST -> "XamOps host rules";
            default -> source;
        };
    }

    static Map<String, Object> row(CloudSecurityFinding f) {
        Map<String, Object> m = new LinkedHashMap<>();
        put(m, "id", f.getId());
        put(m, "source", sourceLabel(f.getSource()));
        put(m, "severity", f.getSeverity());
        put(m, "title", clip(f.getTitle(), TITLE_MAX));
        put(m, "resource", f.getResourceArn());
        put(m, "region", f.getRegion());
        put(m, "eventTime", f.getEventTime() == null ? null : f.getEventTime().toString());
        put(m, "remediation", clip(f.getRemediation(), REMEDIATION_MAX));
        put(m, "principal", f.getPrincipal());
        put(m, "sourceIp", f.getSourceIp());
        put(m, "status", f.getStatus());
        return m;
    }

    private static void put(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value);
        }
    }

    private static void strings(JsonNode array, Set<String> into) {
        for (JsonNode n : array) {
            if (n.isTextual() && !n.asText().isBlank()) {
                into.add(n.asText());
            }
        }
    }

    private static Collection<String> orNone(Set<String> values) {
        return values.isEmpty() ? NONE : values;
    }

    static String clip(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }
}
