package com.xammer.cloud.service.pricing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogPriceTest {

    private static PriceTier t(String begin, String end, String usd) {
        return new PriceTier(new BigDecimal(begin), end == null ? null : new BigDecimal(end), new BigDecimal(usd));
    }

    private static CatalogPrice found(PriceTier... tiers) {
        return new CatalogPrice("k", CatalogPrice.Status.FOUND, "GB-Mo", List.of(tiers), "S", "d", Instant.EPOCH, Instant.EPOCH);
    }

    /** S3 Standard in us-east-1, as recorded. */
    private static final CatalogPrice S3 = found(t("0", "51200", "0.023"), t("51200", "512000", "0.022"),
            t("512000", null, "0.021"));

    /** DynamoDB Standard storage in ap-south-1, as recorded: the first 25 GB free. */
    private static final CatalogPrice DYNAMO = found(t("0", "25", "0"), t("25", null, "0.285"));

    @Test
    @DisplayName("a tiered price has no single rate; its tier rules read the right tier")
    void tierRules() {
        assertThat(S3.singleRate()).isEmpty();
        assertThat(S3.firstTierRate()).hasValue(0.023);
        assertThat(DYNAMO.firstTierRate()).hasValue(0.0);
        assertThat(DYNAMO.firstPaidTierRate()).hasValue(0.285);
        assertThat(found(t("0", null, "0.08")).singleRate()).hasValue(0.08);
    }

    @Test
    @DisplayName("costFor charges each unit at its own tier's rate")
    void costForTiers() {
        assertThat(S3.costFor(100).getAsDouble()).isEqualTo(2.3, org.assertj.core.data.Offset.offset(1e-9));
        // 51,200 GB at 0.023 + 48,800 at 0.022
        assertThat(S3.costFor(100_000).getAsDouble())
                .isEqualTo(51_200 * 0.023 + 48_800 * 0.022, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(DYNAMO.costFor(10)).hasValue(0.0);
        assertThat(DYNAMO.costFor(35).getAsDouble()).isEqualTo(2.85, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(S3.costFor(0)).hasValue(0.0);
        assertThat(S3.costFor(-1)).isEmpty();
        assertThat(S3.costFor(Double.NaN)).isEmpty();
    }

    @Test
    @DisplayName("tiers with a gap, or that end before the quantity, give no cost")
    void brokenTiers() {
        assertThat(found(t("0", "10", "1"), t("20", null, "1")).costFor(30)).isEmpty();
        assertThat(found(t("0", "10", "1")).costFor(30)).isEmpty();
    }

    @Test
    @DisplayName("only FOUND carries tiers, and nothing else yields a rate")
    void statusInvariant() {
        CatalogPrice missing = new CatalogPrice("k", CatalogPrice.Status.NOT_FOUND, "Hrs", List.of(), null, null,
                Instant.EPOCH, Instant.EPOCH);
        assertThat(missing.singleRate()).isEmpty();
        assertThat(missing.firstPaidTierRate()).isEmpty();
        assertThat(missing.costFor(1)).isEmpty();
        assertThatThrownBy(() -> new CatalogPrice("k", CatalogPrice.Status.AMBIGUOUS, "Hrs", List.of(t("0", null, "1")),
                null, null, Instant.EPOCH, Instant.EPOCH)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> t("0", null, "-1")).isInstanceOf(IllegalArgumentException.class);
    }
}
