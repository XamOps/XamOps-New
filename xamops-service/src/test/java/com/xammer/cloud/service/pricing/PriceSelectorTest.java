package com.xammer.cloud.service.pricing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceSelectorTest {

    private static String product(String sku, String region, String usageType, String unit, String usd,
                                  String publicationDate, String extraAttributes) {
        return "{\"publicationDate\":" + (publicationDate == null ? "null" : "\"" + publicationDate + "\"")
                + ",\"product\":{\"sku\":\"" + sku + "\",\"attributes\":{\"regionCode\":\"" + region
                + "\",\"usagetype\":\"" + usageType + "\"" + extraAttributes + "}},"
                + "\"terms\":{\"OnDemand\":{\"" + sku + ".T\":{\"priceDimensions\":{\"" + sku + ".T.D\":"
                + "{\"unit\":\"" + unit + "\",\"beginRange\":\"0\",\"endRange\":\"Inf\",\"description\":\"d " + sku
                + "\",\"pricePerUnit\":{\"USD\":\"" + usd + "\"}}}}}}}";
    }

    private static String product(String sku, String region, String usageType, String unit, String usd) {
        return product(sku, region, usageType, unit, usd, null, "");
    }

    private static PriceQuery query(String region, String suffix, String unit) {
        return PriceQuery.of("AmazonEC2", region, List.of(), suffix, unit);
    }

    @Test
    @DisplayName("the usage type must equal the region prefix plus the suffix, not merely contain it")
    void exactUsageType() {
        PriceSelector.Selection s = PriceSelector.select(query("ap-south-2", "EBS:VolumeUsage.gp3", "GB-Mo"), List.of(
                product("A", "ap-south-2", "APS5-EBS:VolumeUsage.MULTI_AZ_1.gp3", "GB-Mo", "0.1824"),
                product("B", "ap-south-2", "APS5-EBS:VolumeUsage.gp3", "GB-Mo", "0.0912"),
                product("C", "ap-south-2", "APS3-EBS:VolumeUsage.gp3", "GB-Mo", "0.5")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.FOUND);
        assertThat(s.sku()).isEqualTo("B");
        assertThat(s.tiers().get(0).usd()).isEqualByComparingTo("0.0912");
    }

    @Test
    @DisplayName("us-east-1 accepts no prefix and USE1-, eu-west-1 EU- and EUW1-, but not another qualifier such as TS-")
    void usEast1Prefixes() {
        assertThat(PriceSelector.usageTypePattern("us-east-1", "LoadBalancerUsage").matcher("LoadBalancerUsage").matches()).isTrue();
        assertThat(PriceSelector.usageTypePattern("us-east-1", "LoadBalancerUsage").matcher("USE1-LoadBalancerUsage").matches()).isTrue();
        assertThat(PriceSelector.usageTypePattern("us-east-1", "LoadBalancerUsage").matcher("TS-LoadBalancerUsage").matches()).isFalse();
        assertThat(PriceSelector.usageTypePattern("eu-west-1", "NatGateway-Hours").matcher("EU-RegionalNatGateway-Hours").matches()).isFalse();
        assertThat(PriceSelector.usageTypePattern("eu-west-1", "NatGateway-Hours").matcher("EU-NatGateway-Hours").matches()).isTrue();
        assertThat(PriceSelector.usageTypePattern("eu-west-1", "Single-AZUsage:mq.m5.large")
                .matcher("EUW1-Single-AZUsage:mq.m5.large").matches()).as("Amazon MQ in Ireland").isTrue();
    }

    @Test
    @DisplayName("a region newer than the prefix table gets one letters-then-digits prefix")
    void unknownRegionPrefix() {
        var p = PriceSelector.usageTypePattern("xx-new-9", "EBS:VolumeUsage.gp3");
        assertThat(p.matcher("XXN9-EBS:VolumeUsage.gp3").matches()).isTrue();
        assertThat(p.matcher("EBS:VolumeUsage.gp3").matches()).isFalse();
        assertThat(p.matcher("TS-EBS:VolumeUsage.gp3").matches()).isFalse();
    }

    @Test
    @DisplayName("several matching products with different prices are ambiguous, never the first one")
    void differingPricesAreAmbiguous() {
        PriceSelector.Selection s = PriceSelector.select(query("eu-west-1", "BoxUsage:t3.medium", "Hrs"), List.of(
                product("A", "eu-west-1", "EU-BoxUsage:t3.medium", "Hrs", "0.0456"),
                product("B", "eu-west-1", "EU-BoxUsage:t3.medium", "Hrs", "0.064")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.AMBIGUOUS);
        assertThat(s.tiers()).isEmpty();
        assertThat(s.matchingProducts()).isEqualTo(2);
    }

    @Test
    @DisplayName("several matching products at the same price are one price, from the lowest SKU")
    void samePricesAreOne() {
        PriceSelector.Selection s = PriceSelector.select(query("eu-west-1", "X", "Hrs"), List.of(
                product("Z", "eu-west-1", "EU-X", "Hrs", "0.10"),
                product("A", "eu-west-1", "EU-X", "Hours", "0.1")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.FOUND);
        assertThat(s.sku()).isEqualTo("A");
    }

    @Test
    @DisplayName("another unit, another region, an excluded product and unreadable JSON are not candidates")
    void nonCandidates() {
        PriceQuery q = new PriceQuery("AmazonRDS", "eu-west-1", List.of(),
                List.of(new PriceQuery.Exclusion("deploymentModel", "Custom")), "InstanceUsage:db.m5.large", "Hrs");
        PriceSelector.Selection s = PriceSelector.select(q, List.of(
                product("A", "eu-west-1", "EU-InstanceUsage:db.m5.large", "GB-Mo", "1"),
                product("B", "eu-west-2", "EU-InstanceUsage:db.m5.large", "Hrs", "2"),
                product("C", "eu-west-1", "EU-InstanceUsage:db.m5.large", "Hrs", "3", null, ",\"deploymentModel\":\"Custom\""),
                "{not json",
                product("D", "eu-west-1", "EU-InstanceUsage:db.m5.large", "Hrs", "0.189")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.FOUND);
        assertThat(s.sku()).isEqualTo("D");
        assertThat(s.detail()).contains("unreadable=1").contains("other unit=1");
    }

    @Test
    @DisplayName("nothing matching is NOT_FOUND, with an empty price list too")
    void notFound() {
        assertThat(PriceSelector.select(query("eu-west-1", "X", "Hrs"), List.of()).status())
                .isEqualTo(CatalogPrice.Status.NOT_FOUND);
        assertThat(PriceSelector.select(query("eu-west-1", "X", "Hrs"), null).status())
                .isEqualTo(CatalogPrice.Status.NOT_FOUND);
    }

    @Test
    @DisplayName("publishedAt is the newest publication among all products returned, matching or not")
    void publishedAtIsNewest() {
        PriceSelector.Selection s = PriceSelector.select(query("eu-west-1", "X", "Hrs"), List.of(
                product("A", "eu-west-1", "EU-X", "Hrs", "1", "2026-12-01T10:00:00Z", ""),
                product("B", "eu-west-1", "EU-Y", "Hrs", "1", "2026-12-18T19:34:48Z", ""),
                product("C", "eu-west-1", "EU-Z", "Hrs", "1", "garbage", "")));
        assertThat(s.publishedAt()).isEqualTo(Instant.parse("2026-12-18T19:34:48Z"));
        assertThat(PriceSelector.select(query("eu-west-1", "X", "Hrs"), List.of(
                product("A", "eu-west-1", "EU-X", "Hrs", "1"))).publishedAt()).isNull();
    }

    @Test
    @DisplayName("a dimension without a readable USD price makes the product unreadable, not free")
    void unreadablePrice() {
        PriceSelector.Selection s = PriceSelector.select(query("eu-west-1", "X", "Hrs"), List.of(
                product("A", "eu-west-1", "EU-X", "Hrs", "")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.NOT_FOUND);
        assertThat(s.detail()).contains("unreadable=1");
    }

    @Test
    @DisplayName("a found selection needs a tier")
    void foundNeedsTier() {
        assertThatThrownBy(() -> new PriceSelector.Selection(CatalogPrice.Status.FOUND, List.of(), null, null, 1, "", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new PriceTier(BigDecimal.ZERO, null, new BigDecimal("0.10"))
                .sameAs(new PriceTier(new BigDecimal("0.0"), null, new BigDecimal("0.1000")))).isTrue();
    }

    @Test
    @DisplayName("a global query takes only the products with no region; a regional one never takes them")
    void globalProducts() {
        PriceQuery global = PriceQuery.of("AWSGlobalAccelerator", PriceQuery.GLOBAL, List.of(),
                "Global-Accelerator-fixed-fee", "Accelerator-Hours");
        PriceSelector.Selection s = PriceSelector.select(global, List.of(
                product("R", "us-east-1", "Global-Accelerator-fixed-fee", "Accelerator-Hours", "0.5"),
                product("P", "us-east-1", "USE1-Global-Accelerator-fixed-fee", "Accelerator-Hours", "0.6"),
                product("G", "", "Global-Accelerator-fixed-fee", "Accelerator-Hours", "0.025")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.FOUND);
        assertThat(s.sku()).isEqualTo("G");
        assertThat(s.tiers().get(0).usd()).isEqualByComparingTo("0.025");

        assertThat(PriceSelector.select(query("us-east-1", "Global-Accelerator-fixed-fee", "Accelerator-Hours"),
                List.of(product("G", "", "Global-Accelerator-fixed-fee", "Accelerator-Hours", "0.025"))).status())
                .isEqualTo(CatalogPrice.Status.NOT_FOUND);
        assertThat(global.global()).isTrue();
        assertThat(query("us-east-1", "X", "Hrs").global()).isFalse();
    }

    @Test
    @DisplayName("any usage type still needs the region's own prefix: the filters alone name the product")
    void anyUsageType() {
        var mumbai = PriceSelector.usageTypePattern("ap-south-1", PriceQuery.ANY_USAGE_TYPE);
        assertThat(mumbai.matcher("APS3-AW-HW-2").matches()).isTrue();
        assertThat(mumbai.matcher("APS2-AW-HW-2").matches()).isFalse();
        assertThat(mumbai.matcher("APS3-").matches()).as("a prefix alone is no usage type").isFalse();
        assertThat(PriceSelector.usageTypePattern("ap-south-1", "*").matcher("APS3-*").matches())
                .as("the wildcard is not quoted").isTrue();

        PriceSelector.Selection s = PriceSelector.select(PriceQuery.of("AmazonWorkSpaces", "ap-south-1", List.of(),
                PriceQuery.ANY_USAGE_TYPE, "Month"), List.of(
                product("A", "ap-south-1", "APS3-AW-HW-2", "Month", "35"),
                product("B", "ap-south-1", "APS3-AW-HW-2-H", "Hourly", "0.3")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.FOUND);
        assertThat(s.sku()).isEqualTo("A");
    }

    @Test
    @DisplayName("KMS usage types start with the region code, in every region, and only KMS's do")
    void kmsRegionCodePrefix() {
        var mumbai = PriceSelector.usageTypePattern("awskms", "ap-south-1", "KMS-Keys");
        assertThat(mumbai.matcher("ap-south-1-KMS-Keys").matches()).isTrue();
        assertThat(mumbai.matcher("APS3-KMS-Keys").matches()).isFalse();
        assertThat(mumbai.matcher("ap-south-2-KMS-Keys").matches()).as("Hyderabad's key").isFalse();
        assertThat(mumbai.matcher("KMS-Keys").matches()).isFalse();
        assertThat(PriceSelector.usageTypePattern("awskms", "us-east-1", "KMS-Keys").matcher("KMS-Keys").matches())
                .as("us-east-1's empty prefix is not KMS's").isFalse();
        assertThat(PriceSelector.usageTypePattern("awskms", "us-east-1", "KMS-Requests")
                .matcher("Global-KMS-Requests").matches()).as("the global free tier").isFalse();
        assertThat(PriceSelector.usageTypePattern("AmazonEC2", "ap-south-1", "KMS-Keys")
                .matcher("ap-south-1-KMS-Keys").matches()).as("other services keep the short prefix").isFalse();

        PriceSelector.Selection s = PriceSelector.select(AwsPriceQueries.kmsKey("ap-south-1"), List.of(
                product("K", "ap-south-1", "ap-south-1-KMS-Keys", "Keys", "1.0000000000"),
                product("R", "ap-south-1", "ap-south-1-KMS-Requests", "Requests", "0.000003")));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.FOUND);
        assertThat(s.sku()).isEqualTo("K");
    }

    @Test
    @DisplayName("Singapore's secret is APS1-AWSSecretsManager-Secret, singular; the family and group still name it")
    void singaporeSecretUsageType() {
        String group = ",\"group\":\"AWSSecretsManager-Secret\"";
        PriceSelector.Selection s = PriceSelector.select(AwsPriceQueries.secretsManagerSecret("ap-southeast-1"),
                List.of(product("S", "ap-southeast-1", "APS1-AWSSecretsManager-Secret", "Secrets", "0.4", null, group),
                        product("X", "ap-southeast-1", "APS3-AWSSecretsManager-Secrets", "Secrets", "0.5", null, group)));
        assertThat(s.status()).isEqualTo(CatalogPrice.Status.FOUND);
        assertThat(s.sku()).isEqualTo("S");
        assertThat(s.tiers().get(0).usd()).isEqualByComparingTo("0.4");
    }
}
