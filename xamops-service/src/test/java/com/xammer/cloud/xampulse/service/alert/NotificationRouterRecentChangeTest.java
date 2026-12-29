package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.alert.channel.NotificationChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The router adds the "Recent change" line to FIRED alerts of the routed account only (NotificationRouterDispatchTest setup). */
class NotificationRouterRecentChangeTest {

    private static final String LINE = "Recent change: Deploy checkout-api v1.42 (12 min before)";
    private final Instant now = Instant.parse("2026-12-29T10:00:00Z");
    private final Instant firedAt = Instant.parse("2026-12-29T09:58:00Z");
    private final Duration window = Duration.ofMinutes(15);
    private ChannelService channels;
    private NotificationChannel slack;
    private NotificationChannel teams;
    private NotificationChannel googleChat;
    private NotificationChannel email;
    private NotificationChannel webhook;
    private RecentChangeLookup lookup;
    private final ChannelConfig slackCfg = new ChannelConfig(null, "https://hooks.slack.com/services/A");
    private final ChannelConfig teamsCfg = new ChannelConfig(null, "https://example.webhook.office.com/A");
    private final ChannelConfig chatCfg = new ChannelConfig(null, "https://chat.googleapis.com/v1/spaces/A/messages");
    private final ChannelConfig emailCfg = new ChannelConfig(List.of("ops@example.com"), null);
    private final ChannelConfig webhookCfg = new ChannelConfig(null, "https://example.com/hook");

    @BeforeEach
    void setUp() {
        channels = mock(ChannelService.class);
        slack = mock(NotificationChannel.class);
        teams = mock(NotificationChannel.class);
        googleChat = mock(NotificationChannel.class);
        email = mock(NotificationChannel.class);
        webhook = mock(NotificationChannel.class);
        lookup = mock(RecentChangeLookup.class);
        // Channels 1-3: Slack, Teams, Google Chat of account 7. Channel 4: email of account 7.
        when(channels.kindOf(1L, 7L)).thenReturn("SLACK");
        when(channels.load(1L, 7L)).thenReturn(slackCfg);
        when(channels.kindOf(2L, 7L)).thenReturn("TEAMS");
        when(channels.load(2L, 7L)).thenReturn(teamsCfg);
        when(channels.kindOf(3L, 7L)).thenReturn("GOOGLE_CHAT");
        when(channels.load(3L, 7L)).thenReturn(chatCfg);
        when(channels.kindOf(4L, 7L)).thenReturn("EMAIL");
        when(channels.load(4L, 7L)).thenReturn(emailCfg);
        when(channels.sender("SLACK")).thenReturn(slack);
        when(channels.sender("TEAMS")).thenReturn(teams);
        when(channels.sender("GOOGLE_CHAT")).thenReturn(googleChat);
        when(channels.sender("EMAIL")).thenReturn(email);
        // Channel 5: webhook of account 7.
        when(channels.kindOf(5L, 7L)).thenReturn("WEBHOOK");
        when(channels.load(5L, 7L)).thenReturn(webhookCfg);
        when(channels.sender("WEBHOOK")).thenReturn(webhook);
    }

    private NotificationRouter router() {
        NotificationRouter r = new NotificationRouter(channels);
        r.setRecentChanges(lookup);
        return r;
    }

    private Notification n(String kind, Long accountId) {
        return new Notification(kind, "High CPU", "text", "HIGH", accountId, "i-1", 42L, "/xampulse/alerts?incident=42", firedAt);
    }

    private static Notification sent(NotificationChannel ch) throws Exception {
        ArgumentCaptor<Notification> c = ArgumentCaptor.forClass(Notification.class);
        verify(ch).send(any(), c.capture());
        return c.getValue();
    }

    @Test
    void aFiredAlertCarriesTheLineToSlackTeamsAndGoogleChat() throws Exception {
        when(lookup.lineFor(7L, "i-1", firedAt)).thenReturn(Optional.of(LINE));
        var res = router().route(7L, 5L, "i-1", window, List.of(1L, 2L, 3L), n("FIRED", 7L), false, now);
        assertEquals(NotificationRouter.Status.SENT, res.status());
        assertEquals(3, res.delivered());
        assertEquals(LINE, sent(slack).recentChange());
        assertEquals(LINE, sent(teams).recentChange());
        assertEquals(LINE, sent(googleChat).recentChange());
        verify(lookup, times(1)).lineFor(any(), any(), any());
    }

