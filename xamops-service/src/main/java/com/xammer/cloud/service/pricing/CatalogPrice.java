package com.xammer.cloud.service.pricing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * What the catalog knows about one {@link PriceQuery}: the price AWS publishes for it, or that AWS
 * publishes no single price for it.
 *
 * <p>Every rate method returns empty rather than a guess when the answer is not one clear number, so a
 * caller can only ever show a price AWS actually lists.
 *
 * @param key         the query's {@link PriceQuery#key()}
 * @param status      whether exactly one price was found
 * @param unit        the unit the tiers are priced in
 * @param tiers       the price's tiers in order; empty unless {@link Status#FOUND}
 * @param sku         the AWS product the price belongs to, or null
 * @param description AWS's description of the price, or null
 * @param checkedAt   when the price was last read from AWS
 * @param changedAt   when the stored price last changed (or was first stored)
 */
public record CatalogPrice(String key, Status status, String unit, List<PriceTier> tiers, String sku,
                           String description, Instant checkedAt, Instant changedAt) {

    /** The outcome of selecting a price from AWS's products. */
    public enum Status {
        /** Exactly one price matched. */
        FOUND,
        /** No product had this usage type and unit. */
        NOT_FOUND,
        /** Several products matched with different prices, so none of them can be trusted. */
        AMBIGUOUS
    }

    public CatalogPrice {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(status, "status");
        tiers = tiers == null ? List.of() : List.copyOf(tiers);
        if (status == Status.FOUND && tiers.isEmpty()) {
            throw new IllegalArgumentException("a found price needs at least one tier");
        }
        if (status != Status.FOUND && !tiers.isEmpty()) {
            throw new IllegalArgumentException("only a found price has tiers");
        }
    }

    public boolean found() {
        return status == Status.FOUND;
    }

    /**
     * The rate when the price is the same for all usage: a single tier, or tiers that all charge the
     * same. Empty for a genuinely tiered price, which needs {@link #costFor} or a tier rule.
     */
    public OptionalDouble singleRate() {
        if (!found()) {
            return OptionalDouble.empty();
        }
        BigDecimal first = tiers.get(0).usd();
        for (PriceTier t : tiers) {
            if (t.usd().compareTo(first) != 0) {
                return OptionalDouble.empty();
            }
        }
        return OptionalDouble.of(first.doubleValue());
    }

    /** The rate of the tier that starts at zero: what the first units cost. */
    public OptionalDouble firstTierRate() {
        if (!found()) {
            return OptionalDouble.empty();
        }
        for (PriceTier t : tiers) {
            if (t.beginRange().signum() == 0) {
                return OptionalDouble.of(t.usd().doubleValue());
            }
        }
        return OptionalDouble.empty();
    }

    /** The rate of the first tier that charges anything: the price past a free allowance. */
    public OptionalDouble firstPaidTierRate() {
        if (!found()) {
            return OptionalDouble.empty();
        }
        for (PriceTier t : tiers) {
            if (t.usd().signum() > 0) {
                return OptionalDouble.of(t.usd().doubleValue());
            }
        }
        return OptionalDouble.empty();
    }

    /**
     * What {@code quantity} units cost across the tiers, each unit at the rate of the tier it falls in.
     * Empty when the price is not found, or the tiers do not cover the whole quantity.
     */
    public OptionalDouble costFor(double quantity) {
        if (!found() || quantity < 0 || Double.isNaN(quantity) || Double.isInfinite(quantity)) {
            return OptionalDouble.empty();
        }
        if (quantity == 0) {
            return OptionalDouble.of(0.0);
        }
        BigDecimal remainingFrom = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal q = BigDecimal.valueOf(quantity);
        for (PriceTier t : tiers) {
            if (t.beginRange().compareTo(remainingFrom) != 0) {
                return OptionalDouble.empty(); // a gap or overlap: the tiers do not describe one scale
            }
            BigDecimal end = t.endRange() == null || t.endRange().compareTo(q) > 0 ? q : t.endRange();
            total = total.add(end.subtract(t.beginRange()).multiply(t.usd()));
            if (end.compareTo(q) == 0) {
                return OptionalDouble.of(total.doubleValue());
            }
            remainingFrom = end;
        }
        return OptionalDouble.empty();
    }
}
