package com.xammer.cloud.service.pricing;

import com.xammer.cloud.service.pricing.PriceCatalogStore.StoredPrice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AWS list prices, stored once for every account and server. List prices are the same for everyone,
 * so a price is read from AWS once, kept in the {@code aws_price_catalog} table, and served from memory.
 *
 * <p>Load: a lookup is a map read. A price not in memory is read from the table; one not stored yet is
 * read from the Price List API by one thread (others asking for it wait for that answer), with at most
 * {@code aws-concurrency} AWS calls at once on this server. A failed AWS call is not retried for that
 * price for {@code failure-backoff}, and nothing is stored for it, so a scan in that window shows the
 * figure as unpriced rather than guessed. Memory is reloaded from the table every
 * {@code reload-interval}, which is how a price the nightly job re-checked on another server reaches
 * this one. {@link AwsPriceCatalogRefreshJob} keeps the table current.
 */
@Service
public class AwsPriceCatalog {

    private static final Logger log = LoggerFactory.getLogger(AwsPriceCatalog.class);

    /** How the catalog is tuned. */
    public record Settings(int awsConcurrency, Duration gateWait, Duration reloadInterval, Duration failureBackoff) {
        public Settings {
            if (awsConcurrency < 1) {
                throw new IllegalArgumentException("awsConcurrency must be at least 1");
            }
        }

        public static Settings defaults() {
            return new Settings(2, Duration.ofSeconds(30), Duration.ofHours(1), Duration.ofMinutes(5));
        }
    }

    /** Counters since start, for the job's log line. */
    public record Stats(long memoryHits, long tableHits, long awsReads, long awsFailures, long shed) {
    }

    private final PriceCatalogStore store;
    private final PriceListSource source;
    private final Settings settings;
    private final Clock clock;

    private final Map<String, StoredPrice> memory = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Optional<StoredPrice>>> inFlight = new ConcurrentHashMap<>();
    private final Map<String, Instant> failedUntil = new ConcurrentHashMap<>();
    private final Semaphore awsGate;
    private final AtomicBoolean reloading = new AtomicBoolean();
    private volatile Instant loadedAt;

    private final AtomicLong memoryHits = new AtomicLong();
    private final AtomicLong tableHits = new AtomicLong();
    private final AtomicLong awsReads = new AtomicLong();
    private final AtomicLong awsFailures = new AtomicLong();
    private final AtomicLong shed = new AtomicLong();

    @Autowired
    public AwsPriceCatalog(PriceCatalogStore store, PriceListSource source,
                           @Value("${xamops.price-catalog.aws-concurrency:2}") int awsConcurrency,
                           @Value("${xamops.price-catalog.gate-wait-seconds:30}") long gateWaitSeconds,
                           @Value("${xamops.price-catalog.reload-minutes:60}") long reloadMinutes,
                           @Value("${xamops.price-catalog.failure-backoff-minutes:5}") long backoffMinutes) {
        this(store, source, new Settings(awsConcurrency, Duration.ofSeconds(gateWaitSeconds),
                Duration.ofMinutes(reloadMinutes), Duration.ofMinutes(backoffMinutes)), Clock.systemUTC());
    }

    public AwsPriceCatalog(PriceCatalogStore store, PriceListSource source, Settings settings, Clock clock) {
        this.store = store;
        this.source = source;
        this.settings = settings;
        this.clock = clock;
        this.awsGate = new Semaphore(settings.awsConcurrency(), true);
    }

    /**
     * The price AWS lists for {@code query}, or what AWS said instead ({@link CatalogPrice.Status#NOT_FOUND},
     * {@link CatalogPrice.Status#AMBIGUOUS}). Empty when no answer could be had now (AWS or the table
     * unreachable, or this server's AWS calls all busy for longer than the gate wait): the figure is then
     * unpriced, never estimated.
     */
    public Optional<CatalogPrice> price(PriceQuery query) {
        maybeReload();
        String key = query.key();
        StoredPrice hit = memory.get(key);
        if (hit != null) {
            memoryHits.incrementAndGet();
            return Optional.of(hit.price());
        }
        Instant until = failedUntil.get(key);
        if (until != null && clock.instant().isBefore(until)) {
            return Optional.empty();
        }
        CompletableFuture<Optional<StoredPrice>> mine = new CompletableFuture<>();
        CompletableFuture<Optional<StoredPrice>> running = inFlight.putIfAbsent(key, mine);
        if (running != null) {
            return await(running, key).map(StoredPrice::price);
        }
        Optional<StoredPrice> result = Optional.empty();
        try {
            result = load(query);
            return result.map(StoredPrice::price);
        } finally {
            mine.complete(result);
            inFlight.remove(key, mine);
        }
    }

