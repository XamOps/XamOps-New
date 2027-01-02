package com.xammer.cloud.xamai.chat;

import com.xammer.cloud.security.ClientUserDetails;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class XamAiLimiterTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-29T10:00:00Z"));
    private final Clock clock = new Clock() {
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    };

    private static ClientUserDetails user(long client, long id) {
        ClientUserDetails u = mock(ClientUserDetails.class);
        when(u.getClientId()).thenReturn(client);
        when(u.getId()).thenReturn(id);
        return u;
    }

    @Test
    void refusesTheQuestionAfterTheHourlyLimitAndSaysWhenToAskAgain() {
        XamAiLimiter l = new XamAiLimiter(2, 0, 0, clock);
        ClientUserDetails u = user(7, 1);
        l.acquire(u).close();
        l.acquire(u).close();

        XamAiLimiter.LimitException e = assertThrows(XamAiLimiter.LimitException.class, () -> l.acquire(u));
        assertTrue(e.getMessage().contains("2 questions in the last hour"));
        assertTrue(e.retryAfterSeconds() > 0);

        now.set(now.get().plusSeconds(3601));
        assertDoesNotThrow(() -> l.acquire(u).close());
        // Another user of the same client has their own count.
        assertDoesNotThrow(() -> l.acquire(user(7, 2)).close());
    }

    @Test
    void allowsOnlySoManyAnswersAtOnceAndFreesTheSlotWhenOneEnds() {
        XamAiLimiter l = new XamAiLimiter(0, 1, 0, clock);
        ClientUserDetails u = user(7, 1);
        XamAiLimiter.Permit first = l.acquire(u);
        assertThrows(XamAiLimiter.LimitException.class, () -> l.acquire(u));
        first.close();
        assertDoesNotThrow(() -> l.acquire(u).close());
    }

    @Test
    void stopsAClientAtItsDailyTokenAllowanceUntilTheNextUtcDay() {
        XamAiLimiter l = new XamAiLimiter(0, 0, 1000, clock);
        ClientUserDetails u = user(7, 1);
        l.recordTokens(u, 1000);
        assertThrows(XamAiLimiter.LimitException.class, () -> l.acquire(u));
        assertDoesNotThrow(() -> l.acquire(user(8, 3)).close());

        now.set(Instant.parse("2026-12-30T00:00:01Z"));
        assertDoesNotThrow(() -> l.acquire(u).close());
    }
}
