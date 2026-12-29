package com.xammer.cloud.xampulse.service.change;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * In-process limits for the change ingest endpoint, like the dashboard limiter in Bucket4jCacheConfig: per token id
 * ({@code xampulse.changes.ingest.per-minute}, default 60) and per remote address for failed authentications (30 a
 * minute). Buckets are keyed by token id, never by the raw token, so no credential is held as a cache key.
 */
@Service("xpChangeIngestRateLimiter")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeIngestRateLimiter {

    static final int FAILED_AUTH_PER_MINUTE = 30;

    /** Whether the call may go ahead, and if not how many seconds until it may. */
    public record Result(boolean allowed, long retryAfterSeconds) {}

    private final int perMinute;
    private final Cache<Long, Bucket> perToken = Caffeine.newBuilder().expireAfterAccess(Duration.ofMinutes(10)).maximumSize(100_000).build();
    private final Cache<String, Bucket> failedAuth = Caffeine.newBuilder().expireAfterAccess(Duration.ofMinutes(10)).maximumSize(100_000).build();

    public ChangeIngestRateLimiter(@Value("${xampulse.changes.ingest.per-minute:60}") int perMinute) {
        this.perMinute = Math.max(1, perMinute);
    }

    public Result tryToken(long tokenId) {
        return take(perToken.get(tokenId, k -> bucket(perMinute)));
    }

    /** Counts one failed authentication from this address. */
    public Result tryFailedAuth(String remoteAddress) {
        String key = remoteAddress == null ? "" : remoteAddress;
        return take(failedAuth.get(key, k -> bucket(FAILED_AUTH_PER_MINUTE)));
    }

    /** Whether this address is already over its failed-authentication limit, without counting a new failure. */
    public Result checkFailedAuth(String remoteAddress) {
        Bucket b = failedAuth.getIfPresent(remoteAddress == null ? "" : remoteAddress);
        if (b == null || b.getAvailableTokens() > 0) {
            return new Result(true, 0);
        }
        return take(b);
    }

    private static Bucket bucket(int perMinute) {
        return Bucket.builder().addLimit(l -> l.capacity(perMinute).refillIntervally(perMinute, Duration.ofMinutes(1))).build();
    }

    private static Result take(Bucket b) {
        ConsumptionProbe p = b.tryConsumeAndReturnRemaining(1);
        if (p.isConsumed()) {
            return new Result(true, 0);
        }
        return new Result(false, Math.max(1, TimeUnit.NANOSECONDS.toSeconds(p.getNanosToWaitForRefill()) + 1));
    }
}