    @Test
    void anEmptyLookupSendsTheAlertAsItIs() throws Exception {
        when(lookup.lineFor(any(), any(), any())).thenReturn(Optional.empty());
        Notification fired = n("FIRED", 7L);
        router().route(7L, 5L, "i-1", window, List.of(1L), fired, false, now);
        verify(slack).send(slackCfg, fired);
        assertNull(sent(slack).recentChange());
    }

    @Test
    void recoveredAcknowledgedAndResolvedNeverAskForALine() throws Exception {
        NotificationRouter r = router();
        r.route(7L, 5L, "i-1", window, List.of(1L), n("RESOLVED", 7L), false, now);
        r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), n("ACKED", 7L), false, now);
        r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), n("INCIDENT_RESOLVED", 7L), false, now);
        r.routePredefined(7L, 1L, n("RESOLVED", 7L));
        verifyNoInteractions(lookup);
        verify(slack, times(4)).send(any(), argThat(x -> x.recentChange() == null));
    }

    @Test
    void aFailingLookupStillDelivers() throws Exception {
        when(lookup.lineFor(any(), any(), any())).thenThrow(new IllegalStateException("store down"));
        Notification fired = n("FIRED", 7L);
        var res = router().route(7L, 5L, "i-1", window, List.of(1L, 4L), fired, false, now);
        assertEquals(NotificationRouter.Status.SENT, res.status());
        assertEquals(2, res.delivered());
        verify(slack).send(slackCfg, fired);
        verify(email).send(emailCfg, fired);
    }

    @Test
    void theLookupUsesTheRoutedAccountAndSkipsANotificationOfAnotherAccount() throws Exception {
        when(lookup.lineFor(any(), any(), any())).thenReturn(Optional.of(LINE));
        NotificationRouter r = router();
        r.route(7L, 5L, "i-1", window, List.of(1L), n("FIRED", 7L), false, now);
        verify(lookup).lineFor(7L, "i-1", firedAt);
        Notification foreign = n("FIRED", 8L);
        r.route(7L, 6L, "i-1", window, List.of(2L), foreign, false, now);
        verify(lookup, never()).lineFor(eq(8L), any(), any());
        verify(lookup, times(1)).lineFor(any(), any(), any());
        verify(teams).send(teamsCfg, foreign);
    }

    @Test
    void aPredefinedFiredAlertCarriesTheLine() throws Exception {
        when(lookup.lineFor(7L, "i-1", firedAt)).thenReturn(Optional.of(LINE));
        assertEquals(NotificationRouter.Status.SENT, router().routePredefined(7L, 3L, n("FIRED", 7L)).status());
        assertEquals(LINE, sent(googleChat).recentChange());
    }

    @Test
    void emailAndWebhookOnlyAlertsNeverAskForALine() throws Exception {
        Notification fired = n("FIRED", 7L);
        NotificationRouter r = router();
        assertEquals(NotificationRouter.Status.SENT, r.route(7L, 5L, "i-1", window, List.of(4L, 5L), fired, false, now).status());
        r.routePredefined(7L, 5L, n("FIRED", 7L));
        verifyNoInteractions(lookup);
        verify(email).send(emailCfg, fired);
        verify(webhook, times(2)).send(webhookCfg, fired); // the rule's and the predefined send, both without a line
    }

    @Test
    void withChatAndOtherTargetsOnlyTheChatChannelsGetTheLine() throws Exception {
        when(lookup.lineFor(7L, "i-1", firedAt)).thenReturn(Optional.of(LINE));
        Notification fired = n("FIRED", 7L);
        var res = router().route(7L, 5L, "i-1", window, List.of(4L, 5L, 1L, 2L), fired, false, now);
        assertEquals(4, res.delivered());
        verify(lookup, times(1)).lineFor(any(), any(), any());
        verify(email).send(emailCfg, fired);
        verify(webhook).send(webhookCfg, fired);
        assertEquals(LINE, sent(slack).recentChange());
        assertEquals(LINE, sent(teams).recentChange());
    }

    @Test
    void aDedupedRepeatDoesNotAskForALine() {
        when(lookup.lineFor(any(), any(), any())).thenReturn(Optional.empty());
        NotificationRouter r = router();
        r.route(7L, 5L, "i-1", window, List.of(1L), n("FIRED", 7L), false, now);
        assertEquals(NotificationRouter.Status.SUPPRESSED_DEDUPE,
                r.route(7L, 5L, "i-1", window, List.of(1L), n("FIRED", 7L), false, now.plusSeconds(60)).status());
        verify(lookup, times(1)).lineFor(any(), any(), any());
    }
}
