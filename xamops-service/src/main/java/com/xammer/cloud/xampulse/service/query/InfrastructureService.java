package com.xammer.cloud.xampulse.service.query;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.AwsCloudResource;
import com.xammer.cloud.domain.AwsInventorySyncState;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.AwsCloudResourceRepository;
import com.xammer.cloud.repository.AwsInventorySyncStateRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpConnections;
import com.xammer.cloud.xampulse.dto.XpContainerRow;
import com.xammer.cloud.xampulse.dto.XpHostRow;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.dto.XpInfrastructure;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Category;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Connection;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Entity;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Problem;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Relation;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Resource;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Visibility;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService.EniOwner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Infrastructure Visibility and Monitoring Coverage. Joins three sources, all already in XamOps, for the accounts the
 * user may see:
 * <ul>
 *   <li>the AWS inventory ({@code aws_cloud_resource}, read from AWS Resource Explorer at no cost to the customer):
 *       what exists, its state, tags and metadata relationships (VPC, subnet, attached volume);</li>
 *   <li>the XamPulse agent registry: which EC2 instances have an agent and its state;</li>
 *   <li>ClickHouse telemetry from the last 15 minutes: hosts, containers, processes and listening sockets, and the
 *       connections agents saw in the last 72 hours;</li>
 *   <li>open incidents, on the instances they fire on.</li>
 * </ul>
 * The only AWS calls are two cached EC2 lookups (not billed, 10 minutes per account and region): DescribeInstances for
 * each instance's Availability Zone, and DescribeNetworkInterfaces for peer addresses the inventory does not name.
 * When either fails, zones are not known and peers are shown by address; the page never fails for it. Visibility and health are separate: only a MONITORED resource carries health, CPU or
 * memory, and only from measured telemetry. Relationships come only from AWS metadata or agent telemetry.
 */
