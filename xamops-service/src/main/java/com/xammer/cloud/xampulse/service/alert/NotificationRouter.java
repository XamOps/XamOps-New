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

/**
 * Decides whether and where a notification goes. Silences suppress delivery (the incident still exists), repeats of
 * the same firing inside the dedupe window are dropped, and demo-data alerts never reach external channels.
 *
 * <p>An alert with its own email recipients emails them instead of the account's email channels; its Slack, Teams and
 * webhook channels are unaffected.
 */
@Service("xpNotificationRouter")
public class NotificationRouter {

    private static final Logger log = LoggerFactory.getLogger(NotificationRouter.class);

    public enum Status { SENT, SUPPRESSED_SILENCED, SUPPRESSED_DEDUPE, SKIPPED_DEMO, NO_CHANNELS, FAILED }

    public record Result(Status status, int delivered, int failed) {}

    private final ChannelService channels;
    private final Cache<String, Instant> lastSent = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofHours(24)).maximumSize(100_000).build();
    /** Resolves an alert's own email recipients; absent in some tests, where such a list sends nothing. */
    private AlertRecipientService recipients;

    public NotificationRouter(ChannelService channels) {
        this.channels = channels;
    }

    @Autowired(required = false)
    public void setRecipients(AlertRecipientService recipients) {
        this.recipients = recipients;
    }

    public Result route(Long accountId, Long ruleId, String groupKey, Duration dedupe, List<Long> channelIds,
                        Notification n, boolean silenced, Instant now) {
        return route(accountId, ruleId, groupKey, dedupe, channelIds, null, n, silenced, now);
    }

    /** As above; emailRecipients, when set, replace the email channels among channelIds. */
    public Result route(Long accountId, Long ruleId, String groupKey, Duration dedupe, List<Long> channelIds,
                        XpEmailRecipients emailRecipients, Notification n, boolean silenced, Instant now) {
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
        for (Long id : noChannels ? List.<Long>of() : channelIds) {
            try {
                String kind = channels.kindOf(id, accountId);
                if (emailRecipients != null && "EMAIL".equals(kind)) {
                    continue; // the rule's own recipients take the place of the account's email channel
                }
                ChannelConfig cfg = channels.load(id, accountId);
                if (kind == null || cfg == null) {
                    bad++;
                    continue;
                }
                channels.sender(kind).send(cfg, n);
                ok++;
            } catch (Exception e) {
                bad++;
                // No destination or payload in the log line.
                log.warn("XamPulse notification failed rule={} channel={} reason={}", ruleId, id, e.getClass().getSimpleName());
            }
        }
        int[] sent = email(emailTo, n, "rule=" + ruleId);
        ok += sent[0];
        bad += sent[1];
        return new Result(ok > 0 ? Status.SENT : Status.FAILED, ok, bad);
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
            channels.sender(kind).send(cfg, n);
            return new Result(Status.SENT, 1, 0);
        } catch (Exception e) {
            log.warn("XamPulse predefined notification failed incident={} channel={} reason={}",
                    n.incidentId(), channelId, e.getClass().getSimpleName());
            return new Result(Status.FAILED, 0, 1);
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
