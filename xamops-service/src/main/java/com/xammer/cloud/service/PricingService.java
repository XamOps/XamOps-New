package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.pricing.AwsPriceCatalog;
import com.xammer.cloud.service.pricing.AwsPriceQueries;
import com.xammer.cloud.service.pricing.CatalogPrice;
import com.xammer.cloud.service.pricing.PriceQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeSpotPriceHistoryRequest;
import software.amazon.awssdk.services.ec2.model.InstanceType;
import software.amazon.awssdk.services.ec2.model.SpotPrice;
import software.amazon.awssdk.services.rds.model.DBInstance;

import java.time.Instant;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Function;

/**
 * AWS prices for the Waste page and the rightsizing views, in the resource's own region.
 *
 * <p>Every on-demand list price comes from {@link AwsPriceCatalog}: read once from the Price List API,
 * stored for all accounts, re-checked monthly and whenever AWS republishes. Each lookup names exactly one
 * product ({@link AwsPriceQueries}); when AWS lists no single price for it, or cannot be reached, the
 * answer is {@link #PRICE_UNAVAILABLE} and the caller shows the figure as unpriced. No method here returns
 * a constant in place of a price AWS did not give.
 */
@Service
public class PricingService {

    private static final Logger logger = LoggerFactory.getLogger(PricingService.class);
    private final AwsPriceCatalog catalog;
    private final AwsClientProvider awsClientProvider;
    private final CostMockService costMockService;

    @Value("${aws.costexplorer.mock:false}")
    private boolean useMockData;

    /** AWS bills on a 730-hour month (365 * 24 / 12), not 720. */
    private static final double HOURS_PER_MONTH = 730.0;

    /** gp3 includes 3,000 IOPS and 125 MiB/s in its storage price; only more is billed. */
    static final int GP3_FREE_IOPS = 3_000;
    static final int GP3_FREE_THROUGHPUT_MIBPS = 125;
    private static final double MIB_PER_GIB = 1024.0;

    // ---------------------------------------------------------------------------------------------
    // Mock-mode rates.
    //
    // Reachable only when aws.costexplorer.mock=true, which ships false and which MockDataGuard
    // refuses to start with in a real profile. Keeping them for mock mode preserves local
    // development while removing them from every path a customer can see.
    // ---------------------------------------------------------------------------------------------
    private static final double MOCK_NAT_GATEWAY_HOURLY = 0.045;
    private static final double MOCK_EBS_SNAPSHOT_GB_MONTH = 0.05;
    private static final double MOCK_EBS_SNAPSHOT_ARCHIVE_GB_MONTH = 0.0125;
    private static final double MOCK_CW_LOGS_GB_MONTH = 0.03;
    private static final double MOCK_S3_STANDARD_GB_MONTH = 0.023;
    private static final double MOCK_S3_IA_GB_MONTH = 0.0125;
    private static final double MOCK_ELASTICACHE_NODE_HOURLY = 0.034;

    /**
     * Sentinel returned when a price genuinely could not be determined.
     *
     * <p>It is {@code 0.0} for backward compatibility, but callers must not treat it as
     * "this resource is free" — use {@link #isPriceAvailable(double)} and exclude the
     * resource from savings totals instead, so a lookup failure cannot silently understate
     * a customer's waste.
     */
    public static final double PRICE_UNAVAILABLE = 0.0;

    /**
     * Returns true when a price returned by this service represents a real rate rather
     * than a failed lookup.
     */
    public static boolean isPriceAvailable(double price) {
        return price > PRICE_UNAVAILABLE;
    }

    public PricingService(AwsPriceCatalog catalog, AwsClientProvider awsClientProvider,
            CostMockService costMockService) {
        this.catalog = catalog;
        this.awsClientProvider = awsClientProvider;
        this.costMockService = costMockService;
    }

