package com.xammer.cloud.xamai.chat;

import com.xammer.cloud.security.ClientUserDetails;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Use limits for XamAI chat, per service instance: questions per user per hour, answers running at once per user, and
 * model tokens per client per day (UTC). A question that would go over a limit is refused before any model call, with
 * a message that says when the user can ask again. Limits are set with {@code xamai.limits.*}; 0 turns one off.
 *
 * <p>Counts live in memory, so with several pods each pod counts on its own; the hourly and concurrent limits then
 * apply per pod. That keeps the guard simple and never blocks a question because a shared store is down.
 */
@Component
public class XamAiLimiter {

    private final int questionsPerHour;
    private final int concurrentPerUser;
    private final long tokensPerClientPerDay;
    private final Clock clock;

    private final Map<String, Deque<Instant>> asked = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> running = new ConcurrentHashMap<>();
    private final Map<Long, AtomicLong> tokens = new ConcurrentHashMap<>();
    private volatile LocalDate tokenDay;

    // Two constructors: without @Autowired Spring looks for a no-arg one and startup fails.
    @Autowired
    public XamAiLimiter(@Value("${xamai.limits.questions-per-hour:30}") int questionsPerHour,
                        @Value("${xamai.limits.concurrent-per-user:2}") int concurrentPerUser,
                        @Value("${xamai.limits.tokens-per-client-per-day:2000000}") long tokensPerClientPerDay) {
        this(questionsPerHour, concurrentPerUser, tokensPerClientPerDay, Clock.systemUTC());
    }

    XamAiLimiter(int questionsPerHour, int concurrentPerUser, long tokensPerClientPerDay, Clock clock) {
        this.questionsPerHour = questionsPerHour;
        this.concurrentPerUser = concurrentPerUser;
        this.tokensPerClientPerDay = tokensPerClientPerDay;
        this.clock = clock;
        this.tokenDay = LocalDate.now(clock.withZone(ZoneOffset.UTC));
    }

    /** Why a question was refused, written for the user, and how many seconds until they can ask again. */
    public static class LimitException extends RuntimeException {
        private final long retryAfterSeconds;

        public LimitException(String message, long retryAfterSeconds) {
            super(message);
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    /** Held while one answer runs; close it when the answer ends. */
    public interface Permit extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Takes a slot for one question, or throws {@link LimitException}.
     */
    public Permit acquire(ClientUserDetails user) {
        String key = key(user);
        Instant now = clock.instant();
        Long clientId = user == null ? null : user.getClientId();

        if (tokensPerClientPerDay > 0 && clientId != null && tokensToday(clientId) >= tokensPerClientPerDay) {
            long secs = java.time.Duration.between(now,
                    tokenDay.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()).getSeconds();
            throw new LimitException("Your team has used today's XamAI allowance. It resets at 05:30 IST (00:00 UTC).",
                    Math.max(60, secs));
        }

        AtomicInteger busy = running.computeIfAbsent(key, k -> new AtomicInteger());
        if (concurrentPerUser > 0 && busy.incrementAndGet() > concurrentPerUser) {
            busy.decrementAndGet();
            throw new LimitException("XamAI is still answering your other question. Wait for it, or stop it, then ask again.", 10);
        } else if (concurrentPerUser <= 0) {
            busy.incrementAndGet();
        }

        if (questionsPerHour > 0) {
            Deque<Instant> times = asked.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (times) {
                Instant hourAgo = now.minusSeconds(3600);
                while (!times.isEmpty() && times.peekFirst().isBefore(hourAgo)) times.pollFirst();
                if (times.size() >= questionsPerHour) {
                    busy.decrementAndGet();
                    long secs = Math.max(1, java.time.Duration.between(now, times.peekFirst().plusSeconds(3600)).getSeconds());
                    throw new LimitException("You've asked " + questionsPerHour + " questions in the last hour. You can ask again in "
                            + Math.max(1, (secs + 59) / 60) + " min.", secs);
                }
                times.addLast(now);
            }
        }
        return busy::decrementAndGet;
    }

    /** Adds one answer's model tokens to its client's daily count. */
    public void recordTokens(ClientUserDetails user, long used) {
        if (user == null || user.getClientId() == null || used <= 0) return;
        rollDay();
        tokens.computeIfAbsent(user.getClientId(), k -> new AtomicLong()).addAndGet(used);
    }

    long tokensToday(Long clientId) {
        rollDay();
        AtomicLong t = tokens.get(clientId);
        return t == null ? 0 : t.get();
    }

    private void rollDay() {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        if (!today.equals(tokenDay)) {
            synchronized (this) {
                if (!today.equals(tokenDay)) {
                    tokens.clear();
                    tokenDay = today;
                }
            }
        }
    }

    private static String key(ClientUserDetails user) {
        if (user == null) return "anonymous";
        return user.getClientId() + ":" + (user.getId() != null ? user.getId() : user.getUsername());
    }
}
