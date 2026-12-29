package com.xammer.cloud.xampulse.service.change;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
/**
 * Reads the on-demand {@link ChangeSource}s (AWS CloudTrail) for one account and window, for change ranking.
 *
 * <ul>
 *   <li><b>Cache:</b> one answer per account, window and region set: a full answer for 10 minutes, one with missing
 *       data for 30 seconds. Callers asking for the same window at once share one lookup.</li>
 *   <li><b>Wait:</b> the caller waits at most its wait (the incident card and XamAI). A lookup still running after
 *       that keeps going in the background and fills the cache, and the caller is told the changes could not be read
 *       yet.</li>
 *   <li><b>Peek:</b> the chat alert path ({@link #peek}) never starts a lookup and never waits: it takes a cached
 *       answer for the same account, window start and regions whose window reaches at least as far, or nothing.</li>
 *   <li><b>Persist:</b> changes read are written to xp_changes once per lookup (idempotent on the provider's event id:
 *       the table keeps one row per change id, and reads use FINAL with one row per change id), so the Overview,
 *       later incidents' history and the postmortem can use them for the table's 90 days. A failed write is logged
 *       and changes nothing else.</li>
 *   <li><b>Isolation:</b> a change whose account is not the one asked for is dropped.</li>
 *   <li><b>Errors are data:</b> nothing here throws; every gap becomes a note "AWS changes could not be read: ...".</li>
 * </ul>
 */
