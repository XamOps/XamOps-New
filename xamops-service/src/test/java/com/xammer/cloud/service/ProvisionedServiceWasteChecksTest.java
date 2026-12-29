package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.dto.DashboardData.WastedResource;
import com.xammer.cloud.service.ManagedServiceWasteChecksTest.FakeCloudWatch;
import com.xammer.cloud.service.pricing.AwsPriceCatalog;
import com.xammer.cloud.service.pricing.FixturePriceListSource;
import com.xammer.cloud.service.pricing.InMemoryPriceCatalogStore;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.bedrock.BedrockClient;
import software.amazon.awssdk.services.bedrock.model.ListProvisionedModelThroughputsRequest;
import software.amazon.awssdk.services.bedrock.model.ListProvisionedModelThroughputsResponse;
import software.amazon.awssdk.services.bedrock.model.ProvisionedModelSummary;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.cloudwatchlogs.model.DescribeLogStreamsRequest;
import software.amazon.awssdk.services.cloudwatchlogs.model.DescribeLogStreamsResponse;
import software.amazon.awssdk.services.cloudwatchlogs.model.LogStream;
import software.amazon.awssdk.services.databasemigration.DatabaseMigrationClient;
import software.amazon.awssdk.services.databasemigration.model.DescribeReplicationInstancesRequest;
import software.amazon.awssdk.services.databasemigration.model.DescribeReplicationInstancesResponse;
import software.amazon.awssdk.services.databasemigration.model.DescribeReplicationTasksRequest;
import software.amazon.awssdk.services.databasemigration.model.DescribeReplicationTasksResponse;
import software.amazon.awssdk.services.databasemigration.model.ReplicationInstance;
import software.amazon.awssdk.services.databasemigration.model.ReplicationTask;
import software.amazon.awssdk.services.databasemigration.model.ReplicationTaskStats;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.AssociationStatus;
import software.amazon.awssdk.services.ec2.model.AvailableCapacity;
import software.amazon.awssdk.services.ec2.model.ClientVpnEndpoint;
import software.amazon.awssdk.services.ec2.model.ClientVpnEndpointStatus;
import software.amazon.awssdk.services.ec2.model.DescribeClientVpnEndpointsRequest;
import software.amazon.awssdk.services.ec2.model.DescribeClientVpnEndpointsResponse;
import software.amazon.awssdk.services.ec2.model.DescribeClientVpnTargetNetworksRequest;
import software.amazon.awssdk.services.ec2.model.DescribeClientVpnTargetNetworksResponse;
import software.amazon.awssdk.services.ec2.model.DescribeHostsRequest;
import software.amazon.awssdk.services.ec2.model.DescribeHostsResponse;
import software.amazon.awssdk.services.ec2.model.DescribeVpnConnectionsRequest;
import software.amazon.awssdk.services.ec2.model.DescribeVpnConnectionsResponse;
import software.amazon.awssdk.services.ec2.model.Host;
import software.amazon.awssdk.services.ec2.model.HostInstance;
import software.amazon.awssdk.services.ec2.model.HostProperties;
import software.amazon.awssdk.services.ec2.model.InstanceCapacity;
import software.amazon.awssdk.services.ec2.model.Placement;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.ec2.model.TargetNetwork;
import software.amazon.awssdk.services.ec2.model.VpnConnection;
import software.amazon.awssdk.services.ec2.model.VpnConnectionOptions;
import software.amazon.awssdk.services.elasticbeanstalk.ElasticBeanstalkClient;
import software.amazon.awssdk.services.elasticbeanstalk.model.DescribeEnvironmentResourcesRequest;
import software.amazon.awssdk.services.elasticbeanstalk.model.DescribeEnvironmentResourcesResponse;
import software.amazon.awssdk.services.elasticbeanstalk.model.DescribeEnvironmentsRequest;
import software.amazon.awssdk.services.elasticbeanstalk.model.DescribeEnvironmentsResponse;
import software.amazon.awssdk.services.elasticbeanstalk.model.EnvironmentDescription;
import software.amazon.awssdk.services.elasticbeanstalk.model.EnvironmentResourceDescription;
import software.amazon.awssdk.services.elasticbeanstalk.model.EnvironmentTier;
import software.amazon.awssdk.services.elasticloadbalancing.ElasticLoadBalancingClient;
import software.amazon.awssdk.services.elasticloadbalancing.model.LoadBalancerDescription;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.LoadBalancerNotFoundException;
import software.amazon.awssdk.services.fsx.FSxClient;
import software.amazon.awssdk.services.fsx.model.DescribeFileSystemsRequest;
import software.amazon.awssdk.services.fsx.model.DescribeFileSystemsResponse;
import software.amazon.awssdk.services.fsx.model.DiskIopsConfiguration;
import software.amazon.awssdk.services.fsx.model.FileSystem;
import software.amazon.awssdk.services.fsx.model.LustreFileSystemConfiguration;
import software.amazon.awssdk.services.fsx.model.OntapFileSystemConfiguration;
import software.amazon.awssdk.services.fsx.model.OpenZFSFileSystemConfiguration;
import software.amazon.awssdk.services.fsx.model.WindowsFileSystemConfiguration;
import software.amazon.awssdk.services.globalaccelerator.GlobalAcceleratorClient;
import software.amazon.awssdk.services.globalaccelerator.model.Accelerator;
import software.amazon.awssdk.services.globalaccelerator.model.ListAcceleratorsRequest;
import software.amazon.awssdk.services.globalaccelerator.model.ListAcceleratorsResponse;
import software.amazon.awssdk.services.globalaccelerator.model.ListListenersRequest;
import software.amazon.awssdk.services.globalaccelerator.model.ListListenersResponse;
import software.amazon.awssdk.services.globalaccelerator.model.Listener;
import software.amazon.awssdk.services.lightsail.LightsailClient;
import software.amazon.awssdk.services.lightsail.model.Bundle;
import software.amazon.awssdk.services.lightsail.model.Disk;
import software.amazon.awssdk.services.lightsail.model.GetBundlesRequest;
import software.amazon.awssdk.services.lightsail.model.GetBundlesResponse;
import software.amazon.awssdk.services.lightsail.model.GetDisksRequest;
import software.amazon.awssdk.services.lightsail.model.GetDisksResponse;
import software.amazon.awssdk.services.lightsail.model.GetInstanceMetricDataRequest;
import software.amazon.awssdk.services.lightsail.model.GetInstanceMetricDataResponse;
import software.amazon.awssdk.services.lightsail.model.GetInstancesRequest;
import software.amazon.awssdk.services.lightsail.model.GetInstancesResponse;
import software.amazon.awssdk.services.lightsail.model.GetStaticIpsRequest;
import software.amazon.awssdk.services.lightsail.model.GetStaticIpsResponse;
import software.amazon.awssdk.services.lightsail.model.MetricDatapoint;
import software.amazon.awssdk.services.lightsail.model.StaticIp;
import software.amazon.awssdk.services.mq.MqClient;
import software.amazon.awssdk.services.mq.model.BrokerSummary;
import software.amazon.awssdk.services.mq.model.DescribeBrokerRequest;
import software.amazon.awssdk.services.mq.model.DescribeBrokerResponse;
import software.amazon.awssdk.services.mq.model.ListBrokersRequest;
import software.amazon.awssdk.services.mq.model.ListBrokersResponse;
import software.amazon.awssdk.services.sagemaker.SageMakerClient;
import software.amazon.awssdk.services.sagemaker.model.DescribeNotebookInstanceRequest;
import software.amazon.awssdk.services.sagemaker.model.DescribeNotebookInstanceResponse;
import software.amazon.awssdk.services.sagemaker.model.ListNotebookInstancesRequest;
import software.amazon.awssdk.services.sagemaker.model.ListNotebookInstancesResponse;
import software.amazon.awssdk.services.sagemaker.model.NotebookInstanceSummary;
import software.amazon.awssdk.services.transfer.TransferClient;
import software.amazon.awssdk.services.transfer.model.DescribeServerRequest;
import software.amazon.awssdk.services.transfer.model.DescribeServerResponse;
import software.amazon.awssdk.services.transfer.model.DescribedServer;
import software.amazon.awssdk.services.transfer.model.ListHostKeysRequest;
import software.amazon.awssdk.services.transfer.model.ListHostKeysResponse;
import software.amazon.awssdk.services.transfer.model.ListServersRequest;
import software.amazon.awssdk.services.transfer.model.ListServersResponse;
import software.amazon.awssdk.services.transfer.model.ListedHostKey;
import software.amazon.awssdk.services.transfer.model.ListedServer;
import software.amazon.awssdk.services.workspaces.WorkSpacesClient;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspaceBundlesRequest;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspaceBundlesResponse;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspaceImagesRequest;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspaceImagesResponse;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspacesConnectionStatusRequest;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspacesConnectionStatusResponse;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspacesRequest;
import software.amazon.awssdk.services.workspaces.model.DescribeWorkspacesResponse;
import software.amazon.awssdk.services.workspaces.model.Workspace;
import software.amazon.awssdk.services.workspaces.model.WorkspaceBundle;
import software.amazon.awssdk.services.workspaces.model.WorkspaceConnectionStatus;
import software.amazon.awssdk.services.workspaces.model.WorkspaceImage;
import software.amazon.awssdk.services.workspaces.model.WorkspaceProperties;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ProvisionedServiceWasteChecks} against SDK clients answering like AWS, CloudWatch series laid out
 * day by day, and the real price catalog over the Price List's answers recorded on 2026-12-29 (the rates
 * are in {@code AwsPriceQueriesLiveDataTest}). The clients run their real paginators; only the AWS
 * operations underneath are stubbed.
 *
 * <p>Each check is shown to report an idle resource at its Mumbai price (Bedrock at N. Virginia's, the
 * only region of the four that lists it), and not to report one that was used, one whose evidence has
 * gaps, one younger than the window, or the kinds it leaves alone.
 */
