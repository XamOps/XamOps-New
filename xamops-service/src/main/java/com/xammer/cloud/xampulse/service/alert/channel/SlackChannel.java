package com.xammer.cloud.xampulse.service.alert.channel;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Slack incoming webhook: a Block Kit card in a coloured attachment, with a one-line headline as the notification text. */
@Component("xpSlackChannel")
public class SlackChannel implements NotificationChannel {

    private final OutboundHttp http;
    private String frontendUrl;

    public SlackChannel(OutboundHttp http) {
        this.http = http;
    }

    @Value("${app.frontend.url:}")
    public void setFrontendUrl(String frontendUrl) {
        this.frontendUrl = frontendUrl;
    }

    @Override
    public String kind() {
        return "SLACK";
    }

    @Override
    public void send(ChannelConfig config, Notification n) throws Exception {
        DeliveryErrors.check(kind(), http.send(config.url(), payload(n), null));
    }

    Map<String, Object> payload(Notification n) {
        String status = ChatCard.status(n.kind());
        String abs = ChatCard.absoluteLink(frontendUrl, n.deepLink());

        List<Object> blocks = new ArrayList<>();
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("type", "header");
        header.put("text", plain(ChatCard.truncate(ChatCard.headline(n), 150)));
        blocks.add(header);
        blocks.add(section(mrkdwn("*" + status + "* \u00b7 " + ChatCard.truncate(esc(n.body()), 2900))));
        List<Object> fields = new ArrayList<>();
        fields.add(mrkdwn("*Severity*\n" + esc(n.severity())));
        fields.add(mrkdwn("*Account*\n" + ChatCard.account(n)));
        if (n.hostLabel() != null) {
            fields.add(mrkdwn("*Host*\n" + esc(n.hostLabel())));
        }
        String when = ChatCard.when(n);
        if (!when.isEmpty()) {
            fields.add(mrkdwn("*" + ChatCard.timeLabel(n.kind()) + "*\n" + when));
        }
        Map<String, Object> fieldSection = new LinkedHashMap<>();
        fieldSection.put("type", "section");
        fieldSection.put("fields", fields);
        blocks.add(fieldSection);
        List<Object> context = new ArrayList<>();
        context.add(mrkdwn(ChatCard.context(n)));
        String change = ChatCard.recentChangeLine(n);
        if (change != null) {
            context.add(mrkdwn(esc(change)));
        }
        Map<String, Object> contextBlock = new LinkedHashMap<>();
        contextBlock.put("type", "context");
        contextBlock.put("elements", context);
        blocks.add(contextBlock);
        if (abs != null) {
            blocks.add(section(mrkdwn("<" + abs + "|Open in XamOps>")));
        }

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("color", ChatCard.colorHex(n));
        attachment.put("blocks", blocks);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", fallback(n, status));
        payload.put("attachments", List.of(attachment));
        return payload;
    }

    /**
     * The notification text: one headline line, never the body. Top-level text is only a notification fallback when the
     * message has top-level blocks, otherwise "this is the main body text of the message"
     * (https://docs.slack.dev/reference/methods/chat.postMessage#text-blocks-attachments). Our blocks sit in an
     * attachment for the colour bar, so Slack shows this line above the card.
     */
    private static String fallback(Notification n, String status) {
        return ChatCard.truncate("[" + status + "] " + esc(ChatCard.headline(n)) + " (" + esc(n.severity()) + ")", 300);
    }
    /** Slack reads &lt; &gt; &amp; as markup; names, titles and bodies are user text and must not become links or mentions. */
    private static String esc(String s) {
        return ChatCard.slackEscape(s);
    }

    private static Map<String, Object> plain(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "plain_text");
        m.put("text", text);
        return m;
    }

    private static Map<String, Object> mrkdwn(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "mrkdwn");
        m.put("text", text);
        return m;
    }

    private static Map<String, Object> section(Map<String, Object> text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "section");
        m.put("text", text);
        return m;
    }
}