    @Cacheable(value = "spotPrice", key = "#account.awsAccountId + '-' + #region + '-' + #instanceType")
    public double getSpotInstancePrice(String instanceType, String region, CloudAccount account) {
        // Use mock data if enabled
        if (useMockData) {
            logger.info("[MOCK] Using mock data for getSpotInstancePrice");
            return costMockService.getMockSpotInstancePrice(instanceType, region);
        }

        logger.info("Fetching spot price for instance type: {} in region: {}", instanceType, region);
        try {
            Ec2Client ec2Client = awsClientProvider.getEc2Client(account, region);

            DescribeSpotPriceHistoryRequest request = DescribeSpotPriceHistoryRequest.builder()
                    .instanceTypes(InstanceType.fromValue(instanceType))
                    .productDescriptions("Linux/UNIX")
                    .startTime(Instant.now().minusSeconds(3600))
                    .endTime(Instant.now())
                    .build();

            Optional<SpotPrice> spotPrice = ec2Client.describeSpotPriceHistory(request).spotPriceHistory().stream()
                    .max(Comparator.comparing(SpotPrice::timestamp));

            if (spotPrice.isPresent()) {
                return Double.parseDouble(spotPrice.get().spotPrice());
            }
        } catch (Exception e) {
            logger.error("Failed to fetch spot price for instance type {} in region {}", instanceType, region, e);
        }
        return 0.0;
    }

    // ── EBS ─────────────────────────────────────────────────────────────────────────

    /** GB-month storage rate of an EBS volume type (storage only; see {@link #getEbsVolumeMonthlyCost}). */
    public double getEbsGbMonthPrice(String region, String volumeType) {
        if (useMockData) {
            return costMockService.getMockEbsGbMonthPrice(region, volumeType);
        }
        if (!hasRegion(region, "EBS " + volumeType)) {
            return PRICE_UNAVAILABLE;
        }
        Optional<PriceQuery> query = AwsPriceQueries.ebsStorage(region, volumeType);
        if (query.isEmpty()) {
            logger.warn("No Price List product known for EBS volume type '{}'; reported unpriced", volumeType);
            return PRICE_UNAVAILABLE;
        }
        return rate(query.get(), CatalogPrice::singleRate);
    }

