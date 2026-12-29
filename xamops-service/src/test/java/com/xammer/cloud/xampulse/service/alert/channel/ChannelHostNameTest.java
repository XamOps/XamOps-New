package com.xammer.cloud.xampulse.service.alert.channel;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Slack, Teams and webhooks name the host the same way the email does: "Name (instance-id)". */
class ChannelHostNameTest {

    private static final String ID = "i-0abc1234def567890";
    private static final String URL = "https://hooks.example.com/x";

    private OutboundHttp http;
    private final ChannelConfig config = new ChannelConfig(null, URL);

    @BeforeEach
    void setUp() throws Exception {
        http = okHttp();
    }

    private static OutboundHttp okHttp() throws Exception {
        OutboundHttp h = mock(OutboundHttp.class);
        when(h.send(any(), any(), any())).thenReturn(new OutboundHttp.Response(200, null, "ok"));
        return h;
    }

    @Test
    void slack_addsHostLineWithNameAndId() throws Exception {
        new SlackChannel(http).send(config, EmailChannelTest.alert(ID, "web-prod-1", "High CPU on web-prod-1 (" + ID + ")"));

        assertThat(text(posted())).isEqualTo("[FIRED] web-prod-1 (" + ID + ") \u2014 High CPU (HIGH)");
    }

    @Test
    void slack_withoutName_showsInstanceId_andNonHostHasNoHostLine() throws Exception {
        new SlackChannel(http).send(config, EmailChannelTest.alert(ID, null, "High CPU on " + ID));
        assertThat(text(posted())).isEqualTo("[FIRED] " + ID + " \u2014 High CPU (HIGH)");

        OutboundHttp other = okHttp();
        new SlackChannel(other).send(config, EmailChannelTest.alert("checkout-service", null, "Error rate"));
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(other).send(eq(URL), payload.capture(), any());
        assertThat(text(payload.getValue())).isEqualTo("[FIRED] High CPU (HIGH)");
    }

    @Test
    void slack_escapesMarkupInTheName() throws Exception {
        new SlackChannel(http).send(config, EmailChannelTest.alert(ID, "<!channel> & co", "High CPU"));

        Object payload = posted();
        assertThat(text(payload)).isEqualTo("[FIRED] &lt;!channel&gt; &amp; co (" + ID + ") \u2014 High CPU (HIGH)");
        Map<?, ?> attachment = (Map<?, ?>) ((List<?>) ((Map<?, ?>) payload).get("attachments")).get(0);
        List<?> blocks = (List<?>) attachment.get("blocks");
        // The header is plain_text, which Slack never reads as markup; the mrkdwn fields are escaped.
        Map<?, ?> header = (Map<?, ?>) ((Map<?, ?>) blocks.get(0)).get("text");
        assertThat(header.get("type")).isEqualTo("plain_text");
        assertThat(header.get("text")).isEqualTo("<!channel> & co (" + ID + ") \u2014 High CPU");
        List<?> fields = (List<?>) ((Map<?, ?>) blocks.get(2)).get("fields");
        assertThat(fields).anySatisfy(f -> assertThat(((Map<?, ?>) f).get("text"))
                .isEqualTo("*Host*\n&lt;!channel&gt; &amp; co (" + ID + ")"));
        assertThat(fields.toString()).doesNotContain("<!channel>");
    }

    @Test
    void teams_addsHostLineWithNameAndId() throws Exception {
        new TeamsChannel(http).send(config, EmailChannelTest.alert(ID, "web-prod-1", "Load averaged 9.2."));

        Map<?, ?> attachment = (Map<?, ?>) ((List<?>) ((Map<?, ?>) posted()).get("attachments")).get(0);
        List<?> body = (List<?>) ((Map<?, ?>) attachment.get("content")).get("body");
        assertThat(((Map<?, ?>) body.get(2)).get("text")).isEqualTo("Load averaged 9.2.");
        List<Object> facts = new java.util.ArrayList<>((List<?>) ((Map<?, ?>) body.get(3)).get("facts"));
        // Parentheses are plain text in Adaptive Card markdown; only [ ] * _ are escaped, so the host reads cleanly.
        assertThat(facts).contains(Map.of("title", "Host", "value", "web-prod-1 (" + ID + ")"));
    }

    @Test
    void webhook_sendsHostNameNextToInstanceId() throws Exception {
        new WebhookChannel(http).send(config, EmailChannelTest.alert(ID, "web-prod-1", "High CPU on web-prod-1 (" + ID + ")"));

        Map<?, ?> body = (Map<?, ?>) posted();
        assertThat(body.get("instanceId")).isEqualTo(ID);
        assertThat(body.get("hostName")).isEqualTo("web-prod-1");
        assertThat(body.get("message")).isEqualTo("High CPU on web-prod-1 (" + ID + ")");
    }

    @Test
    void webhook_withoutName_sendsNullHostName() throws Exception {
        new WebhookChannel(http).send(config, EmailChannelTest.alert(ID, null, "High CPU on " + ID));

        Map<?, ?> body = (Map<?, ?>) posted();
        assertThat(body.containsKey("hostName")).isTrue();
        assertThat(body.get("hostName")).isNull();
    }

    @Test
    void oldConstructor_hasNoHostName() {
        Notification n = new Notification("FIRED", "t", "b", "HIGH", 7L, ID, 1L, null, Instant.now());

        assertThat(n.hostName()).isNull();
        assertThat(n.hostLabel()).isEqualTo(ID);
    }

    private Object posted() throws Exception {
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(http).send(eq(URL), payload.capture(), any());
        return payload.getValue();
    }

    private static String text(Object payload) {
        return (String) ((Map<?, ?>) payload).get("text");
    }
}
