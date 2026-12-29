package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.domain.CloudSecurityFinding;
import com.xammer.cloud.repository.CloudSecurityFindingRepository;
import com.xammer.cloud.service.security.SecurityFindingChangedEvent;
import com.xammer.cloud.service.security.SecurityFindingContext;
import com.xammer.cloud.service.security.SecuritySeverity;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A new or reopened security finding opens or joins a XamPulse SECURITY incident; a resolved one notes it on the
 * incident. Newer evidence on an ACTIVE host-rule finding opens or joins one again when its linked incident is no longer
 * open (EVIDENCE), or when it comes more than {@code SecurityFindingIngestService.HOST_REPEAT_GAP} (60 minutes) after
 * the previous hit (REPEATED, a new attack); otherwise it stays in the open incident. Only with
 * {@code xampulse.security.incidents.enabled=true}, only for accounts with XamPulse (an
 * {@code xp_account_config} row), only for ACTIVE findings at or above
 * {@code xampulse.security.incident-min-severity} (HIGH; an invalid value means HIGH).
 *
 * <p>Runs after the ingest transaction commits, on the inventory SQS poller thread. Its writes run in a new
 * transaction; the one email of the incident's open phase (primary user, else the account's first email channel, as
 * predefined alerts do) goes out after that commits; when it is not sent the claim is released, so the Security
 * Center email covers the finding. Nothing escapes: a failure never fails the SQS message.
 */
