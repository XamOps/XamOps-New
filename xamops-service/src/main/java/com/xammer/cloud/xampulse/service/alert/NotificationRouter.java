package com.xammer.cloud.xampulse.service.alert;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.xampulse.dto.XpEmailRecipients;
import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Decides whether and where a notification goes. Silences suppress delivery (the incident still exists), repeats of
 * the same firing inside the dedupe window are dropped, and demo-data alerts never reach external channels.
 *
 * <p>An alert's email goes to the recipients chosen for it, or without them to the account's primary user, in place of
 * the account's email channels; those are used only when the account has no primary user with an address. Its Slack,
 * Teams and webhook channels are unaffected.
 */
@Service("xpNotificationRouter")
public class NotificationRouter {

    private static final Logger log = LoggerFactory.getLogger(NotificationRouter.class);

    public enum Status { SENT, SUPPRESSED_SILENCED, SUPPRESSED_DEDUPE, SKIPPED_DEMO, NO_CHANNELS, FAILED }

    public record Result(Status status, int delivered, int failed) {}

    /** The channel kinds whose cards show the "Recent change" line; the lookup runs only when one is a target. */
    private static final Set<String> CHAT_KINDS = Set.of("SLACK", "TEAMS", "GOOGLE_CHAT");

    private final ChannelService channels;
    private final Cache<String, Instant> lastSent = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofHours(24)).maximumSize(100_000).build();
    /** Resolves an alert's own email recipients; absent in some tests, where such a list sends nothing. */
    private AlertRecipientService recipients;
    /** Sends chat and webhook messages off the caller's thread; absent in unit tests, which then send inline. */
    private NotificationDispatcher dispatcher;
    /** Adds the "Recent change" line to FIRED chat alerts; absent when XamPulse is off and in most unit tests. */
    private RecentChangeLookup recentChanges;

    public NotificationRouter(ChannelService channels) {
        this.channels = channels;
    }

    @Autowired(required = false)
    public void setRecipients(AlertRecipientService recipients) {
        this.recipients = recipients;
    }

    @Autowired(required = false)
    public void setDispatcher(NotificationDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Autowired(required = false)
    public void setRecentChanges(RecentChangeLookup recentChanges) {
        this.recentChanges = recentChanges;
    }

    /** Sends to channelIds as they are, email channels included (the archive alerts, which nobody picks recipients for). */
    public Result route(Long accountId, Long ruleId, String groupKey, Duration dedupe, List<Long> channelIds,
                        Notification n, boolean silenced, Instant now) {
        return deliver(accountId, ruleId, groupKey, dedupe, channelIds, null, false, n, silenced, now);
    }

    /**
     * For an alert rule. Its email goes to emailRecipients when set, else to the account's primary user; either takes
     * the place of the email channels among channelIds, which are used only when there is no primary user with an
     * address. A rule with no email channel and no recipients of its own sends no email.
     */
    public Result route(Long accountId, Long ruleId, String groupKey, Duration dedupe, List<Long> channelIds,
                        XpEmailRecipients emailRecipients, Notification n, boolean silenced, Instant now) {
        return deliver(accountId, ruleId, groupKey, dedupe, channelIds, emailRecipients, true, n, silenced, now);
    }

    private Result deliver(Long accountId, Long ruleId, String groupKey, Duration dedupe, List<Long> channelIds,
                           XpEmailRecipients emailRecipients, boolean primaryByDefault, Notification n,
                           boolean silenced, Instant now) {
        if (silenced) {
            return new Result(Status.SUPPRESSED_SILENCED, 0, 0);
        }
        if (n.instanceId() != null && n.instanceId().startsWith("i-demo")) {
            return new Result(Status.SKIPPED_DEMO, 0, 0);
        }
        List<String> emailTo = recipientAddresses(accountId, emailRecipients);
        boolean noChannels = channelIds == null || channelIds.isEmpty();
        if (noChannels && emailTo.isEmpty()) {
            return new Result(Status.NO_CHANNELS, 0, 0);
        }
        if ("FIRED".equals(n.kind())) {
            String key = ruleId + "|" + groupKey + "|FIRED";
            Instant prev = lastSent.getIfPresent(key);
            if (prev != null && Duration.between(prev, now).compareTo(dedupe) < 0) {
                return new Result(Status.SUPPRESSED_DEDUPE, 0, 0);
            }
            lastSent.put(key, now);
        }
        int ok = 0;
        int bad = 0;
        // Looked up once, at the first email channel: who a rule without recipients of its own emails instead.
        List<String> primary = null;
        // Looked up once, at the first chat channel: the notification with its "Recent change" line.
        Notification chat = null;
        for (Long id : noChannels ? List.<Long>of() : channelIds) {
            try {
                String kind = channels.kindOf(id, accountId);
                if ("EMAIL".equals(kind)) {
                    if (emailRecipients != null) {
                        continue; // the rule's own recipients take the place of the account's email channel
                    }
                    if (primaryByDefault) {
                        if (primary == null) {
                            primary = primaryAddresses(accountId);
                        }
                        if (!primary.isEmpty()) {
                            continue; // without them, the account's primary user does
                        }
                    }
                }
                ChannelConfig cfg = channels.load(id, accountId);
                if (kind == null || cfg == null) {
                    bad++;
                    continue;
                }
                if (CHAT_KINDS.contains(kind) && chat == null) {
                    chat = withChange(accountId, n, now);
                }
                if (sendOne(id, kind, cfg, CHAT_KINDS.contains(kind) ? chat : n, "rule=" + ruleId)) {
                    ok++;
                } else {
                    bad++;
                }
            } catch (Exception e) {
                bad++;
                // No destination or payload in the log line.
                log.warn("XamPulse notification failed rule={} channel={} reason={}", ruleId, id, e.getClass().getSimpleName());
            }
        }
        if (emailRecipients == null && primary != null && !primary.isEmpty()) {
            emailTo = primary;
        }
        int[] sent = email(emailTo, n, "rule=" + ruleId);
        ok += sent[0];
        bad += sent[1];
        return new Result(ok > 0 ? Status.SENT : Status.FAILED, ok, bad);
    }

    /**
     * An incident's state changed (a person acknowledged or resolved it): tells the chat and webhook channels among
     * channelIds; email channels are skipped. A repeat of the same incident and kind inside the dedupe window is dropped.
     */
    public Result routeIncidentUpdate(Long accountId, Long ruleId, Long incidentId, Duration dedupe, List<Long> channelIds,
                                      Notification n, boolean silenced, Instant now) {
        if (silenced) {
            return new Result(Status.SUPPRESSED_SILENCED, 0, 0);
        }
        if (n.instanceId() != null && n.instanceId().startsWith("i-demo")) {
            return new Result(Status.SKIPPED_DEMO, 0, 0);
        }
        if (channelIds == null || channelIds.isEmpty()) {
            return new Result(Status.NO_CHANNELS, 0, 0);
        }
        String key = "incident|" + incidentId + "|" + n.kind();
        Instant prev = lastSent.getIfPresent(key);
        if (prev != null && Duration.between(prev, now).compareTo(dedupe) < 0) {
            return new Result(Status.SUPPRESSED_DEDUPE, 0, 0);
        }
        int ok = 0;
        int bad = 0;
        for (Long id : channelIds) {
            try {
                String kind = channels.kindOf(id, accountId);
                if ("EMAIL".equals(kind)) {
                    continue;
                }
                ChannelConfig cfg = channels.load(id, accountId);
                if (kind == null || cfg == null) {
                    bad++;
                    continue;
                }
                if (sendOne(id, kind, cfg, n, "incident=" + incidentId)) {
                    ok++;
                } else {
                    bad++;
                }
            } catch (Exception e) {
                bad++;
                log.warn("XamPulse notification failed incident={} channel={} reason={}", incidentId, id, e.getClass().getSimpleName());
            }
        }
        if (ok == 0 && bad == 0) {
            return new Result(Status.NO_CHANNELS, 0, 0);
        }
        if (ok > 0) {
            // Only once a send went out or was queued: a failed or refused update must not hide a repeat.
            lastSent.put(key, now);
        }
        return new Result(ok > 0 ? Status.SENT : Status.FAILED, ok, bad);
    }

    /**
     * One channel send. Email, or any kind without a dispatcher, is sent here and throws on failure; other kinds are
     * queued, and false means the queue refused the send. cfg and kind were loaded for this account by the caller.
     */
    private boolean sendOne(Long channelId, String kind, ChannelConfig cfg, Notification n, String logContext) throws Exception {
        if (dispatcher == null || "EMAIL".equals(kind)) {
            channels.sender(kind).send(cfg, n);
            return true;
        }
        return dispatcher.submit(channels.sender(kind), cfg, n, channelId, logContext);
    }

    /** Delivers a database-claimed predefined incident without the custom rule/time-window dedupe cache. */
    public Result routePredefined(Long accountId, Long channelId, Notification n) {
        if (n.instanceId() != null && n.instanceId().startsWith("i-demo")) {
            return new Result(Status.SKIPPED_DEMO, 0, 0);
        }
        if (channelId == null) {
            return new Result(Status.NO_CHANNELS, 0, 0);
        }
        try {
            String kind = channels.kindOf(channelId, accountId);
            ChannelConfig cfg = channels.load(channelId, accountId);
            if (kind == null || cfg == null) {
                return new Result(Status.FAILED, 0, 1);
            }
            channels.sender(kind).send(cfg, CHAT_KINDS.contains(kind) ? withChange(accountId, n, Instant.now()) : n);
            return new Result(Status.SENT, 1, 0);
        } catch (Exception e) {
            log.warn("XamPulse predefined notification failed incident={} channel={} reason={}",
                    n.incidentId(), channelId, e.getClass().getSimpleName());
            return new Result(Status.FAILED, 0, 1);
        }
    }

    /**
     * A FIRED alert of the routed account with its "Recent change" line, when the lookup has one. Any other kind, a
     * notification of another account, or a failed lookup is sent as it is. Called only for a Slack, Teams or Google
     * Chat target: email and webhook payloads never carry the line, so they do not wait for the lookup.
     */
    private Notification withChange(Long accountId, Notification n, Instant now) {
        if (recentChanges == null || !"FIRED".equals(n.kind()) || accountId == null || !accountId.equals(n.accountId())) {
            return n;
        }
        try {
            return recentChanges.lineFor(accountId, n.instanceId(), n.at() != null ? n.at() : now)
                    .map(n::withRecentChange).orElse(n);
        } catch (RuntimeException e) {
            log.warn("XamPulse recent change line skipped reason={}", e.getClass().getSimpleName());
            return n;
        }
    }

    /** Emails a database-claimed predefined incident to the alert's own recipients (resolved by the caller). */
    public Result routePredefinedTo(List<String> addresses, Notification n) {
        if (n.instanceId() != null && n.instanceId().startsWith("i-demo")) {
            return new Result(Status.SKIPPED_DEMO, 0, 0);
        }
        if (addresses == null || addresses.isEmpty()) {
            return new Result(Status.NO_CHANNELS, 0, 0);
        }
        int[] sent = email(addresses, n, "incident=" + n.incidentId());
        return new Result(sent[0] > 0 ? Status.SENT : Status.FAILED, sent[0], sent[1]);
    }

    /** The addresses an alert's own recipient list points at now; empty for no list. */
    public List<String> recipientAddresses(Long accountId, XpEmailRecipients emailRecipients) {
        return emailRecipients == null || recipients == null ? List.of() : recipients.addresses(accountId, emailRecipients);
    }

    /** Who an alert without recipients of its own emails: the account's primary user; empty when there is none. */
    public List<String> primaryAddresses(Long accountId) {
        return recipients == null ? List.of() : recipients.primaryAddresses(accountId);
    }

    /** One email per address, so a refused address does not stop the others. Returns {delivered, failed}. */
    private int[] email(List<String> addresses, Notification n, String what) {
        int ok = 0;
        int bad = 0;
        for (String to : addresses) {
            try {
                channels.sender("EMAIL").send(new ChannelConfig(List.of(to), null), n);
                ok++;
            } catch (Exception e) {
                bad++;
                log.warn("XamPulse alert email failed {} reason={}", what, e.getClass().getSimpleName());
            }
        }
        return new int[] {ok, bad};
    }
}
