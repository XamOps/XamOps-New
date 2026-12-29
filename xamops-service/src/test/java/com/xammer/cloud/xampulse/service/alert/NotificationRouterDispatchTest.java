package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.alert.channel.NotificationChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class NotificationRouterDispatchTest {
    private final Instant now = Instant.parse("2026-12-29T10:00:00Z");
    private final Duration window = Duration.ofMinutes(15);
    private ChannelService channels;
    private NotificationChannel slack;
    private NotificationChannel email;
    private NotificationDispatcher dispatcher;
    private final ChannelConfig slackCfg = new ChannelConfig(null, "https://hooks.slack.com/services/A");
    private final ChannelConfig emailCfg = new ChannelConfig(List.of("ops@example.com"), null);

    @BeforeEach
    void setUp() {
        channels = mock(ChannelService.class);
        slack = mock(NotificationChannel.class);
        email = mock(NotificationChannel.class);
        dispatcher = mock(NotificationDispatcher.class);
        when(dispatcher.submit(any(), any(), any(), any(), any())).thenReturn(true);
        // Channel 1: Slack of account 7. Channel 2: email of account 7. Channel 9: Slack of account 8 only.
        when(channels.kindOf(1L, 7L)).thenReturn("SLACK");
        when(channels.load(1L, 7L)).thenReturn(slackCfg);
        when(channels.kindOf(2L, 7L)).thenReturn("EMAIL");
        when(channels.load(2L, 7L)).thenReturn(emailCfg);
        when(channels.kindOf(9L, 8L)).thenReturn("SLACK");
        when(channels.load(9L, 8L)).thenReturn(slackCfg);
        when(channels.sender("SLACK")).thenReturn(slack);
        when(channels.sender("EMAIL")).thenReturn(email);
    }

    private NotificationRouter router(boolean withDispatcher) {
        NotificationRouter r = new NotificationRouter(channels);
        if (withDispatcher) {
            r.setDispatcher(dispatcher);
        }
        return r;
    }

    private static Notification n(String kind, String instance) {
        return new Notification(kind, "High CPU", "text", "HIGH", 7L, instance, 42L, "/xampulse/alerts?incident=42", Instant.EPOCH);
    }

    @Test
    void chatIsQueuedAndEmailStaysInline() throws Exception {
        Notification fired = n("FIRED", "i-1");
        var res = router(true).route(7L, 5L, "i-1", window, List.of(1L, 2L), fired, false, now);
        assertEquals(NotificationRouter.Status.SENT, res.status());
        assertEquals(2, res.delivered());
        verify(dispatcher).submit(slack, slackCfg, fired, 1L, "rule=5");
        verify(slack, never()).send(any(), any());
        verify(email).send(emailCfg, fired);
    }

    @Test
    void withoutADispatcherEverythingIsSentInline() throws Exception {
        Notification fired = n("FIRED", "i-1");
        var res = router(false).route(7L, 5L, "i-1", window, List.of(1L), fired, false, now);
        assertEquals(NotificationRouter.Status.SENT, res.status());
        verify(slack).send(slackCfg, fired);
        verifyNoInteractions(dispatcher);
    }

    @Test
    void aRefusedQueueCountsAsFailed() {
        when(dispatcher.submit(any(), any(), any(), any(), any())).thenReturn(false);
        var res = router(true).route(7L, 5L, "i-1", window, List.of(1L), n("FIRED", "i-1"), false, now);
        assertEquals(NotificationRouter.Status.FAILED, res.status());
        assertEquals(1, res.failed());
    }

    @Test
    void anotherAccountsChannelIsNeverUsed() throws Exception {
        NotificationRouter r = router(true);
        var alert = r.route(7L, 5L, "i-1", window, List.of(9L), n("FIRED", "i-1"), false, now);
        assertEquals(NotificationRouter.Status.FAILED, alert.status());
        var update = r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(9L), n("ACKED", "i-1"), false, now);
        assertEquals(NotificationRouter.Status.FAILED, update.status());
        verify(channels, never()).load(9L, 8L);
        verifyNoInteractions(dispatcher);
        verify(slack, never()).send(any(), any());
    }

    @Test
    void incidentUpdatesSkipEmailAndDedupePerKind() throws Exception {
        NotificationRouter r = router(true);
        Notification acked = n("ACKED", "i-1");
        var first = r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L, 2L), acked, false, now);
        assertEquals(NotificationRouter.Status.SENT, first.status());
        assertEquals(1, first.delivered());
        verify(dispatcher).submit(slack, slackCfg, acked, 1L, "incident=42");
        verifyNoInteractions(email);

        assertEquals(NotificationRouter.Status.SUPPRESSED_DEDUPE,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), acked, false, now.plusSeconds(60)).status());
        Notification resolved = n("INCIDENT_RESOLVED", "i-1");
        assertEquals(NotificationRouter.Status.SENT,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), resolved, false, now.plusSeconds(120)).status());
        assertEquals(NotificationRouter.Status.SENT,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), acked, false, now.plusSeconds(1000)).status(),
                "window elapsed");
        verify(dispatcher, times(3)).submit(any(), any(), any(), any(), any());
    }

    @Test
    void aRefusedOrFailedUpdateDoesNotSuppressTheNextOne() throws Exception {
        NotificationRouter r = router(true);
        Notification acked = n("ACKED", "i-1");
        when(dispatcher.submit(any(), any(), any(), any(), any())).thenReturn(false);
        assertEquals(NotificationRouter.Status.FAILED,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), acked, false, now).status());
        when(dispatcher.submit(any(), any(), any(), any(), any())).thenReturn(true);
        assertEquals(NotificationRouter.Status.SENT,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), acked, false, now.plusSeconds(60)).status(),
                "the refused ACK was never delivered, so the repeat goes out");
        assertEquals(NotificationRouter.Status.SUPPRESSED_DEDUPE,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), acked, false, now.plusSeconds(120)).status());

        NotificationRouter inline = router(false);
        doThrow(new java.io.IOException("refused")).doNothing().when(slack).send(any(), any());
        assertEquals(NotificationRouter.Status.FAILED,
                inline.routeIncidentUpdate(7L, 5L, 43L, window, List.of(1L), acked, false, now).status());
        assertEquals(NotificationRouter.Status.SENT,
                inline.routeIncidentUpdate(7L, 5L, 43L, window, List.of(1L), acked, false, now.plusSeconds(60)).status(),
                "a failed inline send does not suppress the repeat either");
    }

    @Test
    void incidentUpdatesRespectSilenceDemoAndMissingChannels() {
        NotificationRouter r = router(true);
        assertEquals(NotificationRouter.Status.SUPPRESSED_SILENCED,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), n("ACKED", "i-1"), true, now).status());
        assertEquals(NotificationRouter.Status.SKIPPED_DEMO,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(1L), n("ACKED", "i-demo-1"), false, now).status());
        assertEquals(NotificationRouter.Status.NO_CHANNELS,
                r.routeIncidentUpdate(7L, 5L, 42L, window, List.of(), n("ACKED", "i-1"), false, now).status());
        assertEquals(NotificationRouter.Status.NO_CHANNELS,
                r.routeIncidentUpdate(7L, 5L, 43L, window, List.of(2L), n("ACKED", "i-1"), false, now).status(),
                "only email channels: nothing to tell");
        verifyNoInteractions(dispatcher);
    }
}
