package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.dto.DashboardData.WastedResource;
import com.xammer.cloud.service.pricing.AwsPriceCatalog;
import com.xammer.cloud.service.pricing.FixturePriceListSource;
import com.xammer.cloud.service.pricing.InMemoryPriceCatalogStore;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.GetMetricDataRequest;
import software.amazon.awssdk.services.cloudwatch.model.GetMetricDataResponse;
import software.amazon.awssdk.services.cloudwatch.model.ListMetricsRequest;
import software.amazon.awssdk.services.cloudwatch.model.ListMetricsResponse;
import software.amazon.awssdk.services.cloudwatch.model.Metric;
import software.amazon.awssdk.services.cloudwatch.model.MetricDataQuery;
import software.amazon.awssdk.services.cloudwatch.model.MetricDataResult;
import software.amazon.awssdk.services.docdb.DocDbClient;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.elasticloadbalancing.ElasticLoadBalancingClient;
import software.amazon.awssdk.services.emr.EmrClient;
import software.amazon.awssdk.services.kafka.KafkaClient;
import software.amazon.awssdk.services.memorydb.MemoryDbClient;
import software.amazon.awssdk.services.neptune.NeptuneClient;
import software.amazon.awssdk.services.networkfirewall.NetworkFirewallClient;
import software.amazon.awssdk.services.opensearch.OpenSearchClient;
import software.amazon.awssdk.services.redshift.RedshiftClient;
import software.amazon.awssdk.services.route53resolver.Route53ResolverClient;
import software.amazon.awssdk.services.sagemaker.SageMakerClient;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link ManagedServiceWasteChecks} against SDK clients answering like AWS, CloudWatch series laid out day
 * by day, and the real price catalog over the Price List's answers recorded in Mumbai on 2026-12-29 (the
 * rates are in {@code AwsPriceQueriesLiveDataTest}). The clients run their real paginators; only the AWS
 * operations underneath are stubbed.
 *
 * <p>Each check is shown to report an idle resource at its Mumbai price, and not to report one that had
 * traffic, one whose gauge has gaps, one younger than the window, or the kinds it leaves alone.
 */
class ManagedServiceWasteChecksTest {

    private static final String ACCOUNT_ID = "111122223333";
    private static final String REGION = "ap-south-1";
    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final Instant OLD = NOW.minus(200, ChronoUnit.DAYS);
    private static final Instant RECENT = NOW.minus(10, ChronoUnit.DAYS);
    private static final double HOURS = 730;

    private static FixturePriceListSource fixtures;

    private final AwsClientProvider aws = mock(AwsClientProvider.class);
    private final FakeCloudWatch cw = new FakeCloudWatch();
    private CloudAccount account;
    private ManagedServiceWasteChecks checks;

    @BeforeAll
    static void load() {
        fixtures = new FixturePriceListSource();
    }

    @BeforeEach
    void setUp() {
        account = new CloudAccount();
        account.setAwsAccountId(ACCOUNT_ID);
        when(aws.getCloudWatchClient(any(), anyString())).thenReturn(cw.client);
        AwsPriceCatalog catalog = new AwsPriceCatalog(new InMemoryPriceCatalogStore(), fixtures,
                AwsPriceCatalog.Settings.defaults(), Clock.systemUTC());
        PricingService pricing = new PricingService(catalog, mock(AwsClientProvider.class), mock(CostMockService.class));
        checks = new ManagedServiceWasteChecks(aws, pricing, () -> NOW);
    }

    private static <T> T client(Class<T> type) {
        return mock(type, CALLS_REAL_METHODS);
    }

    private static double[] days(int n, double value) {
        double[] out = new double[n];
        Arrays.fill(out, value);
        return out;
    }

    /** {@code n} daily points, all {@code value} but the last, which is {@code last}. */
    private static double[] daysEndingWith(int n, double value, double last) {
        double[] out = days(n, value);
        out[n - 1] = last;
        return out;
    }

    private static void assertPriced(WastedResource r, String type, double monthly) {
        assertThat(r.getResourceType()).isEqualTo(type);
        assertThat(r.isSavingsUnknown()).as("priced").isFalse();
        assertThat(r.getMonthlySavings()).isCloseTo(monthly, within(1e-6));
        assertThat(r.isAdvisoryOnly()).as("recommendation only").isTrue();
        assertThat(r.getRegion()).isEqualTo(REGION);
    }

    private static void assertUnpriced(WastedResource r) {
        assertThat(r.isSavingsUnknown()).isTrue();
        assertThat(r.getMonthlySavings()).isZero();
        assertThat(r.getReason()).contains("could not be priced");
        assertThat(r.isAdvisoryOnly()).isTrue();
    }

    @Test
    @DisplayName("every type these checks report is a recommendation only, so the delete endpoint refuses it")
    void typesAreRecommendationOnly() {
        assertThat(DashboardData.WastedResource.RECOMMENDATION_ONLY_TYPES)
                .containsAll(ManagedServiceWasteChecks.RESOURCE_TYPES);
        assertThat(ManagedServiceWasteChecks.RESOURCE_TYPES).hasSize(14);
    }

    @Test
    @DisplayName("the RDS check leaves DocumentDB and Neptune to their own checks; EMR nodes are left out of EC2's")
    void exclusionsFromOlderChecks() {
        assertThat(ManagedServiceWasteChecks.isDocDbOrNeptuneEngine("docdb")).isTrue();
        assertThat(ManagedServiceWasteChecks.isDocDbOrNeptuneEngine("Neptune")).isTrue();
        assertThat(ManagedServiceWasteChecks.isDocDbOrNeptuneEngine("aurora-postgresql")).isFalse();
        assertThat(ManagedServiceWasteChecks.isDocDbOrNeptuneEngine(null)).isFalse();

        var emrNode = software.amazon.awssdk.services.ec2.model.Instance.builder().instanceId("i-1")
                .tags(software.amazon.awssdk.services.ec2.model.Tag.builder()
                        .key("aws:elasticmapreduce:job-flow-id").value("j-1").build()).build();
        var plain = software.amazon.awssdk.services.ec2.model.Instance.builder().instanceId("i-2")
                .tags(software.amazon.awssdk.services.ec2.model.Tag.builder().key("Name").value("web").build()).build();
        assertThat(OptimizationService.isEmrNode(emrNode)).isTrue();
        assertThat(OptimizationService.isEmrNode(plain)).isFalse();
        assertThat(OptimizationService.isEmrNode(
                software.amazon.awssdk.services.ec2.model.Instance.builder().instanceId("i-3").build())).isFalse();
    }

    @Test
    @DisplayName("a host that does not resolve where the SDK lists no endpoint is a service not offered; anything else is a failure")
    void notOfferedInRegion() {
        String memoryDb = software.amazon.awssdk.services.memorydb.MemoryDbClient.SERVICE_METADATA_ID;
        // MemoryDB has no endpoint in Hyderabad (seen live: the host does not resolve; the SDK leaves it out).
        assertThat(ManagedServiceWasteChecks.notOfferedInRegion(noHost("memory-db.ap-south-2.amazonaws.com"),
                memoryDb, "ap-south-2")).isTrue();
        // Mumbai is listed: a host that does not resolve there is a DNS fault, which must show as a failure.
        assertThat(ManagedServiceWasteChecks.notOfferedInRegion(noHost("memory-db.ap-south-1.amazonaws.com"),
                memoryDb, "ap-south-1")).isFalse();
        // Redshift is listed in Hyderabad.
        assertThat(ManagedServiceWasteChecks.notOfferedInRegion(noHost("redshift.ap-south-2.amazonaws.com"),
                software.amazon.awssdk.services.redshift.RedshiftClient.SERVICE_METADATA_ID, "ap-south-2")).isFalse();
        // No region list to go by: fail closed.
        assertThat(ManagedServiceWasteChecks.notOfferedInRegion(noHost("x.ap-south-2.amazonaws.com"),
                "no-such-service", "ap-south-2")).isFalse();
        // Not a host that does not resolve.
        assertThat(ManagedServiceWasteChecks.notOfferedInRegion(
                software.amazon.awssdk.core.exception.SdkClientException.create("Unable to load credentials"),
                memoryDb, "ap-south-2")).isFalse();
        assertThat(ManagedServiceWasteChecks.notOfferedInRegion(new java.net.SocketTimeoutException("read timed out"),
                memoryDb, "ap-south-2")).isFalse();
    }

