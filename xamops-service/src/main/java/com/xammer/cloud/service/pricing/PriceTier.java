package com.xammer.cloud.service.pricing;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * One price dimension of a product: the rate for usage from {@code beginRange} up to {@code endRange}.
 *
 * <p>Most prices have a single tier from 0 with no end. Tiered ones keep every tier, in order: S3
 * Standard is $0.023 for the first 50 TB, then cheaper; DynamoDB storage is free for the first 25 GB;
 * io2 IOPS get cheaper above 32,000 and 64,000. Callers pick the tier rule that fits what they price.
 *
 * @param beginRange first unit this rate applies to
 * @param endRange   first unit it no longer applies to, or null when it has no end
 * @param usd        rate in US dollars per unit
 */
public record PriceTier(BigDecimal beginRange, BigDecimal endRange, BigDecimal usd) {

    public PriceTier {
        Objects.requireNonNull(beginRange, "beginRange");
        Objects.requireNonNull(usd, "usd");
        if (usd.signum() < 0) {
            throw new IllegalArgumentException("a price cannot be negative");
        }
        if (endRange != null && endRange.compareTo(beginRange) < 0) {
            throw new IllegalArgumentException("a tier cannot end before it begins");
        }
        beginRange = beginRange.stripTrailingZeros();
        endRange = endRange == null ? null : endRange.stripTrailingZeros();
        usd = usd.stripTrailingZeros();
    }

    /** True when the two tiers cover the same range at the same rate, however their numbers are written. */
    public boolean sameAs(PriceTier other) {
        return other != null && beginRange.compareTo(other.beginRange) == 0
                && usd.compareTo(other.usd) == 0
                && (endRange == null ? other.endRange == null
                        : other.endRange != null && endRange.compareTo(other.endRange) == 0);
    }

    /** True when the two lists hold the same tiers in the same order. */
    public static boolean sameTiers(List<PriceTier> a, List<PriceTier> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).sameAs(b.get(i))) {
                return false;
            }
        }
        return true;
    }
}
