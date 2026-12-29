package com.xammer.cloud.service.pricing;

import com.xammer.cloud.service.pricing.PriceQuery.Exclusion;
import com.xammer.cloud.service.pricing.PriceQuery.Filter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The exact Price List products behind each AWS price the Waste page shows.
 *
 * <p>Each usage type and unit here was read from the live Price List in us-east-1, ap-south-1,
 * ap-south-2 and eu-west-1 on 2026-12-29; the recorded responses are the fixtures in
 * {@code AwsPriceQueriesLiveDataTest}. A query names one product only: the filters narrow what AWS
 * returns, and {@link PriceSelector} keeps the product whose usage type is exactly the one given.
 */
public final class AwsPriceQueries {

    static final String EC2 = "AmazonEC2";
    static final String VPC = "AmazonVPC";
    static final String ELB = "AWSELB";
    static final String EKS = "AmazonEKS";
    static final String ELASTICACHE = "AmazonElastiCache";
    static final String RDS = "AmazonRDS";
    static final String EFS = "AmazonEFS";
    static final String DYNAMODB = "AmazonDynamoDB";
    static final String ECR = "AmazonECR";
    static final String KINESIS = "AmazonKinesis";
    static final String CLOUDWATCH = "AmazonCloudWatch";
    static final String S3 = "AmazonS3";
    static final String REDSHIFT = "AmazonRedshift";
    static final String OPENSEARCH = "AmazonES";
    static final String SAGEMAKER = "AmazonSageMaker";
    static final String MSK = "AmazonMSK";
    static final String DOCDB = "AmazonDocDB";
    static final String NEPTUNE = "AmazonNeptune";
    static final String MEMORYDB = "AmazonMemoryDB";
    static final String EMR = "ElasticMapReduce";
    static final String ROUTE53 = "AmazonRoute53";
    static final String NETWORK_FIREWALL = "AWSNetworkFirewall";

    private static final String GB_MONTH = "GB-Mo";
    private static final String HOURS = "Hrs";

    /** EBS volume type to the suffix of its storage usage type. io1 is billed as "piops", magnetic has none. */
    private static final Map<String, String> EBS_STORAGE_USAGE = Map.of(
            "gp2", "EBS:VolumeUsage.gp2",
            "gp3", "EBS:VolumeUsage.gp3",
            "io1", "EBS:VolumeUsage.piops",
            "io2", "EBS:VolumeUsage.io2",
            "st1", "EBS:VolumeUsage.st1",
            "sc1", "EBS:VolumeUsage.sc1",
            "standard", "EBS:VolumeUsage");

    /** Load balancer type (the ELBv2 API's, plus "classic") to its Price List operation. */
    private static final Map<String, String> ELB_OPERATION = Map.of(
            "application", "LoadBalancing:Application",
            "network", "LoadBalancing:Network",
            "gateway", "LoadBalancing:Gateway",
            "classic", "LoadBalancing");

    /** ElastiCache API engine to its Price List cacheEngine. */
    private static final Map<String, String> CACHE_ENGINE = Map.of(
            "redis", "Redis",
            "valkey", "Valkey",
            "memcached", "Memcached");

    /** OpenSearch EBS volume type to its storage usage type and storageMedia (io1 is "PIOPS-Storage"). */
    private static final Map<String, String[]> OPENSEARCH_STORAGE = Map.of(
            "gp2", new String[]{"ES:GP2-Storage", "GP2"},
            "gp3", new String[]{"ES:GP3-Storage", "GP3"},
            "io1", new String[]{"ES:PIOPS-Storage", "PIOPS-Storage"},
            "standard", new String[]{"ES:Magnetic-Storage", "Magnetic"});

    /** The three io2 IOPS price tiers, as separate products, with where each starts. */
    public enum Io2IopsTier {
        /** IOPS 1 to 32,000. */
        FIRST("EBS:VolumeP-IOPS.io2", 0),
        /** IOPS 32,001 to 64,000. */
        SECOND("EBS:VolumeP-IOPS.io2.tier2", 32_000),
        /** IOPS above 64,000. */
        THIRD("EBS:VolumeP-IOPS.io2.tier3", 64_000);