    /**
     * What an EBS volume costs a month: storage, plus the IOPS and throughput it is billed for. gp3 pays
     * for IOPS above 3,000 and throughput above 125 MiB/s; io1 pays for every provisioned IOPS; io2 pays
     * per IOPS in three tiers (to 32,000, to 64,000, above). Other types are billed for storage alone.
     *
     * @param iops           the volume's provisioned IOPS, as EC2 reports it ({@code Volume.iops()})
     * @param throughputMiBps the volume's throughput ({@code Volume.throughput()}); gp3 only
     * @return the monthly cost, or {@link #PRICE_UNAVAILABLE} when any part of it has no price
     */
    public double getEbsVolumeMonthlyCost(String region, String volumeType, Integer sizeGb, Integer iops,
                                          Integer throughputMiBps) {
        if (sizeGb == null || sizeGb < 0) {
            return PRICE_UNAVAILABLE;
        }
        double gbMonth = getEbsGbMonthPrice(region, volumeType);
        if (!isPriceAvailable(gbMonth)) {
            return PRICE_UNAVAILABLE;
        }
        double cost = sizeGb * gbMonth;
        if (useMockData) {
            return cost;
        }
        String type = volumeType == null ? "" : volumeType.trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case "gp3": {
                int extraIops = Math.max(0, (iops == null ? GP3_FREE_IOPS : iops) - GP3_FREE_IOPS);
                if (extraIops > 0) {
                    double r = rate(AwsPriceQueries.ebsGp3Iops(region), CatalogPrice::singleRate);
                    if (!isPriceAvailable(r)) {
                        return PRICE_UNAVAILABLE;
                    }
                    cost += extraIops * r;
                }
                int extraThroughput = Math.max(0,
                        (throughputMiBps == null ? GP3_FREE_THROUGHPUT_MIBPS : throughputMiBps) - GP3_FREE_THROUGHPUT_MIBPS);
                if (extraThroughput > 0) {
                    double perGibps = rate(AwsPriceQueries.ebsGp3Throughput(region), CatalogPrice::singleRate);
                    if (!isPriceAvailable(perGibps)) {
                        return PRICE_UNAVAILABLE;
                    }
                    cost += extraThroughput / MIB_PER_GIB * perGibps;
                }
                return cost;
            }
            case "io1": {
                if (iops == null || iops < 0) {
                    return PRICE_UNAVAILABLE;
                }
                double r = rate(AwsPriceQueries.ebsIo1Iops(region), CatalogPrice::singleRate);
                return isPriceAvailable(r) ? cost + iops * r : PRICE_UNAVAILABLE;
            }
            case "io2": {
                if (iops == null || iops < 0) {
                    return PRICE_UNAVAILABLE;
                }
                AwsPriceQueries.Io2IopsTier[] tiers = AwsPriceQueries.Io2IopsTier.values();
                for (int i = 0; i < tiers.length; i++) {
                    int from = tiers[i].startsAbove;
                    int to = i + 1 < tiers.length ? tiers[i + 1].startsAbove : Integer.MAX_VALUE;
                    int inTier = Math.max(0, Math.min(iops, to) - from);
                    if (inTier == 0) {
                        continue;
                    }
                    double r = rate(AwsPriceQueries.ebsIo2Iops(region, tiers[i]), CatalogPrice::singleRate);
                    if (!isPriceAvailable(r)) {
                        return PRICE_UNAVAILABLE;
                    }
                    cost += inTier * r;
                }
                return cost;
            }
            default:
                return cost;
        }
    }

    /** GB-month rate of EBS snapshot data in the standard tier. */
    public double getEbsSnapshotGbMonthPrice(String region) {
        return getEbsSnapshotGbMonthPrice(region, false);
    }

    /** GB-month rate of EBS snapshot data in the standard or the archive tier. */
    public double getEbsSnapshotGbMonthPrice(String region, boolean archive) {
        if (useMockData) {
            return archive ? MOCK_EBS_SNAPSHOT_ARCHIVE_GB_MONTH : MOCK_EBS_SNAPSHOT_GB_MONTH;
        }
        if (!hasRegion(region, "EBS snapshot")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.ebsSnapshot(region, archive), CatalogPrice::singleRate);
    }

    // ── EC2 ─────────────────────────────────────────────────────────────────────────

    /** On-demand monthly price of a Linux instance (shared tenancy, no bundled software). */
    public double getEc2InstanceMonthlyPrice(String instanceType, String region) {
        if (useMockData) {
            return costMockService.getMockEc2InstanceMonthlyPrice(instanceType, region);
        }
        return ec2MonthlyPrice(instanceType, region, Ec2PriceProduct.LINUX);
    }

    /**
     * The Price List attributes that select an instance's on-demand rate for its operating
     * system and bundled software.
     *
     * @param operatingSystem Price List {@code operatingSystem} value, e.g. {@code Linux}, {@code RHEL}
     * @param preInstalledSw  Price List {@code preInstalledSw} value, e.g. {@code NA}, {@code SQL Std}
     * @param licenseModel    Price List {@code licenseModel}, or null to leave it unfiltered
     */
    public record Ec2PriceProduct(String operatingSystem, String preInstalledSw, String licenseModel) {
        public static final Ec2PriceProduct LINUX = new Ec2PriceProduct("Linux", "NA", null);

        /**
         * Maps EC2's {@code PlatformDetails} (e.g. {@code "Windows with SQL Server Standard"}) to
         * Price List attributes.
         *
         * @return the product, or empty for a platform this mapping does not know — pricing
         *         such an instance at the Linux rate is what this exists to stop
         */
        public static Optional<Ec2PriceProduct> fromPlatformDetails(String platformDetails) {
            if (platformDetails == null || platformDetails.isBlank()) {
                return Optional.of(LINUX);
            }
            String p = platformDetails.trim().toLowerCase(Locale.ROOT);
            String sql = p.contains("sql server enterprise") ? "SQL Ent"
                    : p.contains("sql server standard") ? "SQL Std"
                    : p.contains("sql server web") ? "SQL Web"
                    : p.contains("sql server") ? null
                    : "NA";
            if (sql == null) {
                return Optional.empty();
            }
            if (p.equals("linux/unix") || p.equals("red hat byol linux")) {
                // A BYOL RHEL instance is billed at the Linux rate; the subscription is paid elsewhere.
                return Optional.of(LINUX);
            }
            if (p.startsWith("windows")) {
                String license = p.contains("byol") ? "Bring your own license" : "No License required";
                return Optional.of(new Ec2PriceProduct("Windows", sql, license));
            }
            if (p.startsWith("red hat enterprise linux")
                    && (p.contains("with ha") || p.endsWith(" and ha"))) {
                return Optional.of(new Ec2PriceProduct("Red Hat Enterprise Linux with HA", sql, null));
            }
            if (p.startsWith("red hat enterprise linux")) {
                return Optional.of(new Ec2PriceProduct("RHEL", sql, null));
            }
            if (p.startsWith("suse")) {
                return Optional.of(new Ec2PriceProduct("SUSE", sql, null));
            }
            if (p.startsWith("ubuntu pro")) {
                return Optional.of(new Ec2PriceProduct("Ubuntu Pro", sql, null));
            }
            if (p.startsWith("linux with sql server")) {
                return Optional.of(new Ec2PriceProduct("Linux", sql, null));
            }
            return Optional.empty();
        }
    }

    /**
     * On-demand monthly price for an instance running {@code platformDetails}. Returns
     * {@link #PRICE_UNAVAILABLE} for a platform that cannot be mapped, so the caller reports the
     * saving as unknown rather than at a Linux rate.
     */
    public double getEc2InstanceMonthlyPrice(String instanceType, String region, String platformDetails) {
        if (useMockData) {
            return costMockService.getMockEc2InstanceMonthlyPrice(instanceType, region);
        }
        Optional<Ec2PriceProduct> product = Ec2PriceProduct.fromPlatformDetails(platformDetails);
        if (product.isEmpty()) {
            logger.warn("No Price List mapping for EC2 platform '{}'; {} in {} is reported unpriced",
                    platformDetails, instanceType, region);
            return PRICE_UNAVAILABLE;
        }
        return ec2MonthlyPrice(instanceType, region, product.get());
    }

    private double ec2MonthlyPrice(String instanceType, String region, Ec2PriceProduct product) {
        if (!hasRegion(region, "EC2 " + instanceType) || instanceType == null || instanceType.isBlank()) {
            return PRICE_UNAVAILABLE;
        }
        double hourly = rate(AwsPriceQueries.ec2Instance(region, instanceType, product.operatingSystem(),
                product.preInstalledSw(), product.licenseModel()), CatalogPrice::singleRate);
        return isPriceAvailable(hourly) ? hourly * HOURS_PER_MONTH : PRICE_UNAVAILABLE;
    }

    // ── network ─────────────────────────────────────────────────────────────────────

    /**
     * Monthly charge of a public IPv4 address that is not associated with a running resource: the
     * meter an unassociated Elastic IP runs on (every public IPv4 address is billed since February 2024).
     */
    public double getElasticIpMonthlyPrice(String region) {
        if (useMockData) {
            return costMockService.getMockElasticIpMonthlyPrice(region);
        }
        if (!hasRegion(region, "public IPv4")) {
            return PRICE_UNAVAILABLE;
        }
        double hourly = rate(AwsPriceQueries.publicIpv4Idle(region), CatalogPrice::singleRate);
        return isPriceAvailable(hourly) ? hourly * HOURS_PER_MONTH : PRICE_UNAVAILABLE;
    }

    /** Hourly charge of a NAT gateway, before data processing. */
    public double getNatGatewayHourlyPrice(String region) {
        if (useMockData) {
            return MOCK_NAT_GATEWAY_HOURLY;
        }
        if (!hasRegion(region, "NAT gateway")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.natGateway(region), CatalogPrice::singleRate);
    }

    /**
     * Hourly charge of a load balancer, before LCUs. An unknown type is unpriced: it used to get the
     * Application Load Balancer rate.
     */
    public double getElbHourlyPrice(String region, String lbType) {
        if (useMockData) {
            return mockElbHourlyPrice(lbType);
        }
        if (!hasRegion(region, "load balancer")) {
            return PRICE_UNAVAILABLE;
        }
        Optional<PriceQuery> query = AwsPriceQueries.loadBalancer(region, lbType);
        if (query.isEmpty()) {
            logger.warn("No Price List product known for load balancer type '{}'; reported unpriced", lbType);
            return PRICE_UNAVAILABLE;
        }
        return rate(query.get(), CatalogPrice::singleRate);
    }

    /** Mock-mode ELB rate. Only reachable when {@code aws.costexplorer.mock} is enabled. */
    private double mockElbHourlyPrice(String lbType) {
        if (lbType == null) {
            return 0.0225;
        }
        switch (lbType.toLowerCase(Locale.ROOT)) {
            case "gateway":
                return 0.0125;
            case "classic":
                return 0.025;
            default:
                return 0.0225;
        }
    }

    // ── databases and caches ─────────────────────────────────────────────────────────

    /**
     * On-demand monthly price of an RDS instance for its engine, edition, licence, deployment (Single-AZ,
     * Multi-AZ; Aurora instances are priced one by one) and Aurora storage mode. Unpriced for Aurora
     * Serverless, RDS Custom, Db2 and engines with no known product.
     */
    public double getRdsInstanceMonthlyPrice(DBInstance dbInstance, String region) {
        if (useMockData) {
            return costMockService.getMockRdsInstanceMonthlyPrice(dbInstance, region);
        }
        if (dbInstance == null || !hasRegion(region, "RDS")) {
            return PRICE_UNAVAILABLE;
        }
        Optional<PriceQuery> query = AwsPriceQueries.rdsInstance(region, dbInstance.dbInstanceClass(),
                dbInstance.engine(), dbInstance.licenseModel(), Boolean.TRUE.equals(dbInstance.multiAZ()),
                dbInstance.storageType());
        if (query.isEmpty()) {
            logger.warn("No Price List product known for RDS {} ({} {}, licence {}); reported unpriced",
                    dbInstance.dbInstanceIdentifier(), dbInstance.engine(), dbInstance.dbInstanceClass(),
                    dbInstance.licenseModel());
            return PRICE_UNAVAILABLE;
        }
        double hourly = rate(query.get(), CatalogPrice::singleRate);
        return isPriceAvailable(hourly) ? hourly * HOURS_PER_MONTH : PRICE_UNAVAILABLE;
    }

    /**
     * Hourly charge of one ElastiCache node of {@code engine} ({@code redis}, {@code valkey},
     * {@code memcached}, as the ElastiCache API reports it). Valkey nodes cost less than Redis ones.
     */
    public double getElastiCacheNodeHourlyPrice(String region, String nodeType, String engine) {
        if (useMockData) {
            return MOCK_ELASTICACHE_NODE_HOURLY;
        }
        if (!hasRegion(region, "ElastiCache")) {
            return PRICE_UNAVAILABLE;
        }
        Optional<PriceQuery> query = AwsPriceQueries.elastiCacheNode(region, nodeType, engine);
        if (query.isEmpty()) {
            logger.warn("No Price List product known for ElastiCache {} node {}; reported unpriced", engine, nodeType);
            return PRICE_UNAVAILABLE;
        }
        return rate(query.get(), CatalogPrice::singleRate);
    }

    /**
     * GB-month rate of DynamoDB Standard table storage past the free 25 GB a region gets: what one
     * more GB costs once the allowance is used.
     */
    public double getDynamoDbGbMonthPrice(String region) {
        if (useMockData) {
            return 0.25;
        }
        if (!hasRegion(region, "DynamoDB")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.dynamoDbStorage(region), CatalogPrice::firstPaidTierRate);
    }

    // ── other services ──────────────────────────────────────────────────────────────

    /**
     * Hourly Kinesis Data Streams charge that runs regardless of traffic: per shard for a
     * provisioned stream, per stream for an on-demand one.
     *
     * @param onDemand true for an ON_DEMAND stream's per-stream hour, false for a provisioned shard-hour
     */
    public double getKinesisHourlyPrice(String region, boolean onDemand) {
        if (useMockData) {
            return onDemand ? 0.04 : 0.015;
        }
        if (!hasRegion(region, "Kinesis")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(onDemand ? AwsPriceQueries.kinesisOnDemandStream(region) : AwsPriceQueries.kinesisShard(region),
                CatalogPrice::singleRate);
    }

    /** GB-month rate of CloudWatch Logs Standard stored data. */
    public double getCloudWatchLogsStorageGbMonthPrice(String region) {
        if (useMockData) {
            return MOCK_CW_LOGS_GB_MONTH;
        }
        if (!hasRegion(region, "CloudWatch Logs")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.cloudWatchLogsStorage(region), CatalogPrice::singleRate);
    }

    /**
     * GB-month rate of S3 storage: {@code "Standard"} (the first 50 TB tier) or {@code "Standard-IA"}.
     * Any other class is unpriced.
     */
    public double getS3StorageClassGbMonthPrice(String region, String storageClass) {
        boolean ia = "Standard-IA".equals(storageClass);
        if (useMockData) {
            return ia ? MOCK_S3_IA_GB_MONTH : MOCK_S3_STANDARD_GB_MONTH;
        }
        if (!ia && !"Standard".equals(storageClass)) {
            logger.warn("No Price List product known for S3 storage class '{}'; reported unpriced", storageClass);
            return PRICE_UNAVAILABLE;
        }
        if (!hasRegion(region, "S3")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.s3Storage(region, ia),
                ia ? CatalogPrice::singleRate : CatalogPrice::firstTierRate);
    }

    /** Hourly charge of an EKS cluster's control plane in standard support. */
    public double getEksClusterHourlyPrice(String region) {
        if (useMockData) {
            return 0.10;
        }
        if (!hasRegion(region, "EKS")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.eksCluster(region), CatalogPrice::singleRate);
    }

    /** GB-month rate of EFS Standard storage. */
    public double getEfsGbMonthPrice(String region) {
        if (useMockData) {
            return 0.30;
        }
        if (!hasRegion(region, "EFS")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.efsStandard(region), CatalogPrice::singleRate);
    }

    /** GB-month rate of ECR image storage. */
    public double getEcrGbMonthPrice(String region) {
        if (useMockData) {
            return 0.10;
        }
        if (!hasRegion(region, "ECR")) {
            return PRICE_UNAVAILABLE;
        }
        return rate(AwsPriceQueries.ecrStorage(region), CatalogPrice::singleRate);
    }

    // ── managed services (the Tier 1 waste checks) ──────────────────────────────────

    /**
     * The single on-demand rate AWS lists for one product of {@link AwsPriceQueries} (Redshift node,
     * OpenSearch instance or volume, SageMaker hosting, MSK, DocumentDB, Neptune, MemoryDB, EMR fee,
     * unused Capacity Reservation, Resolver interface, Network Firewall endpoint, VPC endpoint, Transit
     * Gateway attachment), per the query's own unit. {@link #PRICE_UNAVAILABLE} when the resource maps to
     * no known product ({@code query} empty), when AWS lists no single price, and in mock mode, which has
     * no rates for these.
     *
     * @param what the resource, for the log line when it maps to no product
     */
    public double getListRate(Optional<PriceQuery> query, String what) {
        if (useMockData) {
            return PRICE_UNAVAILABLE;
        }
        if (query == null || query.isEmpty()) {
            logger.warn("No Price List product known for {}; reported unpriced", what);
            return PRICE_UNAVAILABLE;
        }
        if (!hasRegion(query.get().regionCode(), what)) {
            return PRICE_UNAVAILABLE;
        }
        return rate(query.get(), CatalogPrice::singleRate);
    }

    /** {@link #getListRate(Optional, String)} for a product every region names the same way. */
    public double getListRate(PriceQuery query, String what) {
        return getListRate(Optional.ofNullable(query), what);
    }

    /**
     * What {@code quantity} units of a tiered list price cost, each unit at its own tier's rate (a
     * Lightsail static IP is free for its first hour). {@link #PRICE_UNAVAILABLE} as for
     * {@link #getListRate(PriceQuery, String)}, and when the tiers do not cover the quantity.
     */
    public double getListCost(PriceQuery query, double quantity, String what) {
        if (useMockData) {
            return PRICE_UNAVAILABLE;
        }
        if (query == null) {
            logger.warn("No Price List product known for {}; reported unpriced", what);
            return PRICE_UNAVAILABLE;
        }
        if (!hasRegion(query.regionCode(), what)) {
            return PRICE_UNAVAILABLE;
        }
        return rate(query, p -> p.costFor(quantity));
    }

    /** Hours AWS bills in a month, for turning an hourly rate into a monthly figure. */
    public static double hoursPerMonth() {
        return HOURS_PER_MONTH;
    }

    // ── internals ───────────────────────────────────────────────────────────────────

    /**
     * The rate {@code rule} reads from the catalog's price for {@code query}, or
     * {@link #PRICE_UNAVAILABLE} when there is no price, AWS lists none or several, or the rule finds no
     * single rate (a tiered price asked for one number).
     */
    private double rate(PriceQuery query, Function<CatalogPrice, OptionalDouble> rule) {
        Optional<CatalogPrice> price;
        try {
            price = catalog.price(query);
        } catch (RuntimeException e) {
            logger.warn("Price catalog failed for {}; reported unpriced: {}", query.key(), e.toString());
            return PRICE_UNAVAILABLE;
        }
        if (price.isEmpty() || !price.get().found()) {
            return PRICE_UNAVAILABLE;
        }
        OptionalDouble r = rule.apply(price.get());
        if (r.isEmpty() || !(r.getAsDouble() > 0) || Double.isInfinite(r.getAsDouble())) {
            logger.warn("AWS price {} has no single positive rate ({}); reported unpriced", query.key(),
                    price.get().tiers());
            return PRICE_UNAVAILABLE;
        }
        return r.getAsDouble();
    }

    private static boolean hasRegion(String region, String what) {
        if (region == null || region.isBlank()) {
            logger.warn("No region supplied for {} price lookup; reported unpriced", what);
            return false;
        }
        return true;
    }
}
