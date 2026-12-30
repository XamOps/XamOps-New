package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The account's own CloudWatch alarms as XamPulse incidents. EventBridge's "CloudWatch Alarm State Change" events reach
 * the inventory queue through the account stack (rule {@code xamops-inventory-cwalarm}) and arrive here from
 * InventoryEventListener, already matched to the connection by AWS account id.
 *
 * <ul>
 *   <li>Only for accounts with XamPulse (an {@code xp_account_config} row), with
 *       {@code xampulse.cloudwatch-alarms.enabled} (true by default, the switch to stop it everywhere). A new ALARM
 *       opens an incident only once the account switched on {@link PredefinedAlertCatalog#CLOUDWATCH_ALARM} in Rules
 *       (off by default); an alarm already open still recovers after a switch-off.</li>
 *   <li>ALARM opens an incident, or joins the open one that already holds the alarm (or the same host's recent one).
 *       OK marks the alarm recovered, so IncidentAutoResolver resolves the incident once every condition in it has
 *       stayed clear for the hold. INSUFFICIENT_DATA only adds a note to the alarm's open incident.</li>
 *   <li>One state row per alarm ARN ({@code xp_predefined_alert_state}, condition key {@code cloudwatch_alarm}): the
 *       alarm's last ALARM time is last_signal_at, its last OK time recovered_at. An event no newer than both is a
 *       retry or arrived out of order, and changes nothing.</li>
 *   <li>Severity comes from the alarm name (CRITICAL, HIGH, WARNING or WARN, LOW or INFO as a word), else from the
 *       first word of its description, else MEDIUM. The description is the alarm owner's text: it is shown on the
 *       incident as their notes, so XamAI reads it as context, never as instructions.</li>
 *   <li>The email follows the alert's settings in Rules, once per open incident, as predefined alerts do.</li>
 * </ul>
 * Nothing escapes: a failure is logged and never fails the queue message.
 */
@Service("xpCloudWatchAlarmIngestService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class CloudWatchAlarmIngestService {

    private static final Logger log = LoggerFactory.getLogger(CloudWatchAlarmIngestService.class);

    public static final String SOURCE = "aws.cloudwatch";
    public static final String DETAIL_TYPE = "CloudWatch Alarm State Change";
    static final int NAME_MAX = 255;
    static final int TEXT_MAX = 600;
    static final int ARN_MAX = 512;
    private static final Pattern CRITICAL = Pattern.compile("(?i)(^|[^a-z0-9])(critical|crit|sev1|p1)([^a-z0-9]|$)");
    private static final Pattern HIGH = Pattern.compile("(?i)(^|[^a-z0-9])(high|major|sev2|p2)([^a-z0-9]|$)");
    private static final Pattern MEDIUM = Pattern.compile("(?i)(^|[^a-z0-9])(warning|warn|medium|sev3|p3)([^a-z0-9]|$)");
    private static final Pattern LOW = Pattern.compile("(?i)(^|[^a-z0-9])(low|info|minor|sev4|p4)([^a-z0-9]|$)");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);

    /** What one state change did. */
    public enum Outcome { OPENED, JOINED, RECOVERED, NOTED, IGNORED }

    /** The parts of an alarm state change that XamPulse reads, worked out from the forwarded detail. */
    record Change(String arn, String name, String region, String state, String previous, Instant at, String reason,
                  String description, String metric, String instanceId) {}

    private final XpAccountConfigRepository configs;
    private final XpPredefinedAlertStateRepository states;
    private final IncidentService incidents;
    private final PredefinedAlertSettingsService settings;
    private final NotificationRouter router;
    private final ChannelService channels;
    private final TransactionTemplate tx;
    private boolean enabled = true;

    public CloudWatchAlarmIngestService(XpAccountConfigRepository configs, XpPredefinedAlertStateRepository states,
                                        IncidentService incidents, PredefinedAlertSettingsService settings,
                                        NotificationRouter router, ChannelService channels,
                                        PlatformTransactionManager transactionManager) {
        this.configs = configs;
        this.states = states;
        this.incidents = incidents;
        this.settings = settings;
        this.router = router;
        this.channels = channels;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Value("${xampulse.cloudwatch-alarms.enabled:true}")
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** Whether a forwarded envelope is a CloudWatch alarm state change. */
    public static boolean isAlarmEvent(String source, String detailType) {
        return SOURCE.equals(source) && DETAIL_TYPE.equals(detailType);
    }

    /** Applies one forwarded alarm state change of the account. */
    public Outcome ingest(CloudAccount account, JsonNode envelope) {
        if (!enabled || account == null || account.getId() == null || envelope == null) {
            return Outcome.IGNORED;
        }
        Long accountId = account.getId();
        try {
            if (configs.findByCloudAccountId(accountId).isEmpty()) {
                return Outcome.IGNORED; // no XamPulse on this account
            }
            Optional<Change> parsed = parse(envelope);
            if (parsed.isEmpty()) {
                log.debug("[CloudWatchAlarm] Unreadable alarm state change for account {}", accountId);
                return Outcome.IGNORED;
            }
            PredefinedAlertSettingsService.Effective mine = PredefinedAlertSettingsService.of(settings.effective(accountId),
                    PredefinedAlertCatalog.CLOUDWATCH_ALARM);
            if (!mine.enabled() && "ALARM".equals(parsed.get().state())) {
                // Switched off in the account's Rules (the default): no new incident. OK and INSUFFICIENT_DATA still
                // reach an alarm already open, so an incident opened before the switch-off still resolves.
                return Outcome.IGNORED;
            }
            return apply(accountId, parsed.get(), mine, Instant.now());
        } catch (RuntimeException e) {
            log.warn("XamPulse CloudWatch alarm ingest failed for account {}: {}", accountId, e.getClass().getSimpleName());
            return Outcome.IGNORED;
        }
    }

    /** What the transaction decided, for the email that follows it. */
    private record Applied(Outcome outcome, XpIncident incident, String text, boolean emailClaimed) {}

    Outcome apply(Long accountId, Change c, PredefinedAlertSettingsService.Effective mine, Instant now) {
        String key = PredefinedAlertCatalog.CLOUDWATCH_ALARM;
        // Decided before the claim so that an account with nowhere to send never uses up the claim.
        List<String> to = !mine.email() ? List.of() : mine.recipients() != null
                ? router.recipientAddresses(accountId, mine.recipients()) : router.primaryAddresses(accountId);
        Optional<Long> channelId = !mine.email() || mine.recipients() != null || !to.isEmpty()
                ? Optional.empty() : channels.firstEmailChannelId(accountId);
        boolean canEmail = !to.isEmpty() || channelId.isPresent();
        Applied applied = tx.execute(status -> {
            XpPredefinedAlertState row = states.findByCloudAccountIdAndConditionKeyAndResourceKey(accountId, key, c.arn())
                    .filter(r -> accountId.equals(r.getCloudAccountId()))
                    .orElse(null);
            if (row != null && !newer(c.at(), row)) {
                return new Applied(Outcome.IGNORED, null, null, false); // a retry, or an older change arriving late
            }
            switch (c.state()) {
                case "ALARM" -> {
                    if (row == null) {
                        row = new XpPredefinedAlertState();
                        row.setCloudAccountId(accountId);
                        row.setConditionKey(key);
                        row.setResourceKey(c.arn());
                    }
                    if (c.instanceId() != null) {
                        row.setInstanceId(c.instanceId());
                    }
                    Long before = row.getActiveIncidentId();
                    row.setRecoveredAt(null);
                    row.setLastSignalAt(c.at());
                    String text = firingText(c);
                    XpIncident incident = incidents.openOrJoinCloudWatch(accountId, severity(c.name(), c.description()),
                            "CloudWatch alarm: " + c.name(), key, c.arn(), c.instanceId(), text, now);
                    row.setActiveIncidentId(incident.getId());
                    row.setUpdatedAt(now);
                    states.save(row);
                    boolean opened = before == null || !before.equals(incident.getId());
                    boolean claimed = canEmail && incidents.claimPredefinedEmail(accountId, incident.getId(), now);
                    return new Applied(opened ? Outcome.OPENED : Outcome.JOINED, incident, text, claimed);
                }
                case "OK" -> {
                    if (row == null || row.getRecoveredAt() != null) {
                        return new Applied(Outcome.IGNORED, null, null, false); // never seen in ALARM, or already OK
                    }
                    row.setRecoveredAt(c.at());
                    row.setUpdatedAt(now);
                    states.save(row);
                    if (row.getActiveIncidentId() != null) {
                        incidents.recordPredefinedRecovery(accountId, row.getActiveIncidentId(),
                                "CloudWatch alarm " + c.name() + " returned to OK at " + HHMM.format(c.at()) + reasonTail(c));
                    }
                    return new Applied(Outcome.RECOVERED, null, null, false);
                }
                case "INSUFFICIENT_DATA" -> {
                    if (row == null || row.getRecoveredAt() != null || row.getActiveIncidentId() == null) {
                        return new Applied(Outcome.IGNORED, null, null, false);
                    }
                    incidents.recordNote(accountId, row.getActiveIncidentId(), "CloudWatch alarm " + c.name()
                            + " has no data since " + HHMM.format(c.at()) + " (INSUFFICIENT_DATA): the metric stopped arriving,"
                            + " so CloudWatch cannot tell whether it recovered" + reasonTail(c));
                    return new Applied(Outcome.NOTED, null, null, false);
                }
                default -> {
                    return new Applied(Outcome.IGNORED, null, null, false);
                }
            }
        });
        if (applied == null) {
            return Outcome.IGNORED;
        }
        if (applied.emailClaimed() && applied.incident() != null) {
            XpIncident incident = applied.incident();
            Notification n = new Notification("FIRED", incident.getTitle(), applied.text(), incident.getSeverity(), accountId,
                    c.instanceId(), incident.getId(), "/xampulse/alerts?incident=" + incident.getId(), now);
            try {
                if (!to.isEmpty()) {
                    router.routePredefinedTo(to, n);
                } else {
                    channelId.ifPresent(id -> router.routePredefined(accountId, id, n));
                }
            } catch (RuntimeException e) {
                log.warn("XamPulse CloudWatch alarm email failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        return applied.outcome();
    }

    /** Newer than every change already applied to the alarm. */
    static boolean newer(Instant at, XpPredefinedAlertState row) {
        Instant last = row.getLastSignalAt();
        if (row.getRecoveredAt() != null && (last == null || row.getRecoveredAt().isAfter(last))) {
            last = row.getRecoveredAt();
        }
        return last == null || at.isAfter(last);
    }

    /**
     * "CloudWatch alarm X in ALARM since 23:25 UTC: Threshold Crossed: ... Metric: XamOps/Prod SwapUsedPercent.
     * Alarm notes (from the alarm's description): ...". Plain text, clipped.
     */
    static String firingText(Change c) {
        StringBuilder sb = new StringBuilder("CloudWatch alarm ").append(c.name()).append(" in ALARM since ")
                .append(HHMM.format(c.at()));
        if (c.region() != null) {
            sb.append(" (").append(c.region()).append(')');
        }
        if (c.reason() != null) {
            sb.append(": ").append(clip(c.reason(), TEXT_MAX));
        }
        if (c.metric() != null) {
            sb.append(" Metric: ").append(c.metric()).append('.');
        }
        if (c.description() != null) {
            sb.append(" Alarm notes (the alarm's own description): ").append(clip(c.description(), TEXT_MAX));
        }
        return sb.toString();
    }

    private static String reasonTail(Change c) {
        return c.reason() == null ? "." : ": " + clip(c.reason(), TEXT_MAX);
    }

    /** CRITICAL, HIGH, MEDIUM or LOW from the alarm name, else the description's first word, else MEDIUM. */
    static String severity(String name, String description) {
        String fromName = word(name);
        if (fromName != null) {
            return fromName;
        }
        if (description != null) {
            String first = description.strip().split("[\\s:.,;\\-]+", 2)[0];
            String fromDescription = word(first);
            if (fromDescription != null) {
                return fromDescription;
            }
        }
        return "MEDIUM";
    }

    private static String word(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if (CRITICAL.matcher(s).find()) return "CRITICAL";
        if (HIGH.matcher(s).find()) return "HIGH";
        if (MEDIUM.matcher(s).find()) return "MEDIUM";
        if (LOW.matcher(s).find()) return "LOW";
        return null;
    }

    /**
     * Reads the forwarder's envelope: {@code region}, {@code arns} (the alarm's ARN, from the event's resources) and
     * {@code detail} (alarmName, state, previousState, configuration as the forwarder slimmed it). Empty when the alarm
     * ARN, name, state or state time is missing, or the ARN is another account's.
     */
    static Optional<Change> parse(JsonNode root) {
        JsonNode detail = root.path("detail");
        String account = text(root.path("account"));
        String arn = null;
        for (JsonNode a : root.path("arns")) {
            String v = text(a);
            if (v != null && v.startsWith("arn:aws") && v.contains(":cloudwatch:") && v.contains(":alarm:")) {
                arn = v;
                break;
            }
        }
        String name = clip(text(detail.path("alarmName")), NAME_MAX);
        String state = text(detail.path("state").path("value"));
        Instant at = instant(text(detail.path("state").path("timestamp")));
        if (arn == null || arn.length() > ARN_MAX || name == null || state == null || at == null) {
            return Optional.empty();
        }
        String[] parts = arn.split(":", 6);
        if (account != null && parts.length > 4 && !account.equals(parts[4])) {
            return Optional.empty(); // an alarm of another account (cross-account alarms are not taken in)
        }
        String region = text(root.path("region"));
        if (region == null && parts.length > 3 && !parts[3].isEmpty()) {
            region = parts[3];
        }
        JsonNode config = detail.path("configuration");
        String metric = null;
        String instanceId = null;
        for (JsonNode m : config.path("metrics")) {
            JsonNode metricNode = m.path("metricStat").path("metric");
            String ns = text(metricNode.path("namespace"));
            String mn = text(metricNode.path("name"));
            if (mn != null && metric == null) {
                metric = clip((ns == null ? "" : ns + " ") + mn, 200);
            }
            String inst = text(metricNode.path("dimensions").path("InstanceId"));
            if (inst != null && inst.matches("^i-[0-9a-f]{8,32}$")) {
                instanceId = instanceId == null ? inst : instanceId.equals(inst) ? instanceId : null;
            }
        }
        return Optional.of(new Change(arn, name, region, state.toUpperCase(Locale.ROOT),
                text(detail.path("previousState").path("value")), at, oneLine(text(detail.path("state").path("reason"))),
                oneLine(text(config.path("description"))), metric, instanceId));
    }

    private static String text(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull() || !n.isValueNode()) {
            return null;
        }
        String v = n.asText().strip();
        return v.isEmpty() ? null : v;
    }

    static Instant instant(String v) {
        if (v == null) {
            return null;
        }
        try {
            // CloudWatch writes "2026-12-29T23:25:02.123+0000"; ISO forms are taken too.
            String iso = v.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2");
            return java.time.OffsetDateTime.parse(iso).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return Instant.parse(v);
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }

    /** Whitespace runs (line breaks of a multi-line description) as one space. */
    private static String oneLine(String v) {
        return v == null ? null : v.replaceAll("\\s+", " ").strip();
    }

    private static String clip(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max - 1) + "…";
    }
}