class ProvisionedServiceWasteChecksTest {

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
    private ProvisionedServiceWasteChecks checks;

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
        checks = new ProvisionedServiceWasteChecks(aws, pricing, () -> NOW);
    }

    private static <T> T client(Class<T> type) {
        return mock(type, CALLS_REAL_METHODS);
    }

    private static double[] days(int n, double value) {
        double[] out = new double[n];
        Arrays.fill(out, value);
        return out;
    }

    private static double[] daysEndingWith(int n, double value, double last) {
        double[] out = days(n, value);
        out[n - 1] = last;
        return out;
    }

    private static void assertPriced(WastedResource r, String type, double monthly) {
        assertPricedIn(r, type, monthly, REGION);
    }

    private static void assertPricedIn(WastedResource r, String type, double monthly, String region) {
        assertThat(r.getResourceType()).isEqualTo(type);
        assertThat(r.isSavingsUnknown()).as("priced").isFalse();
        assertThat(r.getMonthlySavings()).isCloseTo(monthly, within(1e-6));
        assertThat(r.isAdvisoryOnly()).as("recommendation only").isTrue();
        assertThat(r.getRegion()).isEqualTo(region);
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
                .containsAll(ProvisionedServiceWasteChecks.RESOURCE_TYPES);
        assertThat(ProvisionedServiceWasteChecks.RESOURCE_TYPES).hasSize(15)
                .doesNotContainAnyElementsOf(ManagedServiceWasteChecks.RESOURCE_TYPES);
    }

    @Test
    @DisplayName("helpers: DMS included storage, WorkSpaces OS names, ids out of ARNs, Lightsail memory, AWS times")
    void helpers() {
        assertThat(ProvisionedServiceWasteChecks.includedDmsStorageGb("dms.t3.medium")).isEqualTo(50);
        assertThat(ProvisionedServiceWasteChecks.includedDmsStorageGb("dms.r5.large")).isEqualTo(100);
        assertThat(ProvisionedServiceWasteChecks.includedDmsStorageGb("dms.c6i.large")).isEqualTo(-1);
        assertThat(ProvisionedServiceWasteChecks.includedDmsStorageGb(null)).isEqualTo(-1);
        assertThat(ProvisionedServiceWasteChecks.workSpaceOperatingSystem("WINDOWS_SERVER_2022")).isEqualTo("Windows");
        assertThat(ProvisionedServiceWasteChecks.workSpaceOperatingSystem("UBUNTU_22_04")).isEqualTo("Ubuntu Linux");
        assertThat(ProvisionedServiceWasteChecks.workSpaceOperatingSystem("AMAZON_LINUX_2")).isEqualTo("Amazon Linux");
        assertThat(ProvisionedServiceWasteChecks.workSpaceOperatingSystem("RHEL_8")).isEqualTo("Red Hat Enterprise Linux");
        assertThat(ProvisionedServiceWasteChecks.workSpaceOperatingSystem("ROCKY_8")).isEqualTo("Rocky Linux");
        assertThat(ProvisionedServiceWasteChecks.workSpaceOperatingSystem("SOMETHING_NEW")).isNull();
        assertThat(ProvisionedServiceWasteChecks.acceleratorId(
                "arn:aws:globalaccelerator::111122223333:accelerator/1234abcd-abcd-1234-abcd-1234abcdefgh"))
                .isEqualTo("1234abcd-abcd-1234-abcd-1234abcdefgh");
        assertThat(ProvisionedServiceWasteChecks.modelIdOf(
                "arn:aws:bedrock:us-east-1::foundation-model/amazon.nova-pro-v1:0:300k")).isEqualTo("amazon.nova-pro-v1:0:300k");
        assertThat(ProvisionedServiceWasteChecks.lightsailMemory(0.5f)).isEqualTo("0.5GB");
        assertThat(ProvisionedServiceWasteChecks.lightsailMemory(16f)).isEqualTo("16GB");
        assertThat(ProvisionedServiceWasteChecks.parseAwsTime("2026-06-12T09:15:42"))
                .isEqualTo(Instant.parse("2026-06-12T09:15:42Z"));
        assertThat(ProvisionedServiceWasteChecks.parseAwsTime("2026-06-12T09:15:42Z"))
                .isEqualTo(Instant.parse("2026-06-12T09:15:42Z"));
        assertThat(ProvisionedServiceWasteChecks.parseAwsTime("2026-06-12T14:45:42+05:30"))
                .isEqualTo(Instant.parse("2026-06-12T09:15:42Z"));
        assertThat(ProvisionedServiceWasteChecks.parseAwsTime("yesterday")).isNull();
        assertThat(ProvisionedServiceWasteChecks.parseAwsTime(null)).isNull();
    }

    // ── Amazon MQ ───────────────────────────────────────────────────────────────────

    @Nested
    class AmazonMq {
        private final MqClient mq = client(MqClient.class);
        private final Map<String, String> replication = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getMqClient(any(), anyString())).thenReturn(mq);
            doAnswer(inv -> {
                DescribeBrokerRequest req = inv.getArgument(0);
                return DescribeBrokerResponse.builder().brokerId(req.brokerId())
                        .dataReplicationMode(replication.getOrDefault(req.brokerId(), "NONE")).build();
            }).when(mq).describeBroker(any(DescribeBrokerRequest.class));
        }

        private BrokerSummary.Builder broker(String name) {
            return BrokerSummary.builder().brokerId("b-" + name).brokerName(name)
                    .brokerArn("arn:aws:mq:ap-south-1:111122223333:broker:" + name + ":b-" + name)
                    .brokerState("RUNNING").engineType("ACTIVEMQ").deploymentMode("SINGLE_INSTANCE")
                    .hostInstanceType("mq.m5.large").created(OLD);
        }

        private void brokers(BrokerSummary... bs) {
            doReturn(ListBrokersResponse.builder().brokerSummaries(bs).build()).when(mq).listBrokers(any(ListBrokersRequest.class));
        }

        private void connections(String instance, double... daily) {
            cw.put("AWS/AmazonMQ", "CurrentConnectionsCount", Map.of("Broker", instance), daily);
        }

        @Test
        @DisplayName("ActiveMQ with no connection all month: Mumbai's $0.303/hour for mq.m5.large, storage left out")
        void idleActiveMq() {
            brokers(broker("orders").build());
            connections("orders-1", days(30, 0));

            WastedResource r = checks.idleMqBrokers(account, REGION).get(0);

            assertPriced(r, "Amazon MQ Broker", 0.303 * HOURS);
            assertThat(r.getResourceId()).isEqualTo("b-orders");
            assertThat(r.getReason()).contains("ActiveMQ, single instance, mq.m5.large").contains("storage");
        }

        @Test
        @DisplayName("a RabbitMQ cluster is priced as its three-node product, $0.909/hour")
        void idleRabbitCluster() {
            brokers(broker("events").engineType("RABBITMQ").deploymentMode("CLUSTER_MULTI_AZ").build());
            cw.put("AWS/AmazonMQ", "ConnectionCount", Map.of("Broker", "events"), days(30, 0));

            WastedResource r = checks.idleMqBrokers(account, REGION).get(0);

            assertPriced(r, "Amazon MQ Broker", 0.909 * HOURS);
            assertThat(r.getReason()).contains("RabbitMQ, cluster");
        }

        @Test
        @DisplayName("a broker restart's advisory messages are not use; a client connection advisory is")
        void advisoryTopics() {
            brokers(broker("quiet").build(), broker("blinked").build());
            connections("quiet-1", days(30, 0));
            connections("blinked-1", days(30, 0));
            cw.put("AWS/AmazonMQ", "EnqueueCount", Map.of("Broker", "quiet-1", "Topic", "ActiveMQ.Advisory.MasterBroker"),
                    daysEndingWith(30, 0, 1));
            cw.put("AWS/AmazonMQ", "EnqueueCount", Map.of("Broker", "blinked-1", "Topic", "ActiveMQ.Advisory.Connection"),
                    daysEndingWith(30, 0, 1));

            assertThat(checks.idleMqBrokers(account, REGION)).extracting(WastedResource::getResourceName)
                    .containsExactly("quiet");
        }

        @Test
        @DisplayName("a connection on one day, a message to a queue, gaps, a young broker or a DR replica: not reported")
        void notReported() {
            brokers(broker("busy").build(), broker("sending").build(), broker("gappy").build(),
                    broker("young").created(RECENT).build(), broker("replica").build(),
                    broker("stopped").brokerState("REBOOT_IN_PROGRESS").build());
            connections("busy-1", daysEndingWith(30, 0, 3));
            connections("sending-1", days(30, 0));
            cw.put("AWS/AmazonMQ", "EnqueueCount", Map.of("Broker", "sending-1", "Queue", "orders"), daysEndingWith(30, 0, 9));
            connections("gappy-1", days(20, 0));
            connections("young-1", days(10, 0));
            connections("replica-1", days(30, 0));
            replication.put("b-replica", "CRDR");

            assertThat(checks.idleMqBrokers(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("an instance type the price list does not have is reported unpriced, never at another's rate")
        void unpriced() {
            brokers(broker("graviton").hostInstanceType("mq.m7g.large").build());
            connections("graviton-1", days(30, 0));
            assertUnpriced(checks.idleMqBrokers(account, REGION).get(0));
        }
    }

    // ── DMS ─────────────────────────────────────────────────────────────────────────

    @Nested
    class Dms {
        private final DatabaseMigrationClient dms = client(DatabaseMigrationClient.class);

        @BeforeEach
        void wire() {
            when(aws.getDatabaseMigrationClient(any(), anyString())).thenReturn(dms);
            tasks();
        }

        private ReplicationInstance.Builder instance(String id) {
            return ReplicationInstance.builder().replicationInstanceIdentifier(id)
                    .replicationInstanceArn("arn:aws:dms:ap-south-1:111122223333:rep:" + id.toUpperCase())
                    .replicationInstanceClass("dms.t3.medium").replicationInstanceStatus("available")
                    .instanceCreateTime(OLD).allocatedStorage(100).multiAZ(false);
        }

        private void instances(ReplicationInstance... is) {
            doReturn(DescribeReplicationInstancesResponse.builder().replicationInstances(is).build())
                    .when(dms).describeReplicationInstances(any(DescribeReplicationInstancesRequest.class));
        }

        private void tasks(ReplicationTask... ts) {
            doReturn(DescribeReplicationTasksResponse.builder().replicationTasks(ts).build())
                    .when(dms).describeReplicationTasks(any(DescribeReplicationTasksRequest.class));
        }

        private ReplicationTask.Builder task(String instanceId, String status, Instant stopped) {
            return ReplicationTask.builder().replicationTaskIdentifier("task-" + instanceId)
                    .replicationInstanceArn("arn:aws:dms:ap-south-1:111122223333:rep:" + instanceId.toUpperCase())
                    .status(status).replicationTaskCreationDate(OLD).replicationTaskStartDate(OLD)
                    .replicationTaskStats(ReplicationTaskStats.builder().stopDate(stopped).build());
        }

        @Test
        @DisplayName("no tasks: Mumbai's $0.106/hour for dms.t3.medium plus 50 GB beyond the 50 included at $0.114")
        void idleNoTasks() {
            instances(instance("ri-empty").build());

            WastedResource r = checks.idleDmsReplicationInstances(account, REGION).get(0);

            assertPriced(r, "DMS Replication Instance", 0.106 * HOURS + 50 * 0.114);
            assertThat(r.getReason()).contains("no replication tasks").contains("dms.t3.medium");
        }

        @Test
        @DisplayName("one task stopped since before the window: reported, said in the singular")
        void idleStoppedTask() {
            instances(instance("ri-old").allocatedStorage(50).build());
            tasks(task("ri-old", "stopped", OLD.plus(1, ChronoUnit.DAYS)).build());

            WastedResource r = checks.idleDmsReplicationInstances(account, REGION).get(0);

            assertPriced(r, "DMS Replication Instance", 0.106 * HOURS);
            assertThat(r.getReason()).contains("its one replication task has not run in 30 days");
        }

        @Test
        @DisplayName("Multi-AZ: its own rate, and storage above the included amount said to be left out")
        void multiAz() {
            instances(instance("ri-maz").multiAZ(true).build());

            WastedResource r = checks.idleDmsReplicationInstances(account, REGION).get(0);

            assertPriced(r, "DMS Replication Instance", 0.212 * HOURS);
            assertThat(r.getReason()).contains("Multi-AZ").contains("storage beyond what the instance includes is not included");
        }

        @Test
        @DisplayName("a running task, one stopped in the window, task metrics, a young or free instance: not reported")
        void notReported() {
            instances(instance("ri-running").build(), instance("ri-recent").build(), instance("ri-metrics").build(),
                    instance("ri-young").instanceCreateTime(RECENT).build(),
                    instance("ri-free").freeUntil(NOW.plus(5, ChronoUnit.DAYS)).build(),
                    instance("ri-modifying").replicationInstanceStatus("modifying").build());
            tasks(task("ri-running", "running", null).build(), task("ri-recent", "stopped", RECENT).build());
            cw.put("AWS/DMS", "CDCLatencySource", Map.of("ReplicationInstanceIdentifier", "ri-metrics",
                    "ReplicationTaskIdentifier", "ABCDEF"), days(3, 0));

            assertThat(checks.idleDmsReplicationInstances(account, REGION)).isEmpty();
        }
    }

    // ── FSx ─────────────────────────────────────────────────────────────────────────

    @Nested
    class Fsx {
        private final FSxClient fsx = client(FSxClient.class);

        @BeforeEach
        void wire() {
            when(aws.getFsxClient(any(), anyString())).thenReturn(fsx);
        }

        private void systems(FileSystem... fs) {
            doReturn(DescribeFileSystemsResponse.builder().fileSystems(fs).build())
                    .when(fsx).describeFileSystems(any(DescribeFileSystemsRequest.class));
        }

        private FileSystem.Builder windows(String id) {
            return FileSystem.builder().fileSystemId(id).fileSystemType("WINDOWS").lifecycle("AVAILABLE")
                    .creationTime(OLD).storageCapacity(32).storageType("SSD")
                    .windowsConfiguration(WindowsFileSystemConfiguration.builder().deploymentType("SINGLE_AZ_2")
                            .throughputCapacity(32).diskIopsConfiguration(DiskIopsConfiguration.builder()
                                    .mode("USER_PROVISIONED").iops(3000L).build()).build())
                    .tags(software.amazon.awssdk.services.fsx.model.Tag.builder().key("Name").value("shares-" + id).build());
        }

        private void alive(String id, int n) {
            cw.put("AWS/FSx", "FreeStorageCapacity", Map.of("FileSystemId", id), days(n, 3e10));
        }

        @Test
        @DisplayName("Windows: storage, throughput and IOPS above 3 per GB, each at Mumbai's rate")
        void idleWindows() {
            systems(windows("fs-win").build());
            alive("fs-win", 30);

            WastedResource r = checks.idleFsxFileSystems(account, REGION).get(0);

            assertPriced(r, "FSx File System", 32 * 0.13 + 32 * 2.2 + (3000 - 96) * 0.0132);
            assertThat(r.getResourceName()).isEqualTo("shares-fs-win");
            assertThat(r.getReason()).contains("Windows File Server").contains("32 GB SSD, 32 MB/s").contains("backups");
        }

        @Test
        @DisplayName("Lustre scratch is its storage; ONTAP is storage and throughput, capacity pool said to be left out")
        void idleLustreAndOntap() {
            systems(FileSystem.builder().fileSystemId("fs-lustre").fileSystemType("LUSTRE").lifecycle("AVAILABLE")
                            .creationTime(OLD).storageCapacity(1200).storageType("SSD")
                            .lustreConfiguration(LustreFileSystemConfiguration.builder().deploymentType("SCRATCH_2").build())
                            .build(),
                    FileSystem.builder().fileSystemId("fs-ontap").fileSystemType("ONTAP").lifecycle("AVAILABLE")
                            .creationTime(OLD).storageCapacity(1024).storageType("SSD")
                            .ontapConfiguration(OntapFileSystemConfiguration.builder().deploymentType("MULTI_AZ_1")
                                    .throughputCapacity(128).haPairs(1).build())
                            .build());
            alive("fs-lustre", 30);
            alive("fs-ontap", 30);

            List<WastedResource> found = checks.idleFsxFileSystems(account, REGION);

            assertPriced(found.get(0), "FSx File System", 1200 * 0.14);
            assertThat(found.get(0).getResourceName()).isEqualTo("fs-lustre");
            assertPriced(found.get(1), "FSx File System", 1024 * 0.25 + 128 * 1.2);
            assertThat(found.get(1).getReason()).contains("capacity pool");
        }

        @Test
        @DisplayName("scale-out ONTAP and OpenZFS Intelligent-Tiering are reported unpriced")
        void unpriced() {
            systems(FileSystem.builder().fileSystemId("fs-scale").fileSystemType("ONTAP").lifecycle("AVAILABLE")
                            .creationTime(OLD).storageCapacity(2048).storageType("SSD")
                            .ontapConfiguration(OntapFileSystemConfiguration.builder().deploymentType("SINGLE_AZ_2")
                                    .throughputCapacityPerHAPair(1536).haPairs(2).build()).build(),
                    FileSystem.builder().fileSystemId("fs-int").fileSystemType("OPENZFS").lifecycle("AVAILABLE")
                            .creationTime(OLD).storageCapacity(0).storageType("INTELLIGENT_TIERING")
                            .openZFSConfiguration(OpenZFSFileSystemConfiguration.builder().deploymentType("MULTI_AZ_1")
                                    .throughputCapacity(1280).build()).build());
            alive("fs-scale", 30);
            alive("fs-int", 30);

            List<WastedResource> found = checks.idleFsxFileSystems(account, REGION);
            assertThat(found).hasSize(2);
            found.forEach(ProvisionedServiceWasteChecksTest::assertUnpriced);
        }

        @Test
        @DisplayName("a read on one day, a client connection, gaps, or a young file system: not reported")
        void notReported() {
            systems(windows("fs-read").build(), windows("fs-mounted").build(), windows("fs-gappy").build(),
                    windows("fs-young").creationTime(RECENT).build(), windows("fs-creating").lifecycle("CREATING").build());
            alive("fs-read", 30);
            cw.put("AWS/FSx", "DataReadBytes", Map.of("FileSystemId", "fs-read"), daysEndingWith(30, 0, 4096));
            alive("fs-mounted", 30);
            cw.put("AWS/FSx", "ClientConnections", Map.of("FileSystemId", "fs-mounted"), daysEndingWith(30, 0, 2));
            alive("fs-gappy", 20);
            alive("fs-young", 10);

            assertThat(checks.idleFsxFileSystems(account, REGION)).isEmpty();
        }
    }

    // ── WorkSpaces ──────────────────────────────────────────────────────────────────

    @Nested
    class WorkSpaces {
        private final WorkSpacesClient ws = client(WorkSpacesClient.class);
        private final Map<String, WorkspaceConnectionStatus> status = new HashMap<>();
        private final Map<String, WorkspaceBundle> bundles = new HashMap<>();
        private final Map<String, WorkspaceImage> images = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getWorkSpacesClient(any(), anyString())).thenReturn(ws);
            doAnswer(inv -> {
                DescribeWorkspacesConnectionStatusRequest req = inv.getArgument(0);
                return DescribeWorkspacesConnectionStatusResponse.builder().workspacesConnectionStatus(
                        req.workspaceIds().stream().filter(status::containsKey).map(status::get).toList()).build();
            }).when(ws).describeWorkspacesConnectionStatus(any(DescribeWorkspacesConnectionStatusRequest.class));
            doAnswer(inv -> {
                DescribeWorkspaceBundlesRequest req = inv.getArgument(0);
                return DescribeWorkspaceBundlesResponse.builder().bundles(
                        req.bundleIds().stream().filter(bundles::containsKey).map(bundles::get).toList()).build();
            }).when(ws).describeWorkspaceBundles(any(DescribeWorkspaceBundlesRequest.class));
            doAnswer(inv -> {
                DescribeWorkspaceImagesRequest req = inv.getArgument(0);
                return DescribeWorkspaceImagesResponse.builder().images(
                        req.imageIds().stream().filter(images::containsKey).map(images::get).toList()).build();
            }).when(ws).describeWorkspaceImages(any(DescribeWorkspaceImagesRequest.class));
            bundles.put("wsb-std-win", WorkspaceBundle.builder().bundleId("wsb-std-win").owner("AMAZON")
                    .name("Standard with Windows 10 (Server 2022 based)").description("Windows 10 desktop").imageId("wsi-aws").build());
            bundles.put("wsb-std-al2", WorkspaceBundle.builder().bundleId("wsb-std-al2").owner("AMAZON")
                    .name("Standard with Amazon Linux 2").description("Amazon Linux 2").imageId("wsi-aws-al2").build());
        }

        private Workspace.Builder space(String id, String bundle, String compute, String mode, String os) {
            return Workspace.builder().workspaceId(id).userName("user-" + id).bundleId(bundle).state("AVAILABLE")
                    .workspaceProperties(WorkspaceProperties.builder().computeTypeName(compute).runningMode(mode)
                            .operatingSystemName(os).rootVolumeSizeGib(80).userVolumeSizeGib(50).build());
        }

        private Workspace.Builder windows(String id) {
            return space(id, "wsb-std-win", "STANDARD", "ALWAYS_ON", "WINDOWS_SERVER_2022");
        }

        private void spaces(Workspace... w) {
            doReturn(DescribeWorkspacesResponse.builder().workspaces(w).build())
                    .when(ws).describeWorkspaces(any(DescribeWorkspacesRequest.class));
        }

        private void lastConnected(String id, Instant at) {
            status.put(id, WorkspaceConnectionStatus.builder().workspaceId(id).connectionState("DISCONNECTED")
                    .lastKnownUserConnectionTimestamp(at).build());
        }

        @Test
        @DisplayName("last user connection months ago: Mumbai's Standard Windows AlwaysOn month, $49")
        void idleAlwaysOn() {
            spaces(windows("ws-1").build());
            lastConnected("ws-1", OLD);

            WastedResource r = checks.unusedWorkSpaces(account, REGION).get(0);

            assertPriced(r, "WorkSpace", 49);
            assertThat(r.getResourceName()).isEqualTo("user-ws-1");
            assertThat(r.getReason()).contains("no user connection since 2026-06-12").contains("STANDARD, ALWAYS_ON");
        }

        @Test
        @DisplayName("an AutoStop WorkSpace, stopped, is its monthly part only: $14 for Amazon Linux Standard")
        void idleAutoStop() {
            spaces(space("ws-al2", "wsb-std-al2", "STANDARD", "AUTO_STOP", "AMAZON_LINUX_2").state("STOPPED").build());
            lastConnected("ws-al2", OLD);

            assertPriced(checks.unusedWorkSpaces(account, REGION).get(0), "WorkSpace", 14);
        }

        @Test
        @DisplayName("never connected: reported once it has reported 28 days, Available and Stopped days together")
        void neverConnected() {
            spaces(windows("ws-union").build(), windows("ws-overlap").build());
            status.put("ws-union", WorkspaceConnectionStatus.builder().workspaceId("ws-union").build());
            status.put("ws-overlap", WorkspaceConnectionStatus.builder().workspaceId("ws-overlap").build());
            cw.putEnding("AWS/WorkSpaces", "Available", Map.of("WorkspaceId", "ws-union"), 20, days(10, 1));
            cw.putEnding("AWS/WorkSpaces", "Stopped", Map.of("WorkspaceId", "ws-union"), 0, days(20, 1));
            cw.put("AWS/WorkSpaces", "Available", Map.of("WorkspaceId", "ws-overlap"), days(20, 1));
            cw.put("AWS/WorkSpaces", "Stopped", Map.of("WorkspaceId", "ws-overlap"), days(20, 1));

            List<WastedResource> found = checks.unusedWorkSpaces(account, REGION);

            assertThat(found).extracting(WastedResource::getResourceId).containsExactly("ws-union");
            assertThat(found.get(0).getReason()).contains("no user has connected in the 30 days it has reported");
        }

        @Test
        @DisplayName("a custom Windows bundle on a dedicated image is the BYOL rate, $45, with add-ons said to be left out")
        void customBundle() {
            bundles.put("wsb-custom", WorkspaceBundle.builder().bundleId("wsb-custom").owner(ACCOUNT_ID)
                    .name("finance-desktop").description("our image").imageId("wsi-byol").build());
            images.put("wsi-byol", WorkspaceImage.builder().imageId("wsi-byol").requiredTenancy("DEDICATED").build());
            spaces(space("ws-byol", "wsb-custom", "STANDARD", "ALWAYS_ON", "WINDOWS_10").build());
            lastConnected("ws-byol", OLD);

            WastedResource r = checks.unusedWorkSpaces(account, REGION).get(0);

            assertPriced(r, "WorkSpace", 45);
            assertThat(r.getReason()).contains("software add-ons");
        }

        @Test
        @DisplayName("an Office bundle, a Graphics bundle and a manual running mode are reported unpriced")
        void unpriced() {
            bundles.put("wsb-office", WorkspaceBundle.builder().bundleId("wsb-office").owner("AMAZON")
                    .name("Standard with Windows 10 and Office 2019 Professional Plus").description("Office").imageId("wsi-o").build());
            spaces(space("ws-office", "wsb-office", "STANDARD", "ALWAYS_ON", "WINDOWS_SERVER_2019").build(),
                    space("ws-gfx", "wsb-std-win", "GRAPHICS_G4DN", "ALWAYS_ON", "WINDOWS_SERVER_2022").build(),
                    space("ws-manual", "wsb-std-win", "STANDARD", "MANUAL", "WINDOWS_SERVER_2022").build());
            lastConnected("ws-office", OLD);
            lastConnected("ws-gfx", OLD);
            lastConnected("ws-manual", OLD);

            List<WastedResource> found = checks.unusedWorkSpaces(account, REGION);
            assertThat(found).hasSize(3);
            found.forEach(ProvisionedServiceWasteChecksTest::assertUnpriced);
        }

        @Test
        @DisplayName("a recent connection, a session in the window, too few days reported, or pending: not reported")
        void notReported() {
            spaces(windows("ws-recent").build(), windows("ws-session").build(), windows("ws-connected").build(),
                    windows("ws-new").build(), windows("ws-pending").state("PENDING").build());
            lastConnected("ws-recent", RECENT);
            lastConnected("ws-session", OLD);
            cw.put("AWS/WorkSpaces", "ConnectionSuccess", Map.of("WorkspaceId", "ws-session"), daysEndingWith(30, 0, 1));
            lastConnected("ws-connected", OLD);
            cw.put("AWS/WorkSpaces", "UserConnected", Map.of("WorkspaceId", "ws-connected"), days(30, 1));
            status.put("ws-new", WorkspaceConnectionStatus.builder().workspaceId("ws-new").build());
            cw.put("AWS/WorkSpaces", "Available", Map.of("WorkspaceId", "ws-new"), days(12, 1));
            lastConnected("ws-pending", OLD);

            assertThat(checks.unusedWorkSpaces(account, REGION)).isEmpty();
        }
    }

    // ── Transfer Family ─────────────────────────────────────────────────────────────

    @Nested
    class Transfer {
        private final TransferClient transfer = client(TransferClient.class);
        private final Map<String, Instant> hostKeyImported = new HashMap<>();
        private final Map<String, DescribedServer> described = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getTransferClient(any(), anyString())).thenReturn(transfer);
            doAnswer(inv -> {
                ListHostKeysRequest req = inv.getArgument(0);
                Instant at = hostKeyImported.get(req.serverId());
                return ListHostKeysResponse.builder().serverId(req.serverId()).hostKeys(at == null ? List.of()
                        : List.of(ListedHostKey.builder().hostKeyId("key-" + req.serverId()).dateImported(at).build())).build();
            }).when(transfer).listHostKeys(any(ListHostKeysRequest.class));
            doAnswer(inv -> {
                DescribeServerRequest req = inv.getArgument(0);
                return DescribeServerResponse.builder().server(described.get(req.serverId())).build();
            }).when(transfer).describeServer(any(DescribeServerRequest.class));
        }

        private void server(String id, String state, Instant created, String... protocols) {
            hostKeyImported.put(id, created);
            described.put(id, DescribedServer.builder().serverId(id).arn("arn:aws:transfer:ap-south-1:111122223333:server/" + id)
                    .state(state).domain("S3").protocolsWithStrings(protocols).build());
        }

        private void list(String... ids) {
            doReturn(ListServersResponse.builder().servers(Arrays.stream(ids).map(id -> ListedServer.builder()
                    .serverId(id).arn("arn:aws:transfer:ap-south-1:111122223333:server/" + id)
                    .state(described.get(id) == null ? "ONLINE" : described.get(id).stateAsString()).build()).toList()).build())
                    .when(transfer).listServers(any(ListServersRequest.class));
        }

        @Test
        @DisplayName("no data point all month: one protocol-hour per enabled protocol, 2 × $0.30")
        void idle() {
            server("s-idle", "ONLINE", OLD, "SFTP", "FTPS");
            list("s-idle");

            WastedResource r = checks.idleTransferServers(account, REGION).get(0);

            assertPriced(r, "Transfer Family Server", 2 * 0.30 * HOURS);
            assertThat(r.getReason()).startsWith("Idle Transfer Family server: no connections in 30 days (SFTP, FTPS to S3)");
        }

        @Test
        @DisplayName("a stopped server is still billed, and says so")
        void stopped() {
            server("s-off", "OFFLINE", OLD, "SFTP");
            list("s-off");

            WastedResource r = checks.idleTransferServers(account, REGION).get(0);

            assertPriced(r, "Transfer Family Server", 0.30 * HOURS);
            assertThat(r.getReason()).startsWith("Stopped Transfer Family server, billed until deleted");
        }

        @Test
        @DisplayName("a zero data point (a connection that moved nothing), a workflow run, a young server or no host key: not reported")
        void notReported() {
            server("s-zero", "ONLINE", OLD, "SFTP");
            server("s-workflow", "ONLINE", OLD, "SFTP");
            server("s-young", "ONLINE", RECENT, "SFTP");
            server("s-nokey", "ONLINE", null, "FTPS");
            list("s-zero", "s-workflow", "s-young", "s-nokey");
            cw.put("AWS/Transfer", "BytesIn", Map.of("ServerId", "s-zero"), 0);
            cw.put("AWS/Transfer", "OnUploadExecutionsStarted", Map.of("ServerId", "s-workflow"), 1);

            assertThat(checks.idleTransferServers(account, REGION)).isEmpty();
        }
    }

    // ── Client VPN ──────────────────────────────────────────────────────────────────

    @Nested
    class ClientVpn {
        private final Ec2Client ec2 = client(Ec2Client.class);
        private final Map<String, Integer> associations = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
            doAnswer(inv -> {
                DescribeClientVpnTargetNetworksRequest req = inv.getArgument(0);
                int n = associations.getOrDefault(req.clientVpnEndpointId(), 0);
                List<TargetNetwork> networks = new java.util.ArrayList<>();
                for (int i = 0; i < n; i++) {
                    networks.add(TargetNetwork.builder().associationId("cvpn-assoc-" + i).targetNetworkId("subnet-" + i)
                            .status(AssociationStatus.builder().code("associated").build()).build());
                }
                networks.add(TargetNetwork.builder().associationId("cvpn-assoc-gone").targetNetworkId("subnet-x")
                        .status(AssociationStatus.builder().code("disassociated").build()).build());
                return DescribeClientVpnTargetNetworksResponse.builder().clientVpnTargetNetworks(networks).build();
            }).when(ec2).describeClientVpnTargetNetworks(any(DescribeClientVpnTargetNetworksRequest.class));
        }

        private ClientVpnEndpoint endpoint(String id, String created) {
            return ClientVpnEndpoint.builder().clientVpnEndpointId(id).creationTime(created)
                    .status(ClientVpnEndpointStatus.builder().code("available").build()).build();
        }

        private void endpoints(ClientVpnEndpoint... es) {
            doReturn(DescribeClientVpnEndpointsResponse.builder().clientVpnEndpoints(es).build())
                    .when(ec2).describeClientVpnEndpoints(any(DescribeClientVpnEndpointsRequest.class));
        }

        private void connections(String id, double... daily) {
            cw.put("AWS/ClientVPN", "ActiveConnectionsCount", Map.of("Endpoint", id), daily);
        }

        @Test
        @DisplayName("no connection all month: each associated subnet at Mumbai's $0.15/hour, not the us-east-1 $0.10")
        void idle() {
            endpoints(endpoint("cvpn-endpoint-1", "2026-03-02T10:11:12"));
            associations.put("cvpn-endpoint-1", 2);
            connections("cvpn-endpoint-1", days(30, 0));

            WastedResource r = checks.idleClientVpnEndpoints(account, REGION).get(0);

            assertPriced(r, "Client VPN Endpoint", 2 * 0.15 * HOURS);
            assertThat(r.getReason()).contains("2 subnet associations");
        }

        @Test
        @DisplayName("a connection on one day, bytes, gaps, a young endpoint or no association: not reported")
        void notReported() {
            endpoints(endpoint("cvpn-endpoint-busy", "2026-03-02T10:11:12"), endpoint("cvpn-endpoint-bytes", "2026-03-02T10:11:12"),
                    endpoint("cvpn-endpoint-gappy", "2026-03-02T10:11:12"), endpoint("cvpn-endpoint-young", "2026-12-20T10:11:12"),
                    endpoint("cvpn-endpoint-bare", "2026-03-02T10:11:12"));
            for (String id : List.of("cvpn-endpoint-busy", "cvpn-endpoint-bytes", "cvpn-endpoint-gappy", "cvpn-endpoint-young")) {
                associations.put(id, 1);
            }
            connections("cvpn-endpoint-busy", daysEndingWith(30, 0, 1));
            connections("cvpn-endpoint-bytes", days(30, 0));
            cw.put("AWS/ClientVPN", "IngressBytes", Map.of("Endpoint", "cvpn-endpoint-bytes"), daysEndingWith(30, 0, 512));
            connections("cvpn-endpoint-gappy", days(20, 0));
            connections("cvpn-endpoint-young", days(9, 0));
            connections("cvpn-endpoint-bare", days(30, 0));

            assertThat(checks.idleClientVpnEndpoints(account, REGION)).isEmpty();
        }
    }

    // ── Site-to-Site VPN ────────────────────────────────────────────────────────────

    @Nested
    class SiteToSiteVpn {
        private final Ec2Client ec2 = client(Ec2Client.class);

        @BeforeEach
        void wire() {
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
        }

        private VpnConnection.Builder vpn(String id) {
            return VpnConnection.builder().vpnConnectionId(id).state("available").type("ipsec.1").vpnGatewayId("vgw-1")
                    .options(VpnConnectionOptions.builder().tunnelBandwidth("standard").enableAcceleration(false).build());
        }

        private void vpns(VpnConnection... vs) {
            doReturn(DescribeVpnConnectionsResponse.builder().vpnConnections(vs).build())
                    .when(ec2).describeVpnConnections(any(DescribeVpnConnectionsRequest.class));
        }

        private void tunnels(String id, double... daily) {
            cw.put("AWS/VPN", "TunnelState", Map.of("VpnId", id), daily);
        }

        @Test
        @DisplayName("both tunnels down all month: $0.05/hour; large tunnels on a Transit Gateway $0.60, attachment left out")
        void idle() {
            vpns(vpn("vpn-down").build(), vpn("vpn-large").transitGatewayId("tgw-1").vpnGatewayId(null)
                    .options(VpnConnectionOptions.builder().tunnelBandwidth("large").build()).build());
            tunnels("vpn-down", days(30, 0));
            tunnels("vpn-large", days(30, 0));

            List<WastedResource> found = checks.idleVpnConnections(account, REGION);

            assertPriced(found.get(0), "Site-to-Site VPN Connection", 0.05 * HOURS);
            assertThat(found.get(0).getReason()).isEqualTo("Idle Site-to-Site VPN connection: every tunnel down for 30 days");
            assertPriced(found.get(1), "Site-to-Site VPN Connection", 0.60 * HOURS);
            assertThat(found.get(1).getReason())
                    .endsWith("(large tunnels; the Transit Gateway attachment hour is not included)");
        }

        @Test
        @DisplayName("an accelerated connection is billed with Global Accelerator: reported unpriced")
        void accelerated() {
            vpns(vpn("vpn-acc").transitGatewayId("tgw-1").options(VpnConnectionOptions.builder().enableAcceleration(true).build()).build());
            tunnels("vpn-acc", days(30, 0));
            assertUnpriced(checks.idleVpnConnections(account, REGION).get(0));
        }

        @Test
        @DisplayName("one tunnel up for part of a day, a tunnel series up, or gaps: not reported")
        void notReported() {
            vpns(vpn("vpn-half").build(), vpn("vpn-tunnel").build(), vpn("vpn-gappy").build());
            tunnels("vpn-half", daysEndingWith(30, 0, 0.5));
            tunnels("vpn-tunnel", days(30, 0));
            cw.put("AWS/VPN", "TunnelState", Map.of("VpnId", "vpn-tunnel", "TunnelIpAddress", "203.0.113.9"),
                    daysEndingWith(30, 0, 1));
            tunnels("vpn-gappy", days(20, 0));

            assertThat(checks.idleVpnConnections(account, REGION)).isEmpty();
        }
    }

    // ── Global Accelerator ──────────────────────────────────────────────────────────

    @Nested
    class GlobalAccelerator {
        private final GlobalAcceleratorClient ga = client(GlobalAcceleratorClient.class);
        private final Map<String, Integer> listeners = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getGlobalAcceleratorClient(any())).thenReturn(ga);
            doAnswer(inv -> {
                ListListenersRequest req = inv.getArgument(0);
                int n = listeners.getOrDefault(req.acceleratorArn(), 0);
                List<Listener> ls = new java.util.ArrayList<>();
                for (int i = 0; i < n; i++) {
                    ls.add(Listener.builder().listenerArn(req.acceleratorArn() + "/listener/" + i).build());
                }
                return ListListenersResponse.builder().listeners(ls).build();
            }).when(ga).listListeners(any(ListListenersRequest.class));
        }

        private static String arn(String id) {
            return "arn:aws:globalaccelerator::111122223333:accelerator/" + id;
        }

        private Accelerator.Builder accelerator(String id) {
            return Accelerator.builder().acceleratorArn(arn(id)).name("edge-" + id).enabled(true).status("DEPLOYED")
                    .createdTime(OLD).lastModifiedTime(OLD);
        }

        private void accelerators(Accelerator... as) {
            doReturn(ListAcceleratorsResponse.builder().accelerators(as).build())
                    .when(ga).listAccelerators(any(ListAcceleratorsRequest.class));
        }

        @Test
        @DisplayName("disabled for months, quiet all month, or with no listener: the $0.025/hour fixed fee, region global")
        void idle() {
            accelerators(accelerator("off").enabled(false).build(), accelerator("quiet").build(), accelerator("bare").build());
            cw.put("AWS/GlobalAccelerator", "ProcessedBytesIn", Map.of("Accelerator", "quiet", "Listener", "l-1"), days(30, 0));
            listeners.put(arn("quiet"), 1);

            List<WastedResource> found = checks.idleGlobalAccelerators(account);

            assertThat(found).hasSize(3);
            found.forEach(r -> assertPricedIn(r, "Global Accelerator", 0.025 * HOURS, "global"));
            assertThat(found.get(0).getReason()).contains("disabled").contains("billed while disabled");
            assertThat(found.get(1).getReason()).contains("no client traffic in 30 days");
            assertThat(found.get(2).getReason()).contains("no listeners");
            verify(aws).getCloudWatchClient(account, "us-west-2");
            verify(aws, never()).getCloudWatchClient(account, REGION);
        }

        @Test
        @DisplayName("new flows on a day, recently disabled, listeners but no metrics, young or in progress: not reported")
        void notReported() {
            accelerators(accelerator("busy").build(), accelerator("just-off").enabled(false).lastModifiedTime(RECENT).build(),
                    accelerator("unseen").build(), accelerator("young").createdTime(RECENT).build(),
                    accelerator("changing").status("IN_PROGRESS").build());
            cw.put("AWS/GlobalAccelerator", "ProcessedBytesIn", Map.of("Accelerator", "busy"), days(30, 0));
            cw.put("AWS/GlobalAccelerator", "NewFlowCount", Map.of("Accelerator", "busy", "Listener", "l-1"),
                    daysEndingWith(30, 0, 12));
            listeners.put(arn("unseen"), 1);

            assertThat(checks.idleGlobalAccelerators(account)).isEmpty();
        }
    }

    // ── Dedicated Hosts ─────────────────────────────────────────────────────────────

    @Nested
    class DedicatedHosts {
        private final Ec2Client ec2 = client(Ec2Client.class);

        @BeforeEach
        void wire() {
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
            instancesOn();
        }

        private Host.Builder host(String id) {
            return Host.builder().hostId(id).ownerId(ACCOUNT_ID).state("available").allocationTime(OLD)
                    .hostProperties(HostProperties.builder().instanceFamily("m5").build());
        }

        /** A c5 host as AWS describes it: 72 vCPUs, and {@code usedVcpus} of them taken (in c5.9xlarge pairs). */
        private Host.Builder c5Host(String id, int usedVcpus) {
            int free = 72 - usedVcpus;
            return host(id).hostProperties(HostProperties.builder().instanceFamily("c5").totalVCpus(72).cores(36).sockets(2).build())
                    .availableCapacity(AvailableCapacity.builder().availableVCpus(free).availableInstanceCapacity(
                            InstanceCapacity.builder().instanceType("c5.18xlarge").totalCapacity(1).availableCapacity(free / 72).build(),
                            InstanceCapacity.builder().instanceType("c5.9xlarge").totalCapacity(2).availableCapacity(free / 36).build(),
                            InstanceCapacity.builder().instanceType("c5.large").totalCapacity(36).availableCapacity(free / 2).build())
                            .build());
        }

        private void hosts(Host... hs) {
            doReturn(DescribeHostsResponse.builder().hosts(hs).build()).when(ec2).describeHosts(any(DescribeHostsRequest.class));
        }

        private void instancesOn(String... hostIds) {
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse.builder().reservations(
                    Arrays.stream(hostIds).map(h -> Reservation.builder().instances(software.amazon.awssdk.services.ec2.model.Instance
                            .builder().instanceId("i-on-" + h).placement(Placement.builder().hostId(h).build()).build()).build())
                            .toList()).build())
                    .when(ec2).describeInstances(any(software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest.class));
        }

        @Test
        @DisplayName("an empty On-Demand host allocated months ago: Mumbai's $5.333/hour for an m5 host")
        void empty() {
            hosts(host("h-empty").build());

            WastedResource r = checks.emptyDedicatedHosts(account, REGION).get(0);

            assertPriced(r, "Dedicated Host", 5.333 * HOURS);
            assertThat(r.getReason()).contains("allocated 2026-06-12").contains("m5 host");
        }

        @Test
        @DisplayName("an owned host whose free capacity equals its total is empty and reported")
        void emptyWithFullCapacity() {
            hosts(c5Host("h-free", 0).build());

            assertThat(checks.emptyDedicatedHosts(account, REGION)).extracting(WastedResource::getResourceId)
                    .containsExactly("h-free");
        }

        @Test
        @DisplayName("a host shared from another account (AWS RAM) is not reported: its owner pays, and others' instances are hidden")
        void sharedFromAnotherAccount() {
            hosts(c5Host("h-shared-used", 36).ownerId("444455556666").build(),
                    c5Host("h-shared-free", 0).ownerId("444455556666").build(),
                    host("h-no-owner").ownerId(null).build());

            assertThat(checks.emptyDedicatedHosts(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("an owned host listing no instances but with capacity taken is in use: per instance type or in vCPUs")
        void capacityTaken() {
            hosts(c5Host("h-half", 36).build(),
                    host("h-vcpus").hostProperties(HostProperties.builder().instanceFamily("m5").totalVCpus(96).build())
                            .availableCapacity(AvailableCapacity.builder().availableVCpus(94).build()).build());

            assertThat(checks.emptyDedicatedHosts(account, REGION)).isEmpty();
            assertThat(ProvisionedServiceWasteChecks.capacityInUse(c5Host("h", 2).build())).isTrue();
            assertThat(ProvisionedServiceWasteChecks.capacityInUse(c5Host("h", 0).build())).isFalse();
            assertThat(ProvisionedServiceWasteChecks.capacityInUse(host("h").build())).isFalse();
        }

        @Test
        @DisplayName("a host for one instance type is priced by its family; one the price list lacks is unpriced")
        void family() {
            hosts(host("h-typed").hostProperties(HostProperties.builder().instanceType("m5.large").build()).build(),
                    host("h-unknown").hostProperties(HostProperties.builder().instanceFamily("x9z").build()).build());

            List<WastedResource> found = checks.emptyDedicatedHosts(account, REGION);

            assertPriced(found.get(0), "Dedicated Host", 5.333 * HOURS);
            assertUnpriced(found.get(1));
        }

        @Test
        @DisplayName("an instance on it, a stopped one placed on it, reserved, young, in a resource group or on an Outpost: not reported")
        void notReported() {
            hosts(host("h-busy").instances(HostInstance.builder().instanceId("i-1").build()).build(), host("h-stopped").build(),
                    host("h-reserved").hostReservationId("hr-1").build(), host("h-young").allocationTime(RECENT).build(),
                    host("h-group").memberOfServiceLinkedResourceGroup(true).build(),
                    host("h-outpost").outpostArn("arn:aws:outposts:ap-south-1:111122223333:outpost/op-1").build());
            instancesOn("h-stopped");

            assertThat(checks.emptyDedicatedHosts(account, REGION)).isEmpty();
        }
    }

    // ── Bedrock Provisioned Throughput ──────────────────────────────────────────────

    @Nested
    class BedrockThroughput {
        private static final String NOVA = "arn:aws:bedrock:us-east-1::foundation-model/amazon.nova-pro-v1:0:300k";
        private final BedrockClient bedrock = client(BedrockClient.class);

        @BeforeEach
        void wire() {
            when(aws.getBedrockClient(any(), anyString())).thenReturn(bedrock);
        }

        private ProvisionedModelSummary.Builder pt(String name) {
            return ProvisionedModelSummary.builder().provisionedModelName(name)
                    .provisionedModelArn("arn:aws:bedrock:us-east-1:111122223333:provisioned-model/" + name)
                    .modelArn(NOVA).foundationModelArn(NOVA).modelUnits(2).desiredModelUnits(2)
                    .status("InService").creationTime(OLD);
        }

        private void models(ProvisionedModelSummary... ms) {
            doReturn(ListProvisionedModelThroughputsResponse.builder().provisionedModelSummaries(ms).build())
                    .when(bedrock).listProvisionedModelThroughputs(any(ListProvisionedModelThroughputsRequest.class));
        }

        @Test
        @DisplayName("no invocation in 7 days: 2 model units of Nova Pro at N. Virginia's $60.50/hour each")
        void idle() {
            models(pt("pt-nova").build());

            WastedResource r = checks.idleBedrockProvisionedThroughput(account, "us-east-1").get(0);

            assertPricedIn(r, "Bedrock Provisioned Throughput", 2 * 60.5 * HOURS, "us-east-1");
            assertThat(r.getReason()).contains("no invocations in 7 days").contains("2 model units of amazon.nova-pro-v1:0:300k");
        }

        @Test
        @DisplayName("a custom model is its own rate: Titan Text Premier custom, $32.25/hour")
        void custom() {
            String base = "arn:aws:bedrock:us-east-1::foundation-model/amazon.titan-text-premier-v1:0:32k";
            models(pt("pt-custom").modelUnits(1).foundationModelArn(base)
                    .modelArn("arn:aws:bedrock:us-east-1:111122223333:custom-model/amazon.titan-text-premier-v1:0:32k/abc123").build());

            WastedResource r = checks.idleBedrockProvisionedThroughput(account, "us-east-1").get(0);

            assertPricedIn(r, "Bedrock Provisioned Throughput", 32.25 * HOURS, "us-east-1");
            assertThat(r.getReason()).contains("1 model unit of a custom model on");
        }

        @Test
        @DisplayName("where the price list has no such product (Mumbai), or past a commitment, it is unpriced")
        void unpriced() {
            models(pt("pt-mumbai").build(), pt("pt-expired").commitmentDuration("OneMonth")
                    .commitmentExpirationTime(NOW.minus(3, ChronoUnit.DAYS)).build());
            List<WastedResource> found = checks.idleBedrockProvisionedThroughput(account, REGION);
            assertThat(found).hasSize(2);
            found.forEach(ProvisionedServiceWasteChecksTest::assertUnpriced);
        }

        @Test
        @DisplayName("calls under its own ARN or the base model id, a commitment in force, or a young one: not reported")
        void notReported() {
            models(pt("pt-arn").build(), pt("pt-base").build(),
                    pt("pt-committed").commitmentDuration("SixMonths").commitmentExpirationTime(NOW.plus(60, ChronoUnit.DAYS)).build(),
                    pt("pt-young").creationTime(NOW.minus(3, ChronoUnit.DAYS)).build());
            cw.put("AWS/Bedrock", "Invocations", Map.of("ModelId",
                    "arn:aws:bedrock:us-east-1:111122223333:provisioned-model/pt-arn"), 4);
            // pt-base shares the foundation model with pt-arn, but this call is under the bare model id
            cw.put("AWS/Bedrock", "Invocations", Map.of("ModelId", "amazon.nova-pro-v1:0"), 1);

            assertThat(checks.idleBedrockProvisionedThroughput(account, "us-east-1")).isEmpty();
        }
    }

    // ── SageMaker notebooks ─────────────────────────────────────────────────────────

    @Nested
    class SageMakerNotebooks {
        private final SageMakerClient sm = client(SageMakerClient.class);
        private final CloudWatchLogsClient logs = client(CloudWatchLogsClient.class);
        private final Map<String, Long> lastEvent = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getSageMakerClient(any(), anyString())).thenReturn(sm);
            when(aws.getCloudWatchLogsClient(any(), anyString())).thenReturn(logs);
            doAnswer(inv -> {
                DescribeLogStreamsRequest req = inv.getArgument(0);
                String name = req.logStreamNamePrefix();
                Long at = lastEvent.get(name);
                return DescribeLogStreamsResponse.builder().logStreams(at == null ? List.of()
                        : List.of(LogStream.builder().logStreamName(name).creationTime(OLD.toEpochMilli())
                        .lastEventTimestamp(at).build())).build();
            }).when(logs).describeLogStreams(any(DescribeLogStreamsRequest.class));
            doAnswer(inv -> {
                DescribeNotebookInstanceRequest req = inv.getArgument(0);
                return DescribeNotebookInstanceResponse.builder().notebookInstanceName(req.notebookInstanceName())
                        .instanceType("ml.t3.medium").volumeSizeInGB(5)
                        .acceleratorTypesWithStrings(req.notebookInstanceName().equals("with-ei") ? List.of("ml.eia2.medium") : List.of())
                        .build();
            }).when(sm).describeNotebookInstance(any(DescribeNotebookInstanceRequest.class));
        }

        private NotebookInstanceSummary notebook(String name, Instant modified) {
            return NotebookInstanceSummary.builder().notebookInstanceName(name)
                    .notebookInstanceArn("arn:aws:sagemaker:ap-south-1:111122223333:notebook-instance/" + name)
                    .notebookInstanceStatus("InService").instanceType("ml.t3.medium")
                    .creationTime(OLD).lastModifiedTime(modified).build();
        }

        private void notebooks(NotebookInstanceSummary... ns) {
            doReturn(ListNotebookInstancesResponse.builder().notebookInstances(ns).build())
                    .when(sm).listNotebookInstances(any(ListNotebookInstancesRequest.class));
        }

        @Test
        @DisplayName("nothing in its Jupyter log for months: Mumbai's $0.054/hour ml.t3.medium plus 5 GB at $0.16")
        void idle() {
            notebooks(notebook("research", OLD));
            lastEvent.put("research/jupyter.log", OLD.plus(10, ChronoUnit.DAYS).toEpochMilli());

            WastedResource r = checks.idleSageMakerNotebooks(account, REGION).get(0);

            assertPriced(r, "SageMaker Notebook Instance", 0.054 * HOURS + 5 * 0.16);
            assertThat(r.getReason()).contains("no Jupyter activity logged since 2026-06-22").contains("ml.t3.medium, 5 GB volume");
        }

        @Test
        @DisplayName("an Elastic Inference accelerator is billed on top: reported unpriced")
        void accelerator() {
            notebooks(notebook("with-ei", OLD));
            lastEvent.put("with-ei/jupyter.log", OLD.toEpochMilli());
            assertUnpriced(checks.idleSageMakerNotebooks(account, REGION).get(0));
        }

        @Test
        @DisplayName("a log event in the window, no log at all, or restarted in the window: not reported")
        void notReported() {
            notebooks(notebook("active", OLD), notebook("silent", OLD), notebook("restarted", RECENT));
            lastEvent.put("active/jupyter.log", RECENT.toEpochMilli());
            lastEvent.put("restarted/jupyter.log", OLD.toEpochMilli());

            assertThat(checks.idleSageMakerNotebooks(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("no notebook log group in the region: nothing can be judged, nothing reported")
        void noLogGroup() {
            notebooks(notebook("research", OLD));
            doThrow(software.amazon.awssdk.services.cloudwatchlogs.model.ResourceNotFoundException.builder()
                    .message("The specified log group does not exist.").build())
                    .when(logs).describeLogStreams(any(DescribeLogStreamsRequest.class));

            assertThat(checks.idleSageMakerNotebooks(account, REGION)).isEmpty();
        }
    }

    // ── Elastic Beanstalk ───────────────────────────────────────────────────────────

    @Nested
    class Beanstalk {
        private static final String ALB_ARN =
                "arn:aws:elasticloadbalancing:ap-south-1:111122223333:loadbalancer/app/awseb-AWSEB-shop/50dc6c495c0c9188";
        private static final String ALB_DIM = "app/awseb-AWSEB-shop/50dc6c495c0c9188";
        private final ElasticBeanstalkClient eb = client(ElasticBeanstalkClient.class);
        private final ElasticLoadBalancingV2Client elbv2 = client(ElasticLoadBalancingV2Client.class);
        private final ElasticLoadBalancingClient elb = client(ElasticLoadBalancingClient.class);
        private final Ec2Client ec2 = client(Ec2Client.class);
        private final Map<String, EnvironmentResourceDescription> resources = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getElasticBeanstalkClient(any(), anyString())).thenReturn(eb);
            when(aws.getElbv2Client(any(), anyString())).thenReturn(elbv2);
            when(aws.getElbClient(any(), anyString())).thenReturn(elb);
            when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
            doAnswer(inv -> {
                DescribeEnvironmentResourcesRequest req = inv.getArgument(0);
                return DescribeEnvironmentResourcesResponse.builder().environmentResources(resources.get(req.environmentId())).build();
            }).when(eb).describeEnvironmentResources(any(DescribeEnvironmentResourcesRequest.class));
            instances("m5.large", "m5.large");
        }

        private EnvironmentDescription.Builder env(String id) {
            return EnvironmentDescription.builder().environmentId(id).environmentName("shop-" + id)
                    .environmentArn("arn:aws:elasticbeanstalk:ap-south-1:111122223333:environment/shop/shop-" + id)
                    .status("Ready").tier(EnvironmentTier.builder().name("WebServer").type("Standard").build()).dateCreated(OLD);
        }

        private void envs(EnvironmentDescription... es) {
            doReturn(DescribeEnvironmentsResponse.builder().environments(es).build())
                    .when(eb).describeEnvironments(any(DescribeEnvironmentsRequest.class));
        }

        private void resources(String envId, String lbName, String... instanceIds) {
            resources.put(envId, EnvironmentResourceDescription.builder().environmentName("shop-" + envId)
                    .loadBalancers(lbName == null ? List.of()
                            : List.of(software.amazon.awssdk.services.elasticbeanstalk.model.LoadBalancer.builder().name(lbName).build()))
                    .instances(Arrays.stream(instanceIds).map(i ->
                            software.amazon.awssdk.services.elasticbeanstalk.model.Instance.builder().id(i).build()).toList())
                    .build());
        }

        private void alb(String arn, Instant created, String taggedEnv) {
            doReturn(software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersResponse.builder()
                    .loadBalancers(software.amazon.awssdk.services.elasticloadbalancingv2.model.LoadBalancer.builder()
                            .loadBalancerArn(arn).type("application").createdTime(created).build()).build())
                    .when(elbv2).describeLoadBalancers(any(software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersRequest.class));
            doReturn(software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTagsResponse.builder()
                    .tagDescriptions(software.amazon.awssdk.services.elasticloadbalancingv2.model.TagDescription.builder()
                            .resourceArn(arn).tags(software.amazon.awssdk.services.elasticloadbalancingv2.model.Tag.builder()
                                    .key("elasticbeanstalk:environment-id").value(taggedEnv).build()).build()).build())
                    .when(elbv2).describeTags(any(software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTagsRequest.class));
        }

        private void instances(String... types) {
            List<software.amazon.awssdk.services.ec2.model.Instance> list = new java.util.ArrayList<>();
            for (int i = 0; i < types.length; i++) {
                list.add(software.amazon.awssdk.services.ec2.model.Instance.builder().instanceId("i-" + i).instanceType(types[i])
                        .platformDetails("Linux/UNIX").placement(Placement.builder().tenancy("default").build())
                        .state(software.amazon.awssdk.services.ec2.model.InstanceState.builder().name("running").build()).build());
            }
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse.builder()
                    .reservations(Reservation.builder().instances(list).build()).build())
                    .when(ec2).describeInstances(any(software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest.class));
        }

        private void healthy(String namespace, Map<String, String> dims, int n) {
            cw.put(namespace, "HealthyHostCount", dims, days(n, 2));
        }

        @Test
        @DisplayName("its own ALB served nothing all month: the ALB hour plus 2 × m5.large at Mumbai's rates")
        void idleAlb() {
            envs(env("e-shop").build());
            resources("e-shop", ALB_ARN, "i-0", "i-1");
            alb(ALB_ARN, OLD, "e-shop");
            healthy("AWS/ApplicationELB", Map.of("LoadBalancer", ALB_DIM, "TargetGroup", "targetgroup/awseb-shop/1"), 30);

            WastedResource r = checks.idleBeanstalkEnvironments(account, REGION).get(0);

            assertPriced(r, "Elastic Beanstalk Environment", 0.0239 * HOURS + 2 * 0.101 * HOURS);
            assertThat(r.getResourceName()).isEqualTo("shop-e-shop");
            assertThat(r.getReason()).contains("2 × m5.large and an Application Load Balancer")
                    .contains("EBS volumes and load balancer capacity units are not included");
        }

        @Test
        @DisplayName("a Classic Load Balancer environment: the CLB hour at $0.0266 plus its instance")
        void idleClassic() {
            envs(env("e-old").build());
            resources("e-old", "awseb-e-old-AWSEBLoa-1ABC", "i-0");
            instances("m5.large");
            doThrow(LoadBalancerNotFoundException.builder().message("not found").build()).when(elbv2)
                    .describeLoadBalancers(any(software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersRequest.class));
            doReturn(software.amazon.awssdk.services.elasticloadbalancing.model.DescribeLoadBalancersResponse.builder()
                    .loadBalancerDescriptions(LoadBalancerDescription.builder().loadBalancerName("awseb-e-old-AWSEBLoa-1ABC")
                            .createdTime(OLD).build()).build())
                    .when(elb).describeLoadBalancers(any(software.amazon.awssdk.services.elasticloadbalancing.model.DescribeLoadBalancersRequest.class));
            doReturn(software.amazon.awssdk.services.elasticloadbalancing.model.DescribeTagsResponse.builder()
                    .tagDescriptions(software.amazon.awssdk.services.elasticloadbalancing.model.TagDescription.builder()
                            .loadBalancerName("awseb-e-old-AWSEBLoa-1ABC").tags(software.amazon.awssdk.services.elasticloadbalancing.model.Tag
                                    .builder().key("elasticbeanstalk:environment-id").value("e-old").build()).build()).build())
                    .when(elb).describeTags(any(software.amazon.awssdk.services.elasticloadbalancing.model.DescribeTagsRequest.class));
            healthy("AWS/ELB", Map.of("LoadBalancerName", "awseb-e-old-AWSEBLoa-1ABC"), 30);

            WastedResource r = checks.idleBeanstalkEnvironments(account, REGION).get(0);

            assertPriced(r, "Elastic Beanstalk Environment", 0.0266 * HOURS + 0.101 * HOURS);
            assertThat(r.getReason()).contains("a Classic Load Balancer");
        }

        @Test
        @DisplayName("a Spot instance is billed at a price that moves: reported unpriced")
        void spot() {
            envs(env("e-spot").build());
            resources("e-spot", ALB_ARN, "i-0");
            alb(ALB_ARN, OLD, "e-spot");
            healthy("AWS/ApplicationELB", Map.of("LoadBalancer", ALB_DIM, "TargetGroup", "targetgroup/awseb-shop/1"), 30);
            doReturn(software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse.builder()
                    .reservations(Reservation.builder().instances(software.amazon.awssdk.services.ec2.model.Instance.builder()
                            .instanceId("i-0").instanceType("m5.large").instanceLifecycle("spot").platformDetails("Linux/UNIX")
                            .placement(Placement.builder().tenancy("default").build())
                            .state(software.amazon.awssdk.services.ec2.model.InstanceState.builder().name("running").build())
                            .build()).build()).build())
                    .when(ec2).describeInstances(any(software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest.class));

            assertUnpriced(checks.idleBeanstalkEnvironments(account, REGION).get(0));
        }

        @Test
        @DisplayName("requests on a day, a shared load balancer, a young one, gaps, single-instance or worker: not reported")
        void notReported() {
            envs(env("e-busy").build());
            resources("e-busy", ALB_ARN, "i-0");
            alb(ALB_ARN, OLD, "e-busy");
            healthy("AWS/ApplicationELB", Map.of("LoadBalancer", ALB_DIM, "TargetGroup", "targetgroup/awseb-shop/1"), 30);
            cw.put("AWS/ApplicationELB", "RequestCount", Map.of("LoadBalancer", ALB_DIM), daysEndingWith(30, 0, 40));
            assertThat(checks.idleBeanstalkEnvironments(account, REGION)).as("requests").isEmpty();

            cw.clear();
            healthy("AWS/ApplicationELB", Map.of("LoadBalancer", ALB_DIM, "TargetGroup", "targetgroup/awseb-shop/1"), 30);
            alb(ALB_ARN, OLD, "e-someone-else");
            assertThat(checks.idleBeanstalkEnvironments(account, REGION)).as("shared").isEmpty();

            alb(ALB_ARN, RECENT, "e-busy");
            assertThat(checks.idleBeanstalkEnvironments(account, REGION)).as("young load balancer").isEmpty();

            cw.clear();
            healthy("AWS/ApplicationELB", Map.of("LoadBalancer", ALB_DIM, "TargetGroup", "targetgroup/awseb-shop/1"), 20);
            alb(ALB_ARN, OLD, "e-busy");
            assertThat(checks.idleBeanstalkEnvironments(account, REGION)).as("gaps").isEmpty();

            envs(env("e-single").build(), env("e-worker").tier(EnvironmentTier.builder().name("Worker").type("SQS/HTTP").build()).build());
            resources("e-single", null, "i-0");
            resources("e-worker", ALB_ARN, "i-0");
            assertThat(checks.idleBeanstalkEnvironments(account, REGION)).as("single instance, worker").isEmpty();
        }
    }

    // ── Lightsail ───────────────────────────────────────────────────────────────────

    @Nested
    class Lightsail {
        private final LightsailClient ls = client(LightsailClient.class);
        private final Map<String, List<MetricDatapoint>> cpu = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getLightsailClient(any(), anyString())).thenReturn(ls);
            doReturn(GetBundlesResponse.builder().bundles(
                    bundle("small_3_0", 12.0f, 2.0f, "LINUX_UNIX", 1),
                    bundle("small_win_3_0", 21.99f, 2.0f, "WINDOWS", 1),
                    bundle("small_ipv6_3_0", 10.0f, 2.0f, "LINUX_UNIX", 0),
                    bundle("small_2_0", 10.0f, 2.0f, "LINUX_UNIX", 1)).build())
                    .when(ls).getBundles(any(GetBundlesRequest.class));
            doAnswer(inv -> {
                GetInstanceMetricDataRequest req = inv.getArgument(0);
                return GetInstanceMetricDataResponse.builder().metricData(cpu.getOrDefault(req.instanceName(), List.of())).build();
            }).when(ls).getInstanceMetricData(any(GetInstanceMetricDataRequest.class));
            ips();
            disks();
        }

        private Bundle bundle(String id, float price, float ram, String platform, int ipv4) {
            return Bundle.builder().bundleId(id).price(price).ramSizeInGb(ram).supportedPlatformsWithStrings(platform)
                    .publicIpv4AddressCount(ipv4).build();
        }

        private software.amazon.awssdk.services.lightsail.model.Instance.Builder instance(String name, String bundle, String state) {
            return software.amazon.awssdk.services.lightsail.model.Instance.builder().name(name)
                    .arn("arn:aws:lightsail:ap-south-1:111122223333:Instance/" + name).bundleId(bundle).createdAt(OLD)
                    .state(software.amazon.awssdk.services.lightsail.model.InstanceState.builder().name(state).build());
        }

        private void instances(software.amazon.awssdk.services.lightsail.model.Instance... is) {
            doReturn(GetInstancesResponse.builder().instances(is).build()).when(ls).getInstances(any(GetInstancesRequest.class));
        }

        private void ips(StaticIp... ips) {
            doReturn(GetStaticIpsResponse.builder().staticIps(ips).build()).when(ls).getStaticIps(any(GetStaticIpsRequest.class));
        }

        private void disks(Disk... ds) {
            doReturn(GetDisksResponse.builder().disks(ds).build()).when(ls).getDisks(any(GetDisksRequest.class));
        }

        @Test
        @DisplayName("stopped all month: billed its plan, the $12 plan's $0.01612/hour; Windows and IPv6-only plans too")
        void stoppedInstances() {
            instances(instance("blog", "small_3_0", "stopped").build(), instance("win", "small_win_3_0", "stopped").build(),
                    instance("v6", "small_ipv6_3_0", "stopped").build());

            List<WastedResource> found = checks.lightsailWaste(account, REGION);

            assertPriced(found.get(0), "Lightsail Instance", 0.01612 * HOURS);
            assertThat(found.get(0).getReason()).contains("stopped for 30 days and still billed its plan (small_3_0)");
            assertPriced(found.get(1), "Lightsail Instance", 0.02956 * HOURS);
            assertPriced(found.get(2), "Lightsail Instance", 0.01344 * HOURS);
        }

        @Test
        @DisplayName("a plan whose API price no listed rate matches (an older $10 2 GB plan) is unpriced, not given the $12 rate")
        void olderPlan() {
            instances(instance("legacy", "small_2_0", "stopped").build());
            assertUnpriced(checks.lightsailWaste(account, REGION).get(0));
        }

        @Test
        @DisplayName("an unattached static IP is $0.005/hour after its free first hour; an unattached disk its GB at $0.10")
        void ipsAndDisks() {
            instances();
            ips(StaticIp.builder().name("ip-old").arn("arn:aws:lightsail:ap-south-1:111122223333:StaticIp/ip-old")
                    .ipAddress("13.200.1.2").isAttached(false).build(),
                    StaticIp.builder().name("ip-used").ipAddress("13.200.1.3").isAttached(true).build());
            disks(Disk.builder().name("data").arn("arn:aws:lightsail:ap-south-1:111122223333:Disk/data").sizeInGb(32)
                            .isAttached(false).isSystemDisk(false).state("available").build(),
                    Disk.builder().name("in-use").sizeInGb(64).isAttached(true).isSystemDisk(false).state("in-use").build());

            List<WastedResource> found = checks.lightsailWaste(account, REGION);

            assertThat(found).hasSize(2);
            assertPriced(found.get(0), "Lightsail Static IP", 729 * 0.005);
            assertThat(found.get(0).getReason()).contains("13.200.1.2");
            assertPriced(found.get(1), "Lightsail Disk", 32 * 0.10);
        }

        @Test
        @DisplayName("CPU data in the window (it ran), running, or stopped but young: not reported")
        void notReported() {
            instances(instance("ran", "small_3_0", "stopped").build(), instance("up", "small_3_0", "running").build(),
                    instance("new", "small_3_0", "stopped").createdAt(RECENT).build());
            cpu.put("ran", List.of(MetricDatapoint.builder().maximum(3.5).timestamp(RECENT).build()));

            assertThat(checks.lightsailWaste(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("Hyderabad lists no Lightsail: a stopped instance there is reported unpriced")
        void noPriceList() {
            instances(instance("blog", "small_3_0", "stopped").build());
            assertUnpriced(checks.lightsailWaste(account, "ap-south-2").get(0));
        }
    }
}
