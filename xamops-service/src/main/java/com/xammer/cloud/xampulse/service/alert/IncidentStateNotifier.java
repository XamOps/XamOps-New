package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.dto.XpAlertRule;
import com.xammer.cloud.xampulse.event.XpIncidentStateChangedEvent;
import com.xammer.cloud.xampulse.repository.XpAlertRuleRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Tells an incident's chat and webhook channels when a person acknowledges or resolves it. The channels are those of
 * the incident's rules (each loaded within the incident's account); silenced rules are skipped, and predefined
 * incidents, which have no rules and only email today, send nothing. Email is not sent for these updates.
 */
@Component("xpIncidentStateNotifier")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class IncidentStateNotifier {
    private static final Logger log = LoggerFactory.getLogger(IncidentStateNotifier.class);
    private static final Duration DEFAULT_DEDUPE = Duration.ofMinutes(15);

    private final XpIncidentRepository incidents;
    private final IncidentService incidentService;
    private final XpAlertRuleRepository rules;
    private final SilenceService silences;
    private final NotificationRouter router;
    private final ObjectMapper mapper;
    /** Optional: the host's display name for the card; without it the card shows the instance id. */
    private HostNames hostNames;

    public IncidentStateNotifier(XpIncidentRepository incidents, IncidentService incidentService, XpAlertRuleRepository rules,
                                 SilenceService silences, NotificationRouter router,
                                 @Qualifier("objectMapper") ObjectMapper mapper) {
        this.incidents = incidents;
        this.incidentService = incidentService;
        this.rules = rules;
        this.silences = silences;
        this.router = router;
        this.mapper = mapper;
    }

    @Autowired(required = false)
    public void setHostNames(HostNames hostNames) {
        this.hostNames = hostNames;
    }

    /** Runs after the acting transaction commits. Never throws: a failed update must not fail the user's action. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onStateChanged(XpIncidentStateChangedEvent event) {
        if (event == null || event.cloudAccountId() == null || event.incidentId() == null
                || !("ACKED".equals(event.change()) || "INCIDENT_RESOLVED".equals(event.change()))) {
            return;
        }
        try {
            notify(event);
        } catch (Exception e) {
            log.warn("XamPulse incident update failed incident={} reason={}", event.incidentId(), e.getClass().getSimpleName());
        }
    }

    private void notify(XpIncidentStateChangedEvent event) {
        Long accountId = event.cloudAccountId();
        XpIncident i = incidents.findByIdAndCloudAccountId(event.incidentId(), accountId).orElse(null);
        if (i == null) {
            return;
        }
        IncidentService.Summary s = incidentService.summaryOf(i);
        if (s == null || s.ruleIds == null || s.ruleIds.isEmpty()) {
            return; // predefined incident
        }
        String instance = s.instanceIds == null || s.instanceIds.isEmpty() ? null : s.instanceIds.iterator().next();
        Instant now = Instant.now();
        Set<Long> channelIds = new LinkedHashSet<>();
        Duration dedupe = null;
        Long firstRule = null;
        for (Long ruleId : s.ruleIds) {
            XpAlertRule rule = rules.findByIdAndCloudAccountId(ruleId, accountId)
                    .map(e -> AlertRuleService.toDto(mapper, e)).orElse(null);
            if (rule == null || silences.isSilenced(accountId, ruleId, instance, rule.severity(), now)) {
                continue;
            }
            if (firstRule == null) {
                firstRule = ruleId;
                dedupe = dedupeOf(rule);
            }
            if (rule.routing() != null && rule.routing().channelIds() != null) {
                channelIds.addAll(rule.routing().channelIds());
            }
        }
        if (firstRule == null) {
            return;
        }
        boolean acked = "ACKED".equals(event.change());
        String actor = event.actor() == null ? "Someone" : event.actor();
        String hostName = hostNames == null || instance == null ? null : hostNames.nameOf(accountId, instance);
        Notification n = new Notification(event.change(), i.getTitle(),
                actor + (acked ? " acknowledged the incident" : " resolved the incident"), i.getSeverity(), accountId,
                instance, i.getId(), "/xampulse/alerts?incident=" + i.getId(), now, hostName);
        router.routeIncidentUpdate(accountId, firstRule, i.getId(), dedupe, new ArrayList<>(channelIds), n, false, now);
    }

    private static Duration dedupeOf(XpAlertRule rule) {
        if (rule.grouping() == null || rule.grouping().dedupeWindow() == null) {
            return DEFAULT_DEDUPE;
        }
        try {
            return DurationSpec.parse(rule.grouping().dedupeWindow(), "dedupeWindow");
        } catch (RuntimeException e) {
            return DEFAULT_DEDUPE;
        }
    }
}
