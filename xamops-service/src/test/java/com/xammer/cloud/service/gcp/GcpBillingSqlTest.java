package com.xammer.cloud.service.gcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins what a GCP cost is: consumed cost, after discounts and before promotional credits.
 *
 * <p>The arithmetic was checked by running these exact strings against synthetic export rows
 * (₹3,000 of usage with ₹3,000 of PROMOTION credit reads 3,000). There is no BigQuery here, so
 * these tests guard the text that arithmetic depends on.
 */
class GcpBillingSqlTest {

    @Test
    void onlyPromotionsAreLeftOutOfCost() {
        // Google's own "Promotions and others" column. Free tier and the usage discounts are in
        // its "Discounts" column and must keep lowering the cost.
        assertThat(GcpBillingSql.PAYMENT_CREDIT_TYPES)
                .containsExactly("PROMOTION", "CREDIT_TYPE_UNSPECIFIED")
                .doesNotContain("FREE_TIER", "SUSTAINED_USAGE_DISCOUNT", "COMMITTED_USAGE_DISCOUNT",
                        "COMMITTED_USAGE_DISCOUNT_DOLLAR_BASE", "DISCOUNT", "SUBSCRIPTION_BENEFIT",
                        "RESELLER_MARGIN", "FEE_UTILIZATION_OFFSET");
    }

    @Test
    void consumedCostSubtractsDiscountsButNotPromotions() {
        assertThat(GcpBillingSql.DISCOUNT_CREDIT_PREDICATE)
                .isEqualTo("IFNULL(c.type, '') NOT IN ('PROMOTION', 'CREDIT_TYPE_UNSPECIFIED')");
        assertThat(GcpBillingSql.CONSUMED_COST_SUM)
                .isEqualTo("(SUM(CAST(cost AS NUMERIC)) + SUM(IFNULL((SELECT SUM(CAST(c.amount AS NUMERIC)) "
                        + "FROM UNNEST(credits) AS c WHERE IFNULL(c.type, '') NOT IN "
                        + "('PROMOTION', 'CREDIT_TYPE_UNSPECIFIED')), 0)))");
    }

    @Test
    void fragmentsAreSafeInsideStringFormat() {
        // Most GcpCostService queries are built with String.format, where a stray '%' throws.
        for (String fragment : List.of(GcpBillingSql.CONSUMED_COST_SUM,
                GcpBillingSql.DISCOUNT_CREDIT_PREDICATE)) {
            assertThat(fragment).doesNotContain("%");
        }
    }

    /**
     * Every query that reads the credits array outside this class filters it to discounts.
     *
     * <p>One that did not would net promotional credit again, and a project running on Google's
     * credits would read as zero on that screen while reading as its real usage on the others.
     */
    @Test
    void everyCreditReadLeavesPromotionsOut() throws IOException {
        Path sources = Path.of("src/main/java/com/xammer/cloud");
        Map<String, long[]> reads;
        try (Stream<Path> files = Files.walk(sources)) {
            reads = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("GcpBillingSql.java"))
                    .collect(Collectors.toMap(p -> sources.relativize(p).toString().replace('\\', '/'),
                            GcpBillingSqlTest::creditReadsAndFilters))
                    .entrySet().stream()
                    .filter(e -> e.getValue()[0] > 0)
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        }
        // Guards against the scan finding nothing because the path moved, which would pass vacuously.
        assertThat(reads).containsKeys("service/gcp/GcpCostService.java",
                "service/gcp/GcpCostInsightsService.java");
        reads.forEach((file, counts) -> assertThat(counts[1])
                .as("%s reads UNNEST(credits) %d time(s) but filters with DISCOUNT_CREDIT_PREDICATE %d",
                        file, counts[0], counts[1])
                .isEqualTo(counts[0]));
    }

    private static long[] creditReadsAndFilters(Path file) {
        try {
            String text = Files.readString(file);
            return new long[]{occurrences(text, "UNNEST(credits)"),
                    occurrences(text, "GcpBillingSql.DISCOUNT_CREDIT_PREDICATE")};
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long occurrences(String text, String needle) {
        long count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }
}
