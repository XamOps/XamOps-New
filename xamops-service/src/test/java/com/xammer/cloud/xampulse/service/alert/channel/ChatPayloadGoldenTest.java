package com.xammer.cloud.xampulse.service.alert.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Exact chat payloads (golden files) plus escaping, size and URL rules. */
class ChatPayloadGoldenTest {

    private static final String ID = "i-0abc1234def567890";
    private static final Instant AT = Instant.parse("2026-12-29T10:05:00Z");
    private static final String BASE = "https://live.xamops.com";
    private static final String SLACK_URL = "https://hooks.slack.com/services/T0/B0/SECRET";
    private static final String TEAMS_URL = "https://x.environment.api.powerplatform.com/powerautomate/automations/direct/workflows/abc/triggers/manual/paths/invoke?sig=s";
    private static final String GOOGLE_URL = "https://chat.googleapis.com/v1/spaces/AAAA/messages?key=K&token=T";
    private static final String HOOK_URL = "https://hooks.example.com/x";
    private static final String EVIL = "<!channel> & <https://evil|x>";

    private final ObjectMapper mapper = new ObjectMapper();
    private OutboundHttp http;

    @BeforeEach
    void setUp() throws Exception {
        http = mock(OutboundHttp.class);
        when(http.send(anyString(), any(), any())).thenReturn(new OutboundHttp.Response(200, null, "ok"));
    }

    private static Notification fired() {
        return new Notification("FIRED", "High CPU", "CPU averaged 92% for 5 minutes (threshold 85%).", "HIGH", 7L, ID, 42L,
                "/xampulse/alerts?incident=42", AT, "web-prod-1");
    }

    private static Notification recovered() {
        return new Notification("RESOLVED", "High CPU", "CPU is back under 85%.", "HIGH", 7L, ID, null,
                "/xampulse/alerts", AT, "web-prod-1");
    }

    private static Notification acked() {
        return new Notification("ACKED", "High CPU", "alice acknowledged the incident", "HIGH", 7L, ID, 42L,
                "/xampulse/alerts?incident=42", AT, "web-prod-1");
    }

    private static Notification hostile(String text) {
        return new Notification("FIRED", text, text, "HIGH", 7L, ID, 42L, "/xampulse/alerts?incident=42", AT, text);
    }

    private SlackChannel slack() {
        SlackChannel c = new SlackChannel(http);
        c.setFrontendUrl(BASE);
        return c;
    }

    private TeamsChannel teams() {
        TeamsChannel c = new TeamsChannel(http);
        c.setFrontendUrl(BASE);
        return c;
    }

    private GoogleChatChannel google() {
        GoogleChatChannel c = new GoogleChatChannel(http);
        c.setFrontendUrl(BASE);
        return c;
    }

    private Object sent(String url) throws Exception {
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(http).send(eq(url), payload.capture(), any());
        return payload.getValue();
    }

