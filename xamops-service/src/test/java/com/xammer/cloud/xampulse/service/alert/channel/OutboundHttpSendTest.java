package com.xammer.cloud.xampulse.service.alert.channel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.service.alert.OutboundUrlGuard;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OutboundHttpSendTest {

    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

    @Test
    void signatureHeaderMatchesTheHmacSha256TestVector() {
        assertEquals("sha256=f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
                OutboundHttp.signatureHeader("key", "The quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void retryAfterAcceptsDeltaSeconds() {
        assertEquals(Duration.ofSeconds(3), OutboundHttp.parseRetryAfter("3", NOW));
        assertEquals(Duration.ofSeconds(3), OutboundHttp.parseRetryAfter(" 3 ", NOW));
    }

    @Test
    void retryAfterAcceptsAnHttpDate() {
        assertEquals(Duration.ofSeconds(90), OutboundHttp.parseRetryAfter("Tue, 29 Dec 2026 10:01:30 GMT", NOW));
    }

    @Test
    void retryAfterIsNullWhenAbsentInvalidOrNegative() {
        assertNull(OutboundHttp.parseRetryAfter(null, NOW));
        assertNull(OutboundHttp.parseRetryAfter("", NOW));
        assertNull(OutboundHttp.parseRetryAfter("soon", NOW));
        assertNull(OutboundHttp.parseRetryAfter("-5", NOW));
        assertNull(OutboundHttp.parseRetryAfter("Tue, 29 Dec 2026 09:00:00 GMT", NOW));
    }

    @Test
    void sendToAHostThatResolvesToLoopbackNeverConnects() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        OutboundUrlGuard guard = new OutboundUrlGuard(host -> {
            calls.incrementAndGet();
            return List.of(loopback);
        });
        OutboundHttp http = new OutboundHttp(guard, new ObjectMapper());
        assertThrows(IOException.class, () -> http.send("https://evil.example.com/hook", Map.of("a", 1), "secret"));
        assertEquals(1, calls.get(), "exactly one resolution per request");
    }

    @Test
    void sendChecksSyntaxBeforeAnyLookup() {
        AtomicInteger calls = new AtomicInteger();
        OutboundUrlGuard guard = new OutboundUrlGuard(host -> {
            calls.incrementAndGet();
            return List.of();
        });
        OutboundHttp http = new OutboundHttp(guard, new ObjectMapper());
        assertThrows(RuntimeException.class, () -> http.send("http://hooks.example.com/x", Map.of(), null));
        assertEquals(0, calls.get());
    }
}
