package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpChannel;
import com.xammer.cloud.xampulse.dto.XpChannelConfig;
import com.xammer.cloud.xampulse.dto.XpChannelInput;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpChannelRepository;
import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.DeliveryException;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.alert.channel.NotificationChannel;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChannelServiceValidationTest {

    private static final long ACCOUNT = 7L;
    private static final String RETIRED = "Office 365 connectors were retired in May 2026; create a Workflows webhook";
    private static final String GOOGLE = "https://chat.googleapis.com/v1/spaces/AAAA/messages?key=K&token=T";

    private final ObjectMapper mapper = new ObjectMapper();
    private XpChannelRepository repo;
    private ChannelService service;
    private final ClientUserDetails user = mock(ClientUserDetails.class);
    private final List<Notification> slackSent = new ArrayList<>();
    private Exception slackFailure;

    @BeforeEach
    void setUp() throws Exception {
        repo = mock(XpChannelRepository.class);
        XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
        CloudAccount account = new CloudAccount();
        account.setId(ACCOUNT);
        when(guard.accessibleAccounts(any())).thenReturn(List.of(account));
        when(repo.save(any())).thenAnswer(inv -> {
            XpChannel e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(1L);
            }
            return e;
        });
        InetAddress publicIp = InetAddress.getByName("93.184.216.34");
        NotificationChannel slack = new NotificationChannel() {
            public String kind() {
                return "SLACK";
            }

            public void send(ChannelConfig config, Notification n) throws Exception {
                slackSent.add(n);
                if (slackFailure != null) {
                    throw slackFailure;
                }
            }
        };
        service = new ChannelService(repo, guard, mapper, new OutboundUrlGuard(host -> List.of(publicIp)), List.of(slack));
    }

    private com.xammer.cloud.xampulse.dto.XpChannel create(String kind, String url) {
        return service.create(user, new XpChannelInput(null, ACCOUNT, kind, "c", new XpChannelConfig(null, url)));
    }

    private void rejected(String kind, String url, String message) {
        assertThatThrownBy(() -> create(kind, url)).isInstanceOf(XamPulseException.class).hasMessage(message);
    }

    private XpChannel stored(long id, String kind, String json) {
        XpChannel e = new XpChannel();
        e.setId(id);
        e.setCloudAccountId(ACCOUNT);
        e.setKind(kind);
        e.setName("old");
        e.setConfigEnc(json);
        when(repo.findByIdAndCloudAccountIdIn(eq(id), anyCollection())).thenReturn(Optional.of(e));
        when(repo.findByCloudAccountId(ACCOUNT)).thenReturn(List.of(e));
        return e;
    }

    @Test
    void slackNeedsAnIncomingWebhookHost() {
        assertThat(create("SLACK", "https://hooks.slack.com/services/T0/B0/X").kind()).isEqualTo("SLACK");
        assertThat(create("SLACK", "https://HOOKS.slack-gov.com/services/T0/B0/X").warning()).isNull();
        rejected("SLACK", "https://example.com/x", "A Slack channel needs an incoming webhook URL from hooks.slack.com.");
    }

    @Test
    void teamsAcceptsWorkflowsUrlsAndRejectsRetiredConnectors() {
        assertThat(create("TEAMS", "https://x.environment.api.powerplatform.com/powerautomate/automations/direct/workflows/a/triggers/manual/paths/invoke?sig=s")
                .warning()).isNull();
        assertThat(create("TEAMS", "https://prod-1.westus.logic.azure.com/workflows/a/triggers/manual/paths/invoke?sig=s").warning())
                .startsWith("Check this URL: Power Automate moved workflow URLs to *.environment.api.powerplatform.com.");
        rejected("TEAMS", "https://acme.webhook.office.com/webhookb2/x", RETIRED);
        rejected("TEAMS", "https://outlook.office.com/webhook/x", RETIRED);
        rejected("TEAMS", "https://example.com/x",
                "A Teams channel needs a Workflows webhook URL (channel > Workflows > Send webhook alerts to a channel).");
    }

    @Test
    void googleChatNeedsTheSpaceWebhookUrl() {
        assertThat(create("GOOGLE_CHAT", GOOGLE).kind()).isEqualTo("GOOGLE_CHAT");
        String message = "A Google Chat channel needs the space's webhook URL: https://chat.googleapis.com/v1/spaces/\u2026/messages?key=\u2026&token=\u2026";
        rejected("GOOGLE_CHAT", "https://chat.example.com/v1/spaces/AAAA/messages?key=K&token=T", message);
        rejected("GOOGLE_CHAT", "https://chat.googleapis.com/v1/spaces/AAAA/members?key=K&token=T", message);
        rejected("GOOGLE_CHAT", "https://chat.googleapis.com/v1/spaces/AAAA/messages?key=K", message);
        rejected("GOOGLE_CHAT", "https://chat.googleapis.com/v1/spaces/AAAA/messages?key=K&token=", message);
    }

    @Test
    void webhookIsAsOpenAsBefore() {
        assertThat(create("WEBHOOK", "https://anything.example.org/hook").kind()).isEqualTo("WEBHOOK");
        rejected("WEBHOOK", "http://anything.example.org/hook", "Only https URLs are allowed.");
    }

    @Test
    void renamingAStoredRetiredTeamsChannelStillWorksAndIsFlagged() {
        stored(5L, "TEAMS", "{\"to\":[],\"url\":\"https://outlook.office.com/webhook/x\"}");

        com.xammer.cloud.xampulse.dto.XpChannel renamed = service.update(user, 5L,
                new XpChannelInput(5L, ACCOUNT, "TEAMS", "renamed", new XpChannelConfig(null, null)));

        assertThat(renamed.name()).isEqualTo("renamed");
        assertThat(renamed.warning()).contains("no longer delivers");
        assertThat(service.list(user, ACCOUNT).get(0).warning()).contains("no longer delivers");
        assertThatThrownBy(() -> service.update(user, 5L,
                new XpChannelInput(5L, ACCOUNT, "TEAMS", "renamed", new XpChannelConfig(null, "https://outlook.office.com/webhook/y"))))
                .hasMessage(RETIRED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void webhookSecretIsStoredAndShownOnlyOnCreate() throws Exception {
        ArgumentCaptor<XpChannel> saved = ArgumentCaptor.forClass(XpChannel.class);
        com.xammer.cloud.xampulse.dto.XpChannel created = create("WEBHOOK", "https://hooks.example.org/x");

        assertThat(created.signingSecret()).matches("[0-9a-f]{64}");
        org.mockito.Mockito.verify(repo).save(saved.capture());
        String json = saved.getValue().getConfigEnc();
        assertThat(mapper.readValue(json, Map.class).get("secret")).isEqualTo(created.signingSecret());

        stored(1L, "WEBHOOK", json);
        assertThat(service.list(user, ACCOUNT).get(0).signingSecret()).isNull();
        com.xammer.cloud.xampulse.dto.XpChannel updated = service.update(user, 1L,
                new XpChannelInput(1L, ACCOUNT, "WEBHOOK", "renamed", new XpChannelConfig(null, "https://hooks.example.org/y")));
        assertThat(updated.signingSecret()).isNull();
        ArgumentCaptor<XpChannel> again = ArgumentCaptor.forClass(XpChannel.class);
        org.mockito.Mockito.verify(repo, org.mockito.Mockito.times(2)).save(again.capture());
        Map<String, Object> kept = mapper.readValue(again.getValue().getConfigEnc(), Map.class);
        assertThat(kept.get("secret")).isEqualTo(created.signingSecret());
        assertThat(kept.get("url")).isEqualTo("https://hooks.example.org/y");
    }

    @Test
    void chatChannelsGetNoSecret() {
        assertThat(create("SLACK", "https://hooks.slack.com/services/T0/B0/X").signingSecret()).isNull();
    }

    @Test
    void oldConfigWithoutSecretReadsWithNull() {
        XpChannel e = new XpChannel();
        e.setConfigEnc("{\"to\":[],\"url\":\"https://hooks.example.org/x\"}");
        when(repo.findByIdAndCloudAccountId(3L, ACCOUNT)).thenReturn(Optional.of(e));

        ChannelConfig cfg = service.load(3L, ACCOUNT);
        assertThat(cfg.url()).isEqualTo("https://hooks.example.org/x");
        assertThat(cfg.secret()).isNull();
    }

    @Test
    void testSendsASampleCardAndExplainsVendorFailures() {
        stored(9L, "SLACK", "{\"to\":[],\"url\":\"https://hooks.slack.com/services/T0/B0/X\"}");

        service.test(user, 9L);
        assertThat(slackSent.get(0).title()).isEqualTo("High CPU");
        assertThat(slackSent.get(0).hostLabel()).isEqualTo("web-prod-1 (i-0123456789abcdef0)");

        slackFailure = new DeliveryException(410, null, false, "SLACK_channel_is_archived");
        assertThatThrownBy(() -> service.test(user, 9L))
                .hasMessage("The test message could not be delivered: the Slack channel is archived");
        slackFailure = new DeliveryException(429, null, true, "HTTP_429");
        assertThatThrownBy(() -> service.test(user, 9L))
                .hasMessage("The test message could not be delivered: the destination is rate limiting, try again in a minute");
        slackFailure = new DeliveryException(404, null, false, "HTTP_404");
        assertThatThrownBy(() -> service.test(user, 9L))
                .hasMessage("The test message could not be delivered: the destination answered HTTP 404");
        assertThat(slackSent).hasSize(4);
    }
}
