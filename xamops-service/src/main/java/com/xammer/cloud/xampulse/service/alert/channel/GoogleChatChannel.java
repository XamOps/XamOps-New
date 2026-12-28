package com.xammer.cloud.xampulse.service.alert.channel;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Google Chat space webhook: a cardsV2 card plus a text fallback. Updates about one incident share the thread key
 * {@code xamops-incident-<id>}, so an ACK or RESOLVE lands as a reply under the original alert.
 */
@Component("xpGoogleChatChannel")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class GoogleChatChannel implements NotificationChannel {

    static final String REPLY_OPTION = "messageReplyOption=REPLY_MESSAGE_FALLBACK_TO_NEW_THREAD";

    private final OutboundHttp http;
    private String frontendUrl;

    public GoogleChatChannel(OutboundHttp http) {
        this.http = http;
    }

    @Value("${app.frontend.url:}")
    public void setFrontendUrl(String frontendUrl) {
        this.frontendUrl = frontendUrl;
    }

    @Override
    public String kind() {
        return "GOOGLE_CHAT";
    }

    @Override
    public void send(ChannelConfig config, Notification n) throws Exception {
        DeliveryErrors.check(kind(), http.send(url(config.url(), n), payload(n), null));
    }

    /** Threads only work with a reply option; add it once, keeping the stored key and token. */
    static String url(String stored, Notification n) {
        if (n.incidentId() == null || stored == null || stored.contains("messageReplyOption=")) {
            return stored;
        }
        return stored + (stored.contains("?") ? "&" : "?") + REPLY_OPTION;
    }

    Map<String, Object> payload(Notification n) {
        String status = ChatCard.status(n.kind());
        String abs = ChatCard.absoluteLink(frontendUrl, n.deepLink());
        String id = n.incidentId() == null ? null : "xamops-incident-" + n.incidentId();

        List<Object> widgets = new ArrayList<>();
        widgets.add(decorated("Status", "<font color=\"" + ChatCard.colorHex(n) + "\">" + status + "</font>"));
        widgets.add(decorated("Severity", ChatCard.htmlEscape(n.severity())));
        widgets.add(decorated("Account", ChatCard.account(n)));
        if (n.hostLabel() != null) {
            widgets.add(decorated("Host", ChatCard.htmlEscape(n.hostLabel())));
        }
        String when = ChatCard.when(n);
        if (!when.isEmpty()) {
            widgets.add(decorated(ChatCard.timeLabel(n.kind()), when));
        }
        widgets.add(paragraph(ChatCard.truncate(ChatCard.htmlEscape(n.body()), 3000)));
        String change = ChatCard.recentChangeLine(n);
        if (change != null) {
            widgets.add(paragraph(ChatCard.htmlEscape(change)));
        }
        if (abs != null) {
            Map<String, Object> button = new LinkedHashMap<>();
            button.put("text", "Open in XamOps");
            button.put("onClick", Map.of("openLink", Map.of("url", abs)));
            widgets.add(Map.of("buttonList", Map.of("buttons", List.of(button))));
        }

        Map<String, Object> header = new LinkedHashMap<>();
        header.put("title", ChatCard.truncate(ChatCard.headline(n), 200));
        header.put("subtitle", status + " \u00b7 " + n.severity());
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("header", header);
        card.put("sections", List.of(Map.of("widgets", widgets)));
        Map<String, Object> cardV2 = new LinkedHashMap<>();
        cardV2.put("cardId", id == null ? "xamops-test" : id);
        cardV2.put("card", card);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", ChatCard.truncate(fallback(n, status, abs), 3500));
        if (id != null) {
            payload.put("thread", Map.of("threadKey", id));
        }
        payload.put("cardsV2", List.of(cardV2));
        return payload;
    }

    /** Chat's own text format: *bold* and &lt;url|label&gt; links; user text has &amp; &lt; &gt; escaped. */
    private static String fallback(Notification n, String status, String abs) {
        String prefix = "FIRED".equals(n.kind()) ? "" : "[" + status + "] ";
        String host = n.hostLabel() == null ? "" : "Host: " + ChatCard.slackEscape(n.hostLabel()) + "\n";
        String link = abs != null ? "\n<" + abs + "|Open in XamOps>" : (n.deepLink() == null ? "" : "\n" + n.deepLink());
        return prefix + "*" + ChatCard.slackEscape(n.title()) + "* (" + n.severity() + ")\n" + host + ChatCard.slackEscape(n.body()) + link;
    }

    private static Map<String, Object> decorated(String label, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("topLabel", label);
        m.put("text", value);
        return Map.of("decoratedText", m);
    }

    private static Map<String, Object> paragraph(String text) {
        return Map.of("textParagraph", Map.of("text", text));
    }
}
