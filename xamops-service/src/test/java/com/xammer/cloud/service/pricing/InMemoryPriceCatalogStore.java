package com.xammer.cloud.service.pricing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** {@link PriceCatalogStore} in memory, with the JDBC store's rules, for unit tests. */
public final class InMemoryPriceCatalogStore implements PriceCatalogStore {

    /** A recorded price change. */
    public record Change(String key, CatalogPrice.Status oldStatus, CatalogPrice.Status newStatus, Instant at) {
    }

    private final Map<String, StoredPrice> prices = new TreeMap<>();
    private final List<Change> changes = new ArrayList<>();
    private String owner;
    private Instant startedAt;
    private RunState state = new RunState(null, null, null);
    public int finds;
    public int findAlls;
    public RuntimeException failFind;

    @Override
    public synchronized Optional<StoredPrice> find(String key) {
        finds++;
        if (failFind != null) {
            throw failFind;
        }
        return Optional.ofNullable(prices.get(key));
    }

    @Override
    public synchronized List<StoredPrice> findAll() {
        findAlls++;
        List<StoredPrice> all = new ArrayList<>(prices.values());
        all.sort(Comparator.comparing(StoredPrice::key));
        return all;
    }

    @Override
    public synchronized StoredPrice save(PriceQuery query, PriceSelector.Selection selection, Instant now) {
        StoredPrice previous = prices.get(query.key());
        if (previous != null && previous.price().checkedAt().isAfter(now)) {
            return previous;
        }
        boolean changed = previous != null && (previous.price().status() != selection.status()
                || !PriceTier.sameTiers(previous.price().tiers(), selection.tiers()));
        Instant changedAt = previous == null || changed ? now : previous.price().changedAt();
        StoredPrice saved = new StoredPrice(new CatalogPrice(query.key(), selection.status(), query.unit(),
                selection.tiers(), selection.sku(), selection.description(), now, changedAt), query,
                selection.publishedAt());
        prices.put(query.key(), saved);
        if (changed) {
            changes.add(new Change(query.key(), previous.price().status(), selection.status(), now));
        }
        return saved;
    }

    /** Stores a price as if read at {@code checkedAt} from a publication of {@code publishedAt}. */
    public synchronized void put(PriceQuery query, PriceSelector.Selection selection, Instant checkedAt) {
        prices.remove(query.key());
        save(query, selection, checkedAt);
    }

    public synchronized void remove(String key) {
        prices.remove(key);
    }

    public synchronized List<Change> changes() {
        return List.copyOf(changes);
    }

    @Override
    public synchronized boolean claimRun(String owner, Instant now, Instant staleBefore) {
        if (this.owner != null && startedAt != null && !startedAt.isBefore(staleBefore)) {
            return false;
        }
        this.owner = owner;
        this.startedAt = now;
        return true;
    }

    @Override
    public synchronized RunState runState() {
        return state;
    }

    @Override
    public synchronized void releaseRun(String owner, Instant changeCheckAt, Instant fullCheckAt, String outcome) {
        if (!owner.equals(this.owner)) {
            return;
        }
        this.owner = null;
        this.startedAt = null;
        state = new RunState(changeCheckAt != null ? changeCheckAt : state.lastChangeCheckAt(),
                fullCheckAt != null ? fullCheckAt : state.lastFullCheckAt(), outcome);
    }

    /** Holds the run as another server would. */
    public synchronized void holdRun(String owner, Instant startedAt) {
        this.owner = owner;
        this.startedAt = startedAt;
    }

    public synchronized void setRunState(RunState state) {
        this.state = state;
    }
}