    /**
     * Reads {@code query} from AWS again and stores the answer, for the nightly job. Empty when AWS
     * could not be read; the stored price is then left as it was.
     */
    public Optional<StoredPrice> recheck(PriceQuery query) {
        return fetchAndStore(query, settings.gateWait().multipliedBy(4));
    }

    public Stats stats() {
        return new Stats(memoryHits.get(), tableHits.get(), awsReads.get(), awsFailures.get(), shed.get());
    }

    // ── internals ───────────────────────────────────────────────────────────────

    private Optional<StoredPrice> load(PriceQuery query) {
        String key = query.key();
        try {
            Optional<StoredPrice> stored = store.find(key);
            if (stored.isPresent()) {
                tableHits.incrementAndGet();
                remember(stored.get());
                return stored;
            }
        } catch (RuntimeException e) {
            log.warn("Price catalog table unreadable for {}: {}", key, e.toString());
            failedUntil.put(key, clock.instant().plus(settings.failureBackoff()));
            return Optional.empty();
        }
        return fetchAndStore(query, settings.gateWait());
    }

    private Optional<StoredPrice> fetchAndStore(PriceQuery query, Duration wait) {
        String key = query.key();
        boolean acquired;
        try {
            acquired = awsGate.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
        if (!acquired) {
            shed.incrementAndGet();
            log.info("Price catalog busy; {} is unpriced for now", key);
            return Optional.empty();
        }
        try {
            awsReads.incrementAndGet();
            List<String> products = source.getProducts(query);
            PriceSelector.Selection selection = PriceSelector.select(query, products);
            if (selection.status() != CatalogPrice.Status.FOUND) {
                log.warn("AWS lists no single price for {}: {} ({})", key, selection.status(), selection.detail());
            }
            StoredPrice saved = store.save(query, selection, clock.instant());
            remember(saved);
            failedUntil.remove(key);
            return Optional.of(saved);
        } catch (RuntimeException e) {
            awsFailures.incrementAndGet();
            failedUntil.put(key, clock.instant().plus(settings.failureBackoff()));
            log.warn("Could not read AWS price {}; unpriced for {}: {}", key, settings.failureBackoff(), e.toString());
            return Optional.empty();
        } finally {
            awsGate.release();
        }
    }

    private Optional<StoredPrice> await(CompletableFuture<Optional<StoredPrice>> running, String key) {
        Duration limit = settings.gateWait().plus(SdkPriceListSource.CALL_TIMEOUT).plusSeconds(5);
        try {
            return running.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (TimeoutException | ExecutionException e) {
            log.info("Gave up waiting for AWS price {}: {}", key, e.toString());
            return Optional.empty();
        }
    }

    /** Keeps the newer of what memory has and {@code price}, so a reload never undoes a fresh save. */
    private void remember(StoredPrice price) {
        memory.merge(price.key(), price, AwsPriceCatalog::newer);
    }

    private static StoredPrice newer(StoredPrice a, StoredPrice b) {
        Instant ta = a.price().checkedAt();
        Instant tb = b.price().checkedAt();
        if (ta == null) {
            return b;
        }
        if (tb == null) {
            return a;
        }
        return tb.isBefore(ta) ? a : b;
    }

    /** Reloads memory from the table when it is older than the reload interval; one thread does it. */
    private void maybeReload() {
        Instant now = clock.instant();
        Instant loaded = loadedAt;
        if (loaded != null && now.isBefore(loaded.plus(settings.reloadInterval()))) {
            return;
        }
        if (!reloading.compareAndSet(false, true)) {
            return;
        }
        try {
            List<StoredPrice> all = store.findAll();
            Map<String, StoredPrice> fresh = new HashMap<>();
            for (StoredPrice p : all) {
                fresh.put(p.key(), p);
            }
            // A row gone from the table is forgotten, unless it was stored after this reload began.
            memory.entrySet().removeIf(e -> !fresh.containsKey(e.getKey())
                    && (e.getValue().price().checkedAt() == null || e.getValue().price().checkedAt().isBefore(now)));
            fresh.values().forEach(this::remember);
            loadedAt = now;
            log.debug("Price catalog loaded {} prices", fresh.size());
        } catch (RuntimeException e) {
            // Try again after the backoff, not on every lookup.
            loadedAt = now.minus(settings.reloadInterval()).plus(settings.failureBackoff());
            log.warn("Price catalog reload failed; using {} prices in memory: {}", memory.size(), e.toString());
        } finally {
            reloading.set(false);
        }
    }
}
