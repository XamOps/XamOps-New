package com.xammer.cloud.xampulse.service.change;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChangeIngestRateLimiterTest {

    @Test
    void theSixtyFirstRequestInAMinuteIsRefusedWithARetryTime() {
        ChangeIngestRateLimiter limiter = new ChangeIngestRateLimiter(60);
        for (int i = 0; i < 60; i++) {
            assertThat(limiter.tryToken(1L).allowed()).as("request " + (i + 1)).isTrue();
        }
        ChangeIngestRateLimiter.Result r = limiter.tryToken(1L);
        assertThat(r.allowed()).isFalse();
        assertThat(r.retryAfterSeconds()).isPositive();
    }

    @Test
    void bucketsArePerToken() {
        ChangeIngestRateLimiter limiter = new ChangeIngestRateLimiter(60);
        for (int i = 0; i < 61; i++) {
            limiter.tryToken(1L);
        }
        assertThat(limiter.tryToken(1L).allowed()).isFalse();
        assertThat(limiter.tryToken(2L).allowed()).isTrue();
    }

    @Test
    void failedAuthenticationsAreLimitedPerAddress() {
        ChangeIngestRateLimiter limiter = new ChangeIngestRateLimiter(60);
        assertThat(limiter.checkFailedAuth("203.0.113.9").allowed()).isTrue();
        for (int i = 0; i < ChangeIngestRateLimiter.FAILED_AUTH_PER_MINUTE; i++) {
            assertThat(limiter.tryFailedAuth("203.0.113.9").allowed()).isTrue();
        }
        ChangeIngestRateLimiter.Result r = limiter.checkFailedAuth("203.0.113.9");
        assertThat(r.allowed()).isFalse();
        assertThat(r.retryAfterSeconds()).isPositive();
        assertThat(limiter.checkFailedAuth("198.51.100.1").allowed()).isTrue();
    }
}
