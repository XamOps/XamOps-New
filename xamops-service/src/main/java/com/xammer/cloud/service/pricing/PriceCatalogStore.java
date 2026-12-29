package com.xammer.cloud.service.pricing;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Where the AWS price catalog keeps its prices and the nightly run's claim. One table shared by every
 * account and server; see {@code AwsPriceCatalogJdbcStore}.
 */
public interface PriceCatalogStore {

    /** A stored price with what is needed to ask AWS for it again. */
    record StoredPrice(CatalogPrice price, PriceQuery query, Instant publishedAt) {
        public String key() {
            return price.key();
        }
    }

    /** How the last nightly runs went. */
    record RunState(Instant lastChangeCheckAt, Instant lastFullCheckAt, String lastOutcome) {
    }

    Optional<StoredPrice> find(String key);

    List<StoredPrice> findAll();

    /**
     * Stores what AWS answered for {@code query} at {@code now}, keeping the change date when the price is
     * the same as before and recording a change otherwise. Safe when two servers store the same new price
     * at once.
     */
    StoredPrice save(PriceQuery query, PriceSelector.Selection selection, Instant now);

    /**
     * Claims the nightly run for {@code owner}. Succeeds when no run holds it, or the one that does
     * started before {@code staleBefore} (its server died mid-run).
     */
    boolean claimRun(String owner, Instant now, Instant staleBefore);

    RunState runState();

    /**
     * Ends {@code owner}'s run. A null check time leaves the stored one as it was, so a full check that
     * did not complete is tried again the next night.
     */
    void releaseRun(String owner, Instant changeCheckAt, Instant fullCheckAt, String outcome);
}
