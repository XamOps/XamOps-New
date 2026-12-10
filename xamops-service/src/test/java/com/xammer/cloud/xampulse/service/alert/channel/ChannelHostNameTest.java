package com.xammer.cloud.xampulse.service.alert.channel;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Slack, Teams and webhooks name the host the same way the email does: "Name (instance-id)". */
class ChannelHostNameTest {

    private static final String ID = "i-0abc1234def567890";
    private static final String URL = "https://hooks.example.com/x";

    private OutboundHttp http;
    private final ChannelConfig config = new ChannelConfig(null, URL);

    @BeforeEach
    void setUp() {
        http = mock(OutboundHttp.class);
    }

    @Test
    void slack_addsHostLineWithNameAndId() throws Exception {
        new SlackChannel(http).send(config, EmailChannelTest.alert(ID, "web-prod-1", "High CPU on web-prod-1 (" + ID + ")"));

        assertThat(text(posted())).isEqualTo("*High CPU* (HIGH)\nHost: web-prod-1 (" + ID + ")\nHigh CPU on web-prod-1 ("
                + ID + ")\n/xampulse/alerts?incident=42");
    }

    @Test
    void slack_withoutName_showsInstanceId_andNonHostHasNoHostLine() throws Exception {
        new SlackChannel(http).send(config, EmailChannelTest.alert(ID, null, "High CPU on " + ID));
        assertThat(text(posted())).contains("\nHost: " + ID + "\n");

        OutboundHttp other = mock(OutboundHttp.class);
        new SlackChannel(other).send(config, EmailChannelTest.alert("checkout-service", null, "Error rate"));
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(other).postJson(eq(URL), payload.capture());
        assertThat(text(payload.getValue())).doesNotContain("Host:");
    }

    @Test
    void slack_escapesMarkupInTheName() throws Exception {
        new SlackChannel(http).send(config, EmailChannelTest.alert(ID, "<!channel> & co", "High CPU"));

        assertThat(text(posted())).contains("Host: &lt;!channel&gt; &amp; co (" + ID + ")");
    }

    @Test
    void teams_addsHostLineWithNameAndId() throws Exception {
        new TeamsChannel(http).send(config, EmailChannelTest.alert(ID, "web-prod-1", "Load averaged 9.2."));

        assertThat(text(posted())).isEqualTo("Host: web-prod-1 (" + ID + ")\n\nLoad averaged 9.2.\n\n/xampulse/alerts?incident=42");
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
        verify(http).postJson(eq(URL), payload.capture());
        return payload.getValue();
    }

    private static String text(Object payload) {
        return (String) ((Map<?, ?>) payload).get("text");
    }
}
