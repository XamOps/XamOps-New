package com.xammer.cloud.service;

import com.xammer.cloud.service.pricing.AwsPriceCatalog;
import com.xammer.cloud.service.pricing.AwsPriceQueries;
import com.xammer.cloud.service.pricing.FixturePriceListSource;
import com.xammer.cloud.service.pricing.InMemoryPriceCatalogStore;
import com.xammer.cloud.service.pricing.PriceListSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import software.amazon.awssdk.services.rds.model.DBInstance;

import java.time.Clock;
import java.util.List;
import java.util.function.ToDoubleFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * {@link PricingService} on the real catalog and the Price List's own answers recorded live on
 * 2026-12-29 (see {@code AwsPriceQueriesLiveDataTest} for the rate behind each figure).
 *
 * <p>A lookup that has no price returns {@link PricingService#PRICE_UNAVAILABLE}, never a constant:
 * {@code OptimizationService.wasteWithRate} turns that into an unpriced finding, left out of totals
 * ({@code UnpricedFigureContractTest}).
 */
class PricingServiceTest {

    private static FixturePriceListSource fixtures;

    @BeforeAll
    static void load() {
        fixtures = new FixturePriceListSource();
    }

    private static PricingService service(PriceListSource source) {
        AwsPriceCatalog catalog = new AwsPriceCatalog(new InMemoryPriceCatalogStore(), source,
                AwsPriceCatalog.Settings.defaults(), Clock.systemUTC());
        return new PricingService(catalog, Mockito.mock(AwsClientProvider.class), Mockito.mock(CostMockService.class));
    }

    private static PricingService live() {
        return service(fixtures);
    }

    private static DBInstance db(String instanceClass, String engine, String licence, boolean multiAz, String storage) {
        return DBInstance.builder().dbInstanceIdentifier("db-1").dbInstanceClass(instanceClass).engine(engine)
                .licenseModel(licence).multiAZ(multiAz).storageType(storage).build();
    }

    @Test
    @DisplayName("the Waste page's Hyderabad gp3 row: 12 GB is $1.09 a month, not the Multi-AZ $2.19")
    void screenshotRow() {
        double cost = live().getEbsVolumeMonthlyCost("ap-south-2", "gp3", 12, 3000, 125);
        assertThat(cost).isCloseTo(12 * 0.0912, within(1e-9));
        assertThat(String.format("%.2f", cost)).isEqualTo("1.09");
    }

    @Test
    @DisplayName("gp3 pays for IOPS above 3,000 and throughput above 125 MiB/s, at the region's rates")
    void gp3Extras() {
        // Mumbai: 500 GB x 0.0912 + 3,000 IOPS x 0.0057 + 375 MiB/s x 46.6944 / 1024
        assertThat(live().getEbsVolumeMonthlyCost("ap-south-1", "gp3", 500, 6000, 500))
                .isCloseTo(45.6 + 17.1 + 17.1, within(1e-6));
        assertThat(live().getEbsVolumeMonthlyCost("ap-south-1", "gp3", 500, null, null))
                .isCloseTo(45.6, within(1e-9));
    }

    @Test
    @DisplayName("io1 pays for every IOPS; io2 per IOPS in three tiers")
    void provisionedIops() {
        assertThat(live().getEbsVolumeMonthlyCost("eu-west-1", "io1", 200, 1000, null))
                .isCloseTo(200 * 0.138 + 1000 * 0.072, within(1e-9));
        assertThat(live().getEbsVolumeMonthlyCost("us-east-1", "io2", 100, 80_000, null))
                .isCloseTo(12.5 + 32_000 * 0.065 + 32_000 * 0.0455 + 16_000 * 0.03185, within(1e-6));
        assertThat(live().getEbsVolumeMonthlyCost("us-east-1", "io2", 100, 32_000, null))
                .isCloseTo(12.5 + 32_000 * 0.065, within(1e-6));
        assertThat(live().getEbsVolumeMonthlyCost("us-east-1", "io1", 100, null, null))
                .isEqualTo(PricingService.PRICE_UNAVAILABLE);
        // gp2, st1, sc1 and magnetic are billed for storage alone, whatever IOPS EC2 reports.
        assertThat(live().getEbsVolumeMonthlyCost("us-east-1", "gp2", 100, 300, null)).isCloseTo(10.0, within(1e-9));
        assertThat(live().getEbsVolumeMonthlyCost("us-east-1", "standard", 100, 100, null)).isCloseTo(5.0, within(1e-9));
    }

    @Test
    @DisplayName("every lookup answers with the resource's own region's list price")
    void regionalRates() {
        PricingService s = live();
        assertThat(s.getEbsGbMonthPrice("eu-west-1", "gp3")).isEqualTo(0.088);
        assertThat(s.getEbsSnapshotGbMonthPrice("ap-south-1")).isEqualTo(0.05);
        assertThat(s.getEbsSnapshotGbMonthPrice("ap-south-1", true)).isEqualTo(0.0125);
        assertThat(s.getElasticIpMonthlyPrice("ap-south-1")).isCloseTo(0.005 * 730, within(1e-9));
        assertThat(s.getNatGatewayHourlyPrice("ap-south-1")).isEqualTo(0.056);
        assertThat(s.getElbHourlyPrice("ap-south-2", "application")).isEqualTo(0.0239);
        assertThat(s.getElbHourlyPrice("ap-south-2", "gateway")).isEqualTo(0.0133);
        assertThat(s.getElbHourlyPrice("eu-west-1", "classic")).isEqualTo(0.028);
        assertThat(s.getEksClusterHourlyPrice("us-east-1")).isEqualTo(0.10);
        assertThat(s.getEfsGbMonthPrice("ap-south-1")).isEqualTo(0.33);
        assertThat(s.getDynamoDbGbMonthPrice("ap-south-1")).isEqualTo(0.285); // past the free 25 GB
        assertThat(s.getEcrGbMonthPrice("eu-west-1")).isEqualTo(0.10);
        assertThat(s.getKinesisHourlyPrice("ap-south-1", false)).isEqualTo(0.0175);
        assertThat(s.getKinesisHourlyPrice("ap-south-1", true)).isEqualTo(0.0517);
        assertThat(s.getCloudWatchLogsStorageGbMonthPrice("eu-west-1")).isEqualTo(0.03);
        assertThat(s.getS3StorageClassGbMonthPrice("ap-south-1", "Standard")).isEqualTo(0.025);
        assertThat(s.getS3StorageClassGbMonthPrice("ap-south-1", "Standard-IA")).isEqualTo(0.0138);
        assertThat(s.getElastiCacheNodeHourlyPrice("eu-west-1", "cache.r6g.large", "valkey")).isEqualTo(0.1832);
        assertThat(s.getElastiCacheNodeHourlyPrice("eu-west-1", "cache.r6g.large", "redis")).isEqualTo(0.229);
    }

    @Test
    @DisplayName("EC2 is priced for the instance's platform and licence")
    void ec2Platforms() {
        PricingService s = live();
        assertThat(s.getEc2InstanceMonthlyPrice("m7i.xlarge", "us-east-1")).isCloseTo(0.2016 * 730, within(1e-9));
        assertThat(s.getEc2InstanceMonthlyPrice("m7i.xlarge", "ap-south-2", "Linux/UNIX")).isCloseTo(0.2121 * 730, within(1e-9));
        assertThat(s.getEc2InstanceMonthlyPrice("t3.medium", "us-east-1", "Windows")).isCloseTo(0.06 * 730, within(1e-9));
        assertThat(s.getEc2InstanceMonthlyPrice("t3.medium", "us-east-1", "Windows BYOL")).isCloseTo(0.0416 * 730, within(1e-9));
        assertThat(s.getEc2InstanceMonthlyPrice("t3.medium", "us-east-1", "Some New OS")).isEqualTo(PricingService.PRICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("RDS is priced for engine, edition, licence, deployment and Aurora storage mode")
    void rds() {
        PricingService s = live();
        assertThat(s.getRdsInstanceMonthlyPrice(db("db.m5.large", "postgres", "postgresql-license", false, "gp3"), "us-east-1"))
                .isCloseTo(0.178 * 730, within(1e-9));
        assertThat(s.getRdsInstanceMonthlyPrice(db("db.m5.large", "mysql", "general-public-license", true, "gp2"), "eu-west-1"))
                .isCloseTo(0.378 * 730, within(1e-9));
        assertThat(s.getRdsInstanceMonthlyPrice(db("db.m5.large", "sqlserver-se", "license-included", true, "gp3"), "ap-south-1"))
                .isCloseTo(2.156 * 730, within(1e-9));
        assertThat(s.getRdsInstanceMonthlyPrice(db("db.r6g.large", "aurora-postgresql", "postgresql-license", true, "aurora-iopt1"), "ap-south-2"))
                .isCloseTo(0.382 * 730, within(1e-9));
        assertThat(s.getRdsInstanceMonthlyPrice(db("db.m5.large", "oracle-ee", "bring-your-own-license", false, "gp3"), "ap-south-1"))
                .isCloseTo(0.241 * 730, within(1e-9));
        assertThat(s.getRdsInstanceMonthlyPrice(db("db.serverless", "aurora-postgresql", "postgresql-license", false, "aurora"), "us-east-1"))
                .isEqualTo(PricingService.PRICE_UNAVAILABLE);
        // SQL Server Express is not offered on db.m5.large: AWS lists no price, so none is shown.
        assertThat(s.getRdsInstanceMonthlyPrice(db("db.m5.large", "sqlserver-ex", "license-included", false, "gp3"), "us-east-1"))
                .isEqualTo(PricingService.PRICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("a type, class or engine with no known product is unpriced, not given another's rate")
    void unknownKinds() {
        PricingService s = live();
        assertThat(s.getElbHourlyPrice("us-east-1", "mystery")).isEqualTo(PricingService.PRICE_UNAVAILABLE);
        assertThat(s.getElbHourlyPrice("us-east-1", null)).isEqualTo(PricingService.PRICE_UNAVAILABLE);
        assertThat(s.getEbsGbMonthPrice("us-east-1", "gp9")).isEqualTo(PricingService.PRICE_UNAVAILABLE);
        assertThat(s.getS3StorageClassGbMonthPrice("us-east-1", "Glacier")).isEqualTo(PricingService.PRICE_UNAVAILABLE);
        assertThat(s.getElastiCacheNodeHourlyPrice("us-east-1", "cache.r6g.large", "mystery"))
                .isEqualTo(PricingService.PRICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("when AWS cannot be read, every price is unavailable: no constant stands in")
    void awsDown() {
        PricingService s = service(q -> {
            throw new IllegalStateException("Price List unreachable");
        });
        List<ToDoubleFunction<PricingService>> lookups = List.of(
                x -> x.getEbsGbMonthPrice("ap-south-1", "gp3"),
                x -> x.getEbsVolumeMonthlyCost("ap-south-1", "gp3", 100, 3000, 125),
                x -> x.getEbsSnapshotGbMonthPrice("ap-south-1"),
                x -> x.getEc2InstanceMonthlyPrice("m7i.xlarge", "ap-south-1"),
                x -> x.getEc2InstanceMonthlyPrice("t3.medium", "ap-south-1", "Windows"),
                x -> x.getElasticIpMonthlyPrice("ap-south-1"),
                x -> x.getRdsInstanceMonthlyPrice(db("db.m5.large", "mysql", "general-public-license", false, "gp2"), "ap-south-1"),
                x -> x.getNatGatewayHourlyPrice("ap-south-1"),
                x -> x.getKinesisHourlyPrice("ap-south-1", false),
                x -> x.getElbHourlyPrice("ap-south-1", "application"),
                x -> x.getCloudWatchLogsStorageGbMonthPrice("ap-south-1"),
                x -> x.getS3StorageClassGbMonthPrice("ap-south-1", "Standard"),
                x -> x.getElastiCacheNodeHourlyPrice("ap-south-1", "cache.r6g.large", "redis"),
                x -> x.getEksClusterHourlyPrice("ap-south-1"),
                x -> x.getEfsGbMonthPrice("ap-south-1"),
                x -> x.getDynamoDbGbMonthPrice("ap-south-1"),
                x -> x.getEcrGbMonthPrice("ap-south-1"));
        for (ToDoubleFunction<PricingService> lookup : lookups) {
            assertThat(PricingService.isPriceAvailable(lookup.applyAsDouble(s))).isFalse();
        }
    }

    @Test
    @DisplayName("a missing region is unavailable rather than a query with no region")
    void blankRegion() {
        PricingService s = live();
        assertThat(PricingService.isPriceAvailable(s.getEfsGbMonthPrice(null))).isFalse();
        assertThat(PricingService.isPriceAvailable(s.getEfsGbMonthPrice("  "))).isFalse();
        assertThat(PricingService.isPriceAvailable(s.getEc2InstanceMonthlyPrice("m7i.xlarge", null))).isFalse();
    }

    @Test
    @DisplayName("PRICE_UNAVAILABLE is not mistaken for a free resource")
    void unavailableIsNotFree() {
        assertThat(PricingService.isPriceAvailable(PricingService.PRICE_UNAVAILABLE)).isFalse();
        assertThat(PricingService.isPriceAvailable(0.01)).isTrue();
    }

    @Test
    @DisplayName("a tiered price is costed through its tiers: an unattached Lightsail static IP's first hour is free")
    void tieredCost() {
        PricingService p = live();
        var mumbai = AwsPriceQueries.lightsailUnusedStaticIp("ap-south-1");
        assertThat(p.getListCost(mumbai, 730, "Lightsail static IP")).isCloseTo(729 * 0.005, within(1e-9));
        assertThat(p.getListRate(mumbai, "Lightsail static IP")).as("a tiered price has no single rate")
                .isEqualTo(PricingService.PRICE_UNAVAILABLE);
        assertThat(p.getListCost(AwsPriceQueries.lightsailUnusedStaticIp("ap-south-2"), 730, "Lightsail static IP"))
                .as("Hyderabad lists no Lightsail").isEqualTo(PricingService.PRICE_UNAVAILABLE);
        assertThat(p.getListCost(null, 730, "nothing")).isEqualTo(PricingService.PRICE_UNAVAILABLE);
    }
}
