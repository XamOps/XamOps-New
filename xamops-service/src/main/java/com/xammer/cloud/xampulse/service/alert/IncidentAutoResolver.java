package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAlertState;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAlertRuleRepository;
import com.xammer.cloud.xampulse.repository.XpAlertStateRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Resolves an unresolved incident (open, acknowledged or snoozed) once every alert condition in it has recovered and
 * stayed clear for the hold time ({@code xampulse.incidents.auto-resolve.hold}, 15 min). Run by the per-minute alert
 * evaluator, so it follows its scheduling switch and leader lease.
 *
 * <ul>
 *   <li>Rule incident: each of its rules on each of its hosts, from that rule's alert states. OK or RESOLVED since at
 *       least the hold is clear; FIRING, PENDING and ERROR (unknown) are not.</li>
 *   <li>Predefined incident: each of its condition keys on its resources, from {@code recovered_at}, which the
 *       predefined evaluator sets on fresh health evidence and clears on every new breach.</li>
 *   <li>An incident with a condition that has no evidence (a deleted rule, no state row, a stopped container that aged
 *       out of the scan) is left for a person.</li>
 * </ul>
 * Nothing is sent: no email, no channel message, no event that starts a XamAI investigation.
 */
@Service("xpIncidentAutoResolver")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class IncidentAutoResolver {

    private static final Logger log = LoggerFactory.getLogger(IncidentAutoResolver.class);
    /** A container_down condition counts as back only while its stop would still be reported if it were still down. */
    static final Duration CONTAINER_RETURN_WINDOW = Duration.ofMinutes(10);
    static final Duration DEFAULT_HOLD = Duration.ofMinutes(15);

    /** Threshold, anomaly, forecast and heartbeat keys: clear on an explicit healthy observation. */
    private final Set<String> metricKeys;
    /** Port, service, request, log and security keys: clear when their detector judges the resource healthy. */
    private final Set<String> applicationKeys;
    /** Condition-less keys read by PredefinedHostSignals: no hit after a successful read, on a live host, means clear. */
    private final Set<String> hostSignalKeys;

    private final XpAccountConfigRepository configs;
    private final XpIncidentRepository incidentRepo;
    private final XpAlertRuleRepository rules;
    private final XpAlertStateRepository alertStates;
    private final XpPredefinedAlertStateRepository predefinedStates;
    private final IncidentService incidents;
    private final boolean enabled;
    private final Duration hold;
    /** Optional: the live security findings a SECURITY incident links to. Without it SECURITY incidents stay open. */
    private com.xammer.cloud.repository.CloudSecurityFindingRepository findings;
    static final String SECURITY_TEXT = "Auto-resolved: every linked security finding was resolved or suppressed at the source";
    public IncidentAutoResolver(XpAccountConfigRepository configs, XpIncidentRepository incidentRepo,
                                XpAlertRuleRepository rules, XpAlertStateRepository alertStates,
                                XpPredefinedAlertStateRepository predefinedStates, IncidentService incidents,
                                PredefinedAlertCatalog catalog,
                                @Value("${xampulse.incidents.auto-resolve.enabled:true}") boolean enabled,
                                @Value("${xampulse.incidents.auto-resolve.hold:15m}") String hold) {
        this.configs = configs;
        this.incidentRepo = incidentRepo;
        this.rules = rules;
        this.alertStates = alertStates;
        this.predefinedStates = predefinedStates;
        this.incidents = incidents;
        this.enabled = enabled;
        this.hold = IncidentCorrelator.duration(hold, DEFAULT_HOLD);
        this.metricKeys = keys(catalog.metricDefinitions());
        this.applicationKeys = keys(java.util.stream.Stream.concat(catalog.applicationDefinitions().stream(),
                catalog.securityDefinitions().stream()).toList());
        this.hostSignalKeys = catalog.definitions().stream()
                .filter(d -> d.condition() == null)
                .map(PredefinedAlertCatalog.Definition::key)
                .filter(k -> !PredefinedAlertCatalog.CONTAINER_DOWN.equals(k) && !PredefinedAlertCatalog.CONTAINER_RESTARTING.equals(k))
                .collect(Collectors.toUnmodifiableSet());
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFindings(com.xammer.cloud.repository.CloudSecurityFindingRepository findings) {
        this.findings = findings;
    }

    /** What one predefined evaluation of an account saw healthy, and what it could read. */
    public static final class PredefinedHealth {
        /** {@link AppSignals#healthKey} of each key and resource observed healthy. */
        final Set<String> healthy = new HashSet<>();
        /** Hosts with a fresh heartbeat (also proves the store was readable). */
        final Set<String> liveHosts = new HashSet<>();
        /** {@code instance|container} of every stop the container scan still reports. */
        final Set<String> stoppedContainers = new HashSet<>();
        /** Keys the account switched off. */
        final Set<String> switchedOff = new HashSet<>();
        /** {@link AppSignals#healthKey} of each key and resource that signalled a breach (accepted or not). */
        final Set<String> signalled = new HashSet<>();
        boolean containerScanRead;
        /** Host-signal keys whose own check completed this minute (a check that failed proves nothing). */
        final Set<String> hostSignalsRead = new HashSet<>();
    }

    /** Sets {@code recovered_at} on this account's predefined conditions that show fresh health evidence. */
    public void recordPredefinedHealth(Long accountId, PredefinedHealth h, Instant now) {
        if (!enabled || h == null || accountId == null) {
            return;
        }
        for (XpPredefinedAlertState row : predefinedStates.findByCloudAccountId(accountId)) {
            if (!accountId.equals(row.getCloudAccountId()) || row.getRecoveredAt() != null || row.getLastSignalAt() == null) {
                continue;
            }
            if (healthyNow(row, h, now)) {
                row.setRecoveredAt(now);
                predefinedStates.save(row);
            }
        }
    }

    private boolean healthyNow(XpPredefinedAlertState row, PredefinedHealth h, Instant now) {
        String key = row.getConditionKey();
        String healthKey = AppSignals.healthKey(key, row.getResourceKey());
        if (key == null || h.signalled.contains(healthKey)) {
            return false;
        }
        if (PredefinedAlertCatalog.CLOUDWATCH_ALARM.equals(key)) {
            // Only the alarm's own OK (CloudWatchAlarmIngestService) recovers it; a live host proves nothing about it.
            return false;
        }
        boolean off = h.switchedOff.contains(key);
        if (!off && (metricKeys.contains(key) || applicationKeys.contains(key))) {
            return h.healthy.contains(healthKey);
        }
        if (!off && PredefinedAlertCatalog.CONTAINER_DOWN.equals(key)) {
            return h.containerScanRead && !h.stoppedContainers.contains(row.getResourceKey())
                    && !row.getLastSignalAt().isBefore(now.minus(CONTAINER_RETURN_WINDOW));
        }
        // Quiet keys (no explicit healthy reading) and switched-off keys: not hit this minute, on a live host, after that
        // key's own check completed (so it would have reported the hit).
        if (!off && PredefinedAlertCatalog.CONTAINER_RESTARTING.equals(key) && !h.containerScanRead) {
            return false;
        }
        if (!off && hostSignalKeys.contains(key) && !h.hostSignalsRead.contains(key)) {
            return false;
        }
        if (!row.getLastSignalAt().isBefore(now.truncatedTo(ChronoUnit.MINUTES))) {
            return false;
        }
        String instance = row.getInstanceId() != null ? row.getInstanceId() : AlertEvaluator.instanceOf(row.getResourceKey());
        return h.liveHosts.contains(instance);
    }

    /** Resolves every account's incidents whose conditions have all stayed clear for the hold. */
    public int resolveAll(Instant now) {
        if (!enabled) {
            return 0;
        }
        int total = 0;
        for (XpAccountConfig config : configs.findAll()) {
            if (config.getCloudAccountId() == null) {
                continue;
            }
            try {
                total += resolveAccount(config.getCloudAccountId(), now);
            } catch (RuntimeException e) {
                log.warn("XamPulse incident auto-resolve failed for account {}: {}", config.getCloudAccountId(),
                        e.getClass().getSimpleName());
            }
        }
        return total;
    }

    int resolveAccount(Long accountId, Instant now) {
        if (!enabled) {
            return 0;
        }
        List<XpIncident> open = incidentRepo.findByCloudAccountIdAndStateIn(accountId, IncidentService.OPEN_STATES);
        if (open.isEmpty()) {
            return 0;
        }
        Instant clearBy = now.minus(hold);
        List<XpPredefinedAlertState> predefined = null;
        Map<Long, List<XpAlertState>> ruleRows = new HashMap<>();
        int resolved = 0;
        for (XpIncident incident : open) {
            if (!accountId.equals(incident.getCloudAccountId())) {
                continue;
            }
            IncidentService.Summary s = incidents.summaryOf(incident);
            boolean clear;
            if ("RULE".equals(incident.getOrigin())) {
                clear = ruleClear(accountId, s, clearBy, ruleRows);
            } else if ("PREDEFINED".equals(incident.getOrigin())) {
                if (predefined == null) {
                    predefined = predefinedStates.findByCloudAccountId(accountId).stream()
                            .filter(r -> accountId.equals(r.getCloudAccountId())).toList();
                }
                clear = predefinedClear(s, clearBy, predefined);
            } else if (IncidentService.ORIGIN_SECURITY.equals(incident.getOrigin())) {
                clear = securityClear(accountId, s);
            } else {
                clear = false; // no condition that can recover
            }
            String resolveText = IncidentService.ORIGIN_SECURITY.equals(incident.getOrigin()) ? securityText(incident) : text(incident);
            if (clear && incidents.autoResolveRecovered(accountId, incident.getId(), resolveText, now)) {
                resolved++;
            }
        }
        if (resolved > 0) {
            log.info("XamPulse auto-resolved {} recovered incident(s) for account {}", resolved, accountId);
        }
        return resolved;
    }

    private boolean ruleClear(Long accountId, IncidentService.Summary s, Instant clearBy, Map<Long, List<XpAlertState>> cache) {
        if (s.ruleIds.isEmpty()) {
            return false;
        }
        for (Long ruleId : s.ruleIds) {
            if (ruleId == null) {
                return false;
            }
            List<XpAlertState> rows = cache.computeIfAbsent(ruleId, id ->
                    rules.findByIdAndCloudAccountId(id, accountId).isPresent() ? alertStates.findByRuleId(id) : List.of());
            // A deleted rule, or one that is not this account's, has no rows here and never counts as recovered.
            List<XpAlertState> mine = new ArrayList<>();
            for (XpAlertState row : rows) {
                if (row.getGroupKey() != null && (s.instanceIds.isEmpty()
                        || s.instanceIds.contains(AlertEvaluator.instanceOf(row.getGroupKey())))) {
                    mine.add(row);
                }
            }
            if (mine.isEmpty()) {
                return false;
            }
            for (XpAlertState row : mine) {
                boolean recovered = "OK".equals(row.getState()) || "RESOLVED".equals(row.getState());
                if (!recovered || row.getSince() == null || row.getSince().isAfter(clearBy)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean predefinedClear(IncidentService.Summary s, Instant clearBy, List<XpPredefinedAlertState> rows) {
        if (s.conditionKeys.isEmpty()) {
            return false;
        }
        for (String key : s.conditionKeys) {
            boolean any = false;
            for (XpPredefinedAlertState row : rows) {
                if (!key.equals(row.getConditionKey()) || !s.resourceKeys.contains(row.getResourceKey())) {
                    continue;
                }
                any = true;
                if (row.getRecoveredAt() == null || row.getRecoveredAt().isAfter(clearBy)) {
                    return false;
                }
            }
            if (!any) {
                return false;
            }
        }
        return true;
    }

    /**
     * A SECURITY incident is clear when it links findings, at least one of them is still stored for this account, and
     * every stored one is RESOLVED or SUPPRESSED (a row gone from the table was purged, which happens only to RESOLVED
     * rows). XamOps detector findings never resolve on their own, so an incident of only those waits for a person.
     */
    private boolean securityClear(Long accountId, IncidentService.Summary s) {
        if (findings == null || s.findingIds.isEmpty()) {
            return false;
        }
        List<com.xammer.cloud.domain.CloudSecurityFinding> rows = findings.findByCloudAccountIdAndIdIn(accountId, s.findingIds);
        List<com.xammer.cloud.domain.CloudSecurityFinding> mine = rows == null ? List.of()
                : rows.stream().filter(r -> accountId.equals(r.getCloudAccountId())).toList();
        if (mine.isEmpty()) {
            return false;
        }
        for (com.xammer.cloud.domain.CloudSecurityFinding r : mine) {
            if (!com.xammer.cloud.domain.CloudSecurityFinding.STATUS_RESOLVED.equals(r.getStatus())
                    && !com.xammer.cloud.domain.CloudSecurityFinding.STATUS_SUPPRESSED.equals(r.getStatus())) {
                return false;
            }
        }
        return true;
    }

    private static String securityText(XpIncident incident) {
        if ("ACKED".equals(incident.getState())) {
            return SECURITY_TEXT + (incident.getAckBy() == null ? " (it had been acknowledged)" : " (it had been acknowledged by " + incident.getAckBy() + ")");
        }
        if ("SNOOZED".equals(incident.getState())) {
            return SECURITY_TEXT + " (it had been snoozed)";
        }
        return SECURITY_TEXT;
    }

    private String text(XpIncident incident) {
        String text = "Auto-resolved: all alerts recovered and stayed clear for " + hold.toMinutes() + " min";
        if ("ACKED".equals(incident.getState())) {
            return text + (incident.getAckBy() == null ? " (it had been acknowledged)" : " (it had been acknowledged by " + incident.getAckBy() + ")");
        }
        if ("SNOOZED".equals(incident.getState())) {
            return text + " (it had been snoozed)";
        }
        return text;
    }

    private static Set<String> keys(List<PredefinedAlertCatalog.Definition> definitions) {
        return definitions.stream().map(PredefinedAlertCatalog.Definition::key).collect(Collectors.toUnmodifiableSet());
    }
}