    private void assertGolden(String fixture, Object payload) throws Exception {
        JsonNode expected;
        try (InputStream in = getClass().getResourceAsStream("/xampulse/chat/" + fixture)) {
            assertThat(in).as(fixture).isNotNull();
            expected = mapper.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        JsonNode actual = mapper.valueToTree(payload);
        assertEquals(expected, actual, fixture + " differs; actual:\n" + mapper.writerWithDefaultPrettyPrinter().writeValueAsString(actual));
    }

    // ---- goldens ----

    @Test
    void slackFired() throws Exception {
        slack().send(new ChannelConfig(null, SLACK_URL), fired());
        assertGolden("slack-fired.json", sent(SLACK_URL));
    }

    @Test
    void slackRecovered() throws Exception {
        slack().send(new ChannelConfig(null, SLACK_URL), recovered());
        assertGolden("slack-recovered.json", sent(SLACK_URL));
    }

    @Test
    void teamsFired() throws Exception {
        teams().send(new ChannelConfig(null, TEAMS_URL), fired());
        assertGolden("teams-fired.json", sent(TEAMS_URL));
    }

    @Test
    void googleChatFired() throws Exception {
        google().send(new ChannelConfig(null, GOOGLE_URL), fired());
        assertGolden("google-chat-fired.json", sent(GOOGLE_URL + "&" + GoogleChatChannel.REPLY_OPTION));
    }

    @Test
    void googleChatAcked() throws Exception {
        google().send(new ChannelConfig(null, GOOGLE_URL), acked());
        assertGolden("google-chat-acked.json", sent(GOOGLE_URL + "&" + GoogleChatChannel.REPLY_OPTION));
    }

    // ---- escaping ----

    @Test
    void slackEscapesTitleBodyAndHost() throws Exception {
        slack().send(new ChannelConfig(null, SLACK_URL), hostile(EVIL));
        String json = mapper.writeValueAsString(sent(SLACK_URL));
        Map<?, ?> payload = mapper.readValue(json, Map.class);
        String text = (String) payload.get("text");
        assertThat(text).startsWith("[FIRED] &lt;!channel&gt; &amp; &lt;https://evil|x&gt; (").doesNotContain("\n");
        assertThat(text).doesNotContain("<!channel>").doesNotContain("<https://evil");
        Map<?, ?> attachment = (Map<?, ?>) ((List<?>) payload.get("attachments")).get(0);
        List<?> blocks = (List<?>) attachment.get("blocks");
        // Every mrkdwn block (all but the plain_text header) carries the escaped form only.
        String mrkdwn = mapper.writeValueAsString(blocks.subList(1, blocks.size()));
        assertThat(mrkdwn).contains("&lt;!channel&gt; &amp; &lt;https://evil|x&gt;").doesNotContain("<!channel>").doesNotContain("<https://evil");
        Map<?, ?> header = (Map<?, ?>) ((Map<?, ?>) blocks.get(0)).get("text");
        assertThat(header.get("type")).isEqualTo("plain_text");
    }

    @Test
    void teamsEscapesMarkdownLinks() throws Exception {
        teams().send(new ChannelConfig(null, TEAMS_URL), hostile("[x](https://evil)"));
        String json = mapper.writeValueAsString(sent(TEAMS_URL));
        assertThat(json).doesNotContain("[x](https://evil)");
        assertThat(json).contains("\\\\[x\\\\](https://evil)");
    }

    @Test
    void googleEscapesHtml() throws Exception {
        google().send(new ChannelConfig(null, GOOGLE_URL), hostile("<b>bold</b>"));
        Map<?, ?> payload = mapper.readValue(mapper.writeValueAsString(sent(GOOGLE_URL + "&" + GoogleChatChannel.REPLY_OPTION)), Map.class);
        assertThat(payload.containsKey("text")).as("Chat would show text above the card").isFalse();
        Map<?, ?> card = (Map<?, ?>) ((Map<?, ?>) ((List<?>) payload.get("cardsV2")).get(0)).get("card");
        String widgets = mapper.writeValueAsString(card.get("sections"));
        assertThat(widgets).contains("&lt;b&gt;bold&lt;/b&gt;").doesNotContain("<b>");
    }

    // ---- size, URL, threads ----

    @Test
    void teamsCardStaysUnder28KbWithAHugeBody() throws Exception {
        Notification big = new Notification("FIRED", "High CPU", "x*".repeat(10_000), "HIGH", 7L, ID, 42L,
                "/xampulse/alerts?incident=42", AT, "web-prod-1");
        teams().send(new ChannelConfig(null, TEAMS_URL), big);
        assertThat(mapper.writeValueAsBytes(sent(TEAMS_URL)).length).isLessThanOrEqualTo(28 * 1024);
    }

    @Test
    void googleUrlGetsTheReplyOptionOnceAndKeepsKeyAndToken() throws Exception {
        String already = GOOGLE_URL + "&" + GoogleChatChannel.REPLY_OPTION;
        assertEquals(already, GoogleChatChannel.url(GOOGLE_URL, fired()));
        assertEquals(already, GoogleChatChannel.url(already, fired()));
        assertThat(GoogleChatChannel.url(GOOGLE_URL, fired())).contains("key=K").contains("token=T");
        assertEquals(GOOGLE_URL, GoogleChatChannel.url(GOOGLE_URL, recovered()));
    }

    @Test
    void googleWithoutIncidentHasNoThread() throws Exception {
        google().send(new ChannelConfig(null, GOOGLE_URL), recovered());
        Map<?, ?> payload = (Map<?, ?>) sent(GOOGLE_URL);
        assertThat(payload.containsKey("thread")).isFalse();
        Map<?, ?> cardV2 = (Map<?, ?>) ((List<?>) payload.get("cardsV2")).get(0);
        assertEquals("xamops-test", cardV2.get("cardId"));
    }

    // ---- webhook signing ----

    @Test
    void webhookWithSecretSignsWithIt() throws Exception {
        new WebhookChannel(http).send(new ChannelConfig(null, HOOK_URL, "s3cret"), fired());
        verify(http).send(eq(HOOK_URL), any(), eq("s3cret"));
    }

    @Test
    void webhookWithoutSecretSendsNoSignature() throws Exception {
        new WebhookChannel(http).send(new ChannelConfig(null, HOOK_URL), fired());
        verify(http).send(eq(HOOK_URL), any(), isNull());
    }

    // ---- errors ----

    @Test
    void rateLimitBecomesARetryableDeliveryException() throws Exception {
        when(http.send(anyString(), any(), any())).thenReturn(new OutboundHttp.Response(429, Duration.ofSeconds(3), ""));
        DeliveryException e = assertThrows(DeliveryException.class, () -> slack().send(new ChannelConfig(null, SLACK_URL), fired()));
        assertThat(e.retryable()).isTrue();
        assertEquals(Duration.ofSeconds(3), e.retryAfter());
        assertEquals("HTTP_429", e.reason());
    }
}
