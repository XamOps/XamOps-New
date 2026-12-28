package com.xammer.cloud.xampulse.service.alert.channel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Microsoft Teams through a Workflows "Send webhook alerts to a channel" URL: an Adaptive Card in a message envelope,
 * kept under Teams' 28 KB message limit.
 */
@Component("xpTeamsChannel")
public class TeamsChannel implements NotificationChannel {

    static final int MAX_BYTES = 28 * 1024;
    private static final int MAX_BODY = 4000;
    private static final ObjectMapper SIZER = new ObjectMapper();

    private final OutboundHttp http;
    private String frontendUrl;

    public TeamsChannel(OutboundHttp http) {
        this.http = http;
    }

    @Value("${app.frontend.url:}")
    public void setFrontendUrl(String frontendUrl) {
        this.frontendUrl = frontendUrl;
    }

    @Override
    public String kind() {
        return "TEAMS";
    }

    @Override
    public void send(ChannelConfig config, Notification n) throws Exception {
        DeliveryErrors.check(kind(), http.send(config.url(), payload(n), null));
    }

    Map<String, Object> payload(Notification n) {
        String body = ChatCard.markdownEscape(n.body());
        int max = MAX_BODY;
        Map<String, Object> payload = build(n, ChatCard.truncate(body, max));
        while (size(payload) > MAX_BYTES && max > 100) {
            max /= 2;
            payload = build(n, ChatCard.truncate(body, max));
        }
        return payload;
    }

    private Map<String, Object> build(Notification n, String body) {
        String color = ChatCard.teamsColor(n);
        List<Object> items = new ArrayList<>();
        Map<String, Object> headline = text(ChatCard.markdownEscape(ChatCard.headline(n)));
        headline.put("weight", "Bolder");
        headline.put("size", "Medium");
        headline.put("wrap", true);
        headline.put("color", color);
        items.add(headline);
        Map<String, Object> status = text(ChatCard.status(n.kind()));
        status.put("weight", "Bolder");
        status.put("color", color);
        status.put("spacing", "None");
        items.add(status);
        Map<String, Object> bodyBlock = text(body);
        bodyBlock.put("wrap", true);
        items.add(bodyBlock);
        List<Object> facts = new ArrayList<>();
        facts.add(fact("Severity", ChatCard.markdownEscape(n.severity())));
        facts.add(fact("Account", ChatCard.account(n)));
        if (n.hostLabel() != null) {
            facts.add(fact("Host", ChatCard.markdownEscape(n.hostLabel())));
        }
        String when = ChatCard.when(n);
        if (!when.isEmpty()) {
            facts.add(fact(ChatCard.timeLabel(n.kind()), when));
        }
        Map<String, Object> factSet = new LinkedHashMap<>();
        factSet.put("type", "FactSet");
        factSet.put("facts", facts);
        items.add(factSet);
        items.add(subtle(ChatCard.context(n)));
        String change = ChatCard.recentChangeLine(n);
        if (change != null) {
            items.add(subtle(ChatCard.markdownEscape(change)));
        }

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        card.put("body", items);
        String abs = ChatCard.absoluteLink(frontendUrl, n.deepLink());
        if (abs != null) {
            Map<String, Object> open = new LinkedHashMap<>();
            open.put("type", "Action.OpenUrl");
            open.put("title", "Open in XamOps");
            open.put("url", abs);
            card.put("actions", List.of(open));
        }
        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("contentType", "application/vnd.microsoft.card.adaptive");
        attachment.put("content", card);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "message");
        message.put("attachments", List.of(attachment));
        return message;
    }

    static int size(Object payload) {
        try {
            return SIZER.writeValueAsBytes(payload).length;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Teams card could not be serialised", e);
        }
    }

    private static Map<String, Object> text(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "TextBlock");
        m.put("text", text);
        return m;
    }

    private static Map<String, Object> subtle(String text) {
        Map<String, Object> m = text(text);
        m.put("isSubtle", true);
        m.put("size", "Small");
        m.put("wrap", true);
        return m;
    }

    private static Map<String, Object> fact(String title, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("value", value);
        return m;
    }
}
