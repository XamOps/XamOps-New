package com.xammer.cloud.xampulse.service.alert;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.DeliveryException;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.alert.channel.NotificationChannel;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Sends chat and webhook notifications off the caller's thread. Each destination (kind + hash of its URL) gets a
 * minimum spacing between sends (Slack and Google Chat 1 per second, Teams 4 per second), and a 429 or 5xx answer is
 * retried at most twice, after the destination's Retry-After or 1 s then 2 s. Any other failure is final. At most
 * {@value #MAX_PENDING} sends wait at once; more are dropped. Sends still queued at shutdown are logged as dropped. Log lines never carry the destination or the payload.
 */
@Component("xpNotificationDispatcher")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class NotificationDispatcher {
    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

    static final int MAX_PENDING = 500;
    static final int MAX_RETRIES = 2;
    static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(30);

    /** Runs a task after a delay; the executor in production, a recording fake in tests. */
    interface Scheduler {
        void schedule(Runnable task, long delayMillis);
    }

    private final Scheduler scheduler;
    private final LongSupplier clockMillis;
    private final ScheduledThreadPoolExecutor executor;
    private final AtomicInteger pending = new AtomicInteger();
    /** Attempts scheduled but not started; whoever removes one (the run or shutdown) owns it. */
    private final Set<Attempt> queued = ConcurrentHashMap.newKeySet();
    /** Next free send time (epoch millis) per destination key. */
    private final Cache<String, Long> nextFree = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(10)).maximumSize(10_000).build();
    private volatile boolean shutdown;

    @Autowired
    public NotificationDispatcher() {
        AtomicInteger n = new AtomicInteger();
        ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(2, r -> {
            Thread t = new Thread(r, "xp-notify-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        ex.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        ex.setRemoveOnCancelPolicy(true);
        this.executor = ex;
        this.scheduler = (task, delay) -> ex.schedule(task, delay, TimeUnit.MILLISECONDS);
        this.clockMillis = System::currentTimeMillis;
    }

    /** For tests: a fake scheduler and clock. */
    NotificationDispatcher(Scheduler scheduler, LongSupplier clockMillis) {
        this.executor = null;
        this.scheduler = scheduler;
        this.clockMillis = clockMillis;
    }

    /**
     * Queues one send. False when it was not queued (too many pending sends, or shutting down); the reason is logged.
     * channelId and logContext only label the log line of a final failure.
     */
    public boolean submit(NotificationChannel sender, ChannelConfig cfg, Notification n, Long channelId, String logContext) {
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet();
            fail(logContext, channelId, "QUEUE_FULL");
            return false;
        }
        Attempt first = new Attempt(sender, cfg, n, channelId, logContext, key(sender.kind(), cfg.url()), 0);
        if (!schedule(first, reserve(first.key, sender.kind(), 0))) {
            pending.decrementAndGet();
            fail(logContext, channelId, "SHUTDOWN");
            return false;
        }
        return true;
    }

    @PreDestroy
    void shutdown() {
        shutdown = true;
        if (executor != null) {
            // Cancels every queued send and retry (delayed tasks do not run after shutdown).
            executor.shutdown();
        }
        List<Attempt> dropped = new ArrayList<>();
        for (Attempt a : List.copyOf(queued)) {
            if (queued.remove(a)) {
                dropped.add(a);
            }
        }
        if (!dropped.isEmpty()) {
            log.warn("XamPulse notification dispatcher shut down with {} queued sends dropped", dropped.size());
            for (Attempt a : dropped) {
                pending.decrementAndGet();
                fail(a.logContext, a.channelId, "SHUTDOWN");
            }
        }
        if (executor == null) {
            return;
        }
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    boolean isShutdown() {
        return executor == null ? shutdown : executor.isShutdown();
    }

    /** Minimum gap between two sends to one destination of this kind. */
    static long spacingMillis(String kind) {
        return switch (kind == null ? "" : kind) {
            case "SLACK", "GOOGLE_CHAT" -> 1000;
            case "TEAMS" -> 250;
            default -> 0;
        };
    }

    /** Reserves the destination's next slot no earlier than minDelay from now; returns the delay to wait. */
    private long reserve(String key, String kind, long minDelay) {
        long spacing = spacingMillis(kind);
        if (spacing == 0) {
            return minDelay;
        }
        synchronized (nextFree) {
            long now = clockMillis.getAsLong();
            long at = now + minDelay;
            Long free = nextFree.getIfPresent(key);
            if (free != null && free > at) {
                at = free;
            }
            nextFree.put(key, at + spacing);
            return at - now;
        }
    }

    private boolean schedule(Attempt a, long delay) {
        if (shutdown) {
            return false;
        }
        queued.add(a);
        try {
            scheduler.schedule(a, delay);
            return true;
        } catch (RejectedExecutionException e) {
            queued.remove(a);
            return false;
        }
    }

    private void fail(String logContext, Long channelId, String reason) {
        // No destination or payload in the log line.
        log.warn("XamPulse notification failed {} channel={} reason={}", logContext, channelId, reason);
    }

    private static String key(String kind, String url) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest((url == null ? "" : url).getBytes(StandardCharsets.UTF_8));
            return kind + "|" + HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private final class Attempt implements Runnable {
        final NotificationChannel sender;
        final ChannelConfig cfg;
        final Notification n;
        final Long channelId;
        final String logContext;
        final String key;
        final int attempt;

        Attempt(NotificationChannel sender, ChannelConfig cfg, Notification n, Long channelId, String logContext,
                String key, int attempt) {
            this.sender = sender;
            this.cfg = cfg;
            this.n = n;
            this.channelId = channelId;
            this.logContext = logContext;
            this.key = key;
            this.attempt = attempt;
        }

        @Override
        public void run() {
            if (!queued.remove(this)) {
                return; // dropped and recorded by shutdown
            }
            String reason;
            try {
                sender.send(cfg, n);
                pending.decrementAndGet();
                return;
            } catch (DeliveryException e) {
                reason = e.reason();
                if (e.retryable() && attempt < MAX_RETRIES) {
                    Duration after = e.retryAfter();
                    if (after != null && after.compareTo(MAX_RETRY_AFTER) > 0) {
                        reason = "RATE_LIMITED";
                    } else {
                        long delay = after != null ? after.toMillis() : (attempt == 0 ? 1000 : 2000);
                        Attempt next = new Attempt(sender, cfg, n, channelId, logContext, key, attempt + 1);
                        if (schedule(next, reserve(key, sender.kind(), delay))) {
                            return;
                        }
                        reason = "SHUTDOWN";
                    }
                }
            } catch (Exception e) {
                reason = e.getClass().getSimpleName();
            }
            pending.decrementAndGet();
            fail(logContext, channelId, reason);
        }
    }
}
