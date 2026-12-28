package com.xammer.cloud.xampulse.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpChannel;
import com.xammer.cloud.xampulse.dto.XpChannelConfig;
import com.xammer.cloud.xampulse.dto.XpChannelInput;
import com.xammer.cloud.xampulse.service.alert.AlertPreviewService;
import com.xammer.cloud.xampulse.service.alert.AlertRuleService;
import com.xammer.cloud.xampulse.service.alert.ChannelService;
import com.xammer.cloud.xampulse.service.alert.SilenceService;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import com.xammer.cloud.xampulse.service.platform.XpIdempotencyService;
import com.xammer.cloud.xampulse.service.stream.TicketStore;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A webhook's signing secret is returned once: never stored with the idempotent response, never replayed. */
class XamPulseChannelSecretTest {

    private static final String SECRET = "a".repeat(64);

    private static final class MemoryStore implements TicketStore {
        final Map<String, String> data = new HashMap<>();
        public void put(String k, String v, Duration ttl) { data.put(k, v); }
        public Optional<String> getAndDelete(String k) { return Optional.ofNullable(data.remove(k)); }
        public Optional<String> get(String k) { return Optional.ofNullable(data.get(k)); }
        public boolean putIfAbsent(String k, String v, Duration ttl) { return data.putIfAbsent(k, v) == null; }
    }

    @Test
    void secretOnFirstCallOnlyAndNeverInTheIdempotencyRecord() {
        ChannelService channels = mock(ChannelService.class);
        when(channels.create(any(), any())).thenReturn(
                new XpChannel(1L, 7L, "WEBHOOK", "hook", true, "hooks.example.org/…/••••", null, SECRET));
        MemoryStore store = new MemoryStore();
        XamPulseAlertsController controller = new XamPulseAlertsController(mock(AlertRuleService.class), mock(AlertPreviewService.class),
                mock(SilenceService.class), channels, mock(AuditService.class), new XpIdempotencyService(store, new ObjectMapper()));
        ClientUserDetails user = mock(ClientUserDetails.class);
        when(user.getId()).thenReturn(10L);
        XpChannelInput body = new XpChannelInput(null, 7L, "WEBHOOK", "hook", new XpChannelConfig(null, "https://hooks.example.org/x"));
        HttpServletRequest http = mock(HttpServletRequest.class);

        XpChannel first = controller.createChannel(user, body, http, "key-12345678");
        XpChannel replay = controller.createChannel(user, body, http, "key-12345678");

        assertThat(first.signingSecret()).isEqualTo(SECRET);
        assertThat(replay.signingSecret()).isNull();
        assertThat(replay.id()).isEqualTo(1L);
        verify(channels, times(1)).create(any(), any());
        assertThat(store.data).hasSize(1);
        assertThat(List.copyOf(store.data.values()).get(0)).doesNotContain(SECRET).doesNotContain("signingSecret");
    }

    @Test
    void withoutAKeyTheSecretIsStillReturned() {
        ChannelService channels = mock(ChannelService.class);
        when(channels.create(any(), any())).thenReturn(new XpChannel(1L, 7L, "WEBHOOK", "hook", true, "s", null, SECRET));
        XamPulseAlertsController controller = new XamPulseAlertsController(mock(AlertRuleService.class), mock(AlertPreviewService.class),
                mock(SilenceService.class), channels, mock(AuditService.class));
        XpChannel created = controller.createChannel(mock(ClientUserDetails.class),
                new XpChannelInput(null, 7L, "WEBHOOK", "hook", new XpChannelConfig(null, "https://hooks.example.org/x")),
                mock(HttpServletRequest.class), null);
        assertThat(created.signingSecret()).isEqualTo(SECRET);
    }
}
