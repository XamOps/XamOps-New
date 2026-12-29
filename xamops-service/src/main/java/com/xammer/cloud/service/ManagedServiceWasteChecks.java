package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData.WastedResource;
import com.xammer.cloud.service.pricing.AwsPriceQueries;
import com.xammer.cloud.service.pricing.PriceQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.regions.ServiceMetadata;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.ListMetricsRequest;
import software.amazon.awssdk.services.cloudwatch.model.Metric;
import software.amazon.awssdk.services.cloudwatch.model.MetricDataQuery;
import software.amazon.awssdk.services.cloudwatch.model.MetricStat;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.CapacityReservation;
import software.amazon.awssdk.services.ec2.model.TransitGatewayAttachment;
import software.amazon.awssdk.services.ec2.model.VpcEndpoint;
import software.amazon.awssdk.services.elasticloadbalancing.ElasticLoadBalancingClient;
import software.amazon.awssdk.services.elasticloadbalancing.model.LoadBalancerDescription;
import software.amazon.awssdk.services.emr.EmrClient;
import software.amazon.awssdk.services.emr.model.ClusterState;
import software.amazon.awssdk.services.emr.model.ClusterSummary;
import software.amazon.awssdk.services.emr.model.InstanceState;
import software.amazon.awssdk.services.kafka.KafkaClient;
import software.amazon.awssdk.services.memorydb.MemoryDbClient;
import software.amazon.awssdk.services.networkfirewall.NetworkFirewallClient;
import software.amazon.awssdk.services.networkfirewall.model.DescribeFirewallResponse;
import software.amazon.awssdk.services.networkfirewall.model.FirewallMetadata;
import software.amazon.awssdk.services.opensearch.OpenSearchClient;
import software.amazon.awssdk.services.opensearch.model.ClusterConfig;
import software.amazon.awssdk.services.opensearch.model.DomainStatus;
import software.amazon.awssdk.services.opensearch.model.EBSOptions;
import software.amazon.awssdk.services.redshift.RedshiftClient;
import software.amazon.awssdk.services.route53resolver.Route53ResolverClient;
import software.amazon.awssdk.services.route53resolver.model.ResolverEndpoint;
import software.amazon.awssdk.services.sagemaker.SageMakerClient;
import software.amazon.awssdk.services.sagemaker.model.DescribeEndpointConfigResponse;
import software.amazon.awssdk.services.sagemaker.model.DescribeEndpointResponse;
import software.amazon.awssdk.services.sagemaker.model.EndpointStatus;
import software.amazon.awssdk.services.sagemaker.model.EndpointSummary;
import software.amazon.awssdk.services.sagemaker.model.ProductionVariant;
import software.amazon.awssdk.services.sagemaker.model.ProductionVariantSummary;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Waste checks for managed services that bill by the hour whether or not anything uses them: Redshift,
 * OpenSearch, SageMaker endpoints, MSK, DocumentDB, Neptune, MemoryDB, EMR, On-Demand Capacity
 * Reservations, Route 53 Resolver endpoints, Network Firewall, Classic Load Balancers, interface VPC
 * endpoints and Transit Gateway VPC attachments. Each method checks one region of one account;
 * {@link OptimizationService} runs them in the waste scan.
 *
 * <p>Evidence. CloudWatch is read the way each metric is published:
 * <ul>
 *   <li>A gauge published while the resource runs (Redshift and DocumentDB connections, MemoryDB
 *       connections, OpenSearch nodes, Transit Gateway bytes) must have data on at least
 *       {@value #MIN_DAYS} of the {@value #WINDOW_DAYS} days. A missing series is never read as zero.</li>
 *   <li>A counter that AWS publishes only when it is not zero (SageMaker invocations, Neptune
 *       requests, Resolver queries, firewall packets, load balancer requests, PrivateLink bytes) is
 *       zero when absent only if the resource is shown to have existed for the whole window, by its
 *       own creation time and, where there is one, by a gauge of its own with the same coverage.</li>
 *   <li>Series AWS names by more dimensions than the documented ones are found with ListMetrics and read
 *       as well, so traffic is not missed because one dimension set was not asked for.</li>
 * </ul>
 *
 * <p>Cost. Every rate is the resource's own region's list price from the stored AWS price catalog
 * ({@link PricingService#getListRate}). A finding is priced only when every hourly part of its bill is;
 * otherwise it is reported as unpriced and left out of totals. Usage-billed parts a scan cannot know
 * (managed or tiered storage, data processed) are left out and the reason says so.
 *
 * <p>All findings are recommendations only: XamOps does not delete any of these resources.
 */
final class ManagedServiceWasteChecks {

    private static final Logger logger = LoggerFactory.getLogger(ManagedServiceWasteChecks.class);

    static final String REDSHIFT_CLUSTER = "Redshift Cluster";
    static final String OPENSEARCH_DOMAIN = "OpenSearch Domain";
    static final String SAGEMAKER_ENDPOINT = "SageMaker Endpoint";
    static final String MSK_CLUSTER = "MSK Cluster";
    static final String DOCUMENTDB_CLUSTER = "DocumentDB Cluster";
    static final String NEPTUNE_CLUSTER = "Neptune Cluster";
    static final String MEMORYDB_CLUSTER = "MemoryDB Cluster";
    static final String EMR_CLUSTER = "EMR Cluster";
    static final String CAPACITY_RESERVATION = "Capacity Reservation";
    static final String RESOLVER_ENDPOINT = "Route 53 Resolver Endpoint";
    static final String NETWORK_FIREWALL = "Network Firewall";
    static final String CLASSIC_LOAD_BALANCER = "Classic Load Balancer";
    static final String VPC_ENDPOINT = "VPC Endpoint";
    static final String TRANSIT_GATEWAY_ATTACHMENT = "Transit Gateway Attachment";

    /** Every resource type these checks report. */
    static final Set<String> RESOURCE_TYPES = Set.of(REDSHIFT_CLUSTER, OPENSEARCH_DOMAIN, SAGEMAKER_ENDPOINT,
            MSK_CLUSTER, DOCUMENTDB_CLUSTER, NEPTUNE_CLUSTER, MEMORYDB_CLUSTER, EMR_CLUSTER, CAPACITY_RESERVATION,
            RESOLVER_ENDPOINT, NETWORK_FIREWALL, CLASSIC_LOAD_BALANCER, VPC_ENDPOINT, TRANSIT_GATEWAY_ATTACHMENT);

    static final int WINDOW_DAYS = 30;
    /** Days of the window a gauge must have data on; two may be missing (a CloudWatch gap, a restart). */
    static final int MIN_DAYS = 28;
    /** MemoryDB, like ElastiCache, is judged over 90 days: caches can be read rarely but still be needed. */
    static final int MEMORYDB_WINDOW_DAYS = 90;
    static final int MEMORYDB_MIN_DAYS = 88;
    static final int EMR_IDLE_DAYS = 7;
    static final int RESERVATION_WINDOW_DAYS = 14;
    static final int RESERVATION_MIN_DAYS = 13;

    static final int DAY_SECONDS = 86_400;

    /** EMR applications that do their work outside YARN, so {@code IsIdle} reads 1 while they serve. */
    private static final Set<String> NON_YARN_EMR_APPLICATIONS = Set.of("hbase", "presto", "prestosql", "trino",
            "phoenix");

    /** MemoryDB data commands. Connections are not used: MemoryDB's own monitoring holds a few open. */
    private static final List<String> MEMORYDB_COMMAND_METRICS = List.of("GetTypeCmds", "SetTypeCmds", "KeyBasedCmds",
            "EvalBasedCmds", "PubSubBasedCmds", "StreamBasedCmds", "JsonBasedCmds", "SearchBasedCmds");

    private final AwsClientProvider aws;
    private final PricingService pricing;
    private final Supplier<Instant> clock;

    ManagedServiceWasteChecks(AwsClientProvider aws, PricingService pricing) {
        this(aws, pricing, Instant::now);
    }

    ManagedServiceWasteChecks(AwsClientProvider aws, PricingService pricing, Supplier<Instant> clock) {
        this.aws = aws;
        this.pricing = pricing;
        this.clock = clock;
    }

    /** Whether an RDS API engine is DocumentDB or Neptune, which the RDS API also lists. */
    static boolean isDocDbOrNeptuneEngine(String engine) {
        String e = engine == null ? "" : engine.trim().toLowerCase(Locale.ROOT);
        return e.equals("docdb") || e.equals("neptune");
    }

    /**
     * Whether a call failed because the service is not offered in the region, so there is nothing to
     * check: its host name does not resolve there, and the SDK's own endpoint list for the service
     * ({@code sdkServiceId}, a client's {@code SERVICE_METADATA_ID}) leaves the region out. A host that
     * does not resolve in a region the service is listed for, or where the SDK has no list, is a real
     * failure (a DNS fault, say), not an empty region.
     */
    static boolean notOfferedInRegion(Throwable error, String sdkServiceId, String regionId) {
        if (!causedByUnknownHost(error)) {
            return false;
        }
        try {
            ServiceMetadata metadata = ServiceMetadata.of(sdkServiceId);
            List<Region> regions = metadata == null ? List.of() : metadata.regions();
            return !regions.isEmpty() && !regions.contains(Region.of(regionId));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean causedByUnknownHost(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof java.net.UnknownHostException) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    // ── Redshift ────────────────────────────────────────────────────────────────────

    /**
     * Provisioned clusters, available (a paused cluster bills no compute), older than the window, with no
     * database connection on any day of it and no datashare that other clusters read from.
     */
    List<WastedResource> idleRedshiftClusters(CloudAccount account, String region) {
        RedshiftClient redshift = aws.getRedshiftClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<software.amazon.awssdk.services.redshift.model.Cluster> clusters = new ArrayList<>();
        redshift.describeClustersPaginator(r -> { }).clusters().forEach(c -> {
            if ("available".equalsIgnoreCase(c.clusterStatus()) && olderThan(c.clusterCreateTime(), start)) {
                clusters.add(c);
            }
        });
        if (clusters.isEmpty()) {
            return List.of();
        }
        Batch batch = new Batch();
        Map<String, String> connections = new HashMap<>();
        for (var c : clusters) {
            connections.put(c.clusterIdentifier(), batch.add("AWS/Redshift", "DatabaseConnections", "Maximum",
                    Map.of("ClusterIdentifier", c.clusterIdentifier())));
        }
        Map<String, List<Double>> data = batch.run(aws.getCloudWatchClient(account, region), start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (var c : clusters) {
            List<Double> series = data.get(connections.get(c.clusterIdentifier()));
            if (!covered(series, MIN_DAYS) || anyAbove(series, 0)) {
                continue;
            }
            if (sharesData(redshift, c)) {
                continue;
            }
            String nodeType = c.nodeType();
            int nodes = n(c.numberOfNodes());
            MonthlyCost cost = new MonthlyCost()
                    .hourly(pricing.getListRate(AwsPriceQueries.redshiftNode(region, nodeType), "Redshift " + nodeType),
                            nodes);
            boolean managedStorage = nodeType != null && nodeType.toLowerCase(Locale.ROOT).startsWith("ra3");
            findings.add(finding(c.clusterIdentifier(), c.clusterIdentifier(), REDSHIFT_CLUSTER, region, cost,
                    "Idle Redshift cluster: no database connections in " + WINDOW_DAYS + " days (" + nodes + " × "
                            + nodeType + (managedStorage
                            ? "; managed storage is billed by the GB stored and not included)" : ")")));
        }
        return findings;
    }

    /**
     * Whether other clusters read this one's data through a datashare: they query it without connecting to
     * it, so it is in use with no connections. Unknown is treated as yes.
     */
    private boolean sharesData(RedshiftClient redshift, software.amazon.awssdk.services.redshift.model.Cluster c) {
        if (c.clusterNamespaceArn() == null) {
            return false;
        }
        try {
            return redshift.describeDataSharesForProducerPaginator(r -> r.producerArn(c.clusterNamespaceArn()))
                    .dataShares().stream().findAny().isPresent();
        } catch (RuntimeException e) {
            logger.info("[Waste] Datashares of Redshift cluster {} unreadable; not reported idle: {}",
                    c.clusterIdentifier(), e.toString());
            return true;
        }
    }

    // ── OpenSearch ──────────────────────────────────────────────────────────────────

    /**
     * Domains whose nodes ran all window (the Nodes gauge; domains carry no creation time) and that
     * served no request, search or indexing on any day of it.
     */
    List<WastedResource> idleOpenSearchDomains(CloudAccount account, String region) {
        OpenSearchClient os = aws.getOpenSearchClient(account, region);
        List<String> names = os.listDomainNames(r -> { }).domainNames().stream()
                .map(d -> d.domainName()).filter(Objects::nonNull).collect(Collectors.toList());
        if (names.isEmpty()) {
            return List.of();
        }
        List<DomainStatus> domains = new ArrayList<>();
        for (int i = 0; i < names.size(); i += 5) { // DescribeDomains takes at most five names
            List<String> chunk = names.subList(i, Math.min(i + 5, names.size()));
            os.describeDomains(r -> r.domainNames(chunk)).domainStatusList().stream()
                    .filter(d -> Boolean.TRUE.equals(d.created()) && !Boolean.TRUE.equals(d.deleted()))
                    .forEach(domains::add);
        }
        if (domains.isEmpty()) {
            return List.of();
        }
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        Batch batch = new Batch();
        Map<String, String> nodes = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (DomainStatus d : domains) {
            Map<String, String> dims = Map.of("ClientId", account.getAwsAccountId(), "DomainName", d.domainName());
            nodes.put(d.domainName(), batch.add("AWS/ES", "Nodes", "Minimum", dims));
            activity.put(d.domainName(), List.of(
                    batch.add("AWS/ES", "OpenSearchRequests", "Sum", dims),
                    batch.add("AWS/ES", "ElasticsearchRequests", "Sum", dims),
                    batch.add("AWS/ES", "SearchRate", "Maximum", dims),
                    batch.add("AWS/ES", "IndexingRate", "Maximum", dims)));
        }
        Map<String, List<Double>> data = batch.run(aws.getCloudWatchClient(account, region), start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (DomainStatus d : domains) {
            if (!covered(data.get(nodes.get(d.domainName())), MIN_DAYS)
                    || anyAbove(data, activity.get(d.domainName()), 0)) {
                continue;
            }
            findings.add(finding(d.arn(), d.domainName(), OPENSEARCH_DOMAIN, region, openSearchCost(region, d),
                    "Idle OpenSearch domain: no requests, searches or indexing in " + WINDOW_DAYS + " days"));
        }
        return findings;
    }

    /** Data, cluster manager and coordinator nodes, and the data nodes' EBS volumes. */
    private MonthlyCost openSearchCost(String region, DomainStatus d) {
        MonthlyCost cost = new MonthlyCost();
        ClusterConfig cc = d.clusterConfig();
        if (cc == null) {
            return cost.unpriced();
        }
        if (Boolean.TRUE.equals(cc.warmEnabled())) {
            return cost.unpriced(); // UltraWarm nodes and their managed storage
        }
        int dataNodes = n(cc.instanceCount());
        cost.hourly(openSearchNode(region, cc.instanceTypeAsString()), dataNodes);
        if (Boolean.TRUE.equals(cc.dedicatedMasterEnabled())) {
            cost.hourly(openSearchNode(region, cc.dedicatedMasterTypeAsString()), n(cc.dedicatedMasterCount()));
        }
        cc.nodeOptions().forEach(o -> {
            if (o.nodeConfig() != null && Boolean.TRUE.equals(o.nodeConfig().enabled())) {
                cost.hourly(openSearchNode(region, o.nodeConfig().typeAsString()), n(o.nodeConfig().count()));
            }
        });
        EBSOptions ebs = d.ebsOptions();
        if (ebs != null && Boolean.TRUE.equals(ebs.ebsEnabled())) {
            String type = ebs.volumeTypeAsString();
            double gb = (double) n(ebs.volumeSize()) * dataNodes;
            cost.monthly(pricing.getListRate(AwsPriceQueries.openSearchStorage(region, type),
                    "OpenSearch " + type + " storage"), gb);
            if ("io1".equalsIgnoreCase(type)) {
                cost.monthly(pricing.getListRate(AwsPriceQueries.openSearchIo1Iops(region), "OpenSearch io1 IOPS"),
                        (double) n(ebs.iops()) * dataNodes);
            } else if ("gp3".equalsIgnoreCase(type)
                    && (n(ebs.iops()) > PricingService.GP3_FREE_IOPS
                    || n(ebs.throughput()) > PricingService.GP3_FREE_THROUGHPUT_MIBPS)) {
                // OpenSearch's gp3 baseline grows with volume size and instance; what is billed past it
                // cannot be told from the configuration alone.
                cost.unpriced();
            }
        }
        return cost;
    }

    private double openSearchNode(String region, String instanceType) {
        return pricing.getListRate(AwsPriceQueries.openSearchInstance(region, instanceType), "OpenSearch " + instanceType);
    }

    // ── SageMaker ───────────────────────────────────────────────────────────────────

    /**
     * Real-time endpoints on provisioned instances, in service since before the window, whose instances
     * reported all window and that received no invocation on any day of it. Serverless, asynchronous and
     * inference-component endpoints are not judged: their usage is metered elsewhere.
     */
    List<WastedResource> idleSageMakerEndpoints(CloudAccount account, String region) {
        SageMakerClient sm = aws.getSageMakerClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<EndpointSummary> summaries = new ArrayList<>();
        sm.listEndpointsPaginator(r -> r.statusEquals(EndpointStatus.IN_SERVICE).creationTimeBefore(start))
                .endpoints().forEach(summaries::add);
        if (summaries.isEmpty()) {
            return List.of();
        }
        record Variant(String name, String instanceType, int instances) { }
        record Candidate(EndpointSummary summary, List<Variant> variants) { }
        List<Candidate> candidates = new ArrayList<>();
        for (EndpointSummary s : summaries) {
            if (!olderThan(s.creationTime(), start)) {
                continue;
            }
            DescribeEndpointResponse endpoint = sm.describeEndpoint(r -> r.endpointName(s.endpointName()));
            DescribeEndpointConfigResponse config = sm.describeEndpointConfig(
                    r -> r.endpointConfigName(endpoint.endpointConfigName()));
            List<ProductionVariant> configured = new ArrayList<>(config.productionVariants());
            configured.addAll(config.shadowProductionVariants());
            boolean judged = config.asyncInferenceConfig() == null && !configured.isEmpty()
                    && configured.stream().allMatch(v -> v.serverlessConfig() == null && notBlank(v.modelName()));
            if (!judged) {
                continue;
            }
            Map<String, String> typeByVariant = new HashMap<>();
            configured.forEach(v -> typeByVariant.put(v.variantName(), v.instanceTypeAsString()));
            List<ProductionVariantSummary> running = new ArrayList<>(endpoint.productionVariants());
            running.addAll(endpoint.shadowProductionVariants());
            if (running.stream().anyMatch(v -> v.currentServerlessConfig() != null)) {
                continue;
            }
            List<Variant> variants = running.stream()
                    .filter(v -> n(v.currentInstanceCount()) > 0)
                    .map(v -> new Variant(v.variantName(), typeByVariant.get(v.variantName()), n(v.currentInstanceCount())))
                    .collect(Collectors.toList());
            if (!variants.isEmpty()) {
                candidates.add(new Candidate(s, variants));
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> invocations = new HashMap<>();
        for (Candidate c : candidates) {
            for (Variant v : c.variants()) {
                Map<String, String> dims = Map.of("EndpointName", c.summary().endpointName(), "VariantName", v.name());
                liveness.computeIfAbsent(c.summary().endpointName(), k -> new ArrayList<>())
                        .add(batch.add("/aws/sagemaker/Endpoints", "CPUUtilization", "Maximum", dims));
                invocations.computeIfAbsent(c.summary().endpointName(), k -> new ArrayList<>())
                        .add(batch.add("AWS/SageMaker", "Invocations", "Sum", dims));
            }
        }
        Map<String, List<Double>> data = batch.run(aws.getCloudWatchClient(account, region), start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (Candidate c : candidates) {
            String name = c.summary().endpointName();
            if (!allCovered(data, liveness.get(name), MIN_DAYS) || anyAbove(data, invocations.get(name), 0)) {
                continue;
            }
            MonthlyCost cost = new MonthlyCost();
            int instances = 0;
            for (Variant v : c.variants()) {
                cost.hourly(pricing.getListRate(AwsPriceQueries.sageMakerHosting(region, v.instanceType()),
                        "SageMaker hosting " + v.instanceType()), v.instances());
                instances += v.instances();
            }
            findings.add(finding(c.summary().endpointArn(), name, SAGEMAKER_ENDPOINT, region, cost,
                    "Idle SageMaker endpoint: no invocations in " + WINDOW_DAYS + " days (" + instances
                            + (instances == 1 ? " instance)" : " instances)")));
        }
        return findings;
    }

    // ── MSK ─────────────────────────────────────────────────────────────────────────

    /**
     * Provisioned clusters, active since before the window, whose brokers reported all window and on which
     * no client topic received or served a byte. Internal topics ({@code __consumer_offsets}, MSK's own
     * {@code __amazon_msk_canary}) carry traffic on every cluster and are not counted.
     */
    List<WastedResource> idleMskClusters(CloudAccount account, String region) {
        KafkaClient kafka = aws.getKafkaClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<software.amazon.awssdk.services.kafka.model.Cluster> clusters = new ArrayList<>();
        kafka.listClustersV2Paginator(r -> r.clusterTypeFilter("PROVISIONED")).clusterInfoList().forEach(c -> {
            if ("ACTIVE".equalsIgnoreCase(c.stateAsString()) && c.provisioned() != null
                    && olderThan(c.creationTime(), start)) {
                clusters.add(c);
            }
        });
        if (clusters.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> cpu = byDimension(listMetrics(cw, "AWS/Kafka", "CpuIdle"), "Cluster Name");
        Map<String, List<Metric>> traffic = byDimension(listMetrics(cw, "AWS/Kafka", "BytesInPerSec"), "Cluster Name");
        byDimension(listMetrics(cw, "AWS/Kafka", "BytesOutPerSec"), "Cluster Name")
                .forEach((k, v) -> traffic.computeIfAbsent(k, x -> new ArrayList<>()).addAll(v));

        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (var c : clusters) {
            liveness.put(c.clusterName(), cpu.getOrDefault(c.clusterName(), List.of()).stream()
                    .filter(m -> dimension(m, "Broker ID") != null)
                    .map(m -> batch.add(m, "Minimum")).collect(Collectors.toList()));
            activity.put(c.clusterName(), traffic.getOrDefault(c.clusterName(), List.of()).stream()
                    .filter(m -> {
                        String topic = dimension(m, "Topic");
                        return topic != null && !topic.startsWith("__");
                    })
                    .map(m -> batch.add(m, "Maximum")).collect(Collectors.toList()));
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (var c : clusters) {
            if (!anyCovered(data, liveness.get(c.clusterName()), MIN_DAYS)
                    || anyAbove(data, activity.get(c.clusterName()), 0)) {
                continue;
            }
            var p = c.provisioned();
            int brokers = n(p.numberOfBrokerNodes());
            String instanceType = p.brokerNodeGroupInfo() == null ? null : p.brokerNodeGroupInfo().instanceType();
            MonthlyCost cost = new MonthlyCost().hourly(pricing.getListRate(
                    AwsPriceQueries.mskBroker(region, instanceType), "MSK broker " + instanceType), brokers);
            boolean express = instanceType != null && instanceType.startsWith("express.");
            var ebs = p.brokerNodeGroupInfo() == null || p.brokerNodeGroupInfo().storageInfo() == null ? null
                    : p.brokerNodeGroupInfo().storageInfo().ebsStorageInfo();
            if (!express && ebs != null) {
                cost.monthly(pricing.getListRate(AwsPriceQueries.mskStorage(region), "MSK storage"),
                        (double) n(ebs.volumeSize()) * brokers);
                if (ebs.provisionedThroughput() != null && Boolean.TRUE.equals(ebs.provisionedThroughput().enabled())) {
                    cost.monthly(pricing.getListRate(AwsPriceQueries.mskProvisionedThroughput(region),
                            "MSK provisioned throughput"), (double) n(ebs.provisionedThroughput().volumeThroughput()) * brokers);
                }
            }
            String note = express ? "; Express storage is billed by the GB stored and not included"
                    : "TIERED".equalsIgnoreCase(p.storageModeAsString())
                    ? "; tiered storage is billed by the GB stored and not included" : "";
            findings.add(finding(c.clusterArn(), c.clusterName(), MSK_CLUSTER, region, cost,
                    "Idle MSK cluster: no bytes in or out on any topic in " + WINDOW_DAYS + " days (" + brokers
                            + " × " + instanceType + note + ")"));
        }
        return findings;
    }

    // ── DocumentDB and Neptune ──────────────────────────────────────────────────────

    /** Instance-based clusters, available since before the window, with no connection on any instance. */
    List<WastedResource> idleDocumentDbClusters(CloudAccount account, String region) {
        var docdb = aws.getDocDbClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<ClusterView> clusters = new ArrayList<>();
        docdb.describeDBClustersPaginator(r -> r.filters(f -> f.name("engine").values("docdb"))).dbClusters()
                .forEach(c -> {
                    if ("docdb".equalsIgnoreCase(c.engine()) && "available".equalsIgnoreCase(c.status())
                            && olderThan(c.clusterCreateTime(), start)) {
                        clusters.add(new ClusterView(c.dbClusterIdentifier(), c.storageType(),
                                c.dbClusterMembers().stream().map(m -> m.dbInstanceIdentifier()).collect(Collectors.toList())));
                    }
                });
        if (clusters.isEmpty()) {
            return List.of();
        }
        Map<String, String> classes = new HashMap<>();
        docdb.describeDBInstancesPaginator(r -> r.filters(f -> f.name("engine").values("docdb"))).dbInstances()
                .forEach(i -> classes.put(i.dbInstanceIdentifier(), i.dbInstanceClass()));
        return idleClusters(account, region, clusters, classes, start, end, false);
    }

    /** Instance-based clusters, available since before the window, whose instances served no request. */
    List<WastedResource> idleNeptuneClusters(CloudAccount account, String region) {
        var neptune = aws.getNeptuneClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<ClusterView> clusters = new ArrayList<>();
        neptune.describeDBClustersPaginator(r -> r.filters(f -> f.name("engine").values("neptune"))).dbClusters()
                .forEach(c -> {
                    if ("neptune".equalsIgnoreCase(c.engine()) && "available".equalsIgnoreCase(c.status())
                            && olderThan(c.clusterCreateTime(), start)) {
                        clusters.add(new ClusterView(c.dbClusterIdentifier(), c.storageType(),
                                c.dbClusterMembers().stream().map(m -> m.dbInstanceIdentifier()).collect(Collectors.toList())));
                    }
                });
        if (clusters.isEmpty()) {
            return List.of();
        }
        Map<String, String> classes = new HashMap<>();
        neptune.describeDBInstancesPaginator(r -> r.filters(f -> f.name("engine").values("neptune"))).dbInstances()
                .forEach(i -> classes.put(i.dbInstanceIdentifier(), i.dbInstanceClass()));
        return idleClusters(account, region, clusters, classes, start, end, true);
    }

    private record ClusterView(String id, String storageType, List<String> instances) { }

    /**
     * DocumentDB: {@code DatabaseConnections} (customer connections only) is a gauge every instance
     * reports. Neptune: {@code TotalRequestsPerSec} is published only when not zero, so each instance must
     * also show it ran all window ({@code CPUUtilization}).
     */
    private List<WastedResource> idleClusters(CloudAccount account, String region, List<ClusterView> clusters,
                                              Map<String, String> classes, Instant start, Instant end,
                                              boolean neptune) {
        String namespace = neptune ? "AWS/Neptune" : "AWS/DocDB";
        Batch batch = new Batch();
        Map<String, String> liveness = new HashMap<>();
        Map<String, String> activity = new HashMap<>();
        for (ClusterView c : clusters) {
            for (String instance : c.instances()) {
                Map<String, String> dims = Map.of("DBInstanceIdentifier", instance);
                if (neptune) {
                    liveness.put(instance, batch.add(namespace, "CPUUtilization", "Maximum", dims));
                    activity.put(instance, batch.add(namespace, "TotalRequestsPerSec", "Maximum", dims));
                } else {
                    String id = batch.add(namespace, "DatabaseConnections", "Maximum", dims);
                    liveness.put(instance, id);
                    activity.put(instance, id);
                }
            }
        }
        if (batch.isEmpty()) {
            return List.of();
        }
        Map<String, List<Double>> data = batch.run(aws.getCloudWatchClient(account, region), start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (ClusterView c : clusters) {
            if (c.instances().isEmpty()) {
                continue; // storage only: nothing billed by the hour
            }
            boolean idle = c.instances().stream().allMatch(i -> covered(data.get(liveness.get(i)), MIN_DAYS)
                    && !anyAbove(data.get(activity.get(i)), 0));
            if (!idle) {
                continue;
            }
            boolean ioOptimized = "iopt1".equalsIgnoreCase(c.storageType());
            MonthlyCost cost = new MonthlyCost();
            for (String instance : c.instances()) {
                String cls = classes.get(instance);
                Optional<PriceQuery> q = neptune ? AwsPriceQueries.neptuneInstance(region, cls, ioOptimized)
                        : AwsPriceQueries.docDbInstance(region, cls, ioOptimized);
                cost.hourly(pricing.getListRate(q, (neptune ? "Neptune " : "DocumentDB ") + cls), 1);
            }
            int n = c.instances().size();
            String what = n + (n == 1 ? " instance" : " instances");
            findings.add(finding(c.id(), c.id(), neptune ? NEPTUNE_CLUSTER : DOCUMENTDB_CLUSTER, region, cost,
                    neptune
                            ? "Idle Neptune cluster: no requests in " + WINDOW_DAYS + " days (" + what
                            + "; storage and I/O not included)"
                            : "Idle DocumentDB cluster: no connections in " + WINDOW_DAYS + " days (" + what
                            + "; storage and I/O not included)"));
        }
        return findings;
    }

    // ── MemoryDB ────────────────────────────────────────────────────────────────────

    /**
     * Clusters available for the whole 90 days, whose nodes reported all of it and ran no data command.
     * Connections are not the test: MemoryDB's own monitoring keeps a few open on every node.
     */
    List<WastedResource> idleMemoryDbClusters(CloudAccount account, String region) {
        MemoryDbClient memorydb = aws.getMemoryDbClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(MEMORYDB_WINDOW_DAYS, ChronoUnit.DAYS);
        List<software.amazon.awssdk.services.memorydb.model.Cluster> clusters = new ArrayList<>();
        memorydb.describeClustersPaginator(r -> r.showShardDetails(true)).clusters().forEach(c -> {
            Instant created = c.shards().stream().flatMap(s -> s.nodes().stream())
                    .map(nd -> nd.createTime()).filter(Objects::nonNull).min(Instant::compareTo).orElse(null);
            if ("available".equalsIgnoreCase(c.status()) && olderThan(created, start)) {
                clusters.add(c);
            }
        });
        if (clusters.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> connections = byDimension(listMetrics(cw, "AWS/MemoryDB", "CurrConnections"),
                "ClusterName");
        Map<String, List<Metric>> commands = new HashMap<>();
        for (String metric : MEMORYDB_COMMAND_METRICS) {
            byDimension(listMetrics(cw, "AWS/MemoryDB", metric), "ClusterName")
                    .forEach((k, v) -> commands.computeIfAbsent(k, x -> new ArrayList<>()).addAll(v));
        }
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (var c : clusters) {
            List<String> live = new ArrayList<>();
            List<String> act = new ArrayList<>();
            c.shards().stream().flatMap(s -> s.nodes().stream()).forEach(nd -> {
                Map<String, String> dims = Map.of("ClusterName", c.name(), "NodeName", nd.name());
                live.add(batch.add("AWS/MemoryDB", "CurrConnections", "Minimum", dims));
                MEMORYDB_COMMAND_METRICS.forEach(m -> act.add(batch.add("AWS/MemoryDB", m, "Maximum", dims)));
            });
            connections.getOrDefault(c.name(), List.of()).forEach(m -> live.add(batch.add(m, "Minimum")));
            commands.getOrDefault(c.name(), List.of()).forEach(m -> act.add(batch.add(m, "Maximum")));
            liveness.put(c.name(), live);
            activity.put(c.name(), act);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (var c : clusters) {
            if (!anyCovered(data, liveness.get(c.name()), MEMORYDB_MIN_DAYS)
                    || anyAbove(data, activity.get(c.name()), 0)) {
                continue;
            }
            int nodes = (int) c.shards().stream().mapToLong(s -> s.nodes().size()).sum();
            MonthlyCost cost = new MonthlyCost();
            if (notBlank(c.multiRegionClusterName())) {
                cost.unpriced(); // multi-Region nodes are their own product
            } else {
                cost.hourly(pricing.getListRate(AwsPriceQueries.memoryDbNode(region, c.nodeType(), c.engine()),
                        "MemoryDB " + c.engine() + " " + c.nodeType()), nodes);
            }
            findings.add(finding(c.arn(), c.name(), MEMORYDB_CLUSTER, region, cost,
                    "Idle MemoryDB cluster: no reads or writes in " + MEMORYDB_WINDOW_DAYS + " days (" + nodes
                            + " × " + c.nodeType() + "; data written is billed by the GB and not included)"));
        }
        return findings;
    }

    // ── EMR ─────────────────────────────────────────────────────────────────────────

    /**
     * Clusters waiting or running for more than a week that YARN reported idle every five minutes of every
     * one of the last seven days. Clusters running applications outside YARN are not judged. Their nodes
     * are left out of the EC2 checks, so the cost is counted once, here.
     */
    List<WastedResource> idleEmrClusters(CloudAccount account, String region) {
        EmrClient emr = aws.getEmrClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(EMR_IDLE_DAYS, ChronoUnit.DAYS);
        List<ClusterSummary> clusters = new ArrayList<>();
        emr.listClustersPaginator(r -> r.clusterStates(ClusterState.WAITING, ClusterState.RUNNING)).clusters()
                .forEach(c -> {
                    Instant created = c.status() == null || c.status().timeline() == null ? null
                            : c.status().timeline().creationDateTime();
                    if (olderThan(created, start)) {
                        clusters.add(c);
                    }
                });
        List<ClusterSummary> yarn = new ArrayList<>();
        for (ClusterSummary c : clusters) {
            var detail = emr.describeCluster(r -> r.clusterId(c.id())).cluster();
            boolean nonYarn = detail.applications().stream().map(a -> a.name() == null ? "" : a.name().toLowerCase(Locale.ROOT))
                    .anyMatch(NON_YARN_EMR_APPLICATIONS::contains);
            if (!nonYarn) {
                yarn.add(c);
            }
        }
        if (yarn.isEmpty()) {
            return List.of();
        }
        Batch batch = new Batch();
        Map<String, String> idle = new HashMap<>();
        yarn.forEach(c -> idle.put(c.id(), batch.add("AWS/ElasticMapReduce", "IsIdle", "Minimum",
                Map.of("JobFlowId", c.id()))));
        Map<String, List<Double>> data = batch.run(aws.getCloudWatchClient(account, region), start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (ClusterSummary c : yarn) {
            List<Double> series = data.get(idle.get(c.id()));
            if (!covered(series, EMR_IDLE_DAYS) || series.stream().anyMatch(v -> v < 1)) {
                continue;
            }
            MonthlyCost cost = new MonthlyCost();
            int[] count = {0};
            emr.listInstancesPaginator(r -> r.clusterId(c.id()).instanceStates(InstanceState.RUNNING)).instances()
                    .forEach(i -> {
                        count[0]++;
                        if ("SPOT".equalsIgnoreCase(i.marketAsString())) {
                            cost.unpriced(); // the Spot price varies by the hour
                            return;
                        }
                        cost.monthly(pricing.getEc2InstanceMonthlyPrice(i.instanceType(), region, "Linux/UNIX"), 1);
                        cost.hourly(pricing.getListRate(AwsPriceQueries.emrFee(region, i.instanceType()),
                                "EMR fee " + i.instanceType()), 1);
                    });
            if (count[0] == 0) {
                continue;
            }
            findings.add(finding(c.id(), c.name(), EMR_CLUSTER, region, cost,
                    "Idle EMR cluster: no YARN work in " + EMR_IDLE_DAYS + " days (" + count[0]
                            + (count[0] == 1 ? " instance" : " instances")
                            + " at EC2 + EMR rates; EBS volumes not included)"));
        }
        return findings;
    }

    // ── On-Demand Capacity Reservations ─────────────────────────────────────────────

    /**
     * Active reservations this account owns and pays for, older than 14 days, with capacity left unused on
     * every day of the last 14. AWS bills unused reserved capacity at the On-Demand rate.
     */
    List<WastedResource> unusedCapacityReservations(CloudAccount account, String region) {
        Ec2Client ec2 = aws.getEc2Client(account, region);
        Instant end = clock.get();
        Instant start = end.minus(RESERVATION_WINDOW_DAYS, ChronoUnit.DAYS);
        String self = account.getAwsAccountId();
        List<CapacityReservation> reservations = new ArrayList<>();
        ec2.describeCapacityReservationsPaginator(r -> r.filters(f -> f.name("state").values("active")))
                .capacityReservations().forEach(cr -> {
                    String type = cr.reservationTypeAsString();
                    boolean billedHere = cr.unusedReservationBillingOwnerId() == null
                            || cr.unusedReservationBillingOwnerId().equals(self);
                    if ("active".equalsIgnoreCase(cr.stateAsString()) && self.equals(cr.ownerId()) && billedHere
                            && (type == null || "default".equalsIgnoreCase(type))
                            && "default".equalsIgnoreCase(cr.tenancyAsString()) && cr.outpostArn() == null
                            && n(cr.availableInstanceCount()) > 0 && olderThan(cr.createDate(), start)) {
                        reservations.add(cr);
                    }
                });
        if (reservations.isEmpty()) {
            return List.of();
        }
        Batch batch = new Batch();
        Map<String, String> available = new HashMap<>();
        reservations.forEach(cr -> available.put(cr.capacityReservationId(), batch.add("AWS/EC2CapacityReservations",
                "AvailableInstanceCount", "Minimum", Map.of("CapacityReservationId", cr.capacityReservationId()))));
        Map<String, List<Double>> data = batch.run(aws.getCloudWatchClient(account, region), start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (CapacityReservation cr : reservations) {
            List<Double> series = data.get(available.get(cr.capacityReservationId()));
            if (!covered(series, RESERVATION_MIN_DAYS)) {
                continue;
            }
            double leastUnused = series.stream().mapToDouble(Double::doubleValue).min().orElse(0);
            int unused = (int) Math.floor(Math.min(leastUnused, n(cr.availableInstanceCount())));
            if (unused < 1) {
                continue;
            }
            String platform = cr.instancePlatformAsString();
            Optional<PricingService.Ec2PriceProduct> product = notBlank(platform)
                    ? PricingService.Ec2PriceProduct.fromPlatformDetails(platform) : Optional.empty();
            MonthlyCost cost = new MonthlyCost();
            if (product.isEmpty()) {
                cost.unpriced();
            } else {
                var p = product.get();
                cost.hourly(pricing.getListRate(AwsPriceQueries.ec2UnusedReservation(region, cr.instanceType(),
                        p.operatingSystem(), p.preInstalledSw(), p.licenseModel()),
                        "unused " + cr.instanceType() + " " + platform), unused);
            }
            findings.add(finding(cr.capacityReservationId(), cr.capacityReservationId(), CAPACITY_RESERVATION, region,
                    cost, "Unused capacity reservation: " + unused + " of " + n(cr.totalInstanceCount()) + " × "
                            + cr.instanceType() + " (" + platform + ") unused on every day of the last "
                            + RESERVATION_WINDOW_DAYS + ", billed at the On-Demand rate"));
        }
        return findings;
    }

    // ── Route 53 Resolver endpoints ─────────────────────────────────────────────────

    /**
     * Inbound and outbound endpoints, operational since before the window, whose interfaces reported all
     * window and that answered or forwarded no query on any day of it.
     */
    List<WastedResource> idleResolverEndpoints(CloudAccount account, String region) {
        Route53ResolverClient resolver = aws.getRoute53ResolverClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<ResolverEndpoint> endpoints = new ArrayList<>();
        resolver.listResolverEndpointsPaginator(r -> { }).resolverEndpoints().forEach(e -> {
            String direction = e.directionAsString();
            if ("OPERATIONAL".equalsIgnoreCase(e.statusAsString()) && !notBlank(e.outpostArn())
                    && ("INBOUND".equalsIgnoreCase(direction) || "OUTBOUND".equalsIgnoreCase(direction))
                    && olderThan(parseInstant(e.creationTime()), start)) {
                endpoints.add(e);
            }
        });
        if (endpoints.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> listed = byDimension(listMetrics(cw, "AWS/Route53Resolver", null), "EndpointId");
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (ResolverEndpoint e : endpoints) {
            Map<String, String> dims = Map.of("EndpointId", e.id());
            List<String> live = new ArrayList<>(List.of(batch.add("AWS/Route53Resolver", "EndpointHealthyENICount",
                    "Minimum", dims)));
            List<String> act = new ArrayList<>();
            for (String m : List.of("InboundQueryVolume", "OutboundQueryVolume", "OutboundQueryAggregateVolume")) {
                act.add(batch.add("AWS/Route53Resolver", m, "Sum", dims));
            }
            for (Metric m : listed.getOrDefault(e.id(), List.of())) {
                // InboundQueryVolume, OutboundQueryVolume, OutboundQueryAggregateVolume, per rule or not
                if (m.metricName().contains("Query") && m.metricName().endsWith("Volume")) {
                    act.add(batch.add(m, "Sum"));
                } else if ("EndpointHealthyENICount".equals(m.metricName())) {
                    live.add(batch.add(m, "Minimum"));
                }
            }
            liveness.put(e.id(), live);
            activity.put(e.id(), act);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (ResolverEndpoint e : endpoints) {
            if (!anyCovered(data, liveness.get(e.id()), MIN_DAYS) || anyAbove(data, activity.get(e.id()), 0)) {
                continue;
            }
            boolean doh = e.protocolsAsStrings().stream().anyMatch(p -> p != null && p.toUpperCase(Locale.ROOT).startsWith("DOH"));
            int interfaces = n(e.ipAddressCount());
            MonthlyCost cost = new MonthlyCost().hourly(pricing.getListRate(
                    AwsPriceQueries.route53ResolverEni(region, doh), "Resolver endpoint interface"), interfaces);
            findings.add(finding(e.id(), notBlank(e.name()) ? e.name() : e.id(), RESOLVER_ENDPOINT, region, cost,
                    "Idle Route 53 Resolver " + e.directionAsString().toLowerCase(Locale.ROOT) + " endpoint: no queries in "
                            + WINDOW_DAYS + " days (" + interfaces + (interfaces == 1 ? " IP address)" : " IP addresses)")));
        }
        return findings;
    }

    // ── Network Firewall ────────────────────────────────────────────────────────────

    /**
     * Firewalls whose endpoints have existed since before the window and that received no packet in it.
     * {@code ReceivedPackets} is published only when packets arrive. A firewall has no creation time, so
     * its age is its endpoints' (or its Transit Gateway attachment's); one whose age cannot be read is not
     * judged.
     *
     * <p>AWS waives one NAT gateway hour for each firewall endpoint hour in the region, so deleting a
     * firewall can start NAT gateway hours billing again; that is taken off the saving.
     */
    List<WastedResource> idleNetworkFirewalls(CloudAccount account, String region) {
        NetworkFirewallClient nfw = aws.getNetworkFirewallClient(account, region);
        List<FirewallMetadata> listed = new ArrayList<>();
        nfw.listFirewallsPaginator(r -> { }).firewalls().forEach(listed::add);
        if (listed.isEmpty()) {
            return List.of();
        }
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        Ec2Client ec2 = aws.getEc2Client(account, region);
        record Firewall(DescribeFirewallResponse d, int endpoints, List<String> zones) { }
        List<Firewall> candidates = new ArrayList<>();
        int allEndpoints = 0;
        for (FirewallMetadata meta : listed) {
            DescribeFirewallResponse d = nfw.describeFirewall(r -> r.firewallArn(meta.firewallArn()));
            if (d.firewall() == null || d.firewallStatus() == null) {
                continue;
            }
            List<String> endpointIds = new ArrayList<>();
            List<String> zones = new ArrayList<>();
            d.firewallStatus().syncStates().forEach((zone, sync) -> {
                if (sync.attachment() != null && notBlank(sync.attachment().endpointId())) {
                    endpointIds.add(sync.attachment().endpointId());
                    zones.add(zone);
                }
            });
            int endpoints = !endpointIds.isEmpty() ? endpointIds.size()
                    : notBlank(d.firewall().transitGatewayId()) ? d.firewall().availabilityZoneMappings().size()
                    : d.firewall().subnetMappings().size();
            allEndpoints += endpoints;
            if (!"READY".equalsIgnoreCase(d.firewallStatus().statusAsString()) || endpoints == 0) {
                continue;
            }
            Instant created = firewallCreated(ec2, d, endpointIds);
            if (olderThan(created, start)) {
                if (zones.isEmpty()) {
                    d.firewall().availabilityZoneMappings().forEach(z -> zones.add(z.availabilityZone()));
                }
                candidates.add(new Firewall(d, endpoints, zones));
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> packets = byDimension(listMetrics(cw, "AWS/NetworkFirewall", "ReceivedPackets"),
                "FirewallName");
        Batch batch = new Batch();
        Map<String, List<String>> activity = new HashMap<>();
        for (Firewall f : candidates) {
            String name = f.d().firewall().firewallName();
            List<String> ids = new ArrayList<>();
            for (String zone : f.zones()) {
                ids.add(batch.add("AWS/NetworkFirewall", "ReceivedPackets", "Sum",
                        Map.of("AvailabilityZone", zone, "FirewallName", name)));
                for (String engine : List.of("Stateless", "Stateful")) {
                    ids.add(batch.add("AWS/NetworkFirewall", "ReceivedPackets", "Sum",
                            Map.of("AvailabilityZone", zone, "Engine", engine, "FirewallName", name)));
                }
            }
            packets.getOrDefault(name, List.of()).forEach(m -> ids.add(batch.add(m, "Sum")));
            activity.put(name, ids);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        Integer natGateways = null;
        for (Firewall f : candidates) {
            var fw = f.d().firewall();
            if (anyAbove(data, activity.get(fw.firewallName()), 0)) {
                continue;
            }
            MonthlyCost cost = new MonthlyCost().hourly(pricing.getListRate(
                    AwsPriceQueries.networkFirewallEndpoint(region), "Network Firewall endpoint"), f.endpoints());
            Boolean tls = inspectsTls(nfw, fw.firewallPolicyArn());
            if (tls == null) {
                cost.unpriced();
            } else if (tls) {
                cost.hourly(pricing.getListRate(AwsPriceQueries.networkFirewallAdvancedInspection(region),
                        "Network Firewall TLS inspection"), f.endpoints());
            }
            if (natGateways == null) {
                natGateways = availableNatGateways(ec2);
            }
            int natHoursBack = natGateways < 0 ? -1
                    : Math.min(natGateways, allEndpoints) - Math.min(natGateways, allEndpoints - f.endpoints());
            String natNote = "";
            if (natHoursBack < 0) {
                cost.unpriced();
            } else if (natHoursBack > 0) {
                double natRate = pricing.getNatGatewayHourlyPrice(region);
                if (!PricingService.isPriceAvailable(natRate)) {
                    cost.unpriced();
                } else {
                    cost.less(natRate * natHoursBack * PricingService.hoursPerMonth());
                    natNote = ", less " + natHoursBack + " NAT gateway" + (natHoursBack == 1 ? "" : "s")
                            + " AWS stops waiving";
                }
            }
            findings.add(finding(fw.firewallArn(), fw.firewallName(), NETWORK_FIREWALL, region, cost,
                    "Idle Network Firewall: no packets in " + WINDOW_DAYS + " days (" + f.endpoints()
                            + (f.endpoints() == 1 ? " endpoint" : " endpoints") + (Boolean.TRUE.equals(tls)
                            ? " with TLS inspection" : "") + natNote + ")"));
        }
        return findings;
    }

    /** The oldest of the firewall's endpoints, else its Transit Gateway attachment; null when unreadable. */
    private Instant firewallCreated(Ec2Client ec2, DescribeFirewallResponse d, List<String> endpointIds) {
        try {
            if (!endpointIds.isEmpty()) {
                return ec2.describeVpcEndpoints(r -> r.vpcEndpointIds(endpointIds)).vpcEndpoints().stream()
                        .map(VpcEndpoint::creationTimestamp).filter(Objects::nonNull).min(Instant::compareTo)
                        .orElse(null);
            }
            var tgw = d.firewallStatus().transitGatewayAttachmentSyncState();
            if (tgw != null && notBlank(tgw.attachmentId())) {
                return ec2.describeTransitGatewayAttachments(r -> r.transitGatewayAttachmentIds(tgw.attachmentId()))
                        .transitGatewayAttachments().stream().map(TransitGatewayAttachment::creationTime)
                        .filter(Objects::nonNull).min(Instant::compareTo).orElse(null);
            }
        } catch (RuntimeException e) {
            logger.info("[Waste] Age of firewall {} unreadable; not judged: {}", d.firewall().firewallName(), e.toString());
        }
        return null;
    }

    /** Whether the firewall's policy decrypts TLS (billed per endpoint hour); null when unreadable. */
    private Boolean inspectsTls(NetworkFirewallClient nfw, String policyArn) {
        if (!notBlank(policyArn)) {
            return false;
        }
        try {
            var policy = nfw.describeFirewallPolicy(r -> r.firewallPolicyArn(policyArn)).firewallPolicy();
            return policy != null && notBlank(policy.tlsInspectionConfigurationArn());
        } catch (RuntimeException e) {
            logger.info("[Waste] Firewall policy {} unreadable; firewall reported unpriced: {}", policyArn, e.toString());
            return null;
        }
    }

    /** NAT gateways available in the region, or -1 when they cannot be listed. */
    private int availableNatGateways(Ec2Client ec2) {
        try {
            return (int) ec2.describeNatGatewaysPaginator(r -> r.filter(f -> f.name("state").values("available")))
                    .natGateways().stream().count();
        } catch (RuntimeException e) {
            logger.info("[Waste] NAT gateways unreadable; idle firewalls reported unpriced: {}", e.toString());
            return -1;
        }
    }

    // ── Classic Load Balancers ──────────────────────────────────────────────────────

    /**
     * Classic Load Balancers older than the window that served nothing in it: none registered and none
     * healthy, or instances registered but never healthy, or reporting all window with no request and no
     * byte. Those a controller owns (Kubernetes, CloudFormation, Elastic Beanstalk) are left alone, as for
     * the other load balancers.
     */
    List<WastedResource> idleClassicLoadBalancers(CloudAccount account, String region) {
        ElasticLoadBalancingClient elb = aws.getElbClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<LoadBalancerDescription> lbs = new ArrayList<>();
        elb.describeLoadBalancersPaginator(r -> { }).loadBalancerDescriptions().forEach(lb -> {
            if (olderThan(lb.createdTime(), start)) {
                lbs.add(lb);
            }
        });
        if (lbs.isEmpty()) {
            return List.of();
        }
        Set<String> owned = controllerOwnedClassicLoadBalancers(elb, lbs);
        lbs.removeIf(lb -> owned.contains(lb.loadBalancerName()));
        if (lbs.isEmpty()) {
            return List.of();
        }
        Batch batch = new Batch();
        Map<String, String[]> ids = new HashMap<>();
        for (LoadBalancerDescription lb : lbs) {
            Map<String, String> dims = Map.of("LoadBalancerName", lb.loadBalancerName());
            ids.put(lb.loadBalancerName(), new String[]{
                    batch.add("AWS/ELB", "HealthyHostCount", "Maximum", dims),
                    batch.add("AWS/ELB", "UnHealthyHostCount", "Maximum", dims),
                    batch.add("AWS/ELB", "RequestCount", "Sum", dims),
                    batch.add("AWS/ELB", "EstimatedProcessedBytes", "Sum", dims)});
        }
        Map<String, List<Double>> data = batch.run(aws.getCloudWatchClient(account, region), start, end);

        List<WastedResource> findings = new ArrayList<>();
        double rate = Double.NaN;
        for (LoadBalancerDescription lb : lbs) {
            String[] q = ids.get(lb.loadBalancerName());
            List<Double> healthy = data.get(q[0]);
            List<Double> unhealthy = data.get(q[1]);
            boolean noTraffic = !anyAbove(data.get(q[2]), 0) && !anyAbove(data.get(q[3]), 0);
            String reason;
            if (lb.instances().isEmpty()) {
                if (anyAbove(healthy, 0) || !noTraffic) {
                    continue;
                }
                reason = "no instances registered and none healthy or serving in " + WINDOW_DAYS + " days";
            } else if (covered(healthy, MIN_DAYS) && !anyAbove(healthy, 0)) {
                reason = "no healthy instance in " + WINDOW_DAYS + " days";
            } else if ((covered(healthy, MIN_DAYS) || covered(unhealthy, MIN_DAYS)) && noTraffic) {
                reason = "no requests or bytes in " + WINDOW_DAYS + " days";
            } else {
                continue;
            }
            if (Double.isNaN(rate)) {
                rate = pricing.getElbHourlyPrice(region, "classic");
            }
            findings.add(finding(lb.loadBalancerName(), lb.loadBalancerName(), CLASSIC_LOAD_BALANCER, region,
                    new MonthlyCost().hourly(rate, 1), "Idle Classic Load Balancer: " + reason));
        }
        return findings;
    }

    /** Names of the load balancers a controller owns; DescribeTags takes 20 names a call. Fails open. */
    private Set<String> controllerOwnedClassicLoadBalancers(ElasticLoadBalancingClient elb,
                                                            List<LoadBalancerDescription> lbs) {
        Set<String> owned = new java.util.HashSet<>();
        List<String> names = lbs.stream().map(LoadBalancerDescription::loadBalancerName).collect(Collectors.toList());
        for (int i = 0; i < names.size(); i += 20) {
            List<String> chunk = names.subList(i, Math.min(i + 20, names.size()));
            try {
                elb.describeTags(r -> r.loadBalancerNames(chunk)).tagDescriptions().forEach(d -> {
                    if (d.tags().stream().anyMatch(t -> OptimizationService.isControllerOwnedTagKey(t.key()))) {
                        owned.add(d.loadBalancerName());
                    }
                });
            } catch (RuntimeException e) {
                logger.debug("[Waste] Classic Load Balancer tags unreadable for {} names: {}", chunk.size(), e.toString());
            }
        }
        return owned;
    }

    // ── Interface VPC endpoints ─────────────────────────────────────────────────────

    /**
     * Interface endpoints this account created (not ones a service manages), available since before the
     * window, through which no byte passed in it. PrivateLink publishes {@code BytesProcessed} only on days
     * with traffic. Gateway endpoints (S3, DynamoDB) are free and not listed.
     */
    List<WastedResource> idleInterfaceVpcEndpoints(CloudAccount account, String region) {
        Ec2Client ec2 = aws.getEc2Client(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        String self = account.getAwsAccountId();
        List<VpcEndpoint> endpoints = new ArrayList<>();
        ec2.describeVpcEndpointsPaginator(r -> r.filters(f -> f.name("vpc-endpoint-type").values("Interface"),
                f -> f.name("vpc-endpoint-state").values("available"))).vpcEndpoints().forEach(e -> {
            if ("Interface".equalsIgnoreCase(e.vpcEndpointTypeAsString()) && "available".equalsIgnoreCase(e.stateAsString())
                    && !Boolean.TRUE.equals(e.requesterManaged()) && (e.ownerId() == null || self.equals(e.ownerId()))
                    && olderThan(e.creationTimestamp(), start)) {
                endpoints.add(e);
            }
        });
        if (endpoints.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> listed = byDimension(listMetrics(cw, "AWS/PrivateLinkEndpoints", "BytesProcessed"),
                "VPC Endpoint Id");
        Batch batch = new Batch();
        Map<String, List<String>> activity = new HashMap<>();
        for (VpcEndpoint e : endpoints) {
            List<String> ids = new ArrayList<>();
            ids.add(batch.add("AWS/PrivateLinkEndpoints", "BytesProcessed", "Sum", Map.of("Endpoint Type", "Interface",
                    "Service Name", e.serviceName(), "VPC Endpoint Id", e.vpcEndpointId(), "VPC Id", e.vpcId())));
            listed.getOrDefault(e.vpcEndpointId(), List.of()).forEach(m -> ids.add(batch.add(m, "Sum")));
            activity.put(e.vpcEndpointId(), ids);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        double rate = Double.NaN;
        for (VpcEndpoint e : endpoints) {
            if (anyAbove(data, activity.get(e.vpcEndpointId()), 0)) {
                continue;
            }
            int interfaces = !e.networkInterfaceIds().isEmpty() ? e.networkInterfaceIds().size() : e.subnetIds().size();
            if (interfaces == 0) {
                continue;
            }
            if (Double.isNaN(rate)) {
                rate = pricing.getListRate(AwsPriceQueries.vpcInterfaceEndpoint(region), "interface VPC endpoint");
            }
            findings.add(finding(e.vpcEndpointId(), nameTag(e.tags(), e.serviceName()), VPC_ENDPOINT, region,
                    new MonthlyCost().hourly(rate, interfaces),
                    "Idle interface VPC endpoint for " + e.serviceName() + ": no traffic in " + WINDOW_DAYS + " days ("
                            + interfaces + (interfaces == 1 ? " Availability Zone)" : " Availability Zones)")));
        }
        return findings;
    }

    // ── Transit Gateway attachments ─────────────────────────────────────────────────

    /**
     * VPC attachments of this account's VPCs (the VPC's owner pays for the attachment), available since
     * before the window, that reported all of it with no byte in either direction.
     */
    List<WastedResource> idleTransitGatewayAttachments(CloudAccount account, String region) {
        Ec2Client ec2 = aws.getEc2Client(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        String self = account.getAwsAccountId();
        List<TransitGatewayAttachment> attachments = new ArrayList<>();
        ec2.describeTransitGatewayAttachmentsPaginator(r -> r.filters(f -> f.name("resource-type").values("vpc"),
                f -> f.name("state").values("available"))).transitGatewayAttachments().forEach(a -> {
            if ("vpc".equalsIgnoreCase(a.resourceTypeAsString()) && "available".equalsIgnoreCase(a.stateAsString())
                    && self.equals(a.resourceOwnerId()) && olderThan(a.creationTime(), start)) {
                attachments.add(a);
            }
        });
        if (attachments.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> bytesIn = byDimension(listMetrics(cw, "AWS/TransitGateway", "BytesIn"),
                "TransitGatewayAttachment");
        Map<String, List<Metric>> bytesOut = byDimension(listMetrics(cw, "AWS/TransitGateway", "BytesOut"),
                "TransitGatewayAttachment");
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (TransitGatewayAttachment a : attachments) {
            String id = a.transitGatewayAttachmentId();
            List<String> in = bytesIn.getOrDefault(id, List.of()).stream().map(m -> batch.add(m, "Sum"))
                    .collect(Collectors.toList());
            List<String> all = new ArrayList<>(in);
            bytesOut.getOrDefault(id, List.of()).forEach(m -> all.add(batch.add(m, "Sum")));
            liveness.put(id, in);
            activity.put(id, all);
        }
        if (batch.isEmpty()) {
            return List.of();
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        double rate = Double.NaN;
        for (TransitGatewayAttachment a : attachments) {
            String id = a.transitGatewayAttachmentId();
            if (!anyCovered(data, liveness.get(id), MIN_DAYS) || anyAbove(data, activity.get(id), 0)) {
                continue;
            }
            if (Double.isNaN(rate)) {
                rate = pricing.getListRate(AwsPriceQueries.transitGatewayVpcAttachment(region),
                        "Transit Gateway VPC attachment");
            }
            findings.add(finding(id, nameTag(a.tags(), id), TRANSIT_GATEWAY_ATTACHMENT, region,
                    new MonthlyCost().hourly(rate, 1), "Idle Transit Gateway attachment of " + a.resourceId()
                            + ": no bytes in or out in " + WINDOW_DAYS + " days"));
        }
        return findings;
    }

    // ── shared ──────────────────────────────────────────────────────────────────────

    static WastedResource finding(String id, String name, String type, String region, MonthlyCost cost,
                                          String reason) {
        double monthly = cost.value();
        return OptimizationService.wasteWithRate(id, name, type, region, monthly, monthly, reason).advisory();
    }

    /**
     * Monthly cost of a finding: the sum of its billed parts, or unpriced when any of them has no price.
     */
    static final class MonthlyCost {
        private double total;
        private boolean unpriced;

        /** {@code quantity} units billed {@code rate} an hour all month. */
        MonthlyCost hourly(double rate, double quantity) {
            if (quantity <= 0) {
                return this;
            }
            if (!PricingService.isPriceAvailable(rate)) {
                unpriced = true;
                return this;
            }
            total += rate * quantity * PricingService.hoursPerMonth();
            return this;
        }

        /** {@code quantity} units billed {@code rate} a month (GB-month, IOPS-month, an instance-month). */
        MonthlyCost monthly(double rate, double quantity) {
            if (quantity <= 0) {
                return this;
            }
            if (!PricingService.isPriceAvailable(rate)) {
                unpriced = true;
                return this;
            }
            total += rate * quantity;
            return this;
        }

        MonthlyCost less(double amount) {
            total -= amount;
            return this;
        }

        MonthlyCost unpriced() {
            unpriced = true;
            return this;
        }

        /** The monthly figure, or {@link PricingService#PRICE_UNAVAILABLE}. */
        double value() {
            return unpriced || !(total > 0) ? PricingService.PRICE_UNAVAILABLE : total;
        }
    }

    /** Daily CloudWatch series for one scan; the same series asked twice is fetched once. */
    static final class Batch {
        private final List<MetricDataQuery> queries = new ArrayList<>();
        private final Map<String, String> idByKey = new HashMap<>();

        String add(String namespace, String metricName, String stat, Map<String, String> dimensions) {
            List<Dimension> dims = new TreeMap<>(dimensions).entrySet().stream()
                    .map(e -> Dimension.builder().name(e.getKey()).value(e.getValue()).build())
                    .collect(Collectors.toList());
            return add(Metric.builder().namespace(namespace).metricName(metricName).dimensions(dims).build(), stat);
        }

        String add(Metric metric, String stat) {
            String key = metric.namespace() + "|" + metric.metricName() + "|" + stat + "|"
                    + new TreeMap<>(metric.dimensions().stream()
                    .collect(Collectors.toMap(Dimension::name, Dimension::value, (a, b) -> a)));
            return idByKey.computeIfAbsent(key, k -> {
                String id = "m" + queries.size();
                queries.add(MetricDataQuery.builder().id(id)
                        .metricStat(MetricStat.builder().metric(metric).period(DAY_SECONDS).stat(stat).build())
                        .returnData(true).build());
                return id;
            });
        }

        boolean isEmpty() {
            return queries.isEmpty();
        }

        Map<String, List<Double>> run(CloudWatchClient cw, Instant start, Instant end) {
            return queries.isEmpty() ? Map.of() : OptimizationService.batchGetMetrics(cw, queries, start, end);
        }

        /**
         * The UTC days on which each series has a data point, for when coverage is the union of several
         * series (a WorkSpace reports {@code Available} on some days and {@code Stopped} on others).
         */
        Map<String, Set<java.time.LocalDate>> runDays(CloudWatchClient cw, Instant start, Instant end) {
            Map<String, Set<java.time.LocalDate>> out = new HashMap<>();
            for (int i = 0; i < queries.size(); i += 500) {
                List<MetricDataQuery> chunk = queries.subList(i, Math.min(i + 500, queries.size()));
                String token = null;
                int pages = 0;
                do {
                    var response = cw.getMetricData(software.amazon.awssdk.services.cloudwatch.model.GetMetricDataRequest
                            .builder().startTime(start).endTime(end).metricDataQueries(chunk).nextToken(token).build());
                    response.metricDataResults().forEach(r -> {
                        Set<java.time.LocalDate> days = out.computeIfAbsent(r.id(), k -> new java.util.HashSet<>());
                        r.timestamps().forEach(t -> days.add(java.time.LocalDate.ofInstant(t, java.time.ZoneOffset.UTC)));
                    });
                    token = response.nextToken();
                } while (notBlank(token) && ++pages < 20);
            }
            return out;
        }
    }

    /** Every series of {@code metricName} (all names when null) in the namespace with recent data. */
    static List<Metric> listMetrics(CloudWatchClient cw, String namespace, String metricName) {
        ListMetricsRequest.Builder request = ListMetricsRequest.builder().namespace(namespace);
        if (metricName != null) {
            request.metricName(metricName);
        }
        List<Metric> out = new ArrayList<>();
        cw.listMetricsPaginator(request.build()).metrics().forEach(out::add);
        return out;
    }

    static Map<String, List<Metric>> byDimension(Collection<Metric> metrics, String dimension) {
        Map<String, List<Metric>> out = new LinkedHashMap<>();
        for (Metric m : metrics) {
            String value = dimension(m, dimension);
            if (value != null) {
                out.computeIfAbsent(value, k -> new ArrayList<>()).add(m);
            }
        }
        return out;
    }

    static String dimension(Metric m, String name) {
        return m.dimensions().stream().filter(d -> name.equals(d.name())).map(Dimension::value).findFirst().orElse(null);
    }

    static boolean covered(List<Double> daily, int minDays) {
        return daily != null && daily.size() >= minDays;
    }

    static boolean anyCovered(Map<String, List<Double>> data, List<String> ids, int minDays) {
        return ids != null && ids.stream().anyMatch(id -> covered(data.get(id), minDays));
    }

    static boolean allCovered(Map<String, List<Double>> data, List<String> ids, int minDays) {
        return ids != null && !ids.isEmpty() && ids.stream().allMatch(id -> covered(data.get(id), minDays));
    }

    static boolean anyAbove(List<Double> values, double threshold) {
        return values != null && values.stream().anyMatch(v -> v != null && v > threshold);
    }

    static boolean anyAbove(Map<String, List<Double>> data, List<String> ids, double threshold) {
        return ids != null && ids.stream().anyMatch(id -> anyAbove(data.get(id), threshold));
    }

    static boolean olderThan(Instant created, Instant start) {
        return created != null && created.isBefore(start);
    }

    /** Resolver's creation time is an ISO-8601 string; null when absent or unreadable. */
    static Instant parseInstant(String value) {
        if (!notBlank(value)) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static String nameTag(List<software.amazon.awssdk.services.ec2.model.Tag> tags, String fallback) {
        return tags.stream().filter(t -> "Name".equals(t.key()) && notBlank(t.value()))
                .map(software.amazon.awssdk.services.ec2.model.Tag::value).findFirst().orElse(fallback);
    }

    static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    static int n(Integer value) {
        return value == null ? 0 : value;
    }
}
