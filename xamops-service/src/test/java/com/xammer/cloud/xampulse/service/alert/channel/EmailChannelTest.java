package com.xammer.cloud.xampulse.service.alert.channel;

import com.xammer.cloud.service.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** The XamPulse alert email names the host as "Name (instance-id)", like the CloudSitter emails. */
class EmailChannelTest {

    private static final String ID = "i-0abc1234def567890";
    private static final String TO = "ops@example.com";

    private EmailService emailService;
    private EmailChannel channel;

    @BeforeEach
    void setUp() {
        emailService = mock(EmailService.class);
        channel = new EmailChannel(emailService);
    }

    @Test
    void hostWithName_showsNameAndIdInSubjectAndHostLine() {
        Sent sent = send(alert(ID, "web-prod-1", "High CPU on web-prod-1 (" + ID + ") (value 92.00)"));

        assertThat(sent.subject).isEqualTo("[XamPulse HIGH] High CPU \u2014 web-prod-1 (" + ID + ")");
        assertThat(sent.html).contains("<p>Host: web-prod-1 (" + ID + ")</p>");
        assertThat(sent.html).contains("High CPU on web-prod-1 (" + ID + ") (value 92.00)");
    }

    @Test
    void hostCheckWhoseTextNamesNoHost_stillGetsTheHostLine() {
        Sent sent = send(alert(ID, "web-prod-1", "Load averaged 9.2 over 10 minutes on 4 CPU cores."));

        assertThat(sent.html).contains("<p>Host: web-prod-1 (" + ID + ")</p>");
    }

    @Test
    void hostWithoutName_showsInstanceId() {
        Sent sent = send(alert(ID, null, "High CPU on " + ID));

        assertThat(sent.subject).isEqualTo("[XamPulse HIGH] High CPU \u2014 " + ID);
        assertThat(sent.html).contains("<p>Host: " + ID + "</p>");
    }

    @Test
    void groupThatIsNotAnInstance_isNotCalledAHost() {
        Sent sent = send(alert("checkout-service", null, "Error rate is firing on checkout-service"));

        assertThat(sent.subject).isEqualTo("[XamPulse HIGH] High CPU");
        assertThat(sent.html).doesNotContain("Host:");
    }

    @Test
    void notificationWithoutInstance_isUnchanged() {
        Sent sent = send(new Notification("TEST", "XamPulse test notification", "This is a test message.", "LOW",
                7L, null, null, null, Instant.now()));

        assertThat(sent.subject).isEqualTo("[XamPulse LOW] XamPulse test notification");
        assertThat(sent.html).doesNotContain("Host:");
    }

    @Test
    void hostName_isHtmlEscaped() {
        Sent sent = send(alert(ID, "<b>evil</b>", "High CPU"));

        assertThat(sent.html).doesNotContain("<b>evil</b>");
        assertThat(sent.html).contains("Host: &lt;b&gt;evil&lt;/b&gt; (" + ID + ")");
    }

    @Test
    void everyRecipientGetsTheSameEmail() {
        channel.send(new ChannelConfig(List.of("a@example.com", "b@example.com"), null), alert(ID, "web-prod-1", "High CPU"));

        verify(emailService, times(2)).sendHtmlEmail(anyString(),
                eq("[XamPulse HIGH] High CPU \u2014 web-prod-1 (" + ID + ")"), any());
    }

    static Notification alert(String instanceId, String hostName, String body) {
        return new Notification("FIRED", "High CPU", body, "HIGH", 7L, instanceId, 42L,
                "/xampulse/alerts?incident=42", Instant.now(), hostName);
    }

    private Sent send(Notification n) {
        channel.send(new ChannelConfig(List.of(TO), null), n);
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendHtmlEmail(eq(TO), subject.capture(), html.capture());
        return new Sent(subject.getValue(), html.getValue());
    }

    private record Sent(String subject, String html) {}
}
