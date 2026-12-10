package com.xammer.cloud.xampulse.service.alert.channel;

import org.springframework.stereotype.Component;

import java.util.Map;

@Component("xpSlackChannel")
public class SlackChannel implements NotificationChannel {

    private final OutboundHttp http;

    public SlackChannel(OutboundHttp http) {
        this.http = http;
    }

    @Override
    public String kind() {
        return "SLACK";
    }

    @Override
    public void send(ChannelConfig config, Notification n) throws Exception {
        String link = n.deepLink() == null ? "" : "\n" + n.deepLink();
        String host = n.hostLabel() == null ? "" : "Host: " + slackEscape(n.hostLabel()) + "\n";
        http.postJson(config.url(), Map.of("text", "*" + n.title() + "* (" + n.severity() + ")\n" + host + n.body() + link));
    }

    /** Slack reads &lt; &gt; &amp; as markup; a Name tag is user text and must not become a link or mention. */
    private static String slackEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