    private static software.amazon.awssdk.core.exception.SdkClientException noHost(String host) {
        return software.amazon.awssdk.core.exception.SdkClientException.create(
                "Unable to execute HTTP request: " + host, new java.net.UnknownHostException(host));
    }

    // ── Redshift ────────────────────────────────────────────────────────────────────

    @Nested
    class Redshift {
        private final RedshiftClient redshift = client(RedshiftClient.class);

        @BeforeEach
        void wire() {
            when(aws.getRedshiftClient(any(), anyString())).thenReturn(redshift);
            doReturn(software.amazon.awssdk.services.redshift.model.DescribeDataSharesForProducerResponse.builder().build())
                    .when(redshift).describeDataSharesForProducer(
                            any(software.amazon.awssdk.services.redshift.model.DescribeDataSharesForProducerRequest.class));
        }

        private void clusters(software.amazon.awssdk.services.redshift.model.Cluster... clusters) {
            doReturn(software.amazon.awssdk.services.redshift.model.DescribeClustersResponse.builder().clusters(clusters).build())
                    .when(redshift).describeClusters(any(software.amazon.awssdk.services.redshift.model.DescribeClustersRequest.class));
        }

        private software.amazon.awssdk.services.redshift.model.Cluster cluster(String id, String status, Instant created,
                                                                               String nodeType, int nodes) {
            return software.amazon.awssdk.services.redshift.model.Cluster.builder().clusterIdentifier(id)
                    .clusterStatus(status).clusterCreateTime(created).nodeType(nodeType).numberOfNodes(nodes)
                    .clusterNamespaceArn("arn:aws:redshift:ap-south-1:111122223333:namespace:" + id).build();
        }

        private void connections(String id, double... daily) {
            cw.put("AWS/Redshift", "DatabaseConnections", Map.of("ClusterIdentifier", id), daily);
        }

        @Test
        @DisplayName("no connection on any of 30 days: 2 × dc2.large at Mumbai's $0.315/hour")
        void idle() {
            clusters(cluster("analytics", "available", OLD, "dc2.large", 2));
            connections("analytics", days(30, 0));

            List<WastedResource> found = checks.idleRedshiftClusters(account, REGION);

            assertThat(found).hasSize(1);
            assertPriced(found.get(0), "Redshift Cluster", 2 * 0.315 * HOURS);
            assertThat(found.get(0).getReason()).contains("no database connections in 30 days").contains("2 × dc2.large")
                    .doesNotContain("managed storage");
        }

        @Test
        @DisplayName("RA3 says its managed storage is not included")
        void ra3() {
            clusters(cluster("lake", "available", OLD, "ra3.xlplus", 2));
            connections("lake", days(30, 0));

            WastedResource r = checks.idleRedshiftClusters(account, REGION).get(0);

            assertPriced(r, "Redshift Cluster", 2 * 1.235 * HOURS);
            assertThat(r.getReason()).contains("managed storage is billed by the GB stored and not included");
        }