@Service("xpSecurityIncidentBridge")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class SecurityIncidentBridge {

    private static final Logger log = LoggerFactory.getLogger(SecurityIncidentBridge.class);
    static final int TITLE_MAX = 200;

    private final IncidentService incidents;
    private final CloudSecurityFindingRepository findings;
    private final XpAccountConfigRepository configs;
    private final NotificationRouter router;
    private final ChannelService channels;
    private final TransactionTemplate tx;

    private boolean enabled;
    private String minSeverity = SecuritySeverity.HIGH;
    /** {@code xampulse.security.host-rules.notifications.enabled}: off (the observe period) means no email for host findings. */
    private boolean hostRuleNotifications;

    public SecurityIncidentBridge(IncidentService incidents, CloudSecurityFindingRepository findings,
                                  XpAccountConfigRepository configs, NotificationRouter router, ChannelService channels,
                                  PlatformTransactionManager transactionManager) {
        this.incidents = incidents;
        this.findings = findings;
        this.configs = configs;
        this.router = router;
        this.channels = channels;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Value("${xampulse.security.incidents.enabled:false}")
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Value("${xampulse.security.incident-min-severity:HIGH}")
    void setMinSeverity(String minSeverity) {
        this.minSeverity = minSeverity(minSeverity);
    }

    @Value("${xampulse.security.host-rules.notifications.enabled:false}")
    void setHostRuleNotifications(boolean hostRuleNotifications) {
        this.hostRuleNotifications = hostRuleNotifications;
    }
    public boolean enabled() {
        return enabled;
    }

    /** The configured minimum severity in the normalised vocabulary; blank or unknown means HIGH. */
    static String minSeverity(String raw) {
        if (raw == null || raw.isBlank()) {
            return SecuritySeverity.HIGH;
        }
        String v = raw.trim().toUpperCase(Locale.ROOT);
        return SecuritySeverity.RANKED.contains(v) ? SecuritySeverity.normalize(v) : SecuritySeverity.HIGH;
    }

    /** What the transaction decided, for the email that follows it. */
    private record Opened(IncidentService.SecurityJoin join, boolean emailClaimed, String text, String instanceId) {}

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFindingChanged(SecurityFindingChangedEvent event) {
        if (!enabled || event == null || event.cloudAccountId() == null || event.findingRowId() == null) {
            return;
        }
        Long accountId = event.cloudAccountId();
        try {
            if (configs.findByCloudAccountId(accountId).isEmpty()) {
                return; // no XamPulse on this account: Security Center keeps notifying as before
            }
            if (SecurityFindingChangedEvent.CREATED.equals(event.outcome())) {
                onCreated(accountId, event.findingRowId(), false);
            } else if (SecurityFindingChangedEvent.REPEATED.equals(event.outcome())) {
                onCreated(accountId, event.findingRowId(), true);
            } else if (SecurityFindingChangedEvent.EVIDENCE.equals(event.outcome())) {
                onEvidence(accountId, event.findingRowId());
            } else if (SecurityFindingChangedEvent.RESOLVED.equals(event.outcome())) {
                onResolved(accountId, event.findingRowId());
            }
        } catch (RuntimeException e) {
            log.warn("XamPulse security incident update failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
    }

    /** Continuous evidence: nothing while the linked incident is open; once it is resolved the finding opens or joins one again. */
    private void onEvidence(Long accountId, Long rowId) {
        CloudSecurityFinding row = row(accountId, rowId).orElse(null);
        if (row == null || (row.getXpIncidentId() != null && incidents.isOpenSecurity(accountId, row.getXpIncidentId()))) {
            return;
        }
        onCreated(accountId, row, false);
    }

    private void onCreated(Long accountId, Long rowId, boolean newAttack) {
        CloudSecurityFinding row = row(accountId, rowId).orElse(null);
        if (row != null) {
            onCreated(accountId, row, newAttack);
        }
    }

    private void onCreated(Long accountId, CloudSecurityFinding row, boolean newAttack) {
        if (!CloudSecurityFinding.STATUS_ACTIVE.equals(row.getStatus())
                || !SecuritySeverity.atLeast(row.getSeverity(), minSeverity)) {
            return;
        }
        String instanceId = row.getInstanceId() != null ? row.getInstanceId()
                : SecurityFindingContext.instanceFromResource(row.getResourceArn());
        String text = text(row);
        // Where the email would go, decided before the claim so that no destination never uses up the claim.
        List<String> to = router.primaryAddresses(accountId);
        Optional<Long> channelId = to.isEmpty() ? channels.firstEmailChannelId(accountId) : Optional.empty();
        // Observe period: a host finding still opens or joins the incident and is linked, but sends no email.
        boolean canEmail = (!to.isEmpty() || channelId.isPresent())
                && (hostRuleNotifications || !CloudSecurityFinding.SOURCE_XAMOPS_HOST.equals(row.getSource()));
        Instant now = Instant.now();
        Opened opened = tx.execute(status -> {
            IncidentService.SecurityJoin join = incidents.openOrJoinSecurity(accountId,
                    SecuritySeverity.normalize(row.getSeverity()), row.getTitle(), row.getId(), instanceId,
                    row.getResourceArn(), row.getPrincipal(), text, now, newAttack);
            Long incidentId = join.incident().getId();
            findings.linkIncident(accountId, row.getId(), incidentId);
            boolean claimed = canEmail && !IncidentService.SecurityJoin.ALREADY_LINKED.equals(join.outcome())
                    && incidents.claimSecurityEmail(accountId, incidentId, now);
            return new Opened(join, claimed, text, instanceId);
        });
        if (opened == null || !opened.emailClaimed()) {
            return;
        }
        var incident = opened.join().incident();
        Notification n = new Notification("FIRED", incident.getTitle(), opened.text(), incident.getSeverity(), accountId,
                opened.instanceId(), incident.getId(), "/sre/incidents/" + incident.getId(), now);
        NotificationRouter.Result result = !to.isEmpty()
                ? router.routePredefinedTo(to, n)
                : router.routePredefined(accountId, channelId.get(), n);
        if (result == null || result.status() != NotificationRouter.Status.SENT) {
            // Not sent: give the claim back so the Security Center email still covers this finding.
            tx.executeWithoutResult(status -> incidents.releaseSecurityEmail(accountId, incident.getId(), now));
            log.warn("XamPulse security incident {} email not sent ({}); Security Center will email the finding",
                    incident.getId(), result == null ? "no result" : result.status());
        }
    }

    private void onResolved(Long accountId, Long rowId) {
        CloudSecurityFinding row = row(accountId, rowId).orElse(null);
        if (row == null) {
            return;
        }
        String text = SecurityIncidentFindings.sourceLabel(row.getSource()) + " finding resolved at the source: "
                + SecurityIncidentFindings.clip(row.getTitle(), TITLE_MAX);
        tx.executeWithoutResult(status -> incidents.recordSecurityFindingResolved(accountId, rowId, text));
    }

    /** The finding row, only when it is this account's. */
    private Optional<CloudSecurityFinding> row(Long accountId, Long rowId) {
        List<CloudSecurityFinding> rows = findings.findByCloudAccountIdAndIdIn(accountId, List.of(rowId));
        return (rows == null ? List.<CloudSecurityFinding>of() : rows).stream()
                .filter(f -> accountId.equals(f.getCloudAccountId()) && rowId.equals(f.getId()))
                .findFirst();
    }

    /** "&lt;Source&gt; &lt;SEVERITY&gt;: &lt;title&gt; on &lt;resource&gt; by &lt;principal&gt; from &lt;ip&gt;", each tail only when known. */
    static String text(CloudSecurityFinding f) {
        StringBuilder sb = new StringBuilder();
        sb.append(SecurityIncidentFindings.sourceLabel(f.getSource())).append(' ')
                .append(SecuritySeverity.normalize(f.getSeverity())).append(": ")
                .append(SecurityIncidentFindings.clip(f.getTitle() == null ? "finding" : f.getTitle(), TITLE_MAX));
        String resource = f.getResourceArn() != null && !f.getResourceArn().isBlank() ? f.getResourceArn() : f.getInstanceId();
        if (resource != null && !resource.isBlank()) {
            sb.append(" on ").append(resource);
        }
        if (f.getPrincipal() != null && !f.getPrincipal().isBlank()) {
            sb.append(" by ").append(f.getPrincipal());
        }
        if (f.getSourceIp() != null && !f.getSourceIp().isBlank()) {
            sb.append(" from ").append(f.getSourceIp());
        }
        return sb.toString();
    }
}