@Service("xpInfrastructureService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class InfrastructureService {

    static final Duration LIVE_WINDOW = Duration.ofMinutes(15);
    /** Inventory display types XamPulse shows, by its own resource type. Snapshots, parameter groups, IAM are left out. */
    static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("EC2 Instance", "EC2_INSTANCE"), Map.entry("EBS Volume", "EBS_VOLUME"),
            Map.entry("RDS Instance", "RDS_INSTANCE"), Map.entry("DynamoDB Table", "DYNAMODB_TABLE"),
            Map.entry("ElastiCache Cluster", "ELASTICACHE"), Map.entry("ElastiCache Replication Group", "ELASTICACHE"),
            Map.entry("MemoryDB Cluster", "ELASTICACHE"),
            Map.entry("Load Balancer", "LOAD_BALANCER"), Map.entry("Target Group", "TARGET_GROUP"),
            Map.entry("VPC", "VPC"), Map.entry("Subnet", "SUBNET"), Map.entry("NAT Gateway", "NAT_GATEWAY"),
            Map.entry("Internet Gateway", "INTERNET_GATEWAY"), Map.entry("Lambda Function", "LAMBDA_FUNCTION"),
            Map.entry("EKS Cluster", "EKS_CLUSTER"), Map.entry("ECS Cluster", "ECS_CLUSTER"), Map.entry("ECS Service", "ECS_SERVICE"));
    static final String SSM_TYPE = "SSM Managed Instance";
    static final Set<String> OFFLINE_STATES = Set.of("stopped", "stopping", "shutting-down");
    /** Azure's power states for a VM that is not running (an Azure VM's state comes from the subscription's VM list). */
    static final Set<String> AZURE_OFFLINE_STATES = Set.of("stopped", "stopping", "deallocated", "deallocating");

    /** Category of each resource type, for coverage rows that never mix denominators. */
    static final Map<String, String> CATEGORY = Map.ofEntries(
            Map.entry("EC2_INSTANCE", "EC2"), Map.entry("CONTAINER", "CONTAINERS"), Map.entry("SERVICE", "SERVICES"),
            Map.entry("RDS_INSTANCE", "DATABASES"), Map.entry("DYNAMODB_TABLE", "DATABASES"), Map.entry("ELASTICACHE", "DATABASES"),
            Map.entry("LOAD_BALANCER", "LOAD_BALANCING"), Map.entry("TARGET_GROUP", "LOAD_BALANCING"),
            Map.entry("EBS_VOLUME", "STORAGE"), Map.entry("VPC", "NETWORK"), Map.entry("SUBNET", "NETWORK"),
            Map.entry("NAT_GATEWAY", "NETWORK"), Map.entry("INTERNET_GATEWAY", "NETWORK"),
            Map.entry("LAMBDA_FUNCTION", "SERVERLESS"), Map.entry("EKS_CLUSTER", "SERVERLESS"), Map.entry("ECS_CLUSTER", "SERVERLESS"),
            Map.entry("ECS_SERVICE", "SERVERLESS"));

    static final String OBSERVATION_NOTE = "Dependencies between resources (an application talking to a database, Redis or"
            + " another service) appear once agents report their network connections (agent 1.4.0 and later). Until then nothing"
            + " is shown as observed.";
    static final String ENI_TYPE = "Network Interface";

    /** Process groups kept per host: the busiest, like Smartscape's "most important processes". */
    static final int PROCESSES_PER_HOST = 15;
    /** Pids stamped this close to a host's latest scrape belong to that scrape. */
    static final long SAME_SCRAPE_SEC = 30;

    private static final Logger log = LoggerFactory.getLogger(InfrastructureService.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final QueryScopeFactory scopes;
    private final XamPulseAccessGuard guard;
    private final AwsCloudResourceRepository inventory;
    private final AwsInventorySyncStateRepository syncs;
    private final XpAgentRepository agents;
    private final HostQueryService hosts;
    private final ContainerQueryService containers;
    private final ClickHouseExecutor executor;
    private final Ec2FactsService ec2Facts;
    private final IncidentService incidents;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    public InfrastructureService(QueryScopeFactory scopes, XamPulseAccessGuard guard, AwsCloudResourceRepository inventory,
                                 AwsInventorySyncStateRepository syncs, XpAgentRepository agents, HostQueryService hosts,
                                 ContainerQueryService containers, ClickHouseExecutor executor, Ec2FactsService ec2Facts,
                                 IncidentService incidents) {
        this.scopes = scopes;
        this.guard = guard;
        this.inventory = inventory;
        this.syncs = syncs;
        this.agents = agents;
        this.hosts = hosts;
        this.containers = containers;
        this.executor = executor;
        this.ec2Facts = ec2Facts;
        this.incidents = incidents;
    }

    // ------------------------------------------------------------------ loading

    /** Everything the rules read, for authorised accounts only. */
    record Inputs(Instant now, Map<Long, String> awsAccountIds, Map<Long, Instant> inventoryAsOf, List<AwsCloudResource> inventory,
                  List<XpAgent> agents, List<XpHostRow> hosts, List<XpContainerRow> containers, List<Listening> listening,
                  Map<String, String> zones, List<ProcessSample> processes, List<XpIncident> incidents,
                  List<ObservedConnections.Sample> connections, Map<String, EniOwner> enis) {
        /** Without zones, processes, incidents and connections. */
        Inputs(Instant now, Map<Long, String> awsAccountIds, Map<Long, Instant> inventoryAsOf, List<AwsCloudResource> inventory,
               List<XpAgent> agents, List<XpHostRow> hosts, List<XpContainerRow> containers, List<Listening> listening) {
            this(now, awsAccountIds, inventoryAsOf, inventory, agents, hosts, containers, listening, Map.of(), List.of(), List.of());
        }

        /** Without connections. */
        Inputs(Instant now, Map<Long, String> awsAccountIds, Map<Long, Instant> inventoryAsOf, List<AwsCloudResource> inventory,
               List<XpAgent> agents, List<XpHostRow> hosts, List<XpContainerRow> containers, List<Listening> listening,
               Map<String, String> zones, List<ProcessSample> processes, List<XpIncident> incidents) {
            this(now, awsAccountIds, inventoryAsOf, inventory, agents, hosts, containers, listening, zones, processes, incidents, List.of(), Map.of());
        }
    }

    /** A listening socket reported by an agent (xp.net.listening). */
    record Listening(Long accountId, String instanceId, int port, String bind) {}

    /** One process's latest value of one process metric, and the time of the scrape it came from (epoch seconds). */
    record ProcessSample(Long accountId, String instanceId, String metric, String pid, String name, String user, double value, long t, String cgroup) {
        ProcessSample(Long accountId, String instanceId, String metric, String pid, String name, String user, double value, long t) {
            this(accountId, instanceId, metric, pid, name, user, value, t, "");
        }
    }

    public XpInfrastructure infrastructure(ClientUserDetails user, List<Long> accountIds) {
        return build(load(user, accountIds));
    }

    /** Most flows listed per direction on a host or container page. */
    static final int CONNECTIONS_LISTED = 100;

    /**
     * What one host (container null) or one container on it talks to and what calls it, from the same inputs and rules as
     * the Infrastructure page, so the other end is named the same way in both places.
     */
    public XpConnections connections(ClientUserDetails user, Long accountId, String instanceId, String container) {
        Inputs in = load(user, List.of(accountId));
        return connectionsOf(in, build(in), accountId, instanceId, container);
    }

    /** Pure: the flows of one host or container, out of the page built from {@code in}. */
    static XpConnections connectionsOf(Inputs in, XpInfrastructure built, Long accountId, String instanceId, String container) {
        String hostKey = key(accountId, "EC2_INSTANCE", instanceId);
        boolean reported = in.connections().stream().anyMatch(s -> accountId.equals(s.accountId()) && instanceId.equals(s.instanceId()));
        Map<String, Resource> resources = new HashMap<>();
        built.resources().forEach(r -> resources.put(r.key(), r));
        List<Connection> all = built.connections() == null ? List.of() : built.connections();
        List<XpConnections.Link> talksTo = new ArrayList<>();
        List<XpConnections.Link> calledBy = new ArrayList<>();
        for (Connection c : all) {
            boolean sameHost = hostKey.equals(c.clientKey()) && hostKey.equals(c.serverKey());
            boolean client = hostKey.equals(c.clientKey()) && (container == null || container.equals(c.clientContainer()));
            boolean server = hostKey.equals(c.serverKey()) && (container == null || container.equals(c.serverContainer()));
            if (client) {
                talksTo.add(link(c, false, sameHost, container, resources));
            }
            // A host's own process-to-process flow is listed once, under "talks to"; a container is called by whatever
            // else connects to it, on this host or not, but not by itself.
            boolean self = sameHost && (container == null || container.equals(c.clientContainer()));
            if (server && !self) {
                calledBy.add(link(c, true, sameHost, container, resources));
            }
        }
        java.util.Comparator<XpConnections.Link> busiest = java.util.Comparator.comparing((XpConnections.Link l) -> !l.active())
                .thenComparing(l -> -l.count()).thenComparing(XpConnections.Link::peerLabel).thenComparing(XpConnections.Link::port);
        talksTo.sort(busiest);
        calledBy.sort(busiest);
        return new XpConnections(instanceId, container, reported, in.now(),
                List.copyOf(talksTo.subList(0, Math.min(CONNECTIONS_LISTED, talksTo.size()))),
                List.copyOf(calledBy.subList(0, Math.min(CONNECTIONS_LISTED, calledBy.size()))));
    }

    private static XpConnections.Link link(Connection c, boolean asServer, boolean sameHost, String container, Map<String, Resource> resources) {
        String peerKey = asServer ? c.clientKey() : c.serverKey();
        Resource peer = peerKey == null ? null : resources.get(peerKey);
        return new XpConnections.Link(
                asServer ? c.serverProcess() : c.clientProcess(),
                container != null ? null : asServer ? c.serverContainer() : c.clientContainer(),
                asServer ? c.clientLabel() : c.serverLabel(), peerKey,
                peer == null ? null : peer.resourceType(), peer == null ? null : peer.resourceId(), peer == null ? null : peer.accountId(),
                asServer ? c.clientProcess() : c.serverProcess(), asServer ? c.clientContainer() : c.serverContainer(),
                sameHost, c.port(), c.count(), c.lastSeen(), c.active(), c.evidence());
    }

    /** Everything the page reads, for the accounts the user may see (each one is authorised here). */
    Inputs load(ClientUserDetails user, List<Long> accountIds) {
        Instant now = Instant.now();
        QueryScope live = scopes.build(user, accountIds, now.minus(LIVE_WINDOW), now); // authorises every account
        Map<Long, String> aws = new LinkedHashMap<>();
        Map<Long, Instant> asOf = new LinkedHashMap<>();
        List<AwsCloudResource> inv = new ArrayList<>();
        List<XpAgent> ags = new ArrayList<>();
        for (Long id : live.accountIds()) {
            CloudAccount acct = guard.require(user, id);
            aws.put(id, acct.getAwsAccountId());
            syncs.findById(id).map(AwsInventorySyncState::getLastFullSyncAt).ifPresent(t -> asOf.put(id, t));
            for (AwsCloudResource r : inventory.findActiveByCloudAccountId(id)) {
                if (TYPES.containsKey(r.getDisplayType()) || SSM_TYPE.equals(r.getDisplayType()) || ENI_TYPE.equals(r.getDisplayType())) {
                    inv.add(r);
                }
            }
            ags.addAll(agents.findByCloudAccountId(id));
        }
        Map<String, String> zones = zones(user, live.accountIds(), inv, ags);
        List<XpIncident> open = new ArrayList<>();
        for (Long id : live.accountIds()) {
            open.addAll(incidents.unresolvedFor(id));
        }
        List<Listening> listening = new ArrayList<>();
        long since = live.from().getEpochSecond();
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(live, s -> builder.latestMetrics(s, since, List.of("xp.net.listening")))) {
            for (Map<String, Object> r : tr.rows()) {
                Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
                try {
                    listening.add(new Listening(tr.tenantId(), Rows.s(r, "instance_id"), Integer.parseInt(l.getOrDefault("port", "")),
                            l.getOrDefault("bind", "")));
                } catch (NumberFormatException ignored) {
                    // a socket without a port label is not a service
                }
            }
        }
        List<ProcessSample> procs = new ArrayList<>();
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(live, s -> builder.processLatestAll(s, since))) {
            for (Map<String, Object> r : tr.rows()) {
                Double v = Rows.dOrNull(r, "v");
                if (v != null) {
                    procs.add(new ProcessSample(tr.tenantId(), Rows.s(r, "instance_id"), Rows.s(r, "metric"), Rows.s(r, "pid"),
                            Rows.s(r, "name"), Rows.s(r, "user"), v, Rows.l(r, "last_t"), Rows.s(r, "cgroup")));
                }
            }
        }
        List<ObservedConnections.Sample> conns = connections(live, now);
        return new Inputs(now, aws, asOf, inv, ags, hosts.hosts(live, now), containers.rows(live, null), listening,
                zones, procs, open, conns, interfaces(user, conns, inv, ags));
    }

    /** Every connection series agents reported in the last 72 hours, with its latest count and when it was last seen. */
    private List<ObservedConnections.Sample> connections(QueryScope live, Instant now) {
        long since = now.minus(ObservedConnections.WINDOW).getEpochSecond();
        List<ObservedConnections.Sample> out = new ArrayList<>();
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(live, s -> builder.latestMetrics(s, since, List.of(ObservedConnections.METRIC)))) {
            for (Map<String, Object> r : tr.rows()) {
                Map<String, String> l = ContainerQueryService.labels(Rows.s(r, "labels_key"));
                Double v = Rows.dOrNull(r, "v");
                try {
                    out.add(new ObservedConnections.Sample(tr.tenantId(), Rows.s(r, "instance_id"), l.getOrDefault("direction", "out"),
                            l.getOrDefault("process", ""), l.getOrDefault("peer", ""), Integer.parseInt(l.getOrDefault("port", "")),
                            l.getOrDefault("peer_process", ""), v == null ? 0 : (int) Math.round(v), Instant.ofEpochSecond(Rows.l(r, "last_ts")),
                            l.getOrDefault("container", ""), l.getOrDefault("peer_container", "")));
                } catch (NumberFormatException ignored) {
                    // a series without a port is not a connection
                }
            }
        }
        return out;
    }

    /**
     * Owners of the peer addresses the inventory does not name (load balancers, databases, caches...), from the cached
     * network interface lookup in the region of the host that saw them. A failed lookup leaves them as addresses.
     */
    private Map<String, EniOwner> interfaces(ClientUserDetails user, List<ObservedConnections.Sample> conns, List<AwsCloudResource> inv, List<XpAgent> ags) {
        if (conns.isEmpty()) {
            return Map.of();
        }
        Map<String, String> regionOfHost = new HashMap<>();
        inv.stream().filter(r -> "EC2 Instance".equals(r.getDisplayType()) && r.getRegion() != null)
                .forEach(r -> regionOfHost.put(r.getCloudAccountId() + "/" + r.getResourceId(), r.getRegion()));
        ags.stream().filter(a -> a.getRegion() != null).forEach(a -> regionOfHost.put(a.getCloudAccountId() + "/" + a.getInstanceId(), a.getRegion()));
        Map<String, EniOwner> out = new HashMap<>();
        ObservedConnections.toLookUp(conns, ObservedConnections.inventoryIndex(inv), regionOfHost).forEach((accountRegion, ips) -> {
            String[] p = accountRegion.split("\\|", 2);
            Long acct = Long.valueOf(p[0]);
            try {
                CloudAccount a = guard.require(user, acct);
                ec2Facts.eniOwners(a, p[1], ips).forEach((ip, o) -> out.put(acct + "/" + ip, o));
            } catch (RuntimeException e) {
                log.warn("XamPulse peer lookup failed for account {}: {}", acct, e.getClass().getSimpleName());
            }
        });
        return out;
    }

    /**
     * Availability Zone per instance ({@code accountId/instanceId}), from the cached EC2 lookup, one call per account
     * and region. A failed lookup leaves zones unknown; it never fails the page.
     */
    private Map<String, String> zones(ClientUserDetails user, List<Long> accountIds, List<AwsCloudResource> inv, List<XpAgent> ags) {
        Map<String, String> out = new HashMap<>();
        for (Long id : accountIds) {
            Map<String, Set<String>> byRegion = new HashMap<>();
            for (AwsCloudResource r : inv) {
                if (id.equals(r.getCloudAccountId()) && "EC2 Instance".equals(r.getDisplayType()) && r.getRegion() != null
                        && !"terminated".equalsIgnoreCase(String.valueOf(r.getState()))) {
                    byRegion.computeIfAbsent(r.getRegion(), k -> new TreeSet<>()).add(r.getResourceId());
                }
            }
            for (XpAgent a : ags) {
                if (id.equals(a.getCloudAccountId()) && a.getRegion() != null) {
                    byRegion.computeIfAbsent(a.getRegion(), k -> new TreeSet<>()).add(a.getInstanceId());
                }
            }
            if (byRegion.isEmpty()) {
                continue;
            }
            try {
                CloudAccount acct = guard.require(user, id);
                byRegion.forEach((region, ids) -> ec2Facts.peerKeys(acct, region, ids).forEach((iid, k) -> {
                    if (k.availabilityZone() != null) {
                        out.put(id + "/" + iid, k.availabilityZone());
                    }
                }));
            } catch (RuntimeException e) {
                log.warn("XamPulse zone lookup failed for account {}: {}", id, e.getClass().getSimpleName());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ rules (pure)

    static XpInfrastructure build(Inputs in) {
        Map<String, Resource> out = new LinkedHashMap<>();
        List<Relation> relations = new ArrayList<>();
        Set<String> ssmOnline = new HashSet<>();
        for (AwsCloudResource r : in.inventory()) {
            if (SSM_TYPE.equals(r.getDisplayType()) && "online".equalsIgnoreCase(String.valueOf(r.getState()))) {
                ssmOnline.add(r.getCloudAccountId() + "/" + r.getResourceId());
            }
        }
        Map<String, XpAgent> agentByHost = new HashMap<>();
        in.agents().forEach(a -> agentByHost.put(a.getCloudAccountId() + "/" + a.getInstanceId(), a));
        Map<String, XpHostRow> hostByKey = new HashMap<>();
        in.hosts().forEach(h -> hostByKey.put(h.accountId() + "/" + h.instanceId(), h));
        Map<String, Integer> containersByHost = new HashMap<>();
        in.containers().forEach(c -> containersByHost.merge(c.accountId() + "/" + c.instanceId(), 1, Integer::sum));

        // 1. Inventory resources (AWS metadata).
        Set<String> ec2Seen = new HashSet<>();
        for (AwsCloudResource r : in.inventory()) {
            String type = TYPES.get(r.getDisplayType());
            if (type == null) {
                continue;
            }
            String state = r.getState() == null ? null : r.getState().toLowerCase(Locale.ROOT);
            if ("EC2_INSTANCE".equals(type) && "terminated".equals(state)) {
                continue; // gone: not part of the infrastructure any more
            }
            Map<String, String> details = parseMap(r.getDetails());
            Map<String, String> tags = parseMap(r.getTags());
            String key = key(r.getCloudAccountId(), type, r.getResourceId());
            String vpc = blankToNull(details.get("VPC ID"));
            if ("EC2_INSTANCE".equals(type)) {
                String hk = r.getCloudAccountId() + "/" + r.getResourceId();
                ec2Seen.add(hk);
                out.put(key, ec2(in, key, r.getCloudAccountId(), r.getResourceId(), name(r), r.getRegion(), in.zones().get(hk), state, details, tags, vpc,
                        r.getFirstSeenAt(), agentByHost.get(hk), hostByKey.get(hk), containersByHost.getOrDefault(hk, 0),
                        ssmOnline.contains(hk), "AWS_INVENTORY"));
            } else {
                out.put(key, discovered(in, key, r.getCloudAccountId(), r.getResourceId(), name(r), type, r.getRegion(), state,
                        details, tags, vpc, r.getFirstSeenAt()));
            }
        }
        // 2. Hosts with an agent that the inventory does not list (another region, or inventory not synced yet).
        for (XpAgent a : in.agents()) {
            String hk = a.getCloudAccountId() + "/" + a.getInstanceId();
            if (ec2Seen.contains(hk)) {
                continue;
            }
            XpHostRow h = hostByKey.get(hk);
            String key = key(a.getCloudAccountId(), "EC2_INSTANCE", a.getInstanceId());
            out.put(key, ec2(in, key, a.getCloudAccountId(), a.getInstanceId(), h == null ? a.getInstanceId() : h.name(), a.getRegion(),
                    in.zones().get(hk), h == null || h.state() == null ? null : h.state().toLowerCase(Locale.ROOT), Map.of(), h == null ? Map.of() : h.tags(),
                    null, null, a, h, containersByHost.getOrDefault(hk, 0), ssmOnline.contains(hk), "AGENT"));
        }

        // 3. Metadata relationships: VPC and subnet of an instance, the instance a volume is attached to, the VPC of a
        // database. Only when both ends are known resources; an id that points nowhere draws nothing.
        for (Resource r : new ArrayList<>(out.values())) {
            if (r.vpcId() != null) {
                String vpcKey = key(r.accountId(), "VPC", r.vpcId());
                if (out.containsKey(vpcKey)) {
                    relations.add(new Relation(vpcKey, r.key(), "contains", "AWS_METADATA", "The AWS inventory lists " + r.resourceId() + " in " + r.vpcId() + "."));
                }
            }
            if ("EC2_INSTANCE".equals(r.resourceType()) && r.details() != null && r.details().get("Subnet ID") != null) {
                String subnetKey = key(r.accountId(), "SUBNET", r.details().get("Subnet ID"));
                if (out.containsKey(subnetKey)) {
                    relations.add(new Relation(subnetKey, r.key(), "contains", "AWS_METADATA", "Instance in subnet " + r.details().get("Subnet ID") + "."));
                }
            }
            if ("EBS_VOLUME".equals(r.resourceType()) && r.details() != null && r.details().get("Attached to") != null) {
                String hostKey = key(r.accountId(), "EC2_INSTANCE", r.details().get("Attached to"));
                if (out.containsKey(hostKey)) {
                    relations.add(new Relation(hostKey, r.key(), "attached volume", "AWS_METADATA", "The AWS inventory lists the volume attached to " + r.details().get("Attached to") + "."));
                }
            }
        }

        // 4. Agent telemetry: containers on a monitored host, and the software they (or the host's sockets) run.
        Map<String, Set<String>> softwareByHost = new HashMap<>();
        for (XpContainerRow c : in.containers()) {
            String hostKey = key(c.accountId(), "EC2_INSTANCE", c.instanceId());
            Resource host = out.get(hostKey);
            String ckey = key(c.accountId(), "CONTAINER", c.instanceId() + "/" + c.name());
            boolean fresh = c.lastSeenAt() != null && Duration.between(c.lastSeenAt(), in.now()).toMinutes() <= 5;
            Map<String, String> cd = new LinkedHashMap<>();
            if (c.image() != null) {
                cd.put("Image", c.image());
            }
            cd.put("Container ID", c.containerId().length() > 12 ? c.containerId().substring(0, 12) : c.containerId());
            out.putIfAbsent(ckey, new Resource(ckey, c.accountId(), in.awsAccountIds().get(c.accountId()), c.containerId(), c.name(),
                    "CONTAINER", Entity.CONTAINER, host == null ? null : host.region(), host == null ? null : host.availabilityZone(), fresh ? "running" : null,
                    fresh ? Visibility.MONITORED : Visibility.STALE, null, null, fresh ? c.cpuPct() : null, null, c.lastSeenAt(), fresh,
                    fresh ? List.of("Container CPU and memory", "Restarts", "Container logs") : List.of(),
                    fresh ? List.of() : List.of("Recent container metrics"),
                    fresh ? "The host's agent reports this container." : "The host's agent stopped reporting this container more than 5 minutes ago.",
                    null, hostKey, null, null, Map.of(), cd, null, "AGENT"));
            relations.add(new Relation(hostKey, ckey, "runs container", "AGENT", "Reported by the XamPulse agent on " + c.instanceId() + " (Docker)."));
            Software sw = Software.fromImage(c.image());
            if (sw != null) {
                String skey = key(c.accountId(), "SERVICE", c.instanceId() + "/" + sw.name() + "/" + c.name());
                out.putIfAbsent(skey, service(in, skey, c.accountId(), sw, host, hostKey, fresh,
                        sw.label() + " detected: container " + c.name() + " runs image " + c.image() + "."));
                relations.add(new Relation(ckey, skey, "runs", "AGENT", "Container image " + c.image() + "."));
                softwareByHost.computeIfAbsent(hostKey, k -> new HashSet<>()).add(sw.name());
            }
        }
        for (Listening l : in.listening()) {
            Software sw = Software.fromPort(l.port());
            String hostKey = key(l.accountId(), "EC2_INSTANCE", l.instanceId());
            Resource host = out.get(hostKey);
            if (sw == null || host == null || softwareByHost.getOrDefault(hostKey, Set.of()).contains(sw.name())) {
                continue; // unknown port, unknown host, or already explained by a container
            }
            String skey = key(l.accountId(), "SERVICE", l.instanceId() + "/" + sw.name() + "/" + l.port());
            if (out.putIfAbsent(skey, service(in, skey, l.accountId(), sw, host, hostKey, host.visibility() == Visibility.MONITORED,
                    sw.label() + " detected: the host listens on port " + l.port() + ("loopback".equals(l.bind()) ? " (local only)." : "."))) == null) {
                relations.add(new Relation(hostKey, skey, "listens on " + l.port(), "AGENT", "Listening socket reported by the agent."));
            }
            softwareByHost.computeIfAbsent(hostKey, k -> new HashSet<>()).add(sw.name());
        }

        // 5. Observed traffic: connections the agents report, the other end named from the inventory and interfaces.
        List<XpInfrastructure.Connection> connections = ObservedConnections.apply(in.now(), in.connections(),
                ObservedConnections.inventoryIndex(in.inventory()), in.enis(), out, relations);
        long reportingHosts = in.connections().stream().map(c -> c.accountId() + "/" + c.instanceId()).distinct().count();
        XpInfrastructure.Observation observation = reportingHosts == 0 ? new XpInfrastructure.Observation(false, OBSERVATION_NOTE)
                : new XpInfrastructure.Observation(true, "Connections reported by " + reportingHosts + " monitored host"
                        + (reportingHosts == 1 ? "" : "s") + " in the last 72 hours. Hosts on agents older than 1.4.0 report none.");

        List<Resource> resources = new ArrayList<>(out.values());
        return new XpInfrastructure(in.now(), in.inventoryAsOf(), coverage(resources), agents(in), resources, relations,
                observation, processes(in, out), problems(in, out), connections);
    }

    /**
     * Process groups per monitored host from its latest scrape: pids of the same name added together, busiest first,
     * at most {@link #PROCESSES_PER_HOST}. A pid seen only in an earlier scrape has ended (or fell under the T1
     * filter) and is left out. A host that is not monitored now shows no processes rather than old ones.
     */
    static List<XpInfrastructure.Process> processes(Inputs in, Map<String, Resource> out) {
        Map<String, String> containerNames = new HashMap<>();
        in.containers().forEach(c -> containerNames.put(c.containerId(), c.name()));
        Map<String, List<ProcessSample>> byHost = new LinkedHashMap<>();
        in.processes().forEach(p -> byHost.computeIfAbsent(key(p.accountId(), "EC2_INSTANCE", p.instanceId()), k -> new ArrayList<>()).add(p));
        List<XpInfrastructure.Process> result = new ArrayList<>();
        byHost.forEach((hostKey, samples) -> {
            Resource host = out.get(hostKey);
            if (host == null || host.visibility() != Visibility.MONITORED) {
                return;
            }
            Map<String, Long> latest = new HashMap<>();
            samples.forEach(p -> latest.merge(p.metric(), p.t(), Math::max));
            final class Group {
                final Set<String> pids = new HashSet<>();
                String name;
                String container;
                String unit;
                Double cpu;
                Double mem;
                String user;
                long t;
            }
            Map<String, Group> groups = new LinkedHashMap<>();
            for (ProcessSample p : samples) {
                if (p.t() < latest.get(p.metric()) - SAME_SCRAPE_SEC) {
                    continue;
                }
                String name = p.name() == null || p.name().isBlank() ? "pid " + p.pid() : p.name();
                // One group per name and place: three javas in three containers are three groups.
                Cgroups.Where w = Cgroups.parse(p.cgroup());
                String container = w.containerId() == null ? null : containerNames.getOrDefault(w.containerId(), w.containerId().substring(0, 12));
                String place = container != null ? container : w.unit() != null ? w.unit() : "";
                Group g = groups.computeIfAbsent(name + (place.isEmpty() ? "" : " in " + place), k -> new Group());
                g.name = name;
                g.container = container;
                g.unit = container == null ? w.unit() : null;
                g.pids.add(p.pid());
                g.t = Math.max(g.t, p.t());
                if (g.user == null && p.user() != null && !p.user().isBlank()) {
                    g.user = p.user();
                }
                if ("process.cpu.utilization".equals(p.metric())) {
                    g.cpu = (g.cpu == null ? 0 : g.cpu) + p.value() * 100.0; // a fraction of the host's CPU
                } else if ("process.memory.utilization".equals(p.metric())) {
                    g.mem = (g.mem == null ? 0 : g.mem) + p.value(); // already a percentage
                }
            }
            groups.entrySet().stream()
                    .sorted(Comparator.comparing((Map.Entry<String, Group> e) -> e.getValue().cpu == null ? -1 : e.getValue().cpu).reversed()
                            .thenComparing(e -> e.getValue().mem == null ? -1 : e.getValue().mem, Comparator.reverseOrder())
                            .thenComparing(Map.Entry::getKey))
                    .limit(PROCESSES_PER_HOST)
                    .forEach(e -> {
                        Group g = e.getValue();
                        result.add(new XpInfrastructure.Process(key(host.accountId(), "PROCESS", host.resourceId() + "/" + e.getKey()), hostKey,
                                host.accountId(), host.resourceId(), g.name, g.user, g.pids.size(), g.cpu == null ? null : round1(g.cpu),
                                g.mem == null ? null : round1(g.mem), Instant.ofEpochSecond(g.t), g.container, g.unit));
                    });
        });
        return result;
    }

    /** Each unresolved incident on every instance it names that is in the infrastructure. */
    static List<Problem> problems(Inputs in, Map<String, Resource> out) {
        List<Problem> result = new ArrayList<>();
        for (XpIncident i : in.incidents()) {
            for (String instanceId : i.instanceIds() == null ? List.<String>of() : i.instanceIds()) {
                String k = key(i.accountId(), "EC2_INSTANCE", instanceId);
                if (out.containsKey(k)) {
                    result.add(new Problem(k, i.id(), i.title(), i.severity(), i.state(), i.openedAt()));
                }
            }
        }
        return result;
    }

    private static Resource ec2(Inputs in, String key, Long accountId, String instanceId, String name, String region, String zone, String state,
                                Map<String, String> details, Map<String, String> tags, String vpc, Instant discoveredAt,
                                XpAgent agent, XpHostRow host, int containerCount, boolean ssmOnline, String source) {
        Visibility v;
        String agentStatus;
        String why;
        boolean reporting = host != null && host.lastSeenAt() != null && Duration.between(host.lastSeenAt(), in.now()).compareTo(LIVE_WINDOW) <= 0
                && (host.cpuPct() != null || host.memPct() != null);
        String agentState = agent == null ? null : String.valueOf(agent.getState());
        boolean azureVm = com.xammer.cloud.xampulse.service.platform.HostIds.isAzure(instanceId);
        if (state != null && (azureVm ? AZURE_OFFLINE_STATES : OFFLINE_STATES).contains(state)) {
            v = Visibility.OFFLINE;
            // A stopped instance cannot report; its agent (if any) is waiting, not broken.
            agentStatus = agent == null ? "NOT_INSTALLED" : "REVOKED".equals(agentState) ? "REMOVED" : "STALE";
            why = (azureVm ? "Azure reports the VM " : "AWS reports the instance ") + state + ".";
        } else if (agent == null || "REVOKED".equals(agentState)) {
            agentStatus = agent == null ? "NOT_INSTALLED" : "REMOVED";
            if (state == null && agent == null) {
                v = Visibility.UNKNOWN;
                why = "The AWS inventory does not report this instance's state.";
            } else {
                v = Visibility.DISCOVERED;
                why = agent == null ? "Found in the AWS inventory; no XamPulse agent is installed."
                        : "The XamPulse agent was removed; only AWS metadata is available.";
            }
        } else if (reporting) {
            // Telemetry decides "monitored". A late check-in (heartbeat) with fresh telemetry is said, not hidden:
            // data is arriving, but configuration changes and commands reach the agent only when it checks in.
            v = Visibility.MONITORED;
            boolean lateCheckIn = "STALE".equals(host.agentStatus());
            agentStatus = lateCheckIn ? "CHECK_IN_LATE" : "CONNECTED";
            why = lateCheckIn
                    ? "Telemetry is arriving (last " + host.lastSeenAt() + "), but the agent last checked in at " + agent.getLastSeenAt()
                            + ": configuration changes reach it only when it checks in again."
                    : "The XamPulse agent is reporting (last telemetry " + host.lastSeenAt() + ").";
        } else if ("PENDING".equals(agentState) && (host == null || host.lastSeenAt() == null)) {
            v = Visibility.DISCOVERED;
            agentStatus = "PENDING";
            why = "An agent is installed and enrolling; it counts as monitored once its first telemetry arrives.";
        } else {
            v = Visibility.STALE;
            agentStatus = "STALE";
            Instant last = host != null && host.lastSeenAt() != null ? host.lastSeenAt() : agent.getLastSeenAt();
            why = last == null ? "The agent has never sent telemetry." : "The agent stopped reporting; last telemetry " + last + ".";
        }
        boolean monitored = v == Visibility.MONITORED;
        List<String> telemetry = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        telemetry.add(azureVm ? "Azure VM details (size, power state, tags)" : "AWS metadata (type, state, network, tags)");
        String level = agent == null ? null : agent.getCollectionLevel();
        if (monitored) {
            telemetry.add("Host metrics (CPU, memory, disk, network)");
            telemetry.add("Pressure and OS limits (Throttle Radar)");
            if (!"T0".equals(level)) {
                telemetry.add("Logs");
                telemetry.add("Processes");
            } else {
                missing.add("Logs and processes (collection level T0)");
            }
            if (containerCount > 0) {
                telemetry.add("Containers (" + containerCount + ")");
            }
        } else {
            missing.add("Host metrics (CPU, memory, disk, network)");
            missing.add("Processes");
            missing.add("Containers");
            missing.add("Logs");
        }
        Map<String, String> d = new LinkedHashMap<>(details);
        String type = blankToNull(d.remove("Type"));
        if (type == null && host != null) {
            type = host.instanceType();
        }
        return new Resource(key, accountId, in.awsAccountIds().get(accountId), instanceId, name, "EC2_INSTANCE", Entity.INFRASTRUCTURE,
                region, zone, state, v, agentStatus, monitored ? host.health() : null, monitored ? host.cpuPct() : null,
                monitored ? host.memPct() : null, host != null ? host.lastSeenAt() : agent == null ? null : agent.getLastSeenAt(), monitored,
                telemetry, missing, why, discoveredAt, vpc == null ? null : key(accountId, "VPC", vpc), type, vpc, tags, d,
                ssmOnline, source);
    }

    private static Resource discovered(Inputs in, String key, Long accountId, String resourceId, String name, String type, String region,
                                       String state, Map<String, String> details, Map<String, String> tags, String vpc, Instant discoveredAt) {
        Map<String, String> d = new LinkedHashMap<>(details);
        String size = blankToNull(d.remove("Type"));
        boolean known = state != null;
        return new Resource(key, accountId, in.awsAccountIds().get(accountId), resourceId, name, type, Entity.INFRASTRUCTURE, region, null,
                state, known ? Visibility.DISCOVERED : Visibility.UNKNOWN, null, null, null, null, null, false,
                List.of("AWS metadata (type, state, network, tags)"), List.of(missingFor(type)),
                known ? "Found in the AWS inventory; XamPulse collects no telemetry for this resource type yet."
                        : "Found in the AWS inventory, which does not report its state.",
                discoveredAt, vpc == null ? null : key(accountId, "VPC", vpc), size, vpc, tags, d, null, "AWS_INVENTORY");
    }

    private static Resource service(Inputs in, String key, Long accountId, Software sw, Resource host, String hostKey, boolean live, String evidence) {
        return new Resource(key, accountId, in.awsAccountIds().get(accountId), key, sw.label(), "SERVICE", Entity.SERVICE,
                host == null ? null : host.region(), host == null ? null : host.availabilityZone(), null, live ? Visibility.MONITORED : Visibility.STALE, null, null, null, null, null, live,
                live ? List.of("Host and container metrics of where it runs", "Logs") : List.of(),
                List.of(sw.kind().equals("database") ? "Database metrics (queries, connections, replication)" : "Application metrics (requests, latency, errors)"),
                evidence, null, hostKey, null, null, Map.of(), Map.of("Software", sw.label(), "Kind", sw.kind()), null, "AGENT");
    }

    static String missingFor(String type) {
        return switch (type) {
            case "RDS_INSTANCE", "DYNAMODB_TABLE", "ELASTICACHE" -> "Database metrics (not connected: XamPulse reads no CloudWatch data for this type yet)";
            case "LOAD_BALANCER", "TARGET_GROUP" -> "Request, latency and error metrics (not connected yet)";
            case "EBS_VOLUME" -> "Volume metrics (the attached host's disk metrics cover its I/O when that host is monitored)";
            case "LAMBDA_FUNCTION" -> "Invocation, duration and error metrics (not connected yet)";
            default -> "Telemetry (XamPulse has no source for this resource type)";
        };
    }

    /** One coverage row per category: monitored over this category's own total, never a mixed denominator. */
    static List<Category> coverage(List<Resource> resources) {
        Map<String, List<Resource>> byCat = new LinkedHashMap<>();
        for (String c : List.of("EC2", "CONTAINERS", "SERVICES", "DATABASES", "LOAD_BALANCING", "STORAGE", "NETWORK", "SERVERLESS")) {
            byCat.put(c, new ArrayList<>());
        }
        resources.forEach(r -> Optional.ofNullable(CATEGORY.get(r.resourceType())).ifPresent(c -> byCat.get(c).add(r)));
        List<Category> out = new ArrayList<>();
        byCat.forEach((cat, list) -> {
            int monitored = count(list, Visibility.MONITORED);
            int total = list.size();
            Double pct = null;
            Integer running = null;
            Double runningPct = null;
            String note = null;
            switch (cat) {
                case "EC2" -> {
                    pct = total == 0 ? null : round1(100.0 * monitored / total);
                    running = (int) list.stream().filter(r -> "running".equals(r.awsState()) || r.visibility() == Visibility.MONITORED).count();
                    runningPct = running == 0 ? null : round1(100.0 * monitored / running);
                }
                case "CONTAINERS" -> note = "Counted only on hosts with the agent; containers on other hosts are not seen.";
                case "SERVICES" -> note = "Software found on monitored hosts from container images and listening ports.";
                case "DATABASES" -> note = "From AWS. Seen in traffic once an agent reports a connection to one.";
                // A load balancer is observed when its network interface calls a monitored host, so "no telemetry" is not true of them.
                case "LOAD_BALANCING" -> note = "From AWS. Seen in traffic once one calls a monitored host.";
                default -> note = "From AWS; XamPulse collects no telemetry for these yet.";
            }
            out.add(new Category(cat, "EC2".equals(cat) ? hostsLabel(list) : LABELS.get(cat), total, monitored, count(list, Visibility.OBSERVED), count(list, Visibility.DISCOVERED),
                    count(list, Visibility.STALE), count(list, Visibility.OFFLINE), count(list, Visibility.UNKNOWN), pct, running, runningPct, note));
        });
        return out;
    }

    /**
     * The host row's name for the hosts it counts. Every host is an EC2_INSTANCE inside the map, so an Azure
     * subscription's VMs would otherwise be counted under "EC2 instances".
     */
    static String hostsLabel(List<Resource> hosts) {
        long azure = hosts.stream().filter(r -> com.xammer.cloud.xampulse.service.platform.HostIds.isAzure(r.resourceId())).count();
        return azure == 0 ? LABELS.get("EC2") : azure == hosts.size() ? "Azure VMs" : "Servers (EC2 instances and Azure VMs)";
    }

    static final Map<String, String> LABELS = Map.of("EC2", "EC2 instances", "CONTAINERS", "Containers", "SERVICES", "Detected services",
            "DATABASES", "Managed databases and caches", "LOAD_BALANCING", "Load balancers and target groups", "STORAGE", "EBS volumes",
            "NETWORK", "Networks (VPCs, subnets, gateways)", "SERVERLESS", "Serverless and orchestration");

    private static XpInfrastructure.Agents agents(Inputs in) {
        int reporting = 0;
        int stale = 0;
        int pending = 0;
        int removed = 0;
        Map<String, XpHostRow> hostByKey = new HashMap<>();
        in.hosts().forEach(h -> hostByKey.put(h.accountId() + "/" + h.instanceId(), h));
        for (XpAgent a : in.agents()) {
            String st = String.valueOf(a.getState());
            XpHostRow h = hostByKey.get(a.getCloudAccountId() + "/" + a.getInstanceId());
            boolean live = h != null && h.lastSeenAt() != null && Duration.between(h.lastSeenAt(), in.now()).compareTo(LIVE_WINDOW) <= 0
                    && (h.cpuPct() != null || h.memPct() != null);
            if ("REVOKED".equals(st)) {
                removed++;
            } else if ("PENDING".equals(st) && !live) {
                pending++;
            } else if (live) {
                reporting++;
            } else {
                stale++;
            }
        }
        return new XpInfrastructure.Agents(reporting, stale, pending, removed);
    }

    /** Software recognised from a container image or a well-known listening port. */
    record Software(String name, String label, String kind) {
        private static final Map<String, Software> BY_IMAGE = new LinkedHashMap<>();
        private static final Map<Integer, Software> BY_PORT = new HashMap<>();

        static {
            Software pg = new Software("postgresql", "PostgreSQL", "database");
            Software my = new Software("mysql", "MySQL", "database");
            Software maria = new Software("mariadb", "MariaDB", "database");
            Software redis = new Software("redis", "Redis", "database");
            Software mongo = new Software("mongodb", "MongoDB", "database");
            Software es = new Software("elasticsearch", "Elasticsearch", "database");
            Software os = new Software("opensearch", "OpenSearch", "database");
            Software ch = new Software("clickhouse", "ClickHouse", "database");
            Software mem = new Software("memcached", "Memcached", "database");
            Software kafka = new Software("kafka", "Kafka", "messaging");
            Software rabbit = new Software("rabbitmq", "RabbitMQ", "messaging");
            Software zk = new Software("zookeeper", "ZooKeeper", "messaging");
            Software nginx = new Software("nginx", "nginx", "web");
            Software httpd = new Software("apache", "Apache httpd", "web");
            Software haproxy = new Software("haproxy", "HAProxy", "web");
            Software traefik = new Software("traefik", "Traefik", "web");
            for (Object[] e : new Object[][] {{"postgis", pg}, {"postgres", pg}, {"mariadb", maria}, {"mysql", my}, {"valkey", redis},
                    {"redis", redis}, {"mongo", mongo}, {"opensearch", os}, {"elasticsearch", es}, {"clickhouse", ch},
                    {"memcached", mem}, {"kafka", kafka}, {"rabbitmq", rabbit}, {"zookeeper", zk}, {"nginx", nginx},
                    {"httpd", httpd}, {"haproxy", haproxy}, {"traefik", traefik}}) {
                BY_IMAGE.put((String) e[0], (Software) e[1]);
            }
            BY_PORT.put(5432, pg);
            BY_PORT.put(3306, my);
            BY_PORT.put(6379, redis);
            BY_PORT.put(27017, mongo);
            BY_PORT.put(9200, es);
            BY_PORT.put(8123, ch);
            BY_PORT.put(11211, mem);
            BY_PORT.put(9092, kafka);
            BY_PORT.put(5672, rabbit);
            BY_PORT.put(2181, zk);
        }

        /** By the image's repository name (the last path part, before the tag): "bitnami/redis:7" is Redis. */
        static Software fromImage(String image) {
            if (image == null || image.isBlank()) {
                return null;
            }
            String repo = image.toLowerCase(Locale.ROOT);
            int at = repo.indexOf('@');
            repo = at >= 0 ? repo.substring(0, at) : repo;
            int slash = repo.lastIndexOf('/');
            String last = slash >= 0 ? repo.substring(slash + 1) : repo;
            int colon = last.indexOf(':');
            last = colon >= 0 ? last.substring(0, colon) : last;
            if (last.contains("exporter")) {
                return null; // redis_exporter, postgres-exporter: a metrics sidecar, not the database itself
            }
            for (Map.Entry<String, Software> e : BY_IMAGE.entrySet()) {
                if (last.equals(e.getKey()) || last.startsWith(e.getKey() + "-") || last.startsWith(e.getKey() + "_")) {
                    return e.getValue();
                }
            }
            return null;
        }

        static Software fromPort(int port) {
            return BY_PORT.get(port);
        }
    }

    // ------------------------------------------------------------------ helpers

    static String key(Long accountId, String type, String id) {
        return accountId + ":" + type + ":" + id;
    }

    private static int count(List<Resource> list, Visibility v) {
        return (int) list.stream().filter(r -> r.visibility() == v).count();
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static String name(AwsCloudResource r) {
        return r.getName() == null || r.getName().isBlank() ? r.getResourceId() : r.getName();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    static Map<String, String> parseMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> raw = JSON.readValue(json, new TypeReference<Map<String, Object>>() { });
            Map<String, String> out = new LinkedHashMap<>();
            raw.forEach((k, v) -> {
                if (v != null) {
                    out.put(k, String.valueOf(v));
                }
            });
            return out;
        } catch (Exception e) {
            return Map.of();
        }
    }
}