        final String usageType;
        /** The number of IOPS below this tier; AWS's descriptions name 32001-64000 and "over 64000". */
        public final int startsAbove;

        Io2IopsTier(String usageType, int startsAbove) {
            this.usageType = usageType;
            this.startsAbove = startsAbove;
        }
    }

    private AwsPriceQueries() {
    }

    /** GB-month storage of an EBS volume type, or empty for a type with no known product. */
    public static Optional<PriceQuery> ebsStorage(String region, String volumeType) {
        String type = lower(volumeType);
        String usage = EBS_STORAGE_USAGE.get(type);
        if (usage == null) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(EC2, region,
                List.of(Filter.term("productFamily", "Storage"), Filter.term("volumeApiName", type)),
                usage, GB_MONTH));
    }

    /** Provisioned IOPS-month of io1. */
    public static PriceQuery ebsIo1Iops(String region) {
        return ebsIops(region, "EBS:VolumeP-IOPS.piops");
    }

    /** IOPS-month of gp3 above its free 3,000 IOPS. */
    public static PriceQuery ebsGp3Iops(String region) {
        return ebsIops(region, "EBS:VolumeP-IOPS.gp3");
    }

    /** IOPS-month of io2 in one of its tiers. */
    public static PriceQuery ebsIo2Iops(String region, Io2IopsTier tier) {
        return ebsIops(region, tier.usageType);
    }

    private static PriceQuery ebsIops(String region, String usage) {
        return PriceQuery.of(EC2, region,
                List.of(Filter.term("productFamily", "System Operation"),
                        Filter.contains("usagetype", "EBS:VolumeP-IOPS")),
                usage, "IOPS-Mo");
    }

    /** gp3 throughput above its free 125 MiB/s, priced per GiB/s-month (1 GiB/s = 1,024 MiB/s). */
    public static PriceQuery ebsGp3Throughput(String region) {
        return PriceQuery.of(EC2, region,
                List.of(Filter.term("productFamily", "Provisioned Throughput"),
                        Filter.contains("usagetype", "EBS:VolumeP-Throughput")),
                "EBS:VolumeP-Throughput.gp3", "GiBps-mo");
    }

    /** GB-month of EBS snapshot data, in the standard tier or the archive tier. */
    public static PriceQuery ebsSnapshot(String region, boolean archive) {
        return PriceQuery.of(EC2, region, List.of(Filter.term("productFamily", "Storage Snapshot")),
                archive ? "EBS:SnapshotArchiveStorage" : "EBS:SnapshotUsage", GB_MONTH);
    }

    /**
     * On-demand hour of an EC2 instance, shared tenancy.
     *
     * @param operatingSystem Price List {@code operatingSystem}, e.g. {@code Linux}, {@code Windows}
     * @param preInstalledSw  Price List {@code preInstalledSw}, e.g. {@code NA}, {@code SQL Std}
     * @param licenseModel    Price List {@code licenseModel}, or null when the OS has only one. Windows
     *                        has three products with the same usage type, so it must be given there.
     */
    public static PriceQuery ec2Instance(String region, String instanceType, String operatingSystem,
                                         String preInstalledSw, String licenseModel) {
        return ec2Hour(region, instanceType, operatingSystem, preInstalledSw, licenseModel, "Used", "BoxUsage:");
    }

    /**
     * Hour of one unused instance in an On-Demand Capacity Reservation, shared tenancy. AWS bills unused
     * reserved capacity at the On-Demand rate as its own product ({@code UnusedBox}), which this names.
     * The arguments are as for {@link #ec2Instance}.
     */
    public static PriceQuery ec2UnusedReservation(String region, String instanceType, String operatingSystem,
                                                  String preInstalledSw, String licenseModel) {
        return ec2Hour(region, instanceType, operatingSystem, preInstalledSw, licenseModel,
                "UnusedCapacityReservation", "UnusedBox:");
    }

    private static PriceQuery ec2Hour(String region, String instanceType, String operatingSystem,
                                      String preInstalledSw, String licenseModel, String capacityStatus,
                                      String usagePrefix) {
        List<Filter> filters = new ArrayList<>(List.of(
                Filter.term("instanceType", instanceType),
                Filter.term("tenancy", "Shared"),
                Filter.term("operatingSystem", operatingSystem),
                Filter.term("capacitystatus", capacityStatus),
                Filter.term("preInstalledSw", preInstalledSw),
                Filter.contains("usagetype", usagePrefix + instanceType)));
        if (licenseModel != null) {
            filters.add(Filter.term("licenseModel", licenseModel));
        }
        return PriceQuery.of(EC2, region, filters, usagePrefix + instanceType, HOURS);
    }

    /**
     * Hour of a public IPv4 address that is not associated with a running resource. Since February 2024
     * every public IPv4 address is billed; this is the meter an unassociated Elastic IP runs on.
     */
    public static PriceQuery publicIpv4Idle(String region) {
        return PriceQuery.of(VPC, region, List.of(Filter.contains("usagetype", "PublicIPv4:IdleAddress")),
                "PublicIPv4:IdleAddress", HOURS);
    }

    /** Hour of a NAT gateway (not the Regional NAT gateway products, which share the name's ending). */
    public static PriceQuery natGateway(String region) {
        return PriceQuery.of(EC2, region,
                List.of(Filter.term("productFamily", "NAT Gateway"), Filter.contains("usagetype", "NatGateway-Hours")),
                "NatGateway-Hours", HOURS);
    }

    /**
     * Hour of a load balancer, without LCU charges. Empty for a type with no known product rather than
     * the Application rate, which is what an unknown type used to get.
     *
     * @param type {@code application}, {@code network}, {@code gateway} or {@code classic}
     */
    public static Optional<PriceQuery> loadBalancer(String region, String type) {
        String operation = ELB_OPERATION.get(lower(type));
        if (operation == null) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(ELB, region,
                List.of(Filter.term("operation", operation), Filter.contains("usagetype", "LoadBalancerUsage")),
                "LoadBalancerUsage", HOURS));
    }

    /** Hour of an EKS cluster's control plane in standard support. */
    public static PriceQuery eksCluster(String region) {
        return PriceQuery.of(EKS, region, List.of(Filter.contains("usagetype", "AmazonEKS-Hours:perCluster")),
                "AmazonEKS-Hours:perCluster", HOURS);
    }

    /**
     * Hour of one ElastiCache node of an engine. Empty for an engine with no known product.
     *
     * @param engine the ElastiCache API's engine: {@code redis}, {@code valkey} or {@code memcached}
     */
    public static Optional<PriceQuery> elastiCacheNode(String region, String nodeType, String engine) {
        String cacheEngine = CACHE_ENGINE.get(lower(engine));
        if (cacheEngine == null || nodeType == null || nodeType.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(ELASTICACHE, region,
                List.of(Filter.term("instanceType", nodeType), Filter.term("cacheEngine", cacheEngine),
                        Filter.contains("usagetype", "NodeUsage:" + nodeType)),
                "NodeUsage:" + nodeType, HOURS));
    }

    /**
     * Hour of an RDS instance, from what the RDS API reports about it. Empty for an engine, edition or
     * licence this cannot name exactly (RDS Custom, Db2, an unknown engine): that instance is unpriced.
     *
     * @param engine       {@code DBInstance.engine()}, e.g. {@code postgres}, {@code sqlserver-se}
     * @param licenseModel {@code DBInstance.licenseModel()}, e.g. {@code license-included}
     * @param multiAz      {@code DBInstance.multiAZ()}
     * @param storageType  {@code DBInstance.storageType()}; {@code aurora-iopt1} is Aurora I/O-Optimized
     */
    public static Optional<PriceQuery> rdsInstance(String region, String instanceClass, String engine,
                                                   String licenseModel, boolean multiAz, String storageType) {
        if (instanceClass == null || instanceClass.isBlank() || "db.serverless".equalsIgnoreCase(instanceClass)) {
            return Optional.empty(); // Aurora Serverless is billed per ACU-hour, not per instance
        }
        RdsEngine e = RdsEngine.of(engine);
        if (e == null) {
            return Optional.empty();
        }
        List<Filter> filters = new ArrayList<>(List.of(
                Filter.term("instanceType", instanceClass),
                Filter.term("databaseEngine", e.databaseEngine)));
        String usage;
        if (e.aurora) {
            // Aurora prices each instance on its own: there is no Multi-AZ instance product.
            filters.add(Filter.term("deploymentOption", "Single-AZ"));
            usage = ("aurora-iopt1".equalsIgnoreCase(storageType) ? "InstanceUsageIOOptimized:" : "InstanceUsage:")
                    + instanceClass;
        } else {
            filters.add(Filter.term("deploymentOption", multiAz ? "Multi-AZ" : "Single-AZ"));
            // SQL Server's Multi-AZ product is the mirroring one; Multi-AZUsage there is RDS Custom.
            usage = (multiAz ? (e.sqlServer ? "MirrorUsage:" : "Multi-AZUsage:") : "InstanceUsage:") + instanceClass;
        }
        if (e.databaseEdition != null) {
            filters.add(Filter.term("databaseEdition", e.databaseEdition));
            String license = rdsLicense(licenseModel);
            if (license == null) {
                return Optional.empty();
            }
            filters.add(Filter.term("licenseModel", license));
        }
        return Optional.of(new PriceQuery(RDS, region, filters,
                List.of(new Exclusion("deploymentModel", "Custom")), usage, HOURS));
    }

    /** GB-month of EFS Standard storage. */
    public static PriceQuery efsStandard(String region) {
        return PriceQuery.of(EFS, region,
                List.of(Filter.term("storageClass", "General Purpose"), Filter.contains("usagetype", "TimedStorage-ByteHrs")),
                "TimedStorage-ByteHrs", GB_MONTH);
    }

    /** GB-month of DynamoDB Standard table storage; tiered, with a free first 25 GB. */
    public static PriceQuery dynamoDbStorage(String region) {
        return PriceQuery.of(DYNAMODB, region, List.of(Filter.term("productFamily", "Database Storage")),
                "TimedStorage-ByteHrs", GB_MONTH);
    }

    /** GB-month of ECR image storage (not the archive tier). */
    public static PriceQuery ecrStorage(String region) {
        return PriceQuery.of(ECR, region, List.of(Filter.contains("usagetype", "TimedStorage-ByteHrs")),
                "TimedStorage-ByteHrs", GB_MONTH);
    }

    /** Hour of one provisioned Kinesis shard (not extended retention). */
    public static PriceQuery kinesisShard(String region) {
        return PriceQuery.of(KINESIS, region, List.of(Filter.contains("usagetype", "Storage-ShardHour")),
                "Storage-ShardHour", "ShardHour");
    }

    /** Hour of one on-demand Kinesis stream. */
    public static PriceQuery kinesisOnDemandStream(String region) {
        return PriceQuery.of(KINESIS, region, List.of(Filter.contains("usagetype", "OnDemand-StreamHour")),
                "OnDemand-StreamHour", "StreamHr");
    }

    /** GB-month of CloudWatch Logs Standard storage (not Infrequent Access). */
    public static PriceQuery cloudWatchLogsStorage(String region) {
        return PriceQuery.of(CLOUDWATCH, region,
                List.of(Filter.term("productFamily", "Storage Snapshot"), Filter.contains("usagetype", "TimedStorage-ByteHrs")),
                "TimedStorage-ByteHrs", GB_MONTH);
    }

    /** GB-month of S3 Standard (tiered by volume) or S3 Standard-IA storage. */
    public static PriceQuery s3Storage(String region, boolean infrequentAccess) {
        return PriceQuery.of(S3, region,
                List.of(Filter.term("volumeType", infrequentAccess ? "Standard - Infrequent Access" : "Standard"),
                        Filter.contains("usagetype", "TimedStorage")),
                infrequentAccess ? "TimedStorage-SIA-ByteHrs" : "TimedStorage-ByteHrs", GB_MONTH);
    }

    /** Hour of one Redshift provisioned node, e.g. {@code dc2.large}, {@code ra3.xlplus}. */
    public static Optional<PriceQuery> redshiftNode(String region, String nodeType) {
        if (blank(nodeType)) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(REDSHIFT, region,
                List.of(Filter.term("productFamily", "Compute Instance"), Filter.term("instanceType", nodeType)),
                "Node:" + nodeType, HOURS));
    }

    /**
     * Hour of one OpenSearch Service node (data, cluster manager, coordinator or UltraWarm), e.g.
     * {@code r6g.large.search}. Not the extended-support product that shares the instance type.
     */
    public static Optional<PriceQuery> openSearchInstance(String region, String instanceType) {
        String type = instanceType == null ? "" : instanceType.trim();
        String base = type.endsWith(".search") ? type.substring(0, type.length() - ".search".length())
                : type.endsWith(".elasticsearch") ? type.substring(0, type.length() - ".elasticsearch".length())
                : null;
        if (base == null || base.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(OPENSEARCH, region,
                List.of(Filter.term("productFamily", "Amazon OpenSearch Service Instance"),
                        Filter.term("instanceType", base + ".search")),
                "ESInstance:" + base, HOURS));
    }

    /** GB-month of an OpenSearch data node's EBS volume, or empty for a type with no known product. */
    public static Optional<PriceQuery> openSearchStorage(String region, String volumeType) {
        String[] product = OPENSEARCH_STORAGE.get(lower(volumeType));
        if (product == null) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(OPENSEARCH, region,
                List.of(Filter.term("productFamily", "Amazon OpenSearch Service Volume"),
                        Filter.term("storageMedia", product[1])),
                product[0], GB_MONTH));
    }

    /** Provisioned IOPS-month of an OpenSearch io1 volume. */
    public static PriceQuery openSearchIo1Iops(String region) {
        return PriceQuery.of(OPENSEARCH, region,
                List.of(Filter.term("productFamily", "Amazon OpenSearch Service Volume"),
                        Filter.term("storageMedia", "PIOPS")),
                "ES:PIOPS", "IOPS-Mo");
    }

    /** Hour of one SageMaker real-time hosting instance, e.g. {@code ml.m5.large}. */
    public static Optional<PriceQuery> sageMakerHosting(String region, String instanceType) {
        if (blank(instanceType)) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(SAGEMAKER, region,
                List.of(Filter.term("productFamily", "ML Instance"), Filter.term("component", "Hosting"),
                        Filter.term("instanceName", instanceType)),
                "Host:" + instanceType, HOURS));
    }

    /**
     * Hour of one MSK Provisioned broker: a Standard broker ({@code kafka.m5.large}) or an Express one
     * ({@code express.m7g.large}). Empty for any other form.
     */
    public static Optional<PriceQuery> mskBroker(String region, String instanceType) {
        String type = instanceType == null ? "" : instanceType.trim();
        if (type.startsWith("kafka.") && type.length() > "kafka.".length()) {
            String family = type.substring("kafka.".length());
            return Optional.of(PriceQuery.of(MSK, region,
                    List.of(Filter.term("group", "Broker"), Filter.term("computeFamily", family)),
                    "Kafka." + family, HOURS));
        }
        if (type.startsWith("express.") && type.length() > "express.".length()) {
            return Optional.of(PriceQuery.of(MSK, region,
                    List.of(Filter.term("group", "ExpressBroker"), Filter.term("computeFamily", type)),
                    "Express." + type.substring("express.".length()), HOURS));
        }
        return Optional.empty();
    }

    /** GB-month of an MSK Standard broker's EBS storage. */
    public static PriceQuery mskStorage(String region) {
        return PriceQuery.of(MSK, region,
                List.of(Filter.term("group", "Storage"), Filter.term("storageFamily", "GP2")),
                "Kafka.Storage.GP2", GB_MONTH);
    }

    /** MiB/s-month of MSK provisioned storage throughput; AWS bills all of it, with no free baseline. */
    public static PriceQuery mskProvisionedThroughput(String region) {
        return PriceQuery.of(MSK, region,
                List.of(Filter.term("group", "Storage"), Filter.contains("usagetype", "Kafka.Throughput")),
                "Kafka.Throughput", "MiBps-Mo");
    }

    /** Hour of one DocumentDB instance, Standard or I/O-Optimized cluster storage. */
    public static Optional<PriceQuery> docDbInstance(String region, String instanceClass, boolean ioOptimized) {
        return clusterDbInstance(DOCDB, "Amazon DocumentDB", region, instanceClass, ioOptimized);
    }

    /** Hour of one Neptune instance, Standard or I/O-Optimized cluster storage. */
    public static Optional<PriceQuery> neptuneInstance(String region, String instanceClass, boolean ioOptimized) {
        return clusterDbInstance(NEPTUNE, "Amazon Neptune", region, instanceClass, ioOptimized);
    }

    private static Optional<PriceQuery> clusterDbInstance(String service, String engine, String region,
                                                          String instanceClass, boolean ioOptimized) {
        if (blank(instanceClass) || "db.serverless".equalsIgnoreCase(instanceClass.trim())) {
            return Optional.empty(); // serverless capacity is billed per capacity-unit hour, not per instance
        }
        return Optional.of(PriceQuery.of(service, region,
                List.of(Filter.term("productFamily", "Database Instance"), Filter.term("instanceType", instanceClass),
                        Filter.term("databaseEngine", engine)),
                (ioOptimized ? "InstanceUsageIOOptimized:" : "InstanceUsage:") + instanceClass, HOURS));
    }

    /**
     * Hour of one MemoryDB node. Valkey and Redis OSS nodes are separate products at different prices.
     *
     * @param engine the MemoryDB API's engine: {@code redis} or {@code valkey}
     */
    public static Optional<PriceQuery> memoryDbNode(String region, String nodeType, String engine) {
        String e = lower(engine);
        if (blank(nodeType) || !(e.equals("redis") || e.equals("valkey"))) {
            return Optional.empty();
        }
        boolean valkey = e.equals("valkey");
        return Optional.of(PriceQuery.of(MEMORYDB, region,
                List.of(Filter.term("instanceType", nodeType), Filter.term("engine", valkey ? "Valkey" : "Redis")),
                "NodeUsage:" + nodeType + (valkey ? ":Valkey" : ""), HOURS));
    }

    /** Hour of the EMR fee for one instance (the instance's EC2 hour is priced separately). */
    public static Optional<PriceQuery> emrFee(String region, String instanceType) {
        if (blank(instanceType)) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(EMR, region,
                List.of(Filter.term("productFamily", "Elastic Map Reduce Instance"), Filter.term("softwareType", "EMR"),
                        Filter.term("instanceType", instanceType)),
                "BoxUsage:" + instanceType, HOURS));
    }

    /**
     * Hour of one Route 53 Resolver endpoint network interface (IP address). An endpoint that serves DNS
     * over HTTPS runs on its own product.
     */
    public static PriceQuery route53ResolverEni(String region, boolean dnsOverHttps) {
        return PriceQuery.of(ROUTE53, region,
                List.of(Filter.term("productFamily", "DNS Query"), Filter.contains("usagetype", "ResolverNetworkInterface")),
                dnsOverHttps ? "ResolverNetworkInterface-SecurityEnabled" : "ResolverNetworkInterface", HOURS);
    }

    /** Hour of one Network Firewall endpoint (not a secondary endpoint or an internet gateway firewall). */
    public static PriceQuery networkFirewallEndpoint(String region) {
        return PriceQuery.of(NETWORK_FIREWALL, region,
                List.of(Filter.term("productFamily", "AWS Firewall"), Filter.term("subcategory", "Endpoint")),
                "Endpoint-Hour", "Hourly");
    }

    /** Hour of Advanced Inspection (TLS inspection) on one firewall endpoint, billed on top of the endpoint. */
    public static PriceQuery networkFirewallAdvancedInspection(String region) {
        return PriceQuery.of(NETWORK_FIREWALL, region,
                List.of(Filter.term("productFamily", "AWS Firewall"), Filter.term("subcategory", "Endpoint-Advanced")),
                "Advanced-Inspection-Endpoint-Hour", "Hourly");
    }

    /** Hour of an interface VPC endpoint in one Availability Zone (one network interface). */
    public static PriceQuery vpcInterfaceEndpoint(String region) {
        return PriceQuery.of(VPC, region,
                List.of(Filter.term("productFamily", "VpcEndpoint"), Filter.term("endpointType", "PrivateLink")),
                "VpcEndpoint-Hours", HOURS);
    }

    /** Hour of a Transit Gateway VPC attachment (billed to the VPC's owner). */
    public static PriceQuery transitGatewayVpcAttachment(String region) {
        return PriceQuery.of(VPC, region,
                List.of(Filter.term("operation", "TransitGatewayVPC"), Filter.contains("usagetype", "TransitGateway-Hours")),
                "TransitGateway-Hours", HOURS);
    }

    /** Every fixed price of a region (all but instance prices, which depend on the instance), for seeding. */
    public static List<PriceQuery> fixedPrices(String region) {
        List<PriceQuery> all = new ArrayList<>();
        for (String type : EBS_STORAGE_USAGE.keySet()) {
            ebsStorage(region, type).ifPresent(all::add);
        }
        all.add(ebsIo1Iops(region));
        all.add(ebsGp3Iops(region));
        for (Io2IopsTier tier : Io2IopsTier.values()) {
            all.add(ebsIo2Iops(region, tier));
        }
        all.add(ebsGp3Throughput(region));
        all.add(ebsSnapshot(region, false));
        all.add(ebsSnapshot(region, true));
        all.add(publicIpv4Idle(region));
        all.add(natGateway(region));
        for (String type : ELB_OPERATION.keySet()) {
            loadBalancer(region, type).ifPresent(all::add);
        }
        all.add(eksCluster(region));
        all.add(efsStandard(region));
        all.add(dynamoDbStorage(region));
        all.add(ecrStorage(region));
        all.add(kinesisShard(region));
        all.add(kinesisOnDemandStream(region));
        all.add(cloudWatchLogsStorage(region));
        all.add(s3Storage(region, false));
        all.add(s3Storage(region, true));
        for (String type : OPENSEARCH_STORAGE.keySet()) {
            openSearchStorage(region, type).ifPresent(all::add);
        }
        all.add(openSearchIo1Iops(region));
        all.add(mskStorage(region));
        all.add(mskProvisionedThroughput(region));
        all.add(route53ResolverEni(region, false));
        all.add(route53ResolverEni(region, true));
        all.add(networkFirewallEndpoint(region));
        all.add(networkFirewallAdvancedInspection(region));
        all.add(vpcInterfaceEndpoint(region));
        all.add(transitGatewayVpcAttachment(region));
        all.sort(java.util.Comparator.comparing(PriceQuery::key));
        return all;
    }

    /** RDS licence model, API form to Price List form; null when it has none here. */
    private static String rdsLicense(String licenseModel) {
        return switch (lower(licenseModel)) {
            case "license-included" -> "License included";
            case "bring-your-own-license" -> "Bring your own license";
            default -> null;
        };
    }

    /** What the Price List calls an RDS API engine, and how it is priced. */
    private record RdsEngine(String databaseEngine, String databaseEdition, boolean aurora, boolean sqlServer) {
        static RdsEngine of(String engine) {
            return switch (lower(engine)) {
                case "postgres" -> new RdsEngine("PostgreSQL", null, false, false);
                case "mysql" -> new RdsEngine("MySQL", null, false, false);
                case "mariadb" -> new RdsEngine("MariaDB", null, false, false);
                case "aurora", "aurora-mysql" -> new RdsEngine("Aurora MySQL", null, true, false);
                case "aurora-postgresql" -> new RdsEngine("Aurora PostgreSQL", null, true, false);
                case "oracle-ee", "oracle-ee-cdb" -> new RdsEngine("Oracle", "Enterprise", false, false);
                case "oracle-se2", "oracle-se2-cdb" -> new RdsEngine("Oracle", "Standard Two", false, false);
                case "sqlserver-ex" -> new RdsEngine("SQL Server", "Express", false, true);
                case "sqlserver-web" -> new RdsEngine("SQL Server", "Web", false, true);
                case "sqlserver-se" -> new RdsEngine("SQL Server", "Standard", false, true);
                case "sqlserver-ee" -> new RdsEngine("SQL Server", "Enterprise", false, true);
                default -> null;
            };
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }
}
