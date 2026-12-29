package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData.WastedResource;
import com.xammer.cloud.service.ManagedServiceWasteChecks.Batch;
import com.xammer.cloud.service.ManagedServiceWasteChecks.MonthlyCost;
import com.xammer.cloud.service.pricing.AwsPriceQueries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.bedrock.BedrockClient;
import software.amazon.awssdk.services.bedrock.model.ProvisionedModelSummary;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Metric;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.cloudwatchlogs.model.LogStream;
import software.amazon.awssdk.services.databasemigration.DatabaseMigrationClient;
import software.amazon.awssdk.services.databasemigration.model.ReplicationInstance;
import software.amazon.awssdk.services.databasemigration.model.ReplicationTask;
import software.amazon.awssdk.services.databasemigration.model.ReplicationTaskStats;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.ClientVpnEndpoint;
import software.amazon.awssdk.services.ec2.model.Host;
import software.amazon.awssdk.services.ec2.model.VpnConnection;
import software.amazon.awssdk.services.elasticbeanstalk.ElasticBeanstalkClient;
import software.amazon.awssdk.services.elasticbeanstalk.model.DescribeEnvironmentsResponse;
import software.amazon.awssdk.services.elasticbeanstalk.model.EnvironmentDescription;
import software.amazon.awssdk.services.elasticbeanstalk.model.EnvironmentResourceDescription;
import software.amazon.awssdk.services.elasticloadbalancing.ElasticLoadBalancingClient;
import software.amazon.awssdk.services.elasticloadbalancing.model.LoadBalancerDescription;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.fsx.FSxClient;
import software.amazon.awssdk.services.fsx.model.DiskIopsConfiguration;
import software.amazon.awssdk.services.fsx.model.FileSystem;
import software.amazon.awssdk.services.globalaccelerator.GlobalAcceleratorClient;
import software.amazon.awssdk.services.globalaccelerator.model.Accelerator;
import software.amazon.awssdk.services.lightsail.LightsailClient;
import software.amazon.awssdk.services.lightsail.model.Bundle;
import software.amazon.awssdk.services.lightsail.model.Disk;
import software.amazon.awssdk.services.lightsail.model.InstanceMetricName;
import software.amazon.awssdk.services.lightsail.model.MetricStatistic;
import software.amazon.awssdk.services.lightsail.model.MetricUnit;
import software.amazon.awssdk.services.lightsail.model.StaticIp;
import software.amazon.awssdk.services.mq.MqClient;
import software.amazon.awssdk.services.mq.model.BrokerSummary;
import software.amazon.awssdk.services.sagemaker.SageMakerClient;
import software.amazon.awssdk.services.sagemaker.model.DescribeNotebookInstanceResponse;
import software.amazon.awssdk.services.sagemaker.model.NotebookInstanceStatus;
import software.amazon.awssdk.services.sagemaker.model.NotebookInstanceSummary;
import software.amazon.awssdk.services.transfer.TransferClient;
import software.amazon.awssdk.services.transfer.model.DescribedServer;
import software.amazon.awssdk.services.transfer.model.ListedHostKey;
import software.amazon.awssdk.services.transfer.model.ListedServer;
import software.amazon.awssdk.services.workspaces.WorkSpacesClient;
import software.amazon.awssdk.services.workspaces.model.Workspace;
import software.amazon.awssdk.services.workspaces.model.WorkspaceBundle;
import software.amazon.awssdk.services.workspaces.model.WorkspaceConnectionStatus;
import software.amazon.awssdk.services.workspaces.model.WorkspaceImage;
import software.amazon.awssdk.services.workspaces.model.WorkspaceProperties;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.xammer.cloud.service.ManagedServiceWasteChecks.MIN_DAYS;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.WINDOW_DAYS;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.anyAbove;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.anyCovered;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.byDimension;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.covered;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.dimension;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.finding;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.listMetrics;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.n;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.nameTag;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.notBlank;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.olderThan;

/**
 * Waste checks for provisioned capacity billed by the hour or month whether or not it is used: Amazon MQ
 * brokers, DMS replication instances, FSx file systems, WorkSpaces, Transfer Family servers, Client VPN
 * endpoints, Site-to-Site VPN connections, Global Accelerator accelerators, Dedicated Hosts, Bedrock
 * Provisioned Throughput, SageMaker notebook instances, Elastic Beanstalk environments and Lightsail.
 * {@link OptimizationService} runs them in the waste scan, each in every active region (Global
 * Accelerator once per account).
 *
 * <p>Evidence follows {@link ManagedServiceWasteChecks}: a gauge must have data on at least
 * {@value ManagedServiceWasteChecks#MIN_DAYS} of the {@value ManagedServiceWasteChecks#WINDOW_DAYS}
 * days, a counter AWS publishes only when it is not zero counts as zero only for a resource shown to
 * have existed the whole window, and series named by more dimensions than the documented ones are found
 * with ListMetrics and read as well. Where AWS keeps the evidence elsewhere it is read there: a
 * WorkSpace's last user connection, a notebook's Jupyter log, a DMS task's run dates.
 *
 * <p>Cost: every rate is the resource's own region's list price from the stored AWS price catalog. A
 * finding is priced only when every fixed part of its bill is; usage-billed parts are left out and the
 * reason names them. All findings are recommendations only.
 */
final class ProvisionedServiceWasteChecks {

    private static final Logger logger = LoggerFactory.getLogger(ProvisionedServiceWasteChecks.class);

    static final String MQ_BROKER = "Amazon MQ Broker";
    static final String DMS_REPLICATION_INSTANCE = "DMS Replication Instance";
    static final String FSX_FILE_SYSTEM = "FSx File System";
    static final String WORKSPACE = "WorkSpace";
    static final String TRANSFER_SERVER = "Transfer Family Server";
    static final String CLIENT_VPN_ENDPOINT = "Client VPN Endpoint";
    static final String VPN_CONNECTION = "Site-to-Site VPN Connection";
    static final String GLOBAL_ACCELERATOR = "Global Accelerator";
    static final String DEDICATED_HOST = "Dedicated Host";
    static final String BEDROCK_PROVISIONED_THROUGHPUT = "Bedrock Provisioned Throughput";
    static final String SAGEMAKER_NOTEBOOK = "SageMaker Notebook Instance";
    static final String BEANSTALK_ENVIRONMENT = "Elastic Beanstalk Environment";
    static final String LIGHTSAIL_INSTANCE = "Lightsail Instance";
    static final String LIGHTSAIL_STATIC_IP = "Lightsail Static IP";
    static final String LIGHTSAIL_DISK = "Lightsail Disk";

    /** Every resource type these checks report. */
    static final Set<String> RESOURCE_TYPES = Set.of(MQ_BROKER, DMS_REPLICATION_INSTANCE, FSX_FILE_SYSTEM,
            WORKSPACE, TRANSFER_SERVER, CLIENT_VPN_ENDPOINT, VPN_CONNECTION, GLOBAL_ACCELERATOR, DEDICATED_HOST,
            BEDROCK_PROVISIONED_THROUGHPUT, SAGEMAKER_NOTEBOOK, BEANSTALK_ENVIRONMENT, LIGHTSAIL_INSTANCE,
            LIGHTSAIL_STATIC_IP, LIGHTSAIL_DISK);

    /** Provisioned Throughput bills tens of dollars an hour per model unit; a week without a call is decisive. */
    static final int BEDROCK_WINDOW_DAYS = 7;

    /** Global Accelerator publishes its metrics, and serves its API, only in us-west-2. */
    static final String GLOBAL_ACCELERATOR_REGION = "us-west-2";

    /** Lightsail's hourly list rates are its monthly bundle prices over 744 hours ($5.00 / 744 = $0.00672). */
    static final double LIGHTSAIL_PRICE_HOURS = 744;

    /** DMS task states in which nothing replicates. */
    private static final Set<String> IDLE_DMS_TASK_STATES = Set.of("stopped", "failed", "ready", "failed-move");

    /** FSx metrics that show the file system being read, written or mounted. */
    private static final Set<String> FSX_ACTIVITY_METRICS = Set.of("DataReadBytes", "DataWriteBytes",
            "DataReadOperations", "DataWriteOperations", "MetadataOperations", "ClientConnections");

    /** WorkSpaces compute types the price list names by bundle group; others are reported unpriced. */
    private static final Map<String, String> WORKSPACE_BUNDLE_GROUP = Map.of(
            "VALUE", "Value",
            "STANDARD", "Standard",
            "PERFORMANCE", "Performance",
            "POWER", "Power",
            "POWERPRO", "PowerPro");

    /** A Bedrock model id's context-window suffix, e.g. {@code :300k} in {@code amazon.nova-pro-v1:0:300k}. */
    private static final java.util.regex.Pattern CONTEXT_SUFFIX = java.util.regex.Pattern.compile(":[0-9]+k$");

    private final AwsClientProvider aws;
    private final PricingService pricing;
    private final Supplier<Instant> clock;

    ProvisionedServiceWasteChecks(AwsClientProvider aws, PricingService pricing) {
        this(aws, pricing, Instant::now);
    }

    ProvisionedServiceWasteChecks(AwsClientProvider aws, PricingService pricing, Supplier<Instant> clock) {
        this.aws = aws;
        this.pricing = pricing;
        this.clock = clock;
    }

    // ── Amazon MQ ───────────────────────────────────────────────────────────────────

