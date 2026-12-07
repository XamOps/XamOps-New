package com.xammer.cloud.xampulse.service.platform;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Several backends, one runs XamPulse's jobs: production runs xamops-service on every server of an Auto Scaling group.
 * The fake Redis below keeps one key, as SET NX with an expiry and the compare-then-act scripts would.
 */
class XpJobLeaderTest {

    /** A Redis with one lease: who holds it. Expiry is simulated by {@link #expire()}. */
    static final class FakeRedis {
        final Map<String, String> keys = new HashMap<>();
        boolean down;
        final StringRedisTemplate template = mock(StringRedisTemplate.class);

        @SuppressWarnings("unchecked")
        FakeRedis() {
            ValueOperations<String, String> ops = mock(ValueOperations.class);
            when(template.opsForValue()).thenReturn(ops);
            when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(inv -> {
                if (down) {
                    throw new RedisConnectionFailureException("down");
                }
                return keys.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null;
            });
            when(template.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenAnswer(inv -> {
                if (down) {
                    throw new RedisConnectionFailureException("down");
                }
                RedisScript<Long> script = inv.getArgument(0);
                List<String> k = inv.getArgument(1);
                String who = inv.getArgument(2);
                if (!who.equals(keys.get(k.get(0)))) {
                    return 0L;
                }
                if (script.getScriptAsString().contains("'del'")) {
                    keys.remove(k.get(0));
                }
                return 1L;
            });
        }

        void expire() {
            keys.clear();
        }
    }

    @Test
    void oneOfSeveralServersRunsTheJobsAndAnotherTakesOverWhenItStops() {
        FakeRedis redis = new FakeRedis();
        XpJobLeader a = new XpJobLeader(redis.template, "server-a");
        XpJobLeader b = new XpJobLeader(redis.template, "server-b");
        a.renew();
        b.renew();
        assertTrue(a.isLeader());
        assertFalse(b.isLeader(), "five servers, one runs the jobs");
        a.renew();
        b.renew();
        assertTrue(a.isLeader(), "the leader keeps its lease by renewing it");
        assertFalse(b.isLeader());

        a.release(); // a clean shutdown hands over at once
        b.renew();
        assertTrue(b.isLeader());
        a.renew();
        assertFalse(a.isLeader(), "a server that comes back waits");

        redis.expire(); // b died without releasing: its lease ran out
        a.renew();
        assertTrue(a.isLeader());
    }

    @Test
    void withoutRedisOrWhenItIsDownJobsStillRunOnce() {
        assertTrue(new XpJobLeader(null, "laptop").isLeader(), "a backend without Redis runs its own jobs");

        FakeRedis redis = new FakeRedis();
        redis.down = true;
        XpJobLeader fresh = new XpJobLeader(redis.template, "fresh");
        fresh.renew();
        assertTrue(fresh.isLeader(), "a server that never reached Redis leads (a single backend)");

        redis.down = false;
        XpJobLeader a = new XpJobLeader(redis.template, "server-a");
        XpJobLeader b = new XpJobLeader(redis.template, "server-b");
        a.renew();
        b.renew();
        redis.down = true;
        a.renew();
        b.renew();
        assertTrue(a.isLeader(), "Redis down: the leader goes on leading");
        assertFalse(b.isLeader(), "and the others go on waiting, so nothing runs twice");
    }
}
