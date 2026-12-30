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
 * {@code AwsPriceQueriesLiveDataTest}. The Secrets Manager, KMS and CloudWatch alarm products were read
 * on 2026-12-30 from AWS's public bulk price files for ten regions, the same products GetProducts returns. A query names one product only: the filters narrow what AWS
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
    static final String AMAZON_MQ = "AmazonMQ";
    static final String DMS = "AWSDatabaseMigrationSvc";
    static final String FSX = "AmazonFSx";
    static final String TRANSFER = "AWSTransfer";
    static final String GLOBAL_ACCELERATOR = "AWSGlobalAccelerator";
    static final String BEDROCK = "AmazonBedrock";
    static final String LIGHTSAIL = "AmazonLightsail";
    static final String WORKSPACES = "AmazonWorkSpaces";
    static final String SECRETS_MANAGER = "AWSSecretsManager";
    static final String KMS = "awskms";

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

    /** FSx API file system type to its Price List {@code fileSystemType}. */
    private static final Map<String, String> FSX_TYPE = Map.of(
            "WINDOWS", "Windows",
            "LUSTRE", "Lustre",
            "ONTAP", "ONTAP",
            "OPENZFS", "OpenZFS");

    /** FSx for ONTAP deployment type to the code in its usage types ({@code Storage.MAZ:SSD}). */
    private static final Map<String, String> FSX_ONTAP_DEPLOYMENT = Map.of(
            "MULTI_AZ_1", "MAZ",
            "MULTI_AZ_2", "MAZ2",
            "SINGLE_AZ_1", "SAZ_2N",
            "SINGLE_AZ_2", "SAZ_2N2");

    /** FSx for OpenZFS deployment type to the code in its usage types ({@code Storage.SAZ:SSD}). */
    private static final Map<String, String> FSX_OPENZFS_DEPLOYMENT = Map.of(
            "SINGLE_AZ_1", "SAZ",
            "SINGLE_AZ_2", "SAZ2",
            "SINGLE_AZ_HA_1", "SAZ_HA",
            "SINGLE_AZ_HA_2", "SAZ_HA2",
            "MULTI_AZ_1", "MAZ");

    /**
     * Amazon foundation models with a no-commitment Provisioned Throughput product, by model id without
     * its version and context suffixes ({@code amazon.nova-pro-v1:0:300k} is {@code amazon.nova-pro-v1}),
     * to the start of its usage type. Read from the live Price List on 2026-12-29; AWS lists no
     * no-commitment rate for other providers' models in {@code AmazonBedrock}.
     */
    private static final Map<String, String> BEDROCK_PT_MODEL = Map.ofEntries(
            Map.entry("amazon.nova-pro-v1", "NovaPro"),
            Map.entry("amazon.nova-lite-v1", "NovaLite"),
            Map.entry("amazon.nova-micro-v1", "NovaMicro"),
            Map.entry("amazon.nova-canvas-v1", "NovaCanvas"),
            Map.entry("amazon.nova-2-lite-v1", "Nova2.0Lite"),
            Map.entry("amazon.titan-text-express-v1", "TitanTextG1-Express"),
            Map.entry("amazon.titan-text-lite-v1", "TitanTextG1-Lite"),
            Map.entry("amazon.titan-text-premier-v1", "TitanText-Premier"),
            Map.entry("amazon.titan-image-generator-v1", "TitanImageGeneratorG1"),
            Map.entry("amazon.titan-image-generator-v2", "TitanImageGeneratorV2"),
            Map.entry("amazon.titan-embed-image-v1", "TitanEmbeddingsG1-Image"));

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

    /**
     * Hour of one Amazon MQ broker, all its nodes: the Multi-AZ product already bills both ActiveMQ
     * nodes and the RabbitMQ cluster product all three. Storage is billed by use and priced apart.
     *
     * @param engineType       the API's engine, {@code ACTIVEMQ} or {@code RABBITMQ}
     * @param deploymentMode   {@code SINGLE_INSTANCE}, {@code ACTIVE_STANDBY_MULTI_AZ} or {@code CLUSTER_MULTI_AZ}
     * @param hostInstanceType e.g. {@code mq.m5.large}; usage types shorten sizes from 2xlarge up ({@code mq.m5.2xl})
     */
    public static Optional<PriceQuery> amazonMqBroker(String region, String engineType, String deploymentMode,
                                                      String hostInstanceType) {
        String type = hostInstanceType == null ? "" : hostInstanceType.trim();
        if (!type.startsWith("mq.") || type.length() <= "mq.".length()) {
            return Optional.empty();
        }
        String base = type.substring("mq.".length());
        int dot = base.indexOf('.');
        if (dot <= 0 || dot == base.length() - 1) {
            return Optional.empty();
        }
        String size = base.substring(dot + 1);
        String usageSize = size.matches("[0-9]+xlarge") ? size.substring(0, size.length() - "arge".length()) : size;
        String usageInstance = "mq." + base.substring(0, dot) + "." + usageSize;
        String engine = upper(engineType);
        String mode = upper(deploymentMode);
        String option;
        String usage;
        if (engine.equals("ACTIVEMQ") && mode.equals("SINGLE_INSTANCE")) {
            option = "Single-AZ";
            usage = "Single-AZUsage:";
        } else if (engine.equals("ACTIVEMQ") && mode.equals("ACTIVE_STANDBY_MULTI_AZ")) {
            option = "Multi-AZ";
            usage = "Multi-AZUsage:";
        } else if (engine.equals("RABBITMQ") && mode.equals("SINGLE_INSTANCE")) {
            option = "Single-AZ";
            usage = "RabbitMQ-Single-InstanceUsage:";
        } else if (engine.equals("RABBITMQ") && mode.equals("CLUSTER_MULTI_AZ")) {
            option = "Multi-AZ";
            usage = "RabbitMQ-3-InstanceUsage:";
        } else {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(AMAZON_MQ, region,
                List.of(Filter.term("productFamily", "Broker Instances"),
                        Filter.term("brokerEngine", engine.equals("ACTIVEMQ") ? "ActiveMQ" : "RabbitMQ"),
                        Filter.term("deploymentOption", option), Filter.term("instanceType", base),
                        Filter.term("cross-regionDataReplication", "No")),
                usage + usageInstance, HOURS));
    }

    /** Hour of one DMS replication instance, e.g. {@code dms.t3.medium}; Multi-AZ is its own product. */
    public static Optional<PriceQuery> dmsReplicationInstance(String region, String instanceClass, boolean multiAz) {
        String type = instanceClass == null ? "" : instanceClass.trim();
        if (!type.startsWith("dms.") || type.length() <= "dms.".length()) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(DMS, region,
                List.of(Filter.term("productFamily", "Replication Server"),
                        Filter.term("instanceType", type.substring("dms.".length())),
                        Filter.term("availabilityZone", multiAz ? "Multiple" : "Single")),
                (multiAz ? "Multi-AZUsg:" : "InstanceUsg:") + type, HOURS));
    }

    /** GB-month of DMS replication instance storage beyond what the instance includes. */
    public static PriceQuery dmsStorage(String region, boolean multiAz) {
        return PriceQuery.of(DMS, region,
                List.of(Filter.term("productFamily", "Replication Storage"),
                        Filter.term("availabilityZone", multiAz ? "Multiple" : "Single")),
                multiAz ? "DMS:Multi-AZ-GP2-Storage" : "DMS:GP2-Storage", GB_MONTH);
    }

    /**
     * GB-month of an FSx file system's provisioned storage. Empty for a form with no single product:
     * Intelligent-Tiering, Lustre throughput tiers not listed, unknown deployment types.
     *
     * @param fileSystemType    the API's type: {@code WINDOWS}, {@code LUSTRE}, {@code ONTAP}, {@code OPENZFS}
     * @param deploymentType    the API's deployment type for that file system type
     * @param storageType       {@code SSD}, {@code HDD} or {@code INTELLIGENT_TIERING}
     * @param perUnitThroughput Lustre persistent MB/s per TiB (50, 100, 200, 125, 250, 500, 1000; 12 or 40 on HDD)
     * @param driveCacheType    Lustre HDD read cache, {@code READ} or {@code NONE}
     */
    public static Optional<PriceQuery> fsxStorage(String region, String fileSystemType, String deploymentType,
                                                  String storageType, Integer perUnitThroughput,
                                                  String driveCacheType) {
        String type = upper(fileSystemType);
        String deployment = upper(deploymentType);
        String storage = upper(storageType);
        String usage = switch (type) {
            case "WINDOWS" -> {
                boolean multiAz = deployment.equals("MULTI_AZ_1");
                boolean single = deployment.equals("SINGLE_AZ_1") || deployment.equals("SINGLE_AZ_2");
                if (!(multiAz || single) || !(storage.equals("SSD") || storage.equals("HDD"))) {
                    yield null;
                }
                yield multiAz ? "Storage.MultiAZ:" + storage : storage.equals("SSD") ? "Storage" : "Storage:HDD";
            }
            case "LUSTRE" -> lustreStorageUsage(deployment, storage, perUnitThroughput, upper(driveCacheType));
            case "ONTAP", "OPENZFS" -> {
                String code = fsxDeploymentCode(type, deployment);
                yield code == null || !storage.equals("SSD") ? null : "Storage." + code + ":SSD";
            }
            default -> null;
        };
        return usage == null ? Optional.empty() : Optional.of(fsxPrice(region, type, "Storage", usage, GB_MONTH));
    }

    /** MiB/s-month of an FSx file system's provisioned throughput (Windows, ONTAP, OpenZFS). */
    public static Optional<PriceQuery> fsxThroughput(String region, String fileSystemType, String deploymentType) {
        String usage = fsxCapacityUsage("ThroughputCapacity", upper(fileSystemType), upper(deploymentType));
        return usage == null ? Optional.empty()
                : Optional.of(fsxPrice(region, upper(fileSystemType), "Provisioned Throughput", usage, "MiBps-Mo"));
    }

    /**
     * IOPS-month of SSD IOPS provisioned beyond the three per GB that FSx for Windows, ONTAP and OpenZFS
     * include.
     */
    public static Optional<PriceQuery> fsxSsdIops(String region, String fileSystemType, String deploymentType) {
        String usage = fsxCapacityUsage("ProvisionedSSDIOPS", upper(fileSystemType), upper(deploymentType));
        return usage == null ? Optional.empty()
                : Optional.of(fsxPrice(region, upper(fileSystemType), "Provisioned IOPS", usage, "IOPS-Mo"));
    }

    private static String lustreStorageUsage(String deployment, String storage, Integer perUnitThroughput,
                                             String driveCache) {
        int t = perUnitThroughput == null ? 0 : perUnitThroughput;
        return switch (deployment) {
            case "SCRATCH_1", "SCRATCH_2" -> storage.equals("SSD") ? "Storage" : null;
            case "PERSISTENT_1" -> {
                if (storage.equals("SSD") && (t == 50 || t == 100 || t == 200)) {
                    yield "Storage.SSD." + t;
                }
                if (storage.equals("HDD") && (t == 12 || t == 40)) {
                    yield "Storage.HDD." + t + (driveCache.equals("READ") ? ".RC20" : "");
                }
                yield null;
            }
            case "PERSISTENT_2" -> storage.equals("SSD") && (t == 125 || t == 250 || t == 500 || t == 1000)
                    ? "Storage.SSD." + t : null;
            default -> null;
        };
    }

    private static String fsxCapacityUsage(String name, String type, String deployment) {
        if (type.equals("WINDOWS")) {
            if (deployment.equals("MULTI_AZ_1")) {
                return name + ".MultiAZ";
            }
            return deployment.equals("SINGLE_AZ_1") || deployment.equals("SINGLE_AZ_2") ? name : null;
        }
        if (type.equals("ONTAP") || type.equals("OPENZFS")) {
            String code = fsxDeploymentCode(type, deployment);
            return code == null ? null : name + "." + code;
        }
        return null;
    }

    private static String fsxDeploymentCode(String type, String deployment) {
        return type.equals("ONTAP") ? FSX_ONTAP_DEPLOYMENT.get(deployment) : FSX_OPENZFS_DEPLOYMENT.get(deployment);
    }

    private static PriceQuery fsxPrice(String region, String type, String productFamily, String usage, String unit) {
        return PriceQuery.of(FSX, region,
                List.of(Filter.term("productFamily", productFamily), Filter.term("fileSystemType", FSX_TYPE.get(type))),
                usage, unit);
    }

    /**
     * Hour of one protocol enabled on a Transfer Family server; AWS bills each enabled protocol from the
     * server's creation to its deletion, stopped or not.
     *
     * @param protocol {@code SFTP}, {@code FTP}, {@code FTPS} or {@code AS2}
     * @param domain   {@code S3} or {@code EFS}
     */
    public static Optional<PriceQuery> transferProtocolHour(String region, String protocol, String domain) {
        String p = upper(protocol);
        String d = upper(domain);
        if (!(p.equals("SFTP") || p.equals("FTP") || p.equals("FTPS") || p.equals("AS2"))
                || !(d.equals("S3") || d.equals("EFS")) || (p.equals("AS2") && !d.equals("S3"))) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(TRANSFER, region,
                List.of(Filter.term("operation", (p.equals("AS2") ? "AS2-HTTP" : p) + ":" + d),
                        Filter.contains("usagetype", "ProtocolHours")),
                "ProtocolHours", "Hourly"));
    }

    /** Hour of one Client VPN endpoint association (each associated subnet is billed). */
    public static PriceQuery clientVpnEndpointAssociation(String region) {
        return PriceQuery.of(VPC, region,
                List.of(Filter.term("operation", "ClientVPNEndpoints"), Filter.contains("usagetype", "ClientVPN")),
                "ClientVPN-EndpointHours", "Hourly");
    }

    /** Hour of one Site-to-Site VPN connection: standard tunnels, or large (5 Gbps) tunnels. */
    public static PriceQuery siteToSiteVpnConnection(String region, boolean largeTunnels) {
        return PriceQuery.of(VPC, region,
                List.of(Filter.term("operation", "CreateVpnConnection"), Filter.contains("usagetype", "VPN")),
                largeTunnels ? "VPN-large-Usage-Hours:ipsec.1" : "VPN-Usage-Hours:ipsec.1", HOURS);
    }

    /** Hour of a Global Accelerator standard accelerator's fixed fee, enabled or disabled; one global price. */
    public static PriceQuery globalAcceleratorFixedFee() {
        return PriceQuery.of(GLOBAL_ACCELERATOR, PriceQuery.GLOBAL,
                List.of(Filter.term("usagetype", "Global-Accelerator-fixed-fee")),
                "Global-Accelerator-fixed-fee", "Accelerator-Hours");
    }

    /** Hour of one On-Demand EC2 Dedicated Host of an instance family, e.g. {@code m5}, {@code mac1}. */
    public static Optional<PriceQuery> dedicatedHost(String region, String instanceFamily) {
        if (blank(instanceFamily)) {
            return Optional.empty();
        }
        String family = instanceFamily.trim();
        return Optional.of(PriceQuery.of(EC2, region,
                List.of(Filter.term("productFamily", "Dedicated Host"), Filter.term("tenancy", "Host"),
                        Filter.term("instanceType", family)),
                "HostUsage:" + family, HOURS));
    }

    /**
     * Hour of one model unit of no-commitment Bedrock Provisioned Throughput for an Amazon model, or for a
     * custom model built on one. Empty for a model with no such product.
     *
     * @param foundationModelId e.g. {@code amazon.nova-pro-v1:0:300k}
     */
    public static Optional<PriceQuery> bedrockProvisionedThroughput(String region, String foundationModelId,
                                                                    boolean customModel) {
        String id = foundationModelId == null ? "" : foundationModelId.trim().toLowerCase(Locale.ROOT);
        int colon = id.indexOf(':');
        String stem = BEDROCK_PT_MODEL.get(colon < 0 ? id : id.substring(0, colon));
        if (stem == null) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(BEDROCK, region,
                List.of(Filter.contains("usagetype", stem + "-ProvisionedThroughput")),
                stem + (customModel ? "-ProvisionedThroughput-Custom-NoCommit-ModelUnits"
                        : "-ProvisionedThroughput-NoCommit-ModelUnits"), HOURS));
    }

    /** Hour of one SageMaker notebook instance, e.g. {@code ml.t3.medium}. */
    public static Optional<PriceQuery> sageMakerNotebook(String region, String instanceType) {
        if (blank(instanceType)) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(SAGEMAKER, region,
                List.of(Filter.term("productFamily", "ML Instance"), Filter.term("component", "Notebook"),
                        Filter.term("instanceName", instanceType.trim())),
                "Notebk:" + instanceType.trim(), HOURS));
    }

    /** GB-month of a SageMaker notebook instance's ML storage volume. */
    public static PriceQuery sageMakerNotebookStorage(String region) {
        return PriceQuery.of(SAGEMAKER, region,
                List.of(Filter.term("productFamily", "Storage"), Filter.term("volumeType", "General Purpose-Notebook")),
                "Notebk:VolumeUsage.gp2", GB_MONTH);
    }

    /**
     * Hour of one Lightsail instance bundle, named by AWS's usage type: {@code BundleUsage:2GB},
     * {@code BundleUsage:2GB_win}, {@code MemoryOptimizedBundleUsage:16GB_IPv6}, ...
     *
     * @param memory the bundle's memory as the usage type writes it, e.g. {@code 0.5GB}
     */
    public static Optional<PriceQuery> lightsailBundle(String region, String usageType, String memory,
                                                       boolean windows) {
        if (blank(usageType) || blank(memory)) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(LIGHTSAIL, region,
                List.of(Filter.term("productFamily", "Lightsail Instance"), Filter.term("memory", memory),
                        Filter.term("operatingSystem", windows ? "Windows" : "Linux")),
                usageType, HOURS));
    }

    /** GB-month of Lightsail block storage, attached or not. */
    public static PriceQuery lightsailDisk(String region) {
        return PriceQuery.of(LIGHTSAIL, region, List.of(Filter.term("productFamily", "Lightsail Storage"),
                Filter.contains("usagetype", "DiskUsage")), "DiskUsage", GB_MONTH);
    }

    /** Hours of a Lightsail static IP attached to nothing; tiered, the first hour free. */
    public static PriceQuery lightsailUnusedStaticIp(String region) {
        return PriceQuery.of(LIGHTSAIL, region, List.of(Filter.term("productFamily", "Lightsail Networking"),
                Filter.contains("usagetype", "UnusedStaticIP")), "UnusedStaticIP", HOURS);
    }

    /**
     * Month of one Secrets Manager secret; each replica is billed the same in its own region. The usage
     * type is {@code -Secrets} in most regions and {@code APS1-AWSSecretsManager-Secret} in Singapore, so
     * the product is named by its family and group, one per region.
     */
    public static PriceQuery secretsManagerSecret(String region) {
        return PriceQuery.of(SECRETS_MANAGER, region,
                List.of(Filter.term("productFamily", "Secret"), Filter.term("group", "AWSSecretsManager-Secret")),
                PriceQuery.ANY_USAGE_TYPE, "Secrets");
    }

    /**
     * Month of one customer managed KMS key version: the key, and each of its first two rotated key
     * materials. Usage types start with the region code ({@code ap-south-1-KMS-Keys}); see
     * {@link PriceSelector#REGION_CODE_PREFIX_SERVICES}.
     */
    public static PriceQuery kmsKey(String region) {
        return PriceQuery.of(KMS, region, List.of(Filter.term("productFamily", "Encryption Key")), "KMS-Keys",
                "Keys");
    }

    /**
     * Month of one metric of a CloudWatch metric alarm, at standard (a period of a minute or more) or high
     * resolution. The account's first ten standard alarm metrics are free (a separate global product,
     * {@code Global-CW:AlarmMonitorUsage}, that this does not select).
     */
    public static PriceQuery cloudWatchAlarmMetric(String region, boolean highResolution) {
        return PriceQuery.of(CLOUDWATCH, region,
                List.of(Filter.term("productFamily", "Alarm"), Filter.term("group", "Alarm"),
                        Filter.term("alarmType", highResolution ? "High Resolution" : "Standard")),
                highResolution ? "CW:HighResAlarmMonitorUsage" : "CW:AlarmMonitorUsage", "Alarms");
    }

    /**
     * Month of one WorkSpaces Personal WorkSpace's hardware: the whole fee when AlwaysOn, the monthly part
     * when AutoStop (its hours are billed only while it runs). WorkSpaces usage codes ({@code AW-HW-1})
     * carry no meaning, so the attributes name the product; two left at different prices are AMBIGUOUS.
     *
     * @param bundleGroup     the Price List bundle group, e.g. {@code Standard}
     * @param operatingSystem the Price List operating system, e.g. {@code Windows}, {@code Ubuntu Linux}
     * @param license         {@code Included}, {@code Bring Your Own License} or {@code None}
     * @param runningMode     {@code AlwaysOn} or {@code AutoStop}
     */
    public static Optional<PriceQuery> workSpaceMonth(String region, String bundleGroup, String operatingSystem,
                                                      String license, String runningMode, int rootVolumeGb,
                                                      int userVolumeGb) {
        if (blank(bundleGroup) || blank(operatingSystem) || blank(license)
                || !("AlwaysOn".equals(runningMode) || "AutoStop".equals(runningMode))
                || rootVolumeGb <= 0 || userVolumeGb < 0) {
            return Optional.empty();
        }
        return Optional.of(PriceQuery.of(WORKSPACES, region,
                List.of(Filter.term("productFamily", "Enterprise Applications"),
                        Filter.term("resourceType", "Hardware"), Filter.term("group", "User"),
                        Filter.term("bundleGroup", bundleGroup), Filter.term("operatingSystem", operatingSystem),
                        Filter.term("license", license), Filter.term("runningMode", runningMode),
                        Filter.term("rootvolume", rootVolumeGb + " GB"), Filter.term("uservolume", userVolumeGb + " GB")),
                PriceQuery.ANY_USAGE_TYPE, "Month"));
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
        all.add(dmsStorage(region, false));
        all.add(dmsStorage(region, true));
        all.add(clientVpnEndpointAssociation(region));
        all.add(siteToSiteVpnConnection(region, false));
        all.add(siteToSiteVpnConnection(region, true));
        all.add(sageMakerNotebookStorage(region));
        all.add(lightsailDisk(region));
        all.add(lightsailUnusedStaticIp(region));
        all.add(secretsManagerSecret(region));
        all.add(kmsKey(region));
        all.add(cloudWatchAlarmMetric(region, false));
        all.add(cloudWatchAlarmMetric(region, true));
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

    private static String upper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
