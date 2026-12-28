package com.xammer.cloud.xampulse.service.alert.channel;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryErrorsTest {

    private static DeliveryException fail(String kind, int status, Duration retryAfter, String body) {
        return assertThrows(DeliveryException.class, () -> DeliveryErrors.check(kind, new OutboundHttp.Response(status, retryAfter, body)));
    }

    @Test
    void twoHundredsPass() {
        assertDoesNotThrow(() -> DeliveryErrors.check("SLACK", new OutboundHttp.Response(200, null, "ok")));
        assertDoesNotThrow(() -> DeliveryErrors.check("TEAMS", new OutboundHttp.Response(202, null, "")));
        assertDoesNotThrow(() -> DeliveryErrors.check("GOOGLE_CHAT", new OutboundHttp.Response(200, null, "{}")));
        assertDoesNotThrow(() -> DeliveryErrors.check("WEBHOOK", new OutboundHttp.Response(204, null, "")));
    }

    @Test
    void rateLimitIsRetryableWithTheRetryAfter() {
        for (String kind : new String[] {"SLACK", "TEAMS", "GOOGLE_CHAT", "WEBHOOK"}) {
            DeliveryException e = fail(kind, 429, Duration.ofSeconds(3), "");
            assertTrue(e.retryable(), kind);
            assertEquals("HTTP_429", e.reason());
            assertEquals(Duration.ofSeconds(3), e.retryAfter());
            assertEquals(429, e.status());
        }
    }

    @Test
    void serverErrorsAreRetryable() {
        for (String kind : new String[] {"SLACK", "TEAMS", "GOOGLE_CHAT", "WEBHOOK"}) {
            DeliveryException e = fail(kind, 503, null, "busy");
            assertTrue(e.retryable(), kind);
            assertEquals("HTTP_5XX", e.reason());
        }
    }

    @Test
    void slackTokensAreNamedAndFinal() {
        DeliveryException e = fail("SLACK", 410, null, "channel_is_archived\n");
        assertFalse(e.retryable());
        assertEquals("SLACK_channel_is_archived", e.reason());
        assertEquals("SLACK_no_service", fail("SLACK", 404, null, "no_service").reason());
        assertEquals("SLACK_invalid_payload", fail("SLACK", 400, null, "invalid_payload").reason());
        assertEquals("SLACK_action_prohibited", fail("SLACK", 403, null, "action_prohibited").reason());
        assertEquals("HTTP_400", fail("SLACK", 400, null, "something else").reason());
    }

    @Test
    void otherClientErrorsAreFinal() {
        DeliveryException teams = fail("TEAMS", 400, null, "Bad payload");
        assertFalse(teams.retryable());
        assertEquals("HTTP_400", teams.reason());
        DeliveryException google = fail("GOOGLE_CHAT", 403, null, "{\"error\":{}}");
        assertFalse(google.retryable());
        assertEquals("HTTP_403", google.reason());
        assertFalse(fail("WEBHOOK", 404, null, "").retryable());
        assertEquals("HTTP_400", fail("TEAMS", 400, null, "channel_is_archived").reason(), "Slack tokens only for Slack");
    }

    @Test
    void messageIsTheReasonOnly() {
        assertEquals("HTTP_404", fail("WEBHOOK", 404, null, "https://secret").getMessage());
    }
}