        @Test
        @DisplayName("one connection, gaps in the gauge, a young or paused cluster, a datashare producer: not idle")
        void notIdle() {
            clusters(cluster("used", "available", OLD, "dc2.large", 1), cluster("gappy", "available", OLD, "dc2.large", 1),
                    cluster("young", "available", RECENT, "dc2.large", 1), cluster("paused", "paused", OLD, "dc2.large", 1),
                    cluster("silent", "available", OLD, "dc2.large", 1));
            connections("used", daysEndingWith(30, 0, 1));
            connections("gappy", days(20, 0));
            connections("young", days(30, 0));
            connections("paused", days(30, 0));
            connections("silent", days(30, 0));
            assertThat(checks.idleRedshiftClusters(account, REGION)).extracting(WastedResource::getResourceId)
                    .containsExactly("silent");

            doAnswer(inv -> {
                var req = (software.amazon.awssdk.services.redshift.model.DescribeDataSharesForProducerRequest) inv.getArgument(0);
                var share = software.amazon.awssdk.services.redshift.model.DataShare.builder()
                        .dataShareArn("arn:share").producerArn(req.producerArn()).build();
                return software.amazon.awssdk.services.redshift.model.DescribeDataSharesForProducerResponse.builder()
                        .dataShares(share).build();
            }).when(redshift).describeDataSharesForProducer(
                    any(software.amazon.awssdk.services.redshift.model.DescribeDataSharesForProducerRequest.class));
            assertThat(checks.idleRedshiftClusters(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("a node type AWS lists no price for is reported unpriced, not at a guess")
        void unknownNodeType() {
            clusters(cluster("odd", "available", OLD, "zz9.large", 2));
            connections("odd", days(30, 0));

            assertUnpriced(checks.idleRedshiftClusters(account, REGION).get(0));
        }
    }

    // ── OpenSearch ──────────────────────────────────────────────────────────────────

    @Nested
    class OpenSearch {
        private final OpenSearchClient os = client(OpenSearchClient.class);

        @BeforeEach
        void wire() {
            when(aws.getOpenSearchClient(any(), anyString())).thenReturn(os);
            doReturn(software.amazon.awssdk.services.opensearch.model.ListDomainNamesResponse.builder()
                    .domainNames(software.amazon.awssdk.services.opensearch.model.DomainInfo.builder().domainName("logs").build())
                    .build()).when(os).listDomainNames(any(software.amazon.awssdk.services.opensearch.model.ListDomainNamesRequest.class));
        }

        private void domain(boolean warm, Integer iops, String volumeType) {
            var cc = software.amazon.awssdk.services.opensearch.model.ClusterConfig.builder()
                    .instanceType("r6g.large.search").instanceCount(2).dedicatedMasterEnabled(true)
                    .dedicatedMasterType("m6g.large.search").dedicatedMasterCount(3).warmEnabled(warm).build();
            var ebs = software.amazon.awssdk.services.opensearch.model.EBSOptions.builder().ebsEnabled(true)
                    .volumeType(volumeType).volumeSize(100).iops(iops).throughput(125).build();
            var status = software.amazon.awssdk.services.opensearch.model.DomainStatus.builder().domainName("logs")
                    .arn("arn:aws:es:ap-south-1:111122223333:domain/logs").created(true).deleted(false)
                    .clusterConfig(cc).ebsOptions(ebs).build();
            doReturn(software.amazon.awssdk.services.opensearch.model.DescribeDomainsResponse.builder()
                    .domainStatusList(status).build())
                    .when(os).describeDomains(any(software.amazon.awssdk.services.opensearch.model.DescribeDomainsRequest.class));
        }

        private Map<String, String> dims() {
            return Map.of("ClientId", ACCOUNT_ID, "DomainName", "logs");
        }

        @Test
        @DisplayName("nodes up all month, no request, search or index: data + manager nodes + gp3 at Mumbai rates")
        void idle() {
            domain(false, 3000, "gp3");
            cw.put("AWS/ES", "Nodes", dims(), days(30, 5));
            cw.put("AWS/ES", "SearchRate", dims(), days(30, 0));
            cw.put("AWS/ES", "IndexingRate", dims(), days(30, 0));

            WastedResource r = checks.idleOpenSearchDomains(account, REGION).get(0);

            assertPriced(r, "OpenSearch Domain", 2 * 0.108 * HOURS + 3 * 0.084 * HOURS + 200 * 0.1391);
            assertThat(r.getResourceName()).isEqualTo("logs");
        }

        @Test
        @DisplayName("io1 storage pays its IOPS per data node")
        void io1() {
            domain(false, 1000, "io1");
            cw.put("AWS/ES", "Nodes", dims(), days(30, 5));

            assertPriced(checks.idleOpenSearchDomains(account, REGION).get(0), "OpenSearch Domain",
                    2 * 0.108 * HOURS + 3 * 0.084 * HOURS + 200 * 0.177 + 2000 * 0.092);
        }

        @Test
        @DisplayName("a search on one day, or nodes not shown up all month: not idle")
        void notIdle() {
            domain(false, 3000, "gp3");
            cw.put("AWS/ES", "Nodes", dims(), days(30, 5));
            cw.put("AWS/ES", "SearchRate", dims(), daysEndingWith(30, 0, 0.2));
            assertThat(checks.idleOpenSearchDomains(account, REGION)).isEmpty();

            cw.clear();
            cw.put("AWS/ES", "Nodes", dims(), days(25, 5));
            assertThat(checks.idleOpenSearchDomains(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("UltraWarm, or gp3 performance past the baseline, is reported unpriced")
        void unpriced() {
            cw.put("AWS/ES", "Nodes", dims(), days(30, 5));
            domain(true, 3000, "gp3");
            assertUnpriced(checks.idleOpenSearchDomains(account, REGION).get(0));
            domain(false, 6000, "gp3");
            assertUnpriced(checks.idleOpenSearchDomains(account, REGION).get(0));
        }
    }

    // ── SageMaker ───────────────────────────────────────────────────────────────────

    @Nested
    class SageMaker {
        private final SageMakerClient sm = client(SageMakerClient.class);

        @BeforeEach
        void wire() {
            when(aws.getSageMakerClient(any(), anyString())).thenReturn(sm);
            doReturn(software.amazon.awssdk.services.sagemaker.model.ListEndpointsResponse.builder()
                    .endpoints(software.amazon.awssdk.services.sagemaker.model.EndpointSummary.builder()
                            .endpointName("churn").endpointArn("arn:aws:sagemaker:ap-south-1:111122223333:endpoint/churn")
                            .creationTime(OLD).endpointStatus("InService").build()).build())
                    .when(sm).listEndpoints(any(software.amazon.awssdk.services.sagemaker.model.ListEndpointsRequest.class));
            doReturn(software.amazon.awssdk.services.sagemaker.model.DescribeEndpointResponse.builder()
                    .endpointName("churn").endpointConfigName("churn-cfg")
                    .productionVariants(software.amazon.awssdk.services.sagemaker.model.ProductionVariantSummary.builder()
                            .variantName("AllTraffic").currentInstanceCount(2).build()).build())
                    .when(sm).describeEndpoint(any(software.amazon.awssdk.services.sagemaker.model.DescribeEndpointRequest.class));
            config(software.amazon.awssdk.services.sagemaker.model.ProductionVariant.builder().variantName("AllTraffic")
                    .instanceType("ml.m5.large").modelName("churn-model").build(), false);
        }

        private void config(software.amazon.awssdk.services.sagemaker.model.ProductionVariant variant, boolean async) {
            var b = software.amazon.awssdk.services.sagemaker.model.DescribeEndpointConfigResponse.builder()
                    .productionVariants(variant);
            if (async) {
                b.asyncInferenceConfig(software.amazon.awssdk.services.sagemaker.model.AsyncInferenceConfig.builder().build());
            }
            doReturn(b.build()).when(sm).describeEndpointConfig(
                    any(software.amazon.awssdk.services.sagemaker.model.DescribeEndpointConfigRequest.class));
        }

        private Map<String, String> dims() {
            return Map.of("EndpointName", "churn", "VariantName", "AllTraffic");
        }

        @Test
        @DisplayName("instances up all month, no invocation: 2 × ml.m5.large hosting at Mumbai's $0.121/hour")
        void idle() {
            cw.put("/aws/sagemaker/Endpoints", "CPUUtilization", dims(), days(30, 3));

            WastedResource r = checks.idleSageMakerEndpoints(account, REGION).get(0);

            assertPriced(r, "SageMaker Endpoint", 2 * 0.121 * HOURS);
            assertThat(r.getReason()).contains("no invocations in 30 days").contains("2 instances");
        }

        @Test
        @DisplayName("an invocation, or instances not shown up all month: not idle")
        void notIdle() {
            cw.put("/aws/sagemaker/Endpoints", "CPUUtilization", dims(), days(30, 3));
            cw.put("AWS/SageMaker", "Invocations", dims(), daysEndingWith(30, 0, 4));
            assertThat(checks.idleSageMakerEndpoints(account, REGION)).isEmpty();

            cw.clear();
            cw.put("/aws/sagemaker/Endpoints", "CPUUtilization", dims(), days(12, 3));
            assertThat(checks.idleSageMakerEndpoints(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("asynchronous, serverless and inference-component endpoints are not judged")
        void notJudged() {
            cw.put("/aws/sagemaker/Endpoints", "CPUUtilization", dims(), days(30, 3));
            var variant = software.amazon.awssdk.services.sagemaker.model.ProductionVariant.builder()
                    .variantName("AllTraffic").instanceType("ml.m5.large").modelName("churn-model").build();
            config(variant, true);
            assertThat(checks.idleSageMakerEndpoints(account, REGION)).isEmpty();
            config(variant.toBuilder().serverlessConfig(
                    software.amazon.awssdk.services.sagemaker.model.ProductionVariantServerlessConfig.builder()
                            .memorySizeInMB(2048).maxConcurrency(5).build()).build(), false);
            assertThat(checks.idleSageMakerEndpoints(account, REGION)).isEmpty();
            config(variant.toBuilder().modelName(null).build(), false);
            assertThat(checks.idleSageMakerEndpoints(account, REGION)).isEmpty();
        }
    }

    // ── MSK ─────────────────────────────────────────────────────────────────────────

    @Nested
    class Msk {
        private final KafkaClient kafka = client(KafkaClient.class);

        @BeforeEach
        void wire() {
            when(aws.getKafkaClient(any(), anyString())).thenReturn(kafka);
        }

        private void cluster(String instanceType, Boolean throughput, String storageMode) {
            var ebs = software.amazon.awssdk.services.kafka.model.EBSStorageInfo.builder().volumeSize(100);
            if (throughput != null) {
                ebs.provisionedThroughput(software.amazon.awssdk.services.kafka.model.ProvisionedThroughput.builder()
                        .enabled(throughput).volumeThroughput(250).build());
            }
            var provisioned = software.amazon.awssdk.services.kafka.model.Provisioned.builder().numberOfBrokerNodes(3)
                    .storageMode(storageMode)
                    .brokerNodeGroupInfo(software.amazon.awssdk.services.kafka.model.BrokerNodeGroupInfo.builder()
                            .instanceType(instanceType)
                            .storageInfo(software.amazon.awssdk.services.kafka.model.StorageInfo.builder()
                                    .ebsStorageInfo(ebs.build()).build()).build()).build();
            doReturn(software.amazon.awssdk.services.kafka.model.ListClustersV2Response.builder().clusterInfoList(
                    software.amazon.awssdk.services.kafka.model.Cluster.builder().clusterName("events")
                            .clusterArn("arn:aws:kafka:ap-south-1:111122223333:cluster/events/1").clusterType("PROVISIONED")
                            .state("ACTIVE").creationTime(OLD).provisioned(provisioned).build()).build())
                    .when(kafka).listClustersV2(any(software.amazon.awssdk.services.kafka.model.ListClustersV2Request.class));
        }

        private void brokersUp() {
            for (String broker : List.of("1", "2", "3")) {
                cw.put("AWS/Kafka", "CpuIdle", Map.of("Cluster Name", "events", "Broker ID", broker), days(30, 97));
            }
        }

        private void topic(String metric, String topic, double... daily) {
            cw.put("AWS/Kafka", metric, Map.of("Cluster Name", "events", "Broker ID", "1", "Topic", topic), daily);
        }

        @Test
        @DisplayName("no client topic traffic (MSK's own canary topic ignored): brokers + storage at Mumbai rates")
        void idle() {
            cluster("kafka.m5.large", null, "LOCAL");
            brokersUp();
            topic("BytesInPerSec", "orders", days(30, 0));
            topic("BytesInPerSec", "__amazon_msk_canary", days(30, 120));
            topic("BytesOutPerSec", "__consumer_offsets", days(30, 80));

            WastedResource r = checks.idleMskClusters(account, REGION).get(0);

            assertPriced(r, "MSK Cluster", 3 * 0.221 * HOURS + 300 * 0.114);
            assertThat(r.getReason()).contains("3 × kafka.m5.large").doesNotContain("not included");
        }

        @Test
        @DisplayName("provisioned storage throughput is billed in full; tiered storage is named as not included")
        void throughputAndTiered() {
            cluster("kafka.m5.large", true, "TIERED");
            brokersUp();

            WastedResource r = checks.idleMskClusters(account, REGION).get(0);

            assertPriced(r, "MSK Cluster", 3 * 0.221 * HOURS + 300 * 0.114 + 750 * 0.0912);
            assertThat(r.getReason()).contains("tiered storage is billed by the GB stored and not included");
        }

        @Test
        @DisplayName("Express brokers are priced; their storage is named as not included")
        void express() {
            cluster("express.m7g.large", null, "LOCAL");
            brokersUp();

            WastedResource r = checks.idleMskClusters(account, REGION).get(0);

            assertPriced(r, "MSK Cluster", 3 * 0.2916 * HOURS);
            assertThat(r.getReason()).contains("Express storage is billed by the GB stored and not included");
        }

        @Test
        @DisplayName("bytes out of a client topic on one day, or brokers not shown up: not idle")
        void notIdle() {
            cluster("kafka.m5.large", null, "LOCAL");
            brokersUp();
            topic("BytesOutPerSec", "orders", daysEndingWith(30, 0, 12));
            assertThat(checks.idleMskClusters(account, REGION)).isEmpty();

            cw.clear();
            assertThat(checks.idleMskClusters(account, REGION)).isEmpty();
        }
    }

    // ── DocumentDB and Neptune ──────────────────────────────────────────────────────

    @Nested
    class DocumentDbAndNeptune {
        private final DocDbClient docdb = client(DocDbClient.class);
        private final NeptuneClient neptune = client(NeptuneClient.class);

        @BeforeEach
        void wire() {
            when(aws.getDocDbClient(any(), anyString())).thenReturn(docdb);
            when(aws.getNeptuneClient(any(), anyString())).thenReturn(neptune);
        }

        private void docdbCluster(String storageType) {
            var docs = software.amazon.awssdk.services.docdb.model.DBCluster.builder().dbClusterIdentifier("docs")
                    .engine("docdb").status("available").clusterCreateTime(OLD).storageType(storageType)
                    .dbClusterMembers(
                            software.amazon.awssdk.services.docdb.model.DBClusterMember.builder().dbInstanceIdentifier("docs-1").build(),
                            software.amazon.awssdk.services.docdb.model.DBClusterMember.builder().dbInstanceIdentifier("docs-2").build())
                    .build();
            // The engine filter is AWS's; an Aurora cluster slipping through must still be left out.
            var aurora = software.amazon.awssdk.services.docdb.model.DBCluster.builder().dbClusterIdentifier("pg")
                    .engine("aurora-postgresql").status("available").clusterCreateTime(OLD).build();
            doReturn(software.amazon.awssdk.services.docdb.model.DescribeDbClustersResponse.builder().dbClusters(docs, aurora).build())
                    .when(docdb).describeDBClusters(any(software.amazon.awssdk.services.docdb.model.DescribeDbClustersRequest.class));
            doReturn(software.amazon.awssdk.services.docdb.model.DescribeDbInstancesResponse.builder().dbInstances(
                    software.amazon.awssdk.services.docdb.model.DBInstance.builder().dbInstanceIdentifier("docs-1").dbInstanceClass("db.r5.large").build(),
                    software.amazon.awssdk.services.docdb.model.DBInstance.builder().dbInstanceIdentifier("docs-2").dbInstanceClass("db.r5.large").build())
                    .build()).when(docdb).describeDBInstances(any(software.amazon.awssdk.services.docdb.model.DescribeDbInstancesRequest.class));
        }

        private void neptuneCluster(String instanceClass) {
            var graph = software.amazon.awssdk.services.neptune.model.DBCluster.builder().dbClusterIdentifier("graph")
                    .engine("neptune").status("available").clusterCreateTime(OLD).storageType("standard")
                    .dbClusterMembers(software.amazon.awssdk.services.neptune.model.DBClusterMember.builder()
                            .dbInstanceIdentifier("graph-1").build()).build();
            doReturn(software.amazon.awssdk.services.neptune.model.DescribeDbClustersResponse.builder().dbClusters(graph).build())
                    .when(neptune).describeDBClusters(any(software.amazon.awssdk.services.neptune.model.DescribeDbClustersRequest.class));
            doReturn(software.amazon.awssdk.services.neptune.model.DescribeDbInstancesResponse.builder().dbInstances(
                    software.amazon.awssdk.services.neptune.model.DBInstance.builder().dbInstanceIdentifier("graph-1")
                            .dbInstanceClass(instanceClass).build()).build())
                    .when(neptune).describeDBInstances(any(software.amazon.awssdk.services.neptune.model.DescribeDbInstancesRequest.class));
        }

        @Test
        @DisplayName("DocumentDB: no connection on either instance, Standard and I/O-Optimized storage")
        void docdbIdle() {
            docdbCluster("standard");
            cw.put("AWS/DocDB", "DatabaseConnections", Map.of("DBInstanceIdentifier", "docs-1"), days(30, 0));
            cw.put("AWS/DocDB", "DatabaseConnections", Map.of("DBInstanceIdentifier", "docs-2"), days(30, 0));

            List<WastedResource> found = checks.idleDocumentDbClusters(account, REGION);
            assertThat(found).hasSize(1);
            assertPriced(found.get(0), "DocumentDB Cluster", 2 * 0.315 * HOURS);
            assertThat(found.get(0).getReason()).contains("2 instances").contains("storage and I/O not included");

            docdbCluster("iopt1");
            assertPriced(checks.idleDocumentDbClusters(account, REGION).get(0), "DocumentDB Cluster", 2 * 0.3465 * HOURS);
        }

        @Test
        @DisplayName("DocumentDB: a connection on one instance, or one instance's gauge with gaps: not idle")
        void docdbNotIdle() {
            docdbCluster("standard");
            cw.put("AWS/DocDB", "DatabaseConnections", Map.of("DBInstanceIdentifier", "docs-1"), days(30, 0));
            cw.put("AWS/DocDB", "DatabaseConnections", Map.of("DBInstanceIdentifier", "docs-2"), daysEndingWith(30, 0, 1));
            assertThat(checks.idleDocumentDbClusters(account, REGION)).isEmpty();

            cw.clear();
            cw.put("AWS/DocDB", "DatabaseConnections", Map.of("DBInstanceIdentifier", "docs-1"), days(30, 0));
            cw.put("AWS/DocDB", "DatabaseConnections", Map.of("DBInstanceIdentifier", "docs-2"), days(14, 0));
            assertThat(checks.idleDocumentDbClusters(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("Neptune: requests are published only when there are some, so CPU must show the instance ran")
        void neptune() {
            neptuneCluster("db.r5.large");
            cw.put("AWS/Neptune", "CPUUtilization", Map.of("DBInstanceIdentifier", "graph-1"), days(30, 2));
            assertPriced(checks.idleNeptuneClusters(account, REGION).get(0), "Neptune Cluster", 0.40 * HOURS);

            cw.put("AWS/Neptune", "TotalRequestsPerSec", Map.of("DBInstanceIdentifier", "graph-1"), 0.5);
            assertThat(checks.idleNeptuneClusters(account, REGION)).isEmpty();

            cw.clear();
            assertThat(checks.idleNeptuneClusters(account, REGION)).as("no CPU series: not shown to run").isEmpty();
        }

        @Test
        @DisplayName("Neptune serverless is billed by capacity unit, so it is reported unpriced")
        void neptuneServerless() {
            neptuneCluster("db.serverless");
            cw.put("AWS/Neptune", "CPUUtilization", Map.of("DBInstanceIdentifier", "graph-1"), days(30, 2));
            assertUnpriced(checks.idleNeptuneClusters(account, REGION).get(0));
        }
    }

    // ── MemoryDB ────────────────────────────────────────────────────────────────────

    @Nested
    class MemoryDb {
        private final MemoryDbClient memorydb = client(MemoryDbClient.class);

        @BeforeEach
        void wire() {
            when(aws.getMemoryDbClient(any(), anyString())).thenReturn(memorydb);
            var shard = software.amazon.awssdk.services.memorydb.model.Shard.builder().name("0001").nodes(
                    software.amazon.awssdk.services.memorydb.model.Node.builder().name("sessions-0001-001").createTime(OLD).build(),
                    software.amazon.awssdk.services.memorydb.model.Node.builder().name("sessions-0001-002").createTime(OLD).build())
                    .build();
            doReturn(software.amazon.awssdk.services.memorydb.model.DescribeClustersResponse.builder().clusters(
                    software.amazon.awssdk.services.memorydb.model.Cluster.builder().name("sessions")
                            .arn("arn:aws:memorydb:ap-south-1:111122223333:cluster/sessions").status("available")
                            .nodeType("db.r6g.large").engine("valkey").shards(shard).build()).build())
                    .when(memorydb).describeClusters(any(software.amazon.awssdk.services.memorydb.model.DescribeClustersRequest.class));
        }

        private void node(String node, String metric, double... daily) {
            cw.put("AWS/MemoryDB", metric, Map.of("ClusterName", "sessions", "NodeName", node), daily);
        }

        @Test
        @DisplayName("monitoring connections but no data command in 90 days: 2 Valkey nodes at Mumbai's $0.2219/hour")
        void idle() {
            node("sessions-0001-001", "CurrConnections", days(90, 3));
            node("sessions-0001-002", "CurrConnections", days(90, 3));
            node("sessions-0001-001", "GetTypeCmds", days(90, 0));

            WastedResource r = checks.idleMemoryDbClusters(account, REGION).get(0);

            assertPriced(r, "MemoryDB Cluster", 2 * 0.2219 * HOURS);
            assertThat(r.getReason()).contains("90 days").contains("2 × db.r6g.large");
        }

        @Test
        @DisplayName("one write on one replica, or only a month of data: not idle")
        void notIdle() {
            node("sessions-0001-001", "CurrConnections", days(90, 3));
            node("sessions-0001-002", "SetTypeCmds", daysEndingWith(90, 0, 2));
            assertThat(checks.idleMemoryDbClusters(account, REGION)).isEmpty();

            cw.clear();
            node("sessions-0001-001", "CurrConnections", days(30, 3));
            assertThat(checks.idleMemoryDbClusters(account, REGION)).isEmpty();
        }
    }

    // ── EMR ─────────────────────────────────────────────────────────────────────────

    @Nested
    class Emr {
        private final EmrClient emr = client(EmrClient.class);

        @BeforeEach
        void wire() {
            when(aws.getEmrClient(any(), anyString())).thenReturn(emr);
            doReturn(software.amazon.awssdk.services.emr.model.ListClustersResponse.builder().clusters(
                    software.amazon.awssdk.services.emr.model.ClusterSummary.builder().id("j-ETL").name("nightly-etl")
                            .status(software.amazon.awssdk.services.emr.model.ClusterStatus.builder().state("WAITING")
                                    .timeline(software.amazon.awssdk.services.emr.model.ClusterTimeline.builder()
                                            .creationDateTime(OLD).build()).build()).build()).build())
                    .when(emr).listClusters(any(software.amazon.awssdk.services.emr.model.ListClustersRequest.class));
            applications("Spark", "Hive");
            instances("ON_DEMAND", "ON_DEMAND");
        }

        private void applications(String... names) {
            doReturn(software.amazon.awssdk.services.emr.model.DescribeClusterResponse.builder().cluster(
                    software.amazon.awssdk.services.emr.model.Cluster.builder().id("j-ETL").applications(Arrays.stream(names)
                            .map(n -> software.amazon.awssdk.services.emr.model.Application.builder().name(n).build())
                            .collect(Collectors.toList())).build()).build())
                    .when(emr).describeCluster(any(software.amazon.awssdk.services.emr.model.DescribeClusterRequest.class));
        }

        private void instances(String... markets) {
            doReturn(software.amazon.awssdk.services.emr.model.ListInstancesResponse.builder().instances(Arrays.stream(markets)
                    .map(m -> software.amazon.awssdk.services.emr.model.Instance.builder().instanceType("m5.xlarge")
                            .market(m).build()).collect(Collectors.toList())).build())
                    .when(emr).listInstances(any(software.amazon.awssdk.services.emr.model.ListInstancesRequest.class));
        }

        @Test
        @DisplayName("idle every five minutes of seven days: each node's EC2 rate plus the EMR fee")
        void idle() {
            cw.put("AWS/ElasticMapReduce", "IsIdle", Map.of("JobFlowId", "j-ETL"), days(7, 1));

            WastedResource r = checks.idleEmrClusters(account, REGION).get(0);

            assertPriced(r, "EMR Cluster", 2 * (0.202 + 0.048) * HOURS);
            assertThat(r.getReason()).contains("no YARN work in 7 days").contains("2 instances");
        }

        @Test
        @DisplayName("busy for five minutes on one day, or fewer than seven days of data: not idle")
        void notIdle() {
            cw.put("AWS/ElasticMapReduce", "IsIdle", Map.of("JobFlowId", "j-ETL"), daysEndingWith(7, 1, 0));
            assertThat(checks.idleEmrClusters(account, REGION)).isEmpty();
            cw.clear();
            cw.put("AWS/ElasticMapReduce", "IsIdle", Map.of("JobFlowId", "j-ETL"), days(5, 1));
            assertThat(checks.idleEmrClusters(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("HBase, Trino and the like work outside YARN, so IsIdle cannot judge them")
        void nonYarn() {
            cw.put("AWS/ElasticMapReduce", "IsIdle", Map.of("JobFlowId", "j-ETL"), days(7, 1));
            applications("HBase", "Spark");
            assertThat(checks.idleEmrClusters(account, REGION)).isEmpty();
            applications("Trino");
            assertThat(checks.idleEmrClusters(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("a Spot node makes the cluster unpriced: the Spot price moves by the hour")
        void spot() {
            cw.put("AWS/ElasticMapReduce", "IsIdle", Map.of("JobFlowId", "j-ETL"), days(7, 1));
            instances("ON_DEMAND", "SPOT");
            assertUnpriced(checks.idleEmrClusters(account, REGION).get(0));
        }
    }

    // ── Capacity Reservations ───────────────────────────────────────────────────────

    @Nested
    class CapacityReservations {
        private final Ec2Client ec2 = client(Ec2Client.class);

        @BeforeEach
        void wire() {
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
        }

        private software.amazon.awssdk.services.ec2.model.CapacityReservation.Builder reservation(String id) {
            return software.amazon.awssdk.services.ec2.model.CapacityReservation.builder().capacityReservationId(id)
                    .ownerId(ACCOUNT_ID).instanceType("m5.large").instancePlatform("Linux/UNIX").tenancy("default")
                    .totalInstanceCount(4).availableInstanceCount(3).createDate(OLD).state("active")
                    .reservationType("default");
        }

        private void reservations(software.amazon.awssdk.services.ec2.model.CapacityReservation... rs) {
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeCapacityReservationsResponse.builder()
                    .capacityReservations(rs).build())
                    .when(ec2).describeCapacityReservations(any(software.amazon.awssdk.services.ec2.model.DescribeCapacityReservationsRequest.class));
        }

        private void available(String id, double... daily) {
            cw.put("AWS/EC2CapacityReservations", "AvailableInstanceCount", Map.of("CapacityReservationId", id), daily);
        }

        @Test
        @DisplayName("at least two of four reserved m5.large unused every day: 2 × Mumbai's unused rate, $0.101/hour")
        void unused() {
            reservations(reservation("cr-1").build());
            double[] daily = days(14, 3);
            daily[4] = 2;
            available("cr-1", daily);

            WastedResource r = checks.unusedCapacityReservations(account, REGION).get(0);

            assertPriced(r, "Capacity Reservation", 2 * 0.101 * HOURS);
            assertThat(r.getReason()).contains("2 of 4 × m5.large");
        }

        @Test
        @DisplayName("fully used on one day, too few days, another owner, a capacity block, or billed elsewhere: none")
        void notReported() {
            reservations(reservation("cr-used").build(), reservation("cr-short").build(),
                    reservation("cr-shared").ownerId("999988887777").build(),
                    reservation("cr-block").reservationType("capacity-block").build(),
                    reservation("cr-billed-away").unusedReservationBillingOwnerId("999988887777").build(),
                    reservation("cr-young").createDate(RECENT).build());
            available("cr-used", daysEndingWith(14, 3, 0));
            available("cr-short", days(10, 3));
            for (String id : List.of("cr-shared", "cr-block", "cr-billed-away", "cr-young")) {
                available(id, days(14, 3));
            }
            assertThat(checks.unusedCapacityReservations(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("a platform the price mapping does not know is reported unpriced")
        void unknownPlatform() {
            reservations(reservation("cr-rhel-ha-sql").instancePlatform("RHEL with HA and SQL Server Enterprise").build());
            available("cr-rhel-ha-sql", days(14, 3));
            assertUnpriced(checks.unusedCapacityReservations(account, REGION).get(0));
        }
    }

    // ── Route 53 Resolver ───────────────────────────────────────────────────────────

    @Nested
    class Resolver {
        private final Route53ResolverClient resolver = client(Route53ResolverClient.class);

        @BeforeEach
        void wire() {
            when(aws.getRoute53ResolverClient(any(), anyString())).thenReturn(resolver);
            doReturn(software.amazon.awssdk.services.route53resolver.model.ListResolverEndpointsResponse.builder()
                    .resolverEndpoints(software.amazon.awssdk.services.route53resolver.model.ResolverEndpoint.builder()
                            .id("rslvr-in-1").name("onprem-in").direction("INBOUND").ipAddressCount(2)
                            .status("OPERATIONAL").creationTime("2026-06-01T10:00:00.000Z").protocolsWithStrings("Do53").build())
                    .build()).when(resolver).listResolverEndpoints(
                            any(software.amazon.awssdk.services.route53resolver.model.ListResolverEndpointsRequest.class));
        }

        @Test
        @DisplayName("healthy all month, no query: 2 IP addresses at $0.125/hour each")
        void idle() {
            cw.put("AWS/Route53Resolver", "EndpointHealthyENICount", Map.of("EndpointId", "rslvr-in-1"), days(30, 2));

            WastedResource r = checks.idleResolverEndpoints(account, REGION).get(0);

            assertPriced(r, "Route 53 Resolver Endpoint", 2 * 0.125 * HOURS);
            assertThat(r.getReason()).contains("inbound endpoint").contains("2 IP addresses");
        }

        @Test
        @DisplayName("queries on one day, under any dimension set, or no health gauge: not idle")
        void notIdle() {
            cw.put("AWS/Route53Resolver", "EndpointHealthyENICount", Map.of("EndpointId", "rslvr-in-1"), days(30, 2));
            cw.put("AWS/Route53Resolver", "OutboundQueryAggregateVolume",
                    Map.of("EndpointId", "rslvr-in-1", "RuleId", "rslvr-rr-1"), 40);
            assertThat(checks.idleResolverEndpoints(account, REGION)).isEmpty();

            cw.clear();
            assertThat(checks.idleResolverEndpoints(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("ISO-8601 creation times are read; anything else is not trusted as an age")
        void creationTime() {
            assertThat(ManagedServiceWasteChecks.parseInstant("2026-06-01T10:00:00.000Z"))
                    .isEqualTo(Instant.parse("2026-06-01T10:00:00Z"));
            assertThat(ManagedServiceWasteChecks.parseInstant("yesterday")).isNull();
            assertThat(ManagedServiceWasteChecks.parseInstant(null)).isNull();
        }
    }

    // ── Network Firewall ────────────────────────────────────────────────────────────

    @Nested
    class NetworkFirewall {
        private final NetworkFirewallClient nfw = client(NetworkFirewallClient.class);
        private final Ec2Client ec2 = client(Ec2Client.class);

        @BeforeEach
        void wire() {
            when(aws.getNetworkFirewallClient(any(), anyString())).thenReturn(nfw);
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
            doReturn(software.amazon.awssdk.services.networkfirewall.model.ListFirewallsResponse.builder().firewalls(
                    software.amazon.awssdk.services.networkfirewall.model.FirewallMetadata.builder().firewallName("egress")
                            .firewallArn("arn:aws:network-firewall:ap-south-1:111122223333:firewall/egress").build()).build())
                    .when(nfw).listFirewalls(any(software.amazon.awssdk.services.networkfirewall.model.ListFirewallsRequest.class));
            var attachment = (java.util.function.BiFunction<String, String, software.amazon.awssdk.services.networkfirewall.model.SyncState>)
                    (subnet, endpoint) -> software.amazon.awssdk.services.networkfirewall.model.SyncState.builder()
                            .attachment(software.amazon.awssdk.services.networkfirewall.model.Attachment.builder()
                                    .subnetId(subnet).endpointId(endpoint).status("READY").build()).build();
            Map<String, software.amazon.awssdk.services.networkfirewall.model.SyncState> sync = new LinkedHashMap<>();
            sync.put("ap-south-1a", attachment.apply("subnet-a", "vpce-a"));
            sync.put("ap-south-1b", attachment.apply("subnet-b", "vpce-b"));
            doReturn(software.amazon.awssdk.services.networkfirewall.model.DescribeFirewallResponse.builder()
                    .firewall(software.amazon.awssdk.services.networkfirewall.model.Firewall.builder().firewallName("egress")
                            .firewallArn("arn:aws:network-firewall:ap-south-1:111122223333:firewall/egress")
                            .vpcId("vpc-1").firewallPolicyArn("arn:policy/egress").build())
                    .firewallStatus(software.amazon.awssdk.services.networkfirewall.model.FirewallStatus.builder()
                            .status("READY").syncStates(sync).build()).build())
                    .when(nfw).describeFirewall(any(software.amazon.awssdk.services.networkfirewall.model.DescribeFirewallRequest.class));
            policy(null);
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeVpcEndpointsResponse.builder().vpcEndpoints(
                    software.amazon.awssdk.services.ec2.model.VpcEndpoint.builder().vpcEndpointId("vpce-a").creationTimestamp(OLD).build(),
                    software.amazon.awssdk.services.ec2.model.VpcEndpoint.builder().vpcEndpointId("vpce-b").creationTimestamp(OLD).build())
                    .build()).when(ec2).describeVpcEndpoints(any(software.amazon.awssdk.services.ec2.model.DescribeVpcEndpointsRequest.class));
            natGateways(0);
        }

        private void policy(String tlsArn) {
            doReturn(software.amazon.awssdk.services.networkfirewall.model.DescribeFirewallPolicyResponse.builder()
                    .firewallPolicy(software.amazon.awssdk.services.networkfirewall.model.FirewallPolicy.builder()
                            .statelessDefaultActions("aws:forward_to_sfe").statelessFragmentDefaultActions("aws:forward_to_sfe")
                            .tlsInspectionConfigurationArn(tlsArn).build()).build())
                    .when(nfw).describeFirewallPolicy(any(software.amazon.awssdk.services.networkfirewall.model.DescribeFirewallPolicyRequest.class));
        }

        private void natGateways(int count) {
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeNatGatewaysResponse.builder().natGateways(
                    IntStream.range(0, count).mapToObj(i -> software.amazon.awssdk.services.ec2.model.NatGateway.builder()
                            .natGatewayId("nat-" + i).state("available").build()).collect(Collectors.toList())).build())
                    .when(ec2).describeNatGateways(any(software.amazon.awssdk.services.ec2.model.DescribeNatGatewaysRequest.class));
        }

        @Test
        @DisplayName("no packet in 30 days: 2 endpoints at Mumbai's $0.395/hour")
        void idle() {
            WastedResource r = checks.idleNetworkFirewalls(account, REGION).get(0);

            assertPriced(r, "Network Firewall", 2 * 0.395 * HOURS);
            assertThat(r.getReason()).contains("no packets in 30 days").contains("2 endpoints");
        }

        @Test
        @DisplayName("TLS inspection adds its hourly fee; a NAT gateway whose hours AWS waives comes off the saving")
        void tlsAndNat() {
            policy("arn:tls/inspect");
            natGateways(1);

            WastedResource r = checks.idleNetworkFirewalls(account, REGION).get(0);

            assertPriced(r, "Network Firewall", 2 * (0.395 + 0.38) * HOURS - 0.056 * HOURS);
            assertThat(r.getReason()).contains("with TLS inspection").contains("less 1 NAT gateway AWS stops waiving");
        }

        @Test
        @DisplayName("packets in one zone on one day: not idle")
        void traffic() {
            cw.put("AWS/NetworkFirewall", "ReceivedPackets",
                    Map.of("AvailabilityZone", "ap-south-1b", "Engine", "Stateful", "FirewallName", "egress"), 9);
            assertThat(checks.idleNetworkFirewalls(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("a firewall whose age cannot be read is not judged")
        void unknownAge() {
            doThrow(new RuntimeException("denied")).when(ec2)
                    .describeVpcEndpoints(any(software.amazon.awssdk.services.ec2.model.DescribeVpcEndpointsRequest.class));
            assertThat(checks.idleNetworkFirewalls(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("an unreadable policy leaves the TLS fee unknown, so the firewall is unpriced")
        void unreadablePolicy() {
            doThrow(new RuntimeException("denied")).when(nfw).describeFirewallPolicy(
                    any(software.amazon.awssdk.services.networkfirewall.model.DescribeFirewallPolicyRequest.class));
            assertUnpriced(checks.idleNetworkFirewalls(account, REGION).get(0));
        }
    }

    // ── Classic Load Balancers ──────────────────────────────────────────────────────

    @Nested
    class ClassicLoadBalancers {
        private final ElasticLoadBalancingClient elb = client(ElasticLoadBalancingClient.class);

        @BeforeEach
        void wire() {
            when(aws.getElbClient(any(), anyString())).thenReturn(elb);
            doAnswer(inv -> {
                var req = (software.amazon.awssdk.services.elasticloadbalancing.model.DescribeTagsRequest) inv.getArgument(0);
                return software.amazon.awssdk.services.elasticloadbalancing.model.DescribeTagsResponse.builder()
                        .tagDescriptions(req.loadBalancerNames().stream().map(name ->
                                software.amazon.awssdk.services.elasticloadbalancing.model.TagDescription.builder()
                                        .loadBalancerName(name).tags(software.amazon.awssdk.services.elasticloadbalancing.model.Tag
                                                .builder().key(name.startsWith("k8s") ? "kubernetes.io/cluster/prod" : "team")
                                                .value("x").build()).build()).collect(Collectors.toList())).build();
            }).when(elb).describeTags(any(software.amazon.awssdk.services.elasticloadbalancing.model.DescribeTagsRequest.class));
        }

        private software.amazon.awssdk.services.elasticloadbalancing.model.LoadBalancerDescription lb(String name, Instant created,
                                                                                                    String... instances) {
            return software.amazon.awssdk.services.elasticloadbalancing.model.LoadBalancerDescription.builder()
                    .loadBalancerName(name).createdTime(created).instances(Arrays.stream(instances)
                            .map(i -> software.amazon.awssdk.services.elasticloadbalancing.model.Instance.builder().instanceId(i).build())
                            .collect(Collectors.toList())).build();
        }

        private void lbs(software.amazon.awssdk.services.elasticloadbalancing.model.LoadBalancerDescription... lbs) {
            doReturn(software.amazon.awssdk.services.elasticloadbalancing.model.DescribeLoadBalancersResponse.builder()
                    .loadBalancerDescriptions(lbs).build())
                    .when(elb).describeLoadBalancers(any(software.amazon.awssdk.services.elasticloadbalancing.model.DescribeLoadBalancersRequest.class));
        }

        @Test
        @DisplayName("no instances, never-healthy instances, or no traffic all month: each at Mumbai's $0.0266/hour")
        void idle() {
            lbs(lb("empty", OLD), lb("broken", OLD, "i-1"), lb("quiet", OLD, "i-2"));
            cw.put("AWS/ELB", "HealthyHostCount", Map.of("LoadBalancerName", "broken"), days(30, 0));
            cw.put("AWS/ELB", "HealthyHostCount", Map.of("LoadBalancerName", "quiet"), days(30, 1));

            List<WastedResource> found = checks.idleClassicLoadBalancers(account, REGION);

            assertThat(found).extracting(WastedResource::getResourceName).containsExactly("empty", "broken", "quiet");
            found.forEach(r -> assertPriced(r, "Classic Load Balancer", 0.0266 * HOURS));
            assertThat(found.get(0).getReason()).contains("no instances registered");
            assertThat(found.get(1).getReason()).contains("no healthy instance");
            assertThat(found.get(2).getReason()).contains("no requests or bytes");
        }

        @Test
        @DisplayName("traffic, a controller's load balancer, a young one, or one without a gauge: not reported")
        void notReported() {
            lbs(lb("busy", OLD, "i-1"), lb("k8s-ingress", OLD), lb("new", RECENT), lb("unseen", OLD, "i-3"));
            cw.put("AWS/ELB", "HealthyHostCount", Map.of("LoadBalancerName", "busy"), days(30, 2));
            cw.put("AWS/ELB", "EstimatedProcessedBytes", Map.of("LoadBalancerName", "busy"), 5_000);
            assertThat(checks.idleClassicLoadBalancers(account, REGION)).isEmpty();
        }
    }

    // ── Interface VPC endpoints ─────────────────────────────────────────────────────

    @Nested
    class VpcEndpoints {
        private final Ec2Client ec2 = client(Ec2Client.class);

        @BeforeEach
        void wire() {
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
        }

        private software.amazon.awssdk.services.ec2.model.VpcEndpoint.Builder endpoint(String id) {
            return software.amazon.awssdk.services.ec2.model.VpcEndpoint.builder().vpcEndpointId(id)
                    .vpcEndpointType("Interface").serviceName("com.amazonaws.ap-south-1.ssm").vpcId("vpc-1")
                    .state("available").networkInterfaceIds("eni-1", "eni-2").creationTimestamp(OLD)
                    .requesterManaged(false).ownerId(ACCOUNT_ID);
        }

        private void endpoints(software.amazon.awssdk.services.ec2.model.VpcEndpoint... es) {
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeVpcEndpointsResponse.builder().vpcEndpoints(es).build())
                    .when(ec2).describeVpcEndpoints(any(software.amazon.awssdk.services.ec2.model.DescribeVpcEndpointsRequest.class));
        }

        @Test
        @DisplayName("no byte in 30 days: 2 zones at Mumbai's $0.013/hour, not the us-east-1 $0.01")
        void idle() {
            endpoints(endpoint("vpce-ssm").build());

            WastedResource r = checks.idleInterfaceVpcEndpoints(account, REGION).get(0);

            assertPriced(r, "VPC Endpoint", 2 * 0.013 * HOURS);
            assertThat(r.getReason()).contains("com.amazonaws.ap-south-1.ssm").contains("2 Availability Zones");
        }

        @Test
        @DisplayName("bytes through one subnet's interface, a managed or young endpoint: not reported")
        void notReported() {
            endpoints(endpoint("vpce-busy").build(), endpoint("vpce-managed").requesterManaged(true).build(),
                    endpoint("vpce-new").creationTimestamp(RECENT).build());
            cw.put("AWS/PrivateLinkEndpoints", "BytesProcessed", Map.of("Endpoint Type", "Interface",
                    "Service Name", "com.amazonaws.ap-south-1.ssm", "Subnet Id", "subnet-a",
                    "VPC Endpoint Id", "vpce-busy", "VPC Id", "vpc-1"), 2048);
            assertThat(checks.idleInterfaceVpcEndpoints(account, REGION)).isEmpty();
        }
    }

    // ── Transit Gateway attachments ─────────────────────────────────────────────────

    @Nested
    class TransitGatewayAttachments {
        private final Ec2Client ec2 = client(Ec2Client.class);

        @BeforeEach
        void wire() {
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
        }

        private software.amazon.awssdk.services.ec2.model.TransitGatewayAttachment.Builder attachment(String id) {
            return software.amazon.awssdk.services.ec2.model.TransitGatewayAttachment.builder()
                    .transitGatewayAttachmentId(id).transitGatewayId("tgw-1").resourceOwnerId(ACCOUNT_ID)
                    .resourceType("vpc").resourceId("vpc-1").state("available").creationTime(OLD);
        }

        private void attachments(software.amazon.awssdk.services.ec2.model.TransitGatewayAttachment... as) {
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeTransitGatewayAttachmentsResponse.builder()
                    .transitGatewayAttachments(as).build())
                    .when(ec2).describeTransitGatewayAttachments(
                            any(software.amazon.awssdk.services.ec2.model.DescribeTransitGatewayAttachmentsRequest.class));
        }

        private void bytes(String metric, String id, double... daily) {
            cw.put("AWS/TransitGateway", metric, Map.of("TransitGateway", "tgw-1", "TransitGatewayAttachment", id), daily);
        }

        @Test
        @DisplayName("zero bytes both ways all month: Mumbai's $0.07/hour, not the us-east-1 $0.05")
        void idle() {
            attachments(attachment("tgw-attach-1").build());
            bytes("BytesIn", "tgw-attach-1", days(30, 0));
            bytes("BytesOut", "tgw-attach-1", days(30, 0));

            WastedResource r = checks.idleTransitGatewayAttachments(account, REGION).get(0);

            assertPriced(r, "Transit Gateway Attachment", 0.07 * HOURS);
            assertThat(r.getReason()).contains("vpc-1");
        }

        @Test
        @DisplayName("bytes out on one day, no series at all, or another account's VPC: not reported")
        void notReported() {
            attachments(attachment("tgw-attach-busy").build(), attachment("tgw-attach-unseen").build(),
                    attachment("tgw-attach-theirs").resourceOwnerId("999988887777").build());
            bytes("BytesIn", "tgw-attach-busy", days(30, 0));
            bytes("BytesOut", "tgw-attach-busy", daysEndingWith(30, 0, 64));
            bytes("BytesIn", "tgw-attach-theirs", days(30, 0));
            assertThat(checks.idleTransitGatewayAttachments(account, REGION)).isEmpty();
        }
    }

    // ── a CloudWatch that answers from series laid out by day ───────────────────────

    /**
     * GetMetricData answers each query from the series with its namespace, name and exact dimension set
     * (one value per day, as a daily period returns, each with its day's timestamp); ListMetrics lists
     * every series of a namespace and name.
     */
    static final class FakeCloudWatch {
        /** {@code daily} values, the last one {@code endDaysAgo} days before the request's end. */
        private record Series(String namespace, String metric, Map<String, String> dims, List<Double> daily,
                              int endDaysAgo) { }

        final CloudWatchClient client = mock(CloudWatchClient.class, CALLS_REAL_METHODS);
        private final List<Series> series = Collections.synchronizedList(new ArrayList<>());

        FakeCloudWatch() {
            doAnswer(inv -> {
                GetMetricDataRequest req = inv.getArgument(0);
                List<MetricDataResult> results = new ArrayList<>();
                for (MetricDataQuery q : req.metricDataQueries()) {
                    Metric m = q.metricStat().metric();
                    Map<String, String> dims = m.dimensions().stream()
                            .collect(Collectors.toMap(Dimension::name, Dimension::value));
                    Series found = series.stream()
                            .filter(s -> s.namespace().equals(m.namespace()) && s.metric().equals(m.metricName())
                                    && s.dims().equals(dims))
                            .findFirst().orElse(null);
                    List<Double> values = found == null ? List.of() : found.daily();
                    List<Instant> timestamps = new ArrayList<>();
                    for (int i = 0; i < values.size(); i++) {
                        timestamps.add(req.endTime().minus(found.endDaysAgo() + values.size() - i, ChronoUnit.DAYS));
                    }
                    results.add(MetricDataResult.builder().id(q.id()).values(values).timestamps(timestamps).build());
                }
                return GetMetricDataResponse.builder().metricDataResults(results).build();
            }).when(client).getMetricData(any(GetMetricDataRequest.class));
            doAnswer(inv -> {
                ListMetricsRequest req = inv.getArgument(0);
                List<Metric> metrics = series.stream()
                        .filter(s -> s.namespace().equals(req.namespace())
                                && (req.metricName() == null || s.metric().equals(req.metricName())))
                        .map(s -> Metric.builder().namespace(s.namespace()).metricName(s.metric())
                                .dimensions(s.dims().entrySet().stream()
                                        .map(e -> Dimension.builder().name(e.getKey()).value(e.getValue()).build())
                                        .collect(Collectors.toList())).build())
                        .collect(Collectors.toList());
                return ListMetricsResponse.builder().metrics(metrics).build();
            }).when(client).listMetrics(any(ListMetricsRequest.class));
        }

        void put(String namespace, String metric, Map<String, String> dims, double... daily) {
            putEnding(namespace, metric, dims, 0, daily);
        }

        /** A series whose last day is {@code endDaysAgo} days before the window's end. */
        void putEnding(String namespace, String metric, Map<String, String> dims, int endDaysAgo, double... daily) {
            series.add(new Series(namespace, metric, Map.copyOf(dims),
                    Arrays.stream(daily).boxed().collect(Collectors.toList()), endDaysAgo));
        }

        void clear() {
            series.clear();
        }
    }
}