    /**
     * Running brokers older than the window that had no client connection on any day of it, reporting
     * all of it: ActiveMQ's {@code CurrentConnectionsCount} per broker instance (named
     * {@code <broker>-1}, and {@code -2} for the standby) with no message sent to any destination of its
     * own, RabbitMQ's broker {@code ConnectionCount}. A broker in a cross-region pair is left alone: the
     * replica has no clients by design.
     */
    List<WastedResource> idleMqBrokers(CloudAccount account, String region) {
        MqClient mq = aws.getMqClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<BrokerSummary> brokers = new ArrayList<>();
        mq.listBrokersPaginator(r -> { }).brokerSummaries().forEach(b -> {
            if ("RUNNING".equalsIgnoreCase(b.brokerStateAsString()) && notBlank(b.brokerName())
                    && olderThan(b.created(), start)) {
                brokers.add(b);
            }
        });
        if (brokers.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        boolean anyActiveMq = brokers.stream().anyMatch(ProvisionedServiceWasteChecks::isActiveMq);
        boolean anyRabbit = brokers.stream().anyMatch(b -> !isActiveMq(b));
        Map<String, List<Metric>> activeConnections = anyActiveMq
                ? byDimension(listMetrics(cw, "AWS/AmazonMQ", "CurrentConnectionsCount"), "Broker") : Map.of();
        Map<String, List<Metric>> enqueued = anyActiveMq
                ? byDimension(listMetrics(cw, "AWS/AmazonMQ", "EnqueueCount"), "Broker") : Map.of();
        Map<String, List<Metric>> rabbitConnections = anyRabbit
                ? byDimension(listMetrics(cw, "AWS/AmazonMQ", "ConnectionCount"), "Broker") : Map.of();
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (BrokerSummary b : brokers) {
            List<String> live = new ArrayList<>();
            List<String> act = new ArrayList<>();
            if (isActiveMq(b)) {
                for (String instance : List.of(b.brokerName() + "-1", b.brokerName() + "-2")) {
                    String id = batch.add("AWS/AmazonMQ", "CurrentConnectionsCount", "Maximum",
                            Map.of("Broker", instance));
                    live.add(id);
                    act.add(id);
                    activeConnections.getOrDefault(instance, List.of()).forEach(m -> act.add(batch.add(m, "Maximum")));
                    enqueued.getOrDefault(instance, List.of()).stream().filter(m -> !isAdvisoryDestination(m))
                            .forEach(m -> act.add(batch.add(m, "Sum")));
                }
            } else {
                String id = batch.add("AWS/AmazonMQ", "ConnectionCount", "Maximum", Map.of("Broker", b.brokerName()));
                live.add(id);
                act.add(id);
                rabbitConnections.getOrDefault(b.brokerName(), List.of()).forEach(m -> act.add(batch.add(m, "Maximum")));
            }
            liveness.put(b.brokerId(), live);
            activity.put(b.brokerId(), act);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (BrokerSummary b : brokers) {
            if (!anyCovered(data, liveness.get(b.brokerId()), MIN_DAYS)
                    || anyAbove(data, activity.get(b.brokerId()), 0)) {
                continue;
            }
            String replication;
            try {
                replication = mq.describeBroker(r -> r.brokerId(b.brokerId())).dataReplicationModeAsString();
            } catch (RuntimeException e) {
                logger.info("[Waste] Amazon MQ broker {} unreadable; not judged: {}", b.brokerId(), e.toString());
                continue;
            }
            if ("CRDR".equalsIgnoreCase(replication)) {
                continue;
            }
            MonthlyCost cost = new MonthlyCost().hourly(pricing.getListRate(AwsPriceQueries.amazonMqBroker(region,
                    b.engineTypeAsString(), b.deploymentModeAsString(), b.hostInstanceType()),
                    "Amazon MQ " + b.hostInstanceType()), 1);
            findings.add(finding(b.brokerId(), b.brokerName(), MQ_BROKER, region, cost,
                    "Idle Amazon MQ broker: no client connections in " + WINDOW_DAYS + " days ("
                            + (isActiveMq(b) ? "ActiveMQ" : "RabbitMQ") + ", " + mqDeployment(b.deploymentModeAsString())
                            + ", " + b.hostInstanceType() + "; storage is billed by use and not included)"));
        }
        return findings;
    }

    private static boolean isActiveMq(BrokerSummary b) {
        return "ACTIVEMQ".equalsIgnoreCase(b.engineTypeAsString());
    }

    /**
     * ActiveMQ's own advisory topics carry broker bookkeeping (a restart in the maintenance window
     * writes to them), not client messages. The connection advisory is kept: it records each client
     * that connected, even one gone before the next minute's connection count.
     */
    private static boolean isAdvisoryDestination(Metric m) {
        for (String destination : new String[]{dimension(m, "Queue"), dimension(m, "Topic")}) {
            if (destination != null && destination.startsWith("ActiveMQ.Advisory")
                    && !destination.startsWith("ActiveMQ.Advisory.Connection")) {
                return true;
            }
        }
        return false;
    }

    private static String mqDeployment(String mode) {
        return switch (mode == null ? "" : mode.toUpperCase(Locale.ROOT)) {
            case "SINGLE_INSTANCE" -> "single instance";
            case "ACTIVE_STANDBY_MULTI_AZ" -> "active/standby";
            case "CLUSTER_MULTI_AZ" -> "cluster";
            default -> String.valueOf(mode);
        };
    }

    // ── DMS replication instances ───────────────────────────────────────────────────

    /**
     * Available replication instances older than the window on which no task replicates: every task is
     * stopped, failed or ready and none started, stopped or was created in the window, and no task on it
     * has reported CloudWatch metrics lately (which also covers a task that ran and was then deleted).
     * An instance still in its free period is left out.
     */
    List<WastedResource> idleDmsReplicationInstances(CloudAccount account, String region) {
        DatabaseMigrationClient dms = aws.getDatabaseMigrationClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<ReplicationInstance> instances = new ArrayList<>();
        dms.describeReplicationInstancesPaginator(r -> { }).stream().flatMap(p -> p.replicationInstances().stream()).forEach(i -> {
            if ("available".equalsIgnoreCase(i.replicationInstanceStatus()) && olderThan(i.instanceCreateTime(), start)
                    && (i.freeUntil() == null || i.freeUntil().isBefore(end))) {
                instances.add(i);
            }
        });
        if (instances.isEmpty()) {
            return List.of();
        }
        Map<String, List<ReplicationTask>> tasks = new HashMap<>();
        dms.describeReplicationTasksPaginator(r -> r.withoutSettings(true)).stream()
                .flatMap(p -> p.replicationTasks().stream()).forEach(t ->
                tasks.computeIfAbsent(String.valueOf(t.replicationInstanceArn()), k -> new ArrayList<>()).add(t));
        Set<String> withTaskMetrics = new HashSet<>();
        for (Metric m : listMetrics(aws.getCloudWatchClient(account, region), "AWS/DMS", null)) {
            String instance = dimension(m, "ReplicationInstanceIdentifier");
            if (instance != null && dimension(m, "ReplicationTaskIdentifier") != null) {
                withTaskMetrics.add(instance);
            }
        }

        List<WastedResource> findings = new ArrayList<>();
        for (ReplicationInstance i : instances) {
            List<ReplicationTask> own = tasks.getOrDefault(i.replicationInstanceArn(), List.of());
            boolean busy = own.stream().anyMatch(t -> t.status() == null
                    || !IDLE_DMS_TASK_STATES.contains(t.status().toLowerCase(Locale.ROOT)));
            boolean recent = own.stream().anyMatch(t -> {
                Instant last = lastTaskActivity(t);
                return last == null || !last.isBefore(start);
            });
            if (busy || recent || withTaskMetrics.contains(i.replicationInstanceIdentifier())) {
                continue;
            }
            String instanceClass = i.replicationInstanceClass();
            boolean multiAz = Boolean.TRUE.equals(i.multiAZ());
            MonthlyCost cost = new MonthlyCost().hourly(pricing.getListRate(
                    AwsPriceQueries.dmsReplicationInstance(region, instanceClass, multiAz), "DMS " + instanceClass), 1);
            String storageNote = "";
            int allocated = n(i.allocatedStorage());
            int included = includedDmsStorageGb(instanceClass);
            if (allocated > Math.max(included, 50)) {
                if (included < 0 || multiAz) {
                    storageNote = "; storage beyond what the instance includes is not included";
                } else {
                    cost.monthly(pricing.getListRate(AwsPriceQueries.dmsStorage(region, false), "DMS storage"),
                            allocated - included);
                }
            }
            String what = own.isEmpty() ? "no replication tasks"
                    : own.size() == 1 ? "its one replication task has not run in " + WINDOW_DAYS + " days"
                    : "none of its " + own.size() + " replication tasks has run in " + WINDOW_DAYS + " days";
            findings.add(finding(i.replicationInstanceArn(), i.replicationInstanceIdentifier(), DMS_REPLICATION_INSTANCE,
                    region, cost, "Idle DMS replication instance: " + what + " (" + instanceClass
                            + (multiAz ? ", Multi-AZ" : "") + storageNote + ")"));
        }
        return findings;
    }

    /** The latest of a task's dates: created, started, stopped, full load started or finished. */
    private static Instant lastTaskActivity(ReplicationTask t) {
        List<Instant> dates = new ArrayList<>();
        dates.add(t.replicationTaskCreationDate());
        dates.add(t.replicationTaskStartDate());
        ReplicationTaskStats s = t.replicationTaskStats();
        if (s != null) {
            dates.add(s.freshStartDate());
            dates.add(s.startDate());
            dates.add(s.stopDate());
            dates.add(s.fullLoadStartDate());
            dates.add(s.fullLoadFinishDate());
        }
        return dates.stream().filter(Objects::nonNull).max(Instant::compareTo).orElse(null);
    }

    /**
     * GB of gp2 storage a DMS instance class includes, per AWS's DMS pricing page (burstable T2 and T3:
     * 50 GB; C4, R4 and R5: 100 GB); -1 for a class the page does not state.
     */
    static int includedDmsStorageGb(String instanceClass) {
        String c = instanceClass == null ? "" : instanceClass.trim().toLowerCase(Locale.ROOT);
        String family = c.startsWith("dms.") && c.indexOf('.', 4) > 4 ? c.substring(4, c.indexOf('.', 4)) : "";
        return switch (family) {
            case "t2", "t3" -> 50;
            case "c4", "r4", "r5" -> 100;
            default -> -1;
        };
    }

    // ── FSx ─────────────────────────────────────────────────────────────────────────

    /**
     * Available file systems older than the window with no read, write, metadata operation or client
     * connection on any day of it, reporting all of it (a file-system-level series of its own with data on
     * {@value ManagedServiceWasteChecks#MIN_DAYS} days).
     */
    List<WastedResource> idleFsxFileSystems(CloudAccount account, String region) {
        FSxClient fsx = aws.getFsxClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<FileSystem> systems = new ArrayList<>();
        fsx.describeFileSystemsPaginator(r -> { }).stream().flatMap(p -> p.fileSystems().stream()).forEach(f -> {
            if ("AVAILABLE".equalsIgnoreCase(f.lifecycleAsString()) && olderThan(f.creationTime(), start)) {
                systems.add(f);
            }
        });
        if (systems.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> listed = byDimension(listMetrics(cw, "AWS/FSx", null), "FileSystemId");
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (FileSystem f : systems) {
            String id = f.fileSystemId();
            List<Metric> own = listed.getOrDefault(id, List.of());
            List<Metric> fileSystemLevel = own.stream().filter(m -> m.dimensions().size() == 1)
                    .collect(Collectors.toList());
            List<String> live = (fileSystemLevel.isEmpty() ? own : fileSystemLevel).stream()
                    .map(m -> batch.add(m, "Maximum")).collect(Collectors.toList());
            List<String> act = new ArrayList<>();
            for (String metric : List.of("DataReadBytes", "DataWriteBytes", "DataReadOperations", "DataWriteOperations",
                    "MetadataOperations")) {
                act.add(batch.add("AWS/FSx", metric, "Sum", Map.of("FileSystemId", id)));
            }
            own.stream().filter(m -> FSX_ACTIVITY_METRICS.contains(m.metricName()))
                    .forEach(m -> act.add(batch.add(m, "ClientConnections".equals(m.metricName()) ? "Maximum" : "Sum")));
            liveness.put(id, live);
            activity.put(id, act);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (FileSystem f : systems) {
            String id = f.fileSystemId();
            if (!anyCovered(data, liveness.get(id), MIN_DAYS) || anyAbove(data, activity.get(id), 0)) {
                continue;
            }
            FsxBill bill = fsxBill(region, f);
            String name = f.tags().stream().filter(t -> "Name".equals(t.key()) && notBlank(t.value()))
                    .map(software.amazon.awssdk.services.fsx.model.Tag::value).findFirst().orElse(id);
            findings.add(finding(id, name, FSX_FILE_SYSTEM, region, bill.cost,
                    "Idle FSx for " + fsxLabel(f.fileSystemTypeAsString()) + " file system: no reads, writes or client "
                            + "connections in " + WINDOW_DAYS + " days (" + n(f.storageCapacity()) + " GB "
                            + f.storageTypeAsString() + bill.notes + "; backups are billed by use and not included)"));
        }
        return findings;
    }

    private record FsxBill(MonthlyCost cost, String notes) { }

    /** The fixed monthly bill of a file system: storage, provisioned throughput and IOPS above three per GB. */
    private FsxBill fsxBill(String region, FileSystem f) {
        MonthlyCost cost = new MonthlyCost();
        String type = upper(f.fileSystemTypeAsString());
        String storageType = upper(f.storageTypeAsString());
        int capacity = n(f.storageCapacity());
        StringBuilder notes = new StringBuilder();
        String usageNote = "";
        if (!storageType.equals("SSD") && !storageType.equals("HDD")) {
            cost.unpriced(); // Intelligent-Tiering storage is billed by the GB stored, not provisioned
        }
        String deployment;
        Integer throughput = null;
        DiskIopsConfiguration iops = null;
        switch (type) {
            case "WINDOWS" -> {
                var c = f.windowsConfiguration();
                deployment = c == null ? null : c.deploymentTypeAsString();
                throughput = c == null ? null : c.throughputCapacity();
                iops = c == null ? null : c.diskIopsConfiguration();
                cost.monthly(rate(AwsPriceQueries.fsxStorage(region, type, deployment, storageType, null, null),
                        "FSx Windows storage"), capacity);
            }
            case "LUSTRE" -> {
                var c = f.lustreConfiguration();
                deployment = c == null ? null : c.deploymentTypeAsString();
                if (c != null && c.metadataConfiguration() != null
                        && "USER_PROVISIONED".equalsIgnoreCase(c.metadataConfiguration().modeAsString())) {
                    cost.unpriced(); // provisioned metadata IOPS: the included amount is not in the price list
                }
                cost.monthly(rate(AwsPriceQueries.fsxStorage(region, type, deployment, storageType,
                        c == null ? null : c.perUnitStorageThroughput(), c == null ? null : c.driveCacheTypeAsString()),
                        "FSx Lustre storage"), capacity);
            }
            case "ONTAP" -> {
                var c = f.ontapConfiguration();
                deployment = c == null ? null : c.deploymentTypeAsString();
                if (c != null && n(c.haPairs()) > 1) {
                    cost.unpriced(); // throughput per HA pair: not priced for scale-out file systems
                }
                throughput = c == null ? null
                        : c.throughputCapacity() != null ? c.throughputCapacity() : c.throughputCapacityPerHAPair();
                iops = c == null ? null : c.diskIopsConfiguration();
                cost.monthly(rate(AwsPriceQueries.fsxStorage(region, type, deployment, storageType, null, null),
                        "FSx ONTAP storage"), capacity);
                usageNote = "; capacity pool storage is billed by use and not included";
            }
            case "OPENZFS" -> {
                var c = f.openZFSConfiguration();
                deployment = c == null ? null : c.deploymentTypeAsString();
                throughput = c == null ? null : c.throughputCapacity();
                iops = c == null ? null : c.diskIopsConfiguration();
                cost.monthly(rate(AwsPriceQueries.fsxStorage(region, type, deployment, storageType, null, null),
                        "FSx OpenZFS storage"), capacity);
            }
            default -> {
                deployment = null;
                cost.unpriced();
            }
        }
        if (throughput != null) {
            cost.monthly(rate(AwsPriceQueries.fsxThroughput(region, type, deployment), "FSx throughput"), throughput);
            notes.append(", ").append(throughput).append(" MB/s");
        }
        if (iops != null && "USER_PROVISIONED".equalsIgnoreCase(iops.modeAsString()) && storageType.equals("SSD")) {
            long extra = (iops.iops() == null ? 0 : iops.iops()) - 3L * capacity;
            if (extra > 0) {
                cost.monthly(rate(AwsPriceQueries.fsxSsdIops(region, type, deployment), "FSx SSD IOPS"), extra);
            }
        }
        return new FsxBill(cost, notes.append(usageNote).toString());
    }

    private static String fsxLabel(String type) {
        return switch (upper(type)) {
            case "WINDOWS" -> "Windows File Server";
            case "LUSTRE" -> "Lustre";
            case "ONTAP" -> "NetApp ONTAP";
            case "OPENZFS" -> "OpenZFS";
            default -> String.valueOf(type);
        };
    }

    // ── WorkSpaces ──────────────────────────────────────────────────────────────────

    /**
     * WorkSpaces (Personal) whose user has not connected in the window: AWS's last known user connection
     * is older than it, or there is none and the WorkSpace has reported (available, stopped, unhealthy or
     * in maintenance) on {@value ManagedServiceWasteChecks#MIN_DAYS} of its days. Neither may have a
     * successful connection or a connected user in CloudWatch in the window.
     */
    List<WastedResource> unusedWorkSpaces(CloudAccount account, String region) {
        WorkSpacesClient ws = aws.getWorkSpacesClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<Workspace> spaces = new ArrayList<>();
        ws.describeWorkspacesPaginator(r -> { }).workspaces().forEach(w -> {
            String state = upper(w.stateAsString());
            if (state.equals("AVAILABLE") || state.equals("STOPPED")) {
                spaces.add(w);
            }
        });
        if (spaces.isEmpty()) {
            return List.of();
        }
        Map<String, WorkspaceConnectionStatus> status = new HashMap<>();
        List<String> ids = spaces.stream().map(Workspace::workspaceId).collect(Collectors.toList());
        for (int i = 0; i < ids.size(); i += 25) {
            List<String> chunk = ids.subList(i, Math.min(i + 25, ids.size()));
            ws.describeWorkspacesConnectionStatus(r -> r.workspaceIds(chunk)).workspacesConnectionStatus()
                    .forEach(s -> status.put(s.workspaceId(), s));
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Batch activityBatch = new Batch();
        Batch presenceBatch = new Batch();
        Map<String, List<String>> activity = new HashMap<>();
        Map<String, List<String>> presence = new HashMap<>();
        for (Workspace w : spaces) {
            Map<String, String> dims = Map.of("WorkspaceId", w.workspaceId());
            activity.put(w.workspaceId(), List.of(
                    activityBatch.add("AWS/WorkSpaces", "ConnectionSuccess", "Sum", dims),
                    activityBatch.add("AWS/WorkSpaces", "UserConnected", "Maximum", dims)));
            List<String> p = new ArrayList<>();
            for (String metric : List.of("Available", "Stopped", "Unhealthy", "Maintenance", "UserConnected")) {
                p.add(presenceBatch.add("AWS/WorkSpaces", metric, "Maximum", dims));
            }
            presence.put(w.workspaceId(), p);
        }
        Map<String, List<Double>> data = activityBatch.run(cw, start, end);
        Map<String, Set<LocalDate>> days = null;

        List<Workspace> unused = new ArrayList<>();
        Map<String, Instant> lastConnection = new HashMap<>();
        for (Workspace w : spaces) {
            WorkspaceConnectionStatus s = status.get(w.workspaceId());
            if (s == null || anyAbove(data, activity.get(w.workspaceId()), 0)) {
                continue;
            }
            Instant last = s.lastKnownUserConnectionTimestamp();
            if (last != null) {
                if (last.isBefore(start)) {
                    unused.add(w);
                    lastConnection.put(w.workspaceId(), last);
                }
                continue;
            }
            if (days == null) {
                days = presenceBatch.runDays(cw, start, end);
            }
            Set<LocalDate> reported = new HashSet<>();
            for (String id : presence.get(w.workspaceId())) {
                reported.addAll(days.getOrDefault(id, Set.of()));
            }
            if (reported.size() >= MIN_DAYS) {
                unused.add(w);
            }
        }
        if (unused.isEmpty()) {
            return List.of();
        }
        Map<String, WorkspaceBundle> bundles = workSpaceBundles(ws, unused);
        Map<String, WorkspaceImage> images = workSpaceImages(ws, bundles.values());

        List<WastedResource> findings = new ArrayList<>();
        for (Workspace w : unused) {
            WorkspaceBundle bundle = bundles.get(w.bundleId());
            WorkspaceImage image = bundle == null ? null : images.get(bundle.imageId());
            WorkSpaceBill bill = workSpaceBill(region, w, bundle, image);
            Instant last = lastConnection.get(w.workspaceId());
            String why = last != null
                    ? "no user connection since " + LocalDate.ofInstant(last, ZoneOffset.UTC)
                    : "no user has connected in the " + WINDOW_DAYS + " days it has reported";
            WorkspaceProperties p = w.workspaceProperties();
            String name = notBlank(w.workspaceName()) ? w.workspaceName()
                    : notBlank(w.userName()) ? w.userName() : w.workspaceId();
            findings.add(finding(w.workspaceId(), name, WORKSPACE, region, bill.cost,
                    "Unused WorkSpace: " + why + " (" + (p == null ? "" : p.computeTypeNameAsString() + ", "
                            + p.runningModeAsString()) + bill.notes + ")"));
        }
        return findings;
    }

    private record WorkSpaceBill(MonthlyCost cost, String notes) { }

    /**
     * The fixed monthly fee of a WorkSpace's hardware: the whole fee when AlwaysOn, the monthly part when
     * AutoStop (its hourly part is billed only while it runs). Unpriced when the price list cannot name
     * its product: an unlisted compute type or OS, a licence that cannot be read, a bundle with Office,
     * a standby or replicated WorkSpace, manual running mode.
     */
    private WorkSpaceBill workSpaceBill(String region, Workspace w, WorkspaceBundle bundle, WorkspaceImage image) {
        MonthlyCost cost = new MonthlyCost();
        WorkspaceProperties p = w.workspaceProperties();
        if (p == null || bundle == null) {
            return new WorkSpaceBill(cost.unpriced(), "");
        }
        String text = (String.valueOf(bundle.name()) + " " + String.valueOf(bundle.description())).toLowerCase(Locale.ROOT);
        boolean office = text.contains("office") || text.contains("microsoft 365");
        boolean replicated = w.hasRelatedWorkspaces() && !w.relatedWorkspaces().isEmpty()
                || (w.dataReplicationSettings() != null
                && "PRIMARY_AS_SOURCE".equalsIgnoreCase(w.dataReplicationSettings().dataReplicationAsString()));
        String group = WORKSPACE_BUNDLE_GROUP.get(upper(p.computeTypeNameAsString()));
        String os = workSpaceOperatingSystem(p.operatingSystemNameAsString());
        String mode = switch (upper(p.runningModeAsString())) {
            case "ALWAYS_ON" -> "AlwaysOn";
            case "AUTO_STOP" -> "AutoStop";
            default -> null;
        };
        boolean awsBundle = "AMAZON".equalsIgnoreCase(bundle.owner());
        String license;
        if ("Windows".equals(os)) {
            license = awsBundle ? "Included"
                    : image == null ? null
                    : "DEDICATED".equalsIgnoreCase(image.requiredTenancyAsString()) ? "Bring Your Own License"
                    : "Included";
        } else if ("Amazon Linux".equals(os) || "Ubuntu Linux".equals(os)) {
            license = "None";
        } else {
            license = os == null ? null : "Included";
        }
        if (office || replicated || group == null || os == null || mode == null || license == null) {
            return new WorkSpaceBill(cost.unpriced(), "");
        }
        cost.monthly(pricing.getListRate(AwsPriceQueries.workSpaceMonth(region, group, os, license, mode,
                n(p.rootVolumeSizeGib()), n(p.userVolumeSizeGib())), "WorkSpace " + group), 1);
        String notes = awsBundle ? "" : "; software add-ons in a custom bundle are billed on top and not included";
        return new WorkSpaceBill(cost, notes);
    }

    /** WorkSpaces API operating system to the price list's; null for one it does not list. */
    static String workSpaceOperatingSystem(String name) {
        String n = upper(name);
        if (n.startsWith("WINDOWS")) {
            return "Windows";
        }
        if (n.startsWith("AMAZON_LINUX")) {
            return "Amazon Linux";
        }
        if (n.startsWith("UBUNTU")) {
            return "Ubuntu Linux";
        }
        if (n.startsWith("RHEL")) {
            return "Red Hat Enterprise Linux";
        }
        if (n.startsWith("ROCKY")) {
            return "Rocky Linux";
        }
        return null;
    }

    private static Map<String, WorkspaceBundle> workSpaceBundles(WorkSpacesClient ws, List<Workspace> spaces) {
        List<String> ids = spaces.stream().map(Workspace::bundleId).filter(ProvisionedServiceWasteChecks::present)
                .distinct().collect(Collectors.toList());
        Map<String, WorkspaceBundle> out = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 25) {
            List<String> chunk = ids.subList(i, Math.min(i + 25, ids.size()));
            try {
                ws.describeWorkspaceBundlesPaginator(r -> r.bundleIds(chunk)).bundles()
                        .forEach(b -> out.put(b.bundleId(), b));
            } catch (RuntimeException e) {
                logger.info("[Waste] WorkSpaces bundles unreadable; reported unpriced: {}", e.toString());
            }
        }
        return out;
    }

    private static Map<String, WorkspaceImage> workSpaceImages(WorkSpacesClient ws, Collection<WorkspaceBundle> bundles) {
        List<String> ids = bundles.stream().filter(b -> !"AMAZON".equalsIgnoreCase(b.owner()))
                .map(WorkspaceBundle::imageId).filter(ProvisionedServiceWasteChecks::present).distinct()
                .collect(Collectors.toList());
        Map<String, WorkspaceImage> out = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 25) {
            List<String> chunk = ids.subList(i, Math.min(i + 25, ids.size()));
            try {
                ws.describeWorkspaceImages(r -> r.imageIds(chunk)).images().forEach(im -> out.put(im.imageId(), im));
            } catch (RuntimeException e) {
                logger.info("[Waste] WorkSpaces images unreadable; their WorkSpaces reported unpriced: {}", e.toString());
            }
        }
        return out;
    }

    // ── Transfer Family ─────────────────────────────────────────────────────────────

    /**
     * Servers, online or stopped (AWS bills each enabled protocol until the server is deleted), with no
     * data point of any of their metrics in the window: for SFTP, FTP and FTPS, AWS emits bytes and files
     * every five minutes while a connection is open, a zero when nothing moves, and for AS2 on every
     * message. A server's age is its oldest host key's import date; a server with none has no known age
     * and is not judged.
     */
    List<WastedResource> idleTransferServers(CloudAccount account, String region) {
        TransferClient transfer = aws.getTransferClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<ListedServer> listed = new ArrayList<>();
        transfer.listServersPaginator(r -> { }).servers().forEach(s -> {
            String state = upper(s.stateAsString());
            if (state.equals("ONLINE") || state.equals("OFFLINE")) {
                listed.add(s);
            }
        });
        if (listed.isEmpty()) {
            return List.of();
        }
        List<DescribedServer> servers = new ArrayList<>();
        for (ListedServer s : listed) {
            try {
                Instant created = transfer.listHostKeys(r -> r.serverId(s.serverId())).hostKeys().stream()
                        .map(ListedHostKey::dateImported).filter(Objects::nonNull).min(Instant::compareTo).orElse(null);
                if (olderThan(created, start)) {
                    servers.add(transfer.describeServer(r -> r.serverId(s.serverId())).server());
                }
            } catch (RuntimeException e) {
                logger.info("[Waste] Transfer Family server {} unreadable; not judged: {}", s.serverId(), e.toString());
            }
        }
        if (servers.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> metrics = byDimension(listMetrics(cw, "AWS/Transfer", null), "ServerId");
        Batch batch = new Batch();
        Map<String, List<String>> activity = new HashMap<>();
        for (DescribedServer s : servers) {
            List<String> ids = new ArrayList<>();
            for (String metric : List.of("BytesIn", "BytesOut", "FilesIn", "FilesOut")) {
                ids.add(batch.add("AWS/Transfer", metric, "SampleCount", Map.of("ServerId", s.serverId())));
            }
            metrics.getOrDefault(s.serverId(), List.of()).forEach(m -> ids.add(batch.add(m, "SampleCount")));
            activity.put(s.serverId(), ids);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (DescribedServer s : servers) {
            if (activity.get(s.serverId()).stream().anyMatch(id -> !data.getOrDefault(id, List.of()).isEmpty())) {
                continue;
            }
            List<String> protocols = s.protocolsAsStrings().isEmpty() ? List.of("SFTP") : s.protocolsAsStrings();
            String domain = notBlank(s.domainAsString()) ? s.domainAsString() : "S3";
            MonthlyCost cost = new MonthlyCost();
            for (String protocol : protocols) {
                cost.hourly(pricing.getListRate(AwsPriceQueries.transferProtocolHour(region, protocol, domain),
                        "Transfer Family " + protocol), 1);
            }
            boolean stopped = "OFFLINE".equalsIgnoreCase(s.stateAsString());
            String name = s.tags().stream().filter(t -> "Name".equals(t.key()) && notBlank(t.value()))
                    .map(software.amazon.awssdk.services.transfer.model.Tag::value).findFirst().orElse(s.serverId());
            findings.add(finding(s.serverId(), name, TRANSFER_SERVER, region, cost,
                    (stopped ? "Stopped Transfer Family server, billed until deleted: " : "Idle Transfer Family server: ")
                            + (protocols.equals(List.of("AS2")) ? "no AS2 messages" : protocols.contains("AS2")
                            ? "no connections or AS2 messages" : "no connections") + " in " + WINDOW_DAYS + " days ("
                            + String.join(", ", protocols) + " to " + domain + ")"));
        }
        return findings;
    }

    // ── Client VPN ──────────────────────────────────────────────────────────────────

    /**
     * Available endpoints older than the window that reported all of it with no active connection and no
     * byte in or out. AWS bills each associated subnet by the hour, so the saving is per association.
     */
    List<WastedResource> idleClientVpnEndpoints(CloudAccount account, String region) {
        Ec2Client ec2 = aws.getEc2Client(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<ClientVpnEndpoint> endpoints = new ArrayList<>();
        ec2.describeClientVpnEndpointsPaginator(r -> { }).clientVpnEndpoints().forEach(e -> {
            if (e.status() != null && "available".equalsIgnoreCase(e.status().codeAsString())
                    && olderThan(parseAwsTime(e.creationTime()), start)) {
                endpoints.add(e);
            }
        });
        if (endpoints.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> listed = byDimension(listMetrics(cw, "AWS/ClientVPN", null), "Endpoint");
        Batch batch = new Batch();
        Map<String, String> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (ClientVpnEndpoint e : endpoints) {
            Map<String, String> dims = Map.of("Endpoint", e.clientVpnEndpointId());
            String connections = batch.add("AWS/ClientVPN", "ActiveConnectionsCount", "Maximum", dims);
            List<String> act = new ArrayList<>(List.of(connections,
                    batch.add("AWS/ClientVPN", "IngressBytes", "Sum", dims),
                    batch.add("AWS/ClientVPN", "EgressBytes", "Sum", dims)));
            listed.getOrDefault(e.clientVpnEndpointId(), List.of()).stream()
                    .filter(m -> Set.of("ActiveConnectionsCount", "IngressBytes", "EgressBytes", "IngressPackets",
                            "EgressPackets").contains(m.metricName()))
                    .forEach(m -> act.add(batch.add(m, m.metricName().equals("ActiveConnectionsCount") ? "Maximum" : "Sum")));
            liveness.put(e.clientVpnEndpointId(), connections);
            activity.put(e.clientVpnEndpointId(), act);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        double rate = Double.NaN;
        for (ClientVpnEndpoint e : endpoints) {
            String id = e.clientVpnEndpointId();
            if (!covered(data.get(liveness.get(id)), MIN_DAYS) || anyAbove(data, activity.get(id), 0)) {
                continue;
            }
            long associations = ec2.describeClientVpnTargetNetworksPaginator(r -> r.clientVpnEndpointId(id))
                    .clientVpnTargetNetworks().stream()
                    .filter(t -> t.status() != null && "associated".equalsIgnoreCase(t.status().codeAsString())).count();
            if (associations == 0) {
                continue; // an endpoint with no associated subnet is not billed
            }
            if (Double.isNaN(rate)) {
                rate = pricing.getListRate(AwsPriceQueries.clientVpnEndpointAssociation(region), "Client VPN association");
            }
            findings.add(finding(id, nameTag(e.tags(), id), CLIENT_VPN_ENDPOINT, region,
                    new MonthlyCost().hourly(rate, associations), "Idle Client VPN endpoint: no connections in "
                            + WINDOW_DAYS + " days (" + associations
                            + (associations == 1 ? " subnet association)" : " subnet associations)")));
        }
        return findings;
    }

    // ── Site-to-Site VPN ────────────────────────────────────────────────────────────

    /**
     * Available VPN connections whose every tunnel was down on every day of the window, reporting all of
     * it ({@code TunnelState} 0 on {@value ManagedServiceWasteChecks#MIN_DAYS} or more days, never 1).
     */
    List<WastedResource> idleVpnConnections(CloudAccount account, String region) {
        Ec2Client ec2 = aws.getEc2Client(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<VpnConnection> vpns = ec2.describeVpnConnections(r -> r.filters(f -> f.name("state").values("available")))
                .vpnConnections().stream()
                .filter(v -> "available".equalsIgnoreCase(v.stateAsString()) && "ipsec.1".equalsIgnoreCase(v.typeAsString()))
                .collect(Collectors.toList());
        if (vpns.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> listed = byDimension(listMetrics(cw, "AWS/VPN", "TunnelState"), "VpnId");
        Batch batch = new Batch();
        Map<String, String> liveness = new HashMap<>();
        Map<String, List<String>> tunnels = new HashMap<>();
        for (VpnConnection v : vpns) {
            String id = batch.add("AWS/VPN", "TunnelState", "Maximum", Map.of("VpnId", v.vpnConnectionId()));
            List<String> all = new ArrayList<>(List.of(id));
            listed.getOrDefault(v.vpnConnectionId(), List.of()).forEach(m -> all.add(batch.add(m, "Maximum")));
            liveness.put(v.vpnConnectionId(), id);
            tunnels.put(v.vpnConnectionId(), all);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (VpnConnection v : vpns) {
            String id = v.vpnConnectionId();
            if (!covered(data.get(liveness.get(id)), MIN_DAYS) || anyAbove(data, tunnels.get(id), 0)) {
                continue;
            }
            var options = v.options();
            boolean accelerated = options != null && Boolean.TRUE.equals(options.enableAcceleration());
            boolean large = options != null && "large".equalsIgnoreCase(options.tunnelBandwidthAsString());
            MonthlyCost cost = new MonthlyCost();
            if (accelerated || notBlank(v.vpnConcentratorId())) {
                cost.unpriced(); // billed with Global Accelerator or a VPN concentrator, not as a plain connection
            } else {
                cost.hourly(pricing.getListRate(AwsPriceQueries.siteToSiteVpnConnection(region, large),
                        "Site-to-Site VPN connection"), 1);
            }
            List<String> notes = new ArrayList<>();
            if (large) {
                notes.add("large tunnels");
            }
            if (notBlank(v.coreNetworkArn())) {
                notes.add("the Cloud WAN attachment hour is not included");
            } else if (notBlank(v.transitGatewayId())) {
                notes.add("the Transit Gateway attachment hour is not included");
            }
            findings.add(finding(id, nameTag(v.tags(), id), VPN_CONNECTION, region, cost,
                    "Idle Site-to-Site VPN connection: every tunnel down for " + WINDOW_DAYS + " days"
                            + (notes.isEmpty() ? "" : " (" + String.join("; ", notes) + ")")));
        }
        return findings;
    }

    // ── Global Accelerator ──────────────────────────────────────────────────────────

    /**
     * Standard accelerators, billed a fixed fee every hour enabled or disabled: disabled since before the
     * window; enabled, older than it and reporting all of it with no new client flow and no byte served;
     * or enabled with no listener (so no traffic can reach it) and unchanged since before the window.
     */
    List<WastedResource> idleGlobalAccelerators(CloudAccount account) {
        GlobalAcceleratorClient ga = aws.getGlobalAcceleratorClient(account);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<Accelerator> accelerators = new ArrayList<>();
        ga.listAcceleratorsPaginator(r -> { }).accelerators().forEach(a -> {
            if ("DEPLOYED".equalsIgnoreCase(a.statusAsString()) && olderThan(a.createdTime(), start)) {
                accelerators.add(a);
            }
        });
        if (accelerators.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, GLOBAL_ACCELERATOR_REGION);
        Map<String, List<Metric>> listed = byDimension(listMetrics(cw, "AWS/GlobalAccelerator", null), "Accelerator");
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (Accelerator a : accelerators) {
            String id = acceleratorId(a.acceleratorArn());
            List<Metric> own = listed.getOrDefault(id, List.of());
            liveness.put(id, own.stream().map(m -> batch.add(m, "Maximum")).collect(Collectors.toList()));
            List<String> act = new ArrayList<>();
            for (String metric : List.of("NewFlowCount", "ProcessedBytesOut")) {
                act.add(batch.add("AWS/GlobalAccelerator", metric, "Sum", Map.of("Accelerator", id)));
            }
            own.stream().filter(m -> m.metricName().equals("NewFlowCount") || m.metricName().equals("ProcessedBytesOut"))
                    .forEach(m -> act.add(batch.add(m, "Sum")));
            activity.put(id, act);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        double rate = Double.NaN;
        for (Accelerator a : accelerators) {
            String id = acceleratorId(a.acceleratorArn());
            String reason;
            if (Boolean.FALSE.equals(a.enabled())) {
                if (!olderThan(a.lastModifiedTime(), start)) {
                    continue;
                }
                reason = "disabled since before " + WINDOW_DAYS + " days ago, and billed while disabled";
            } else if (anyCovered(data, liveness.get(id), MIN_DAYS)) {
                if (anyAbove(data, activity.get(id), 0)) {
                    continue;
                }
                reason = "no client traffic in " + WINDOW_DAYS + " days";
            } else if (liveness.get(id).isEmpty() && olderThan(a.lastModifiedTime(), start)
                    && !ga.listListenersPaginator(r -> r.acceleratorArn(a.acceleratorArn())).listeners().iterator().hasNext()) {
                reason = "no listeners, so it cannot receive traffic";
            } else {
                continue;
            }
            if (Double.isNaN(rate)) {
                rate = pricing.getListRate(AwsPriceQueries.globalAcceleratorFixedFee(), "Global Accelerator fixed fee");
            }
            findings.add(finding(a.acceleratorArn(), notBlank(a.name()) ? a.name() : id, GLOBAL_ACCELERATOR, "global",
                    new MonthlyCost().hourly(rate, 1), "Idle Global Accelerator: " + reason));
        }
        return findings;
    }

    /** The id CloudWatch names an accelerator by: the last part of its ARN. */
    static String acceleratorId(String arn) {
        String a = arn == null ? "" : arn;
        int slash = a.lastIndexOf('/');
        return slash >= 0 ? a.substring(slash + 1) : a;
    }

    // ── Dedicated Hosts ─────────────────────────────────────────────────────────────

    /**
     * On-Demand Dedicated Hosts this account owns, allocated before the window, with no instance on them,
     * running or stopped. A host bills its owner by the hour while allocated, whatever runs on it. Hosts
     * shared to this account from another (AWS RAM) are left out: the owner pays for them, and AWS lists
     * only this account's instances on them, so they look empty while others use them. Any host whose
     * free capacity is below its total counts as in use for the same reason. Reserved hosts (paid
     * anyway), hosts in a host resource group (License Manager places instances on them) and Outposts
     * hosts are left out too.
     */
    List<WastedResource> emptyDedicatedHosts(CloudAccount account, String region) {
        Ec2Client ec2 = aws.getEc2Client(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        String self = account.getAwsAccountId();
        List<Host> hosts = new ArrayList<>();
        ec2.describeHostsPaginator(r -> r.filter(f -> f.name("state").values("available"))).hosts().forEach(h -> {
            if ("available".equalsIgnoreCase(h.stateAsString()) && notBlank(self) && self.equals(h.ownerId())
                    && h.instances().isEmpty() && !capacityInUse(h)
                    && olderThan(h.allocationTime(), start) && !notBlank(h.hostReservationId())
                    && !notBlank(h.outpostArn()) && !Boolean.TRUE.equals(h.memberOfServiceLinkedResourceGroup())) {
                hosts.add(h);
            }
        });
        if (hosts.isEmpty()) {
            return List.of();
        }
        Set<String> occupied = new HashSet<>();
        List<String> ids = hosts.stream().map(Host::hostId).collect(Collectors.toList());
        for (int i = 0; i < ids.size(); i += 200) {
            List<String> chunk = ids.subList(i, Math.min(i + 200, ids.size()));
            ec2.describeInstancesPaginator(r -> r.filters(f -> f.name("host-id").values(chunk),
                    f -> f.name("instance-state-name").values("pending", "running", "stopping", "stopped")))
                    .reservations().forEach(res -> res.instances().forEach(inst -> {
                        if (inst.placement() != null && notBlank(inst.placement().hostId())) {
                            occupied.add(inst.placement().hostId());
                        }
                    }));
        }
        List<WastedResource> findings = new ArrayList<>();
        for (Host h : hosts) {
            if (occupied.contains(h.hostId())) {
                continue;
            }
            String family = hostFamily(h);
            MonthlyCost cost = new MonthlyCost().hourly(pricing.getListRate(AwsPriceQueries.dedicatedHost(region, family),
                    "Dedicated Host " + family), 1);
            findings.add(finding(h.hostId(), nameTag(h.tags(), h.hostId()), DEDICATED_HOST, region, cost,
                    "Empty Dedicated Host: no instances on it, allocated " + LocalDate.ofInstant(h.allocationTime(),
                            ZoneOffset.UTC) + " and billed by the hour while allocated (" + family + " host)"));
        }
        return findings;
    }

    /**
     * True when the host reports less free capacity than it has, for any instance type or in vCPUs:
     * something is placed on it, perhaps an instance of another account that AWS does not list here.
     */
    static boolean capacityInUse(Host h) {
        var capacity = h.availableCapacity();
        if (capacity == null) {
            return false;
        }
        for (var c : capacity.availableInstanceCapacity()) {
            if (c.availableCapacity() != null && c.totalCapacity() != null && c.availableCapacity() < c.totalCapacity()) {
                return true;
            }
        }
        Integer total = h.hostProperties() == null ? null : h.hostProperties().totalVCpus();
        return capacity.availableVCpus() != null && total != null && capacity.availableVCpus() < total;
    }

    /** A host's instance family: its own, or the family of the one instance type it supports. */
    static String hostFamily(Host h) {
        var p = h.hostProperties();
        if (p == null) {
            return null;
        }
        if (notBlank(p.instanceFamily())) {
            return p.instanceFamily();
        }
        String type = p.instanceType();
        return notBlank(type) && type.indexOf('.') > 0 ? type.substring(0, type.indexOf('.')) : null;
    }

    // ── Bedrock Provisioned Throughput ──────────────────────────────────────────────

    /**
     * In-service Provisioned Throughput older than {@value #BEDROCK_WINDOW_DAYS} days with no invocation
     * in them, of itself, its custom model or its base model (AWS does not document which model id
     * these calls are counted under, so any of them counts as use). Throughput still inside a commitment
     * is left out: deleting it saves nothing until the term ends.
     */
    List<WastedResource> idleBedrockProvisionedThroughput(CloudAccount account, String region) {
        BedrockClient bedrock = aws.getBedrockClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(BEDROCK_WINDOW_DAYS, ChronoUnit.DAYS);
        List<ProvisionedModelSummary> models = new ArrayList<>();
        bedrock.listProvisionedModelThroughputsPaginator(r -> r.statusEquals("InService")).provisionedModelSummaries()
                .forEach(m -> {
                    boolean committed = notBlank(m.commitmentDurationAsString());
                    boolean inTerm = committed && (m.commitmentExpirationTime() == null
                            || m.commitmentExpirationTime().isAfter(end));
                    if ("InService".equalsIgnoreCase(m.statusAsString()) && olderThan(m.creationTime(), start) && !inTerm) {
                        models.add(m);
                    }
                });
        if (models.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, List<Metric>> listed = byDimension(listMetrics(cw, "AWS/Bedrock", "Invocations"), "ModelId");
        Batch batch = new Batch();
        Map<String, List<String>> activity = new HashMap<>();
        for (ProvisionedModelSummary m : models) {
            List<String> ids = new ArrayList<>();
            for (String modelId : bedrockModelIds(m)) {
                ids.add(batch.add("AWS/Bedrock", "Invocations", "Sum", Map.of("ModelId", modelId)));
                listed.getOrDefault(modelId, List.of()).forEach(metric -> ids.add(batch.add(metric, "Sum")));
            }
            activity.put(m.provisionedModelArn(), ids);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        List<WastedResource> findings = new ArrayList<>();
        for (ProvisionedModelSummary m : models) {
            if (anyAbove(data, activity.get(m.provisionedModelArn()), 0)) {
                continue;
            }
            String base = modelIdOf(m.foundationModelArn());
            boolean custom = String.valueOf(m.modelArn()).contains(":custom-model/");
            int units = n(m.modelUnits());
            MonthlyCost cost = new MonthlyCost();
            if (notBlank(m.commitmentDurationAsString())) {
                cost.unpriced(); // past its term: AWS does not list what it bills then
            } else {
                cost.hourly(pricing.getListRate(AwsPriceQueries.bedrockProvisionedThroughput(region, base, custom),
                        "Bedrock Provisioned Throughput " + base), units);
            }
            findings.add(finding(m.provisionedModelArn(), m.provisionedModelName(), BEDROCK_PROVISIONED_THROUGHPUT,
                    region, cost, "Idle Bedrock Provisioned Throughput: no invocations in " + BEDROCK_WINDOW_DAYS
                            + " days (" + units + (units == 1 ? " model unit of " : " model units of ")
                            + (custom ? "a custom model on " : "") + base + ")"));
        }
        return findings;
    }

    /** The model ids a Provisioned Throughput's calls could be counted under. */
    static Set<String> bedrockModelIds(ProvisionedModelSummary m) {
        Set<String> ids = new LinkedHashSet<>();
        for (String value : new String[]{m.provisionedModelArn(), m.provisionedModelName(), m.modelArn(),
                m.foundationModelArn(), modelIdOf(m.modelArn()), modelIdOf(m.foundationModelArn())}) {
            if (notBlank(value)) {
                ids.add(value);
                String withoutContext = CONTEXT_SUFFIX.matcher(value).replaceFirst("");
                if (notBlank(withoutContext)) {
                    ids.add(withoutContext);
                }
            }
        }
        return ids;
    }

    /** The id after the resource type in a Bedrock model ARN, e.g. {@code amazon.nova-pro-v1:0:300k}. */
    static String modelIdOf(String arn) {
        if (!notBlank(arn)) {
            return null;
        }
        int slash = arn.indexOf('/');
        return slash >= 0 ? arn.substring(slash + 1) : arn;
    }

    // ── SageMaker notebook instances ────────────────────────────────────────────────

    /**
     * Notebook instances in service, unchanged since before the window (a stop or start changes that),
     * whose Jupyter server logged nothing in it: opening a notebook, starting a kernel, saving or opening
     * a terminal all write to {@code /aws/sagemaker/NotebookInstances}. One with no log is not judged.
     */
    List<WastedResource> idleSageMakerNotebooks(CloudAccount account, String region) {
        SageMakerClient sm = aws.getSageMakerClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<NotebookInstanceSummary> notebooks = new ArrayList<>();
        sm.listNotebookInstancesPaginator(r -> r.statusEquals(NotebookInstanceStatus.IN_SERVICE)).notebookInstances()
                .forEach(nb -> {
                    if ("InService".equalsIgnoreCase(nb.notebookInstanceStatusAsString())
                            && olderThan(nb.lastModifiedTime(), start)) {
                        notebooks.add(nb);
                    }
                });
        if (notebooks.isEmpty()) {
            return List.of();
        }
        CloudWatchLogsClient logs = aws.getCloudWatchLogsClient(account, region);
        List<WastedResource> findings = new ArrayList<>();
        for (NotebookInstanceSummary nb : notebooks) {
            String name = nb.notebookInstanceName();
            Optional<Instant> lastLog;
            try {
                lastLog = lastJupyterLog(logs, name);
            } catch (software.amazon.awssdk.services.cloudwatchlogs.model.ResourceNotFoundException e) {
                return findings; // no notebook has written a log in this region: nothing can be judged
            }
            if (lastLog.isEmpty() || !lastLog.get().isBefore(start)) {
                continue;
            }
            DescribeNotebookInstanceResponse d = sm.describeNotebookInstance(r -> r.notebookInstanceName(name));
            MonthlyCost cost = new MonthlyCost();
            if (d.hasAcceleratorTypes() && !d.acceleratorTypes().isEmpty()) {
                cost.unpriced(); // Elastic Inference accelerators are billed on top
            }
            String type = d.instanceTypeAsString();
            int volume = n(d.volumeSizeInGB());
            cost.hourly(pricing.getListRate(AwsPriceQueries.sageMakerNotebook(region, type), "SageMaker notebook " + type), 1)
                    .monthly(pricing.getListRate(AwsPriceQueries.sageMakerNotebookStorage(region),
                            "SageMaker notebook storage"), volume);
            findings.add(finding(nb.notebookInstanceArn(), name, SAGEMAKER_NOTEBOOK, region, cost,
                    "Idle SageMaker notebook instance: in service for over " + WINDOW_DAYS
                            + " days with no Jupyter activity logged since " + LocalDate.ofInstant(lastLog.get(),
                            ZoneOffset.UTC) + " (" + type + ", " + volume + " GB volume)"));
        }
        return findings;
    }

    /** When the notebook's Jupyter log last had an event (or was created, if it never had one); empty with no log. */
    private static Optional<Instant> lastJupyterLog(CloudWatchLogsClient logs, String notebook) {
        String stream = notebook + "/jupyter.log";
        for (LogStream s : logs.describeLogStreamsPaginator(r -> r.logGroupName("/aws/sagemaker/NotebookInstances")
                .logStreamNamePrefix(stream)).logStreams()) {
            if (stream.equals(s.logStreamName())) {
                Long at = s.lastEventTimestamp() != null ? s.lastEventTimestamp() : s.creationTime();
                return at == null ? Optional.empty() : Optional.of(Instant.ofEpochMilli(at));
            }
        }
        return Optional.empty();
    }

    // ── Elastic Beanstalk ───────────────────────────────────────────────────────────

    /**
     * Web server environments, ready and older than the window, whose own load balancer (one Beanstalk
     * created for this environment, not a shared one) is older than it, reported healthy or unhealthy
     * targets all of it, and served no request or flow. The saving is the environment's instances and
     * the load balancer's hour; the other Waste checks leave Beanstalk's resources to this one.
     */
    List<WastedResource> idleBeanstalkEnvironments(CloudAccount account, String region) {
        ElasticBeanstalkClient eb = aws.getElasticBeanstalkClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<EnvironmentDescription> envs = new ArrayList<>();
        String token = null;
        do {
            String t = token;
            DescribeEnvironmentsResponse page = eb.describeEnvironments(r -> r.includeDeleted(false).nextToken(t));
            page.environments().forEach(e -> {
                if ("Ready".equalsIgnoreCase(e.statusAsString()) && e.tier() != null
                        && "WebServer".equalsIgnoreCase(e.tier().name()) && olderThan(e.dateCreated(), start)) {
                    envs.add(e);
                }
            });
            token = page.nextToken();
        } while (notBlank(token));
        if (envs.isEmpty()) {
            return List.of();
        }
        ElasticLoadBalancingV2Client elbv2 = aws.getElbv2Client(account, region);
        ElasticLoadBalancingClient elb = aws.getElbClient(account, region);
        List<BeanstalkEnv> candidates = new ArrayList<>();
        for (EnvironmentDescription e : envs) {
            EnvironmentResourceDescription res = eb.describeEnvironmentResources(r -> r.environmentId(e.environmentId()))
                    .environmentResources();
            if (res == null || res.loadBalancers().size() != 1) {
                continue; // single-instance environments have no load balancer to judge by
            }
            BeanstalkLb lb = beanstalkLoadBalancer(elbv2, elb, res.loadBalancers().get(0).name(), e.environmentId());
            if (lb == null || !olderThan(lb.created, start)) {
                continue;
            }
            List<String> instances = res.instances().stream()
                    .map(software.amazon.awssdk.services.elasticbeanstalk.model.Instance::id)
                    .filter(ProvisionedServiceWasteChecks::present).collect(Collectors.toList());
            candidates.add(new BeanstalkEnv(e, lb, instances));
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Map<String, Map<String, List<Metric>>> healthByNamespace = new HashMap<>();
        Batch batch = new Batch();
        Map<String, List<String>> liveness = new HashMap<>();
        Map<String, List<String>> activity = new HashMap<>();
        for (BeanstalkEnv c : candidates) {
            String ns = c.lb.namespace();
            String dim = c.lb.type.equals("classic") ? "LoadBalancerName" : "LoadBalancer";
            Map<String, List<Metric>> health = healthByNamespace.computeIfAbsent(ns, k -> {
                List<Metric> all = new ArrayList<>(listMetrics(cw, k, "HealthyHostCount"));
                all.addAll(listMetrics(cw, k, "UnHealthyHostCount"));
                return byDimension(all, dim);
            });
            List<String> live = health.getOrDefault(c.lb.dimension, List.of()).stream().map(m -> batch.add(m, "Maximum"))
                    .collect(Collectors.toList());
            if (c.lb.type.equals("classic")) {
                live.add(batch.add(ns, "HealthyHostCount", "Maximum", Map.of(dim, c.lb.dimension)));
                live.add(batch.add(ns, "UnHealthyHostCount", "Maximum", Map.of(dim, c.lb.dimension)));
            }
            List<String> act = new ArrayList<>();
            for (String metric : c.lb.trafficMetrics()) {
                act.add(batch.add(ns, metric, "Sum", Map.of(dim, c.lb.dimension)));
            }
            liveness.put(c.env.environmentId(), live);
            activity.put(c.env.environmentId(), act);
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);

        Ec2Client ec2 = null;
        List<WastedResource> findings = new ArrayList<>();
        for (BeanstalkEnv c : candidates) {
            String id = c.env.environmentId();
            if (!anyCovered(data, liveness.get(id), MIN_DAYS) || anyAbove(data, activity.get(id), 0)) {
                continue;
            }
            MonthlyCost cost = new MonthlyCost().hourly(pricing.getElbHourlyPrice(region, c.lb.type), 1);
            Map<String, Integer> types = new java.util.TreeMap<>();
            if (!c.instances.isEmpty()) {
                if (ec2 == null) {
                    ec2 = aws.getEc2Client(account, region);
                }
                for (var r : ec2.describeInstancesPaginator(q -> q.filters(f -> f.name("instance-id")
                        .values(c.instances))).reservations()) {
                    for (var inst : r.instances()) {
                        if (!"running".equalsIgnoreCase(inst.state() == null ? null : inst.state().nameAsString())) {
                            continue;
                        }
                        boolean spot = "spot".equalsIgnoreCase(inst.instanceLifecycleAsString());
                        boolean shared = inst.placement() == null || "default".equalsIgnoreCase(inst.placement().tenancyAsString());
                        if (spot || !shared) {
                            cost.unpriced();
                        } else {
                            cost.monthly(pricing.getEc2InstanceMonthlyPrice(inst.instanceTypeAsString(), region,
                                    inst.platformDetails()), 1);
                        }
                        types.merge(inst.instanceTypeAsString(), 1, Integer::sum);
                    }
                }
            }
            String fleet = types.isEmpty() ? "no running instances" : types.entrySet().stream()
                    .map(t -> t.getValue() + " × " + t.getKey()).collect(Collectors.joining(", "));
            findings.add(finding(c.env.environmentArn() != null ? c.env.environmentArn() : id, c.env.environmentName(),
                    BEANSTALK_ENVIRONMENT, region, cost, "Idle Elastic Beanstalk environment: its load balancer served "
                            + "no requests in " + WINDOW_DAYS + " days (" + fleet + " and " + c.lb.label()
                            + "; EBS volumes and load balancer capacity units are not included)"));
        }
        return findings;
    }

    private record BeanstalkEnv(EnvironmentDescription env, BeanstalkLb lb, List<String> instances) { }

    /** An environment's load balancer: type ({@code application}, {@code network}, {@code classic}) and metric dimension. */
    private record BeanstalkLb(String type, String dimension, Instant created) {
        String namespace() {
            return switch (type) {
                case "application" -> "AWS/ApplicationELB";
                case "network" -> "AWS/NetworkELB";
                default -> "AWS/ELB";
            };
        }

        List<String> trafficMetrics() {
            return switch (type) {
                case "application" -> List.of("RequestCount", "ProcessedBytes");
                case "network" -> List.of("NewFlowCount", "ProcessedBytes");
                default -> List.of("RequestCount", "EstimatedProcessedBytes");
            };
        }

        String label() {
            return switch (type) {
                case "application" -> "an Application Load Balancer";
                case "network" -> "a Network Load Balancer";
                default -> "a Classic Load Balancer";
            };
        }
    }

    /**
     * The environment's load balancer if Beanstalk created it for this environment (its
     * {@code elasticbeanstalk:environment-id} tag names it); null for a shared or unreadable one.
     */
    private static BeanstalkLb beanstalkLoadBalancer(ElasticLoadBalancingV2Client elbv2, ElasticLoadBalancingClient elb,
                                                     String name, String environmentId) {
        boolean arn = name != null && name.startsWith("arn:");
        try {
            var found = arn ? elbv2.describeLoadBalancers(r -> r.loadBalancerArns(name)).loadBalancers()
                    : elbv2.describeLoadBalancers(r -> r.names(name)).loadBalancers();
            if (!found.isEmpty()) {
                var lb = found.get(0);
                String type = lb.typeAsString() == null ? "" : lb.typeAsString().toLowerCase(Locale.ROOT);
                boolean own = elbv2.describeTags(r -> r.resourceArns(lb.loadBalancerArn())).tagDescriptions().stream()
                        .flatMap(d -> d.tags().stream())
                        .anyMatch(t -> "elasticbeanstalk:environment-id".equals(t.key()) && environmentId.equals(t.value()));
                int at = lb.loadBalancerArn().indexOf(":loadbalancer/");
                if (!own || at < 0 || !(type.equals("application") || type.equals("network"))) {
                    return null;
                }
                return new BeanstalkLb(type, lb.loadBalancerArn().substring(at + ":loadbalancer/".length()), lb.createdTime());
            }
            if (arn) {
                return null;
            }
        } catch (software.amazon.awssdk.services.elasticloadbalancingv2.model.LoadBalancerNotFoundException e) {
            if (arn) {
                return null;
            }
            // not an ELBv2 load balancer: a Classic one
        } catch (RuntimeException e) {
            logger.info("[Waste] Beanstalk load balancer {} unreadable; not judged: {}", name, e.toString());
            return null;
        }
        try {
            List<LoadBalancerDescription> classic = elb.describeLoadBalancers(r -> r.loadBalancerNames(name))
                    .loadBalancerDescriptions();
            if (classic.isEmpty()) {
                return null;
            }
            boolean own = elb.describeTags(r -> r.loadBalancerNames(name)).tagDescriptions().stream()
                    .flatMap(d -> d.tags().stream())
                    .anyMatch(t -> "elasticbeanstalk:environment-id".equals(t.key()) && environmentId.equals(t.value()));
            return own ? new BeanstalkLb("classic", name, classic.get(0).createdTime()) : null;
        } catch (RuntimeException e) {
            logger.info("[Waste] Beanstalk load balancer {} unreadable; not judged: {}", name, e.toString());
            return null;
        }
    }

    // ── Lightsail ───────────────────────────────────────────────────────────────────

    /**
     * Lightsail resources billed while unused: instances stopped for the whole window (Lightsail bills a
     * stopped instance its plan; a stopped one reports no CPU data, so none in the window shows it was
     * stopped throughout), static IPs attached to nothing, and block storage disks attached to nothing.
     */
    List<WastedResource> lightsailWaste(CloudAccount account, String region) {
        LightsailClient ls = aws.getLightsailClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<WastedResource> findings = new ArrayList<>();

        List<software.amazon.awssdk.services.lightsail.model.Instance> stopped = new ArrayList<>();
        String token = null;
        do {
            String t = token;
            var page = ls.getInstances(r -> r.pageToken(t));
            page.instances().forEach(i -> {
                if (i.state() != null && "stopped".equalsIgnoreCase(i.state().name()) && olderThan(i.createdAt(), start)) {
                    stopped.add(i);
                }
            });
            token = page.nextPageToken();
        } while (notBlank(token));
        if (!stopped.isEmpty()) {
            Map<String, Bundle> bundles = lightsailBundles(ls);
            for (var i : stopped) {
                boolean ran = !ls.getInstanceMetricData(r -> r.instanceName(i.name())
                        .metricName(InstanceMetricName.CPU_UTILIZATION).period(86_400).startTime(start).endTime(end)
                        .unit(MetricUnit.PERCENT).statistics(MetricStatistic.MAXIMUM)).metricData().isEmpty();
                if (ran) {
                    continue;
                }
                Bundle bundle = bundles.get(i.bundleId());
                MonthlyCost cost = new MonthlyCost().hourly(lightsailBundleRate(region, bundle), 1);
                findings.add(finding(i.arn() != null ? i.arn() : i.name(), i.name(), LIGHTSAIL_INSTANCE, region, cost,
                        "Stopped Lightsail instance: stopped for " + WINDOW_DAYS + " days and still billed its plan ("
                                + i.bundleId() + ")"));
            }
        }

        List<StaticIp> ips = new ArrayList<>();
        token = null;
        do {
            String t = token;
            var page = ls.getStaticIps(r -> r.pageToken(t));
            page.staticIps().stream().filter(ip -> !Boolean.TRUE.equals(ip.isAttached())).forEach(ips::add);
            token = page.nextPageToken();
        } while (notBlank(token));
        if (!ips.isEmpty()) {
            double monthly = pricing.getListCost(AwsPriceQueries.lightsailUnusedStaticIp(region),
                    PricingService.hoursPerMonth(), "Lightsail static IP");
            for (StaticIp ip : ips) {
                findings.add(finding(ip.arn() != null ? ip.arn() : ip.name(), ip.name(), LIGHTSAIL_STATIC_IP, region,
                        new MonthlyCost().monthly(monthly, 1), "Unattached Lightsail static IP " + ip.ipAddress()
                                + ": billed by the hour while attached to no instance"));
            }
        }

        List<Disk> disks = new ArrayList<>();
        token = null;
        do {
            String t = token;
            var page = ls.getDisks(r -> r.pageToken(t));
            page.disks().stream().filter(d -> !Boolean.TRUE.equals(d.isAttached()) && !Boolean.TRUE.equals(d.isSystemDisk())
                    && "available".equalsIgnoreCase(d.stateAsString())).forEach(disks::add);
            token = page.nextPageToken();
        } while (notBlank(token));
        if (!disks.isEmpty()) {
            double rate = pricing.getListRate(AwsPriceQueries.lightsailDisk(region), "Lightsail disk");
            for (Disk d : disks) {
                findings.add(finding(d.arn() != null ? d.arn() : d.name(), d.name(), LIGHTSAIL_DISK, region,
                        new MonthlyCost().monthly(rate, n(d.sizeInGb())), "Unattached Lightsail disk: "
                                + n(d.sizeInGb()) + " GB attached to no instance, billed the same as attached"));
            }
        }
        return findings;
    }

    private static Map<String, Bundle> lightsailBundles(LightsailClient ls) {
        Map<String, Bundle> out = new HashMap<>();
        String token = null;
        do {
            String t = token;
            var page = ls.getBundles(r -> r.includeInactive(true).pageToken(t));
            page.bundles().forEach(b -> out.put(b.bundleId(), b));
            token = page.nextPageToken();
        } while (notBlank(token));
        return out;
    }

    /**
     * The hourly list rate of a Lightsail bundle. The price list names bundles by memory, platform and
     * IPv6-only, not by id, so a rate is taken only when exactly one candidate product's rate over
     * {@value #LIGHTSAIL_PRICE_HOURS} hours is the bundle's own monthly price from the Lightsail API; any
     * other bundle (an older generation at an older price, Lightsail for Research) is unpriced.
     */
    double lightsailBundleRate(String region, Bundle bundle) {
        if (bundle == null || bundle.price() == null || bundle.ramSizeInGb() == null || !(bundle.price() > 0)) {
            return PricingService.PRICE_UNAVAILABLE;
        }
        String memory = lightsailMemory(bundle.ramSizeInGb());
        List<String> platforms = bundle.supportedPlatformsAsStrings();
        boolean windows = platforms.contains("WINDOWS") && !platforms.contains("LINUX_UNIX");
        boolean ipv6Only = Integer.valueOf(0).equals(bundle.publicIpv4AddressCount());
        String suffix = memory + (windows ? "_win" : "") + (ipv6Only ? "_IPv6" : "");
        Set<Double> matches = new HashSet<>();
        for (String family : List.of("BundleUsage:", "ComputeOptimizedBundleUsage:", "MemoryOptimizedBundleUsage:")) {
            double rate = pricing.getListRate(AwsPriceQueries.lightsailBundle(region, family + suffix, memory, windows),
                    "Lightsail bundle " + bundle.bundleId());
            double monthly = rate * LIGHTSAIL_PRICE_HOURS;
            if (PricingService.isPriceAvailable(rate)
                    && Math.abs(monthly - bundle.price()) <= Math.max(0.02, bundle.price() * 0.0005)) {
                matches.add(rate);
            }
        }
        return matches.size() == 1 ? matches.iterator().next() : PricingService.PRICE_UNAVAILABLE;
    }

    /** Memory as Lightsail usage types write it: {@code 0.5GB}, {@code 16GB}. */
    static String lightsailMemory(float gb) {
        return (gb == Math.rint(gb) ? String.valueOf((long) gb) : String.valueOf(gb)) + "GB";
    }

    // ── shared ──────────────────────────────────────────────────────────────────────

    private double rate(Optional<com.xammer.cloud.service.pricing.PriceQuery> query, String what) {
        return pricing.getListRate(query, what);
    }

    /** An AWS timestamp string: ISO-8601 with an offset, or without one (taken as UTC); null when unreadable. */
    static Instant parseAwsTime(String value) {
        if (!notBlank(value)) {
            return null;
        }
        String v = value.trim();
        try {
            return Instant.parse(v);
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(v).toInstant();
            } catch (DateTimeParseException e2) {
                try {
                    return LocalDateTime.parse(v).toInstant(ZoneOffset.UTC);
                } catch (DateTimeParseException e3) {
                    return null;
                }
            }
        }
    }

    private static boolean present(String s) {
        return notBlank(s);
    }

    private static String upper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