@Service("xpChangeSourceReader")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeSourceReader {
    private static final Logger log = LoggerFactory.getLogger(ChangeSourceReader.class);
    static final Duration FULL_TTL = Duration.ofMinutes(10);
    static final Duration MISSING_TTL = Duration.ofSeconds(30);
    static final int THREADS = 4;
    static final int QUEUE = 32;
    static final String REASON_SLOW = "the lookup is taking longer than expected; it will be ready in a moment";
    static final String REASON_BUSY = "too many lookups are running right now";
    static final String REASON_FAILED = "the lookup failed";
    /** Changes read from the sources and why some could not be read. */
    public record Outcome(List<ChangeEvent> changes, List<String> notes) {
        public Outcome {
            changes = changes == null ? List.of() : List.copyOf(changes);
            notes = notes == null ? List.of() : List.copyOf(notes);
        }
        static final Outcome NONE = new Outcome(List.of(), List.of());
    }
    private final ChangeWriter writer;
    private final Duration wait;
    private final Duration alertWait;
    private List<ChangeSource> sources = List.of();
    private final ThreadPoolExecutor pool;
    private final Map<String, CompletableFuture<Outcome>> running = new ConcurrentHashMap<>();
    /** The widest window end answered per account, window start and regions, for {@link #peek}. */
    private final Cache<String, Instant> widest = Caffeine.newBuilder()
            .expireAfterWrite(FULL_TTL).maximumSize(2_000).build();
    private final Cache<String, Outcome> cache = Caffeine.newBuilder().maximumSize(2_000).expireAfter(new Expiry<String, Outcome>() {
        @Override
        public long expireAfterCreate(String key, Outcome value, long currentTime) {
            return (value.notes().isEmpty() ? FULL_TTL : MISSING_TTL).toNanos();
        }
        @Override
        public long expireAfterUpdate(String key, Outcome value, long currentTime, long currentDuration) {
            return expireAfterCreate(key, value, currentTime);
        }
        @Override
        public long expireAfterRead(String key, Outcome value, long currentTime, long currentDuration) {
            return currentDuration;
        }
    }).build();
    public ChangeSourceReader(ChangeWriter writer,
                              @Value("${xampulse.changes.cloudtrail.wait-ms:6000}") long waitMs,
                              @Value("${xampulse.changes.cloudtrail.alert-wait-ms:2000}") long alertWaitMs) {
        this.writer = writer;
        this.wait = Duration.ofMillis(Math.max(0, waitMs));
        this.alertWait = Duration.ofMillis(Math.max(0, alertWaitMs));
        AtomicInteger n = new AtomicInteger();
        this.pool = new ThreadPoolExecutor(THREADS, THREADS, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(QUEUE), r -> {
            Thread t = new Thread(r, "xp-change-source-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.pool.allowCoreThreadTimeOut(true);
    }
    @Autowired(required = false)
    public void setSources(List<ChangeSource> sources) {
        this.sources = sources == null ? List.of() : List.copyOf(sources);
    }
    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }
    /**
     * The account's changes from the sources in [from, to], waiting at most the configured wait ({@code forAlert}:
     * the shorter alert wait).
     */
    public Outcome read(Long accountId, List<String> regions, Instant from, Instant to, boolean forAlert) {
        if (sources.isEmpty() || accountId == null || from == null || to == null || !to.isAfter(from)) {
            return Outcome.NONE;
        }
        List<String> regionList = regionList(regions);
        String start = startKey(accountId, regionList, from);
        String key = start + "|" + to;
        Outcome hit = cache.getIfPresent(key);
        if (hit != null) {
            return hit;
        }
        CompletableFuture<Outcome> mine = new CompletableFuture<>();
        CompletableFuture<Outcome> future = running.putIfAbsent(key, mine);
        if (future == null) {
            future = mine;
            try {
                pool.execute(() -> {
                    Outcome o;
                    try {
                        o = fetch(accountId, regionList, from, to);
                    } catch (RuntimeException e) {
                        o = missingAll(REASON_FAILED);
                    }
                    cache.put(key, o);
                    widest.asMap().merge(start, to, (a, b) -> a.isAfter(b) ? a : b);
                    running.remove(key, mine);
                    mine.complete(o);
                    // After the answer is handed over, so a waiting caller never waits for the store.
                    persist(o.changes());
                });
            } catch (RejectedExecutionException e) {
                running.remove(key, mine);
                Outcome busy = missingAll(REASON_BUSY);
                mine.complete(busy);
                return busy;
            }
        }
        try {
            return future.get(Math.max(1, (forAlert ? alertWait : wait).toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return missingAll(REASON_SLOW);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return missingAll(REASON_FAILED);
        } catch (java.util.concurrent.ExecutionException | RuntimeException e) {
            return missingAll(REASON_FAILED);
        }
    }
    /**
     * What is already cached for the account and window, without starting a lookup or waiting for one: the answer for
     * the same window start and regions whose end is at or after {@code to} (the incident card's lookup, for the chat
     * alert of the same incident). {@link Outcome#NONE} when nothing is cached.
     */
    public Outcome peek(Long accountId, List<String> regions, Instant from, Instant to) {
        if (sources.isEmpty() || accountId == null || from == null || to == null || !to.isAfter(from)) {
            return Outcome.NONE;
        }
        String start = startKey(accountId, regionList(regions), from);
        Outcome hit = cache.getIfPresent(start + "|" + to);
        if (hit != null) {
            return hit;
        }
        Instant end = widest.getIfPresent(start);
        if (end == null || end.isBefore(to)) {
            return Outcome.NONE;
        }
        hit = cache.getIfPresent(start + "|" + end);
        if (hit == null) {
            widest.asMap().remove(start, end);
            return Outcome.NONE;
        }
        return hit;
    }
    private static List<String> regionList(List<String> regions) {
        return regions == null ? List.of() : List.copyOf(new TreeSet<>(regions.stream()
                .filter(r -> r != null && !r.isBlank()).toList()));
    }
    private static String startKey(Long accountId, List<String> regionList, Instant from) {
        return accountId + "|" + from + "|" + String.join(",", regionList);
    }
    private Outcome missingAll(String reason) {
        List<String> notes = new ArrayList<>();
        for (ChangeSource s : sources) {
            notes.add(note(s, reason));
        }
        return new Outcome(List.of(), notes);
    }
    static String note(ChangeSource source, String reason) {
        return source.label() + " changes could not be read: " + reason;
    }
    private Outcome fetch(Long accountId, List<String> regions, Instant from, Instant to) {
        List<ChangeEvent> out = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (ChangeSource s : sources) {
            try {
                ChangeSource.Read r = s.changes(accountId, regions, from, to);
                if (r == null) {
                    notes.add(note(s, REASON_FAILED));
                    continue;
                }
                for (ChangeEvent c : r.changes()) {
                    if (accountId.equals(c.accountId()) && c.changeId() != null && !c.changeId().isBlank() && c.ts() != null) {
                        out.add(c);
                    }
                }
                if (r.missing() != null && !r.missing().isBlank()) {
                    notes.add(note(s, r.missing()));
                }
            } catch (RuntimeException e) {
                log.warn("XamPulse change source {} failed: {}", s.label(), e.getClass().getSimpleName());
                notes.add(note(s, REASON_FAILED));
            }
        }
        return new Outcome(out, notes);
    }
    private void persist(List<ChangeEvent> changes) {
        if (writer == null || changes.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        int failed = 0;
        for (ChangeEvent c : changes) {
            try {
                writer.write(c, now);
            } catch (Exception e) {
                failed++;
            }
        }
        if (failed > 0) {
            log.warn("XamPulse change source: {} of {} changes were not stored", failed, changes.size());
        }
    }
}
