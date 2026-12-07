package com.xammer.cloud.xampulse.service.platform;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Which backend runs XamPulse's background jobs when several run side by side (production runs xamops-service on every
 * server of an Auto Scaling group, all with scheduling on). Without it every server evaluates every alert rule and
 * sends every email, records every EC2 state change, writes the archive and recomputes baselines: five servers, five
 * times. Some jobs also remember what they last saw in memory (the EC2 state projection), so their runs must stay on
 * one server rather than move between them.
 *
 * <p>One server holds a lease in Redis ({@link #KEY}, {@link #LEASE}) and renews it every {@link #RENEW}; the jobs run
 * only there. When it stops, another takes the lease within a lease's time. On a single server it is that server.
 * When Redis cannot be reached, each server keeps what it was (a leader goes on leading, the others wait), and a
 * server that never reached Redis leads, so a backend without Redis (a laptop) still runs its jobs.
 */
@Component("xpJobLeader")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XpJobLeader {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(XpJobLeader.class);

    static final String KEY = "xampulse:jobs:leader";
    static final Duration LEASE = Duration.ofSeconds(60);
    static final long RENEW_MS = 15_000;
    static final Duration RENEW = Duration.ofMillis(RENEW_MS);
    /** Extends the lease only if this server still holds it: no other server's lease is ever touched. */
    private static final DefaultRedisScript<Long> RENEW_IF_MINE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end", Long.class);

    private final StringRedisTemplate redis;
    private final String me;
    private volatile boolean leader;
    private volatile boolean everReached;

    @Autowired
    public XpJobLeader(@Autowired(required = false) StringRedisTemplate redis) {
        this(redis, host() + "/" + UUID.randomUUID());
    }

    XpJobLeader(StringRedisTemplate redis, String me) {
        this.redis = redis;
        this.me = me;
    }

    /** Whether this server runs XamPulse's background jobs now. */
    public boolean isLeader() {
        return redis == null || leader;
    }

    /** Takes the lease when it is free, renews it while this server holds it. */
    @Scheduled(fixedDelay = RENEW_MS, initialDelay = 0)
    public void renew() {
        if (redis == null) {
            return;
        }
        boolean was = leader;
        try {
            boolean now;
            if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(KEY, me, LEASE))) {
                now = true;
            } else {
                Long kept = redis.execute(RENEW_IF_MINE, List.of(KEY), me, String.valueOf(LEASE.toMillis()));
                now = kept != null && kept == 1L;
            }
            everReached = true;
            leader = now;
        } catch (RuntimeException e) {
            // Redis unreachable: keep what this server was; one that never reached it leads (a single backend).
            leader = everReached ? was : true;
            log.debug("XamPulse job leader: Redis unavailable ({}), {}", e.getClass().getSimpleName(), leader ? "leading" : "waiting");
        }
        if (leader != was) {
            log.info("XamPulse background jobs: {} on this server ({})", leader ? "running" : "not running", me);
        }
    }

    /** Lets the next server take over at once when this one shuts down cleanly. */
    @jakarta.annotation.PreDestroy
    public void release() {
        if (redis == null || !leader) {
            return;
        }
        try {
            redis.execute(new DefaultRedisScript<>("if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
                    Long.class), List.of(KEY), me);
        } catch (RuntimeException ignored) {
            // the lease simply runs out
        }
        leader = false;
    }

    private static String host() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (java.net.UnknownHostException e) {
            return "unknown-host";
        }
    }
}
