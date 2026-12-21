package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.domain.AwsCloudResource;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpContainerRow;
import com.xammer.cloud.xampulse.dto.XpHealth;
import com.xammer.cloud.xampulse.dto.XpHostRow;
import com.xammer.cloud.xampulse.dto.XpInfrastructure;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Category;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Resource;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Visibility;
import com.xammer.cloud.xampulse.service.query.InfrastructureService.Inputs;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Infrastructure visibility: every resource gets a visibility from evidence, health only from measured telemetry,
 * coverage per category with its own denominator, and only relationships the inventory or an agent supports.
 */
class InfrastructureServiceTest {

    private static final long ACC = 129L;
    private static final Instant NOW = Instant.parse("2026-11-24T10:00:00Z");

    private static AwsCloudResource inv(String displayType, String id, String name, String state, String details, String tags) {
        AwsCloudResource r = new AwsCloudResource();
        r.setCloudAccountId(ACC);
        r.setDisplayType(displayType);
        r.setResourceId(id);
        r.setName(name);
        r.setRegion("ap-south-1");
        r.setState(state);
        r.setDetails(details);
        r.setTags(tags);
        r.setFirstSeenAt(NOW.minusSeconds(86_400));
        return r;
    }

    private static XpAgent agent(String instance, String state, Instant lastSeen) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(ACC);
        a.setInstanceId(instance);
        a.setRegion("ap-south-1");
        a.setState(state);
        a.setLastSeenAt(lastSeen);
        a.setCollectionLevel("T1");
        return a;
    }

    private static XpHostRow host(String instance, Instant lastSeen, Double cpu, String agentStatus) {
        return new XpHostRow(ACC, instance, instance, "ap-south-1", "linux", "m7i.large", "running", XpHealth.WARN, 70, "CPU at 83%",
                cpu, 68.0, 64.0, null, null, 3.5, List.of(), lastSeen, agentStatus, "T1", Map.of());
    }

    private static XpContainerRow container(String instance, String name, String image) {
        return new XpContainerRow(ACC, instance, name + "-0123456789abcdef", name, image, 1.5, 1e8, 8e9, 0L, NOW.minusSeconds(30), true, 0L);
    }

    private static XpInfrastructure run(List<AwsCloudResource> inv, List<XpAgent> agents, List<XpHostRow> hosts,
                                        List<XpContainerRow> containers, List<InfrastructureService.Listening> listening) {
        return InfrastructureService.build(new InfrastructureService.Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(ACC, NOW.minusSeconds(600)),
                inv, agents, hosts, containers, listening));
    }

    private static Map<String, Resource> byId(XpInfrastructure x) {
        return x.resources().stream().collect(Collectors.toMap(Resource::resourceId, Function.identity()));
    }

    private static Category cat(XpInfrastructure x, String c) {
        return x.coverage().stream().filter(k -> k.category().equals(c)).findFirst().orElseThrow();
    }

    @Test
    void everyInstanceGetsItsVisibilityFromEvidenceAndOnlyMonitoredOnesCarryHealth() {
        String inVpc = "{\"Type\":\"m7i.large\",\"VPC ID\":\"vpc-1\",\"Subnet ID\":\"subnet-1\",\"Private IP\":\"10.30.21.26\"}";
        List<AwsCloudResource> inv = new ArrayList<>(List.of(
                inv("EC2 Instance", "i-mon", "web-01", "running", inVpc, "{\"aws:autoscaling:groupName\":\"web-asg\"}"),
                inv("EC2 Instance", "i-disc", "db-01", "running", inVpc, null),
                inv("EC2 Instance", "i-stop", "batch-01", "stopped", inVpc, null),
                inv("EC2 Instance", "i-stale", "api-01", "running", inVpc, null),
                inv("EC2 Instance", "i-pend", "new-01", "running", inVpc, null),
                inv("EC2 Instance", "i-gone", "old-01", "terminated", inVpc, null),
                inv("EC2 Instance", "i-unk", "odd-01", null, "{}", null),
                inv("SSM Managed Instance", "i-disc", "i-disc", "Online", "{}", null)));
        List<XpAgent> agents = List.of(agent("i-mon", "ACTIVE", NOW.minusSeconds(20)), agent("i-stop", "ACTIVE", NOW.minusSeconds(7200)),
                agent("i-stale", "ACTIVE", NOW.minusSeconds(3600)), agent("i-pend", "PENDING", null));
        List<XpHostRow> hosts = List.of(host("i-mon", NOW.minusSeconds(20), 83.0, "ACTIVE"), host("i-stale", NOW.minusSeconds(3600), null, "STALE"));
        XpInfrastructure x = run(inv, agents, hosts, List.of(), List.of());
        Map<String, Resource> r = byId(x);

        assertEquals(Visibility.MONITORED, r.get("i-mon").visibility());
        assertEquals("CONNECTED", r.get("i-mon").agentStatus());
        assertEquals(XpHealth.WARN, r.get("i-mon").health());
        assertEquals(83.0, r.get("i-mon").cpuPct());
        assertEquals("web-asg", r.get("i-mon").tags().get("aws:autoscaling:groupName"));
        assertEquals("m7i.large", r.get("i-mon").instanceType());

        Resource disc = r.get("i-disc");
        assertEquals(Visibility.DISCOVERED, disc.visibility());
        assertEquals("NOT_INSTALLED", disc.agentStatus());
        assertNull(disc.health(), "a discovered instance has no health, never Healthy");
        assertNull(disc.cpuPct(), "missing CPU is absent, never 0%");
        assertNull(disc.memPct());
        assertTrue(disc.missing().contains("Host metrics (CPU, memory, disk, network)"));
        assertEquals(Boolean.TRUE, disc.ssmOnline(), "Systems Manager is online: deep monitoring can be enabled");

        assertEquals(Visibility.OFFLINE, r.get("i-stop").visibility(), "AWS says stopped: reliable evidence of offline");
        assertEquals(Visibility.STALE, r.get("i-stale").visibility());
        assertNull(r.get("i-stale").health());
        assertEquals(Visibility.DISCOVERED, r.get("i-pend").visibility(), "monitored only after valid telemetry arrives");
        assertEquals("PENDING", r.get("i-pend").agentStatus());
        assertEquals(Visibility.UNKNOWN, r.get("i-unk").visibility());
        assertFalse(r.containsKey("i-gone"), "terminated instances are not infrastructure any more");

        Category ec2 = cat(x, "EC2");
        assertEquals(6, ec2.total());
        assertEquals(1, ec2.monitored());
        assertEquals(16.7, ec2.coveragePct(), "1 of 6 discovered EC2 instances");
        assertEquals(4, ec2.running());
        assertEquals(25.0, ec2.runningCoveragePct(), "1 of the 4 running instances");
        assertEquals(new XpInfrastructure.Agents(1, 2, 1, 0), x.agents(), "reporting, stale (the stopped one too), pending, removed");
    }

    @Test
    void relationshipsComeOnlyFromInventoryMetadataOrTheAgentAndNeverPointNowhere() {
        List<AwsCloudResource> inv = List.of(
                inv("VPC", "vpc-1", "main", "available", "{}", null),
                inv("EC2 Instance", "i-mon", "web-01", "running", "{\"VPC ID\":\"vpc-1\",\"Subnet ID\":\"subnet-missing\"}", null),
                inv("EC2 Instance", "i-other", "x", "running", "{\"VPC ID\":\"vpc-not-in-inventory\"}", null),
                inv("EBS Volume", "vol-1", "vol-1", "in-use", "{\"Attached to\":\"i-mon\",\"Size\":\"50 GiB\"}", null),
                inv("RDS Instance", "db-1", "orders", "available", "{\"VPC ID\":\"vpc-1\",\"Engine\":\"mysql\"}", null));
        XpInfrastructure x = run(inv, List.of(agent("i-mon", "ACTIVE", NOW)), List.of(host("i-mon", NOW.minusSeconds(10), 20.0, "ACTIVE")),
                List.of(container("i-mon", "redis-uat", "redis:7-alpine"), container("i-mon", "billops", "ghcr.io/xamops/billops:latest")),
                List.of(new InfrastructureService.Listening(ACC, "i-mon", 6379, "all"), new InfrastructureService.Listening(ACC, "i-mon", 5432, "loopback"),
                        new InfrastructureService.Listening(ACC, "i-mon", 8080, "all")));
        List<String> rel = x.relations().stream().map(r -> r.from().replace(ACC + ":", "") + " -" + r.kind() + "-> " + r.to().replace(ACC + ":", "")
                + " [" + r.source() + "]").toList();
        assertTrue(rel.contains("VPC:vpc-1 -contains-> EC2_INSTANCE:i-mon [AWS_METADATA]"), String.valueOf(rel));
        assertTrue(rel.contains("VPC:vpc-1 -contains-> RDS_INSTANCE:db-1 [AWS_METADATA]"));
        assertTrue(rel.contains("EC2_INSTANCE:i-mon -attached volume-> EBS_VOLUME:vol-1 [AWS_METADATA]"));
        assertTrue(rel.stream().noneMatch(s -> s.contains("vpc-not-in-inventory") || s.contains("subnet-missing")), "no edge to a node that does not exist");
        assertTrue(rel.contains("EC2_INSTANCE:i-mon -runs container-> CONTAINER:i-mon/redis-uat [AGENT]"));
        assertTrue(rel.stream().anyMatch(s -> s.startsWith("CONTAINER:i-mon/redis-uat -runs-> SERVICE:") && s.contains("redis")), String.valueOf(rel));
        assertTrue(rel.stream().anyMatch(s -> s.contains("-listens on 5432-> SERVICE:")), "PostgreSQL from its socket");
        assertTrue(rel.stream().noneMatch(s -> s.contains("listens on 6379")), "Redis is already explained by its container");
        assertTrue(rel.stream().noneMatch(s -> s.contains("8080")), "an unknown port is not guessed into a service");

        Map<String, Resource> r = byId(x);
        Resource rds = r.get("db-1");
        assertEquals(Visibility.DISCOVERED, rds.visibility());
        assertNull(rds.health());
        assertTrue(rds.missing().get(0).startsWith("Database metrics"), rds.missing().toString());
        assertEquals("mysql", rds.details().get("Engine"));
        Category dbs = cat(x, "DATABASES");
        assertEquals(1, dbs.total());
        assertNull(dbs.coveragePct(), "no coverage percentage where XamPulse cannot monitor the category");
        assertEquals(2, cat(x, "CONTAINERS").monitored());
        assertEquals(2, cat(x, "SERVICES").total(), "Redis from its container, PostgreSQL from its socket");
        assertEquals(2, cat(x, "EC2").total(), "the two instances only: containers and services never enter the EC2 denominator");
        assertFalse(x.observation().available(), "no connection data yet: dependencies are not shown as none");
    }

    @Test
    void freshTelemetryMeansMonitoredEvenWhenTheAgentsCheckInIsLateAndThatIsSaid() {
        // A laptop backend slept overnight: telemetry resumed at once, the agent's heartbeat a few minutes later.
        XpInfrastructure x = run(List.of(inv("EC2 Instance", "i-late", "uat-app", "running", "{}", null)),
                List.of(agent("i-late", "ACTIVE", NOW.minusSeconds(12 * 3600))),
                List.of(host("i-late", NOW.minusSeconds(20), 80.0, "STALE")), List.of(), List.of());
        Resource r = byId(x).get("i-late");
        assertEquals(Visibility.MONITORED, r.visibility());
        assertEquals("CHECK_IN_LATE", r.agentStatus());
        assertTrue(r.why().contains("checked in"), r.why());
        assertEquals(80.0, r.cpuPct());
        assertEquals(1, x.agents().reporting());
    }

    @Test
    void anAgentHostMissingFromTheInventoryStillAppearsAndARemovedAgentIsNotMonitored() {
        XpInfrastructure x = run(List.of(inv("EC2 Instance", "i-rev", "r", "running", "{}", null)),
                List.of(agent("i-new", "ACTIVE", NOW), agent("i-rev", "REVOKED", NOW.minusSeconds(86_400))),
                List.of(host("i-new", NOW.minusSeconds(15), 10.0, "ACTIVE")), List.of(), List.of());
        Map<String, Resource> r = byId(x);
        assertEquals(Visibility.MONITORED, r.get("i-new").visibility());
        assertEquals("AGENT", r.get("i-new").source());
        assertEquals(Visibility.DISCOVERED, r.get("i-rev").visibility());
        assertEquals("REMOVED", r.get("i-rev").agentStatus());
    }

    private static InfrastructureService.ProcessSample proc(String instance, String metric, String pid, String name, double v, Instant t) {
        return new InfrastructureService.ProcessSample(ACC, instance, metric, pid, name, "app", v, t.getEpochSecond());
    }

    @Test
    void processesComeFromEachHostsLatestScrapeGroupedByNameAndOnlyOnMonitoredHosts() {
        Instant last = NOW.minusSeconds(40);
        Instant earlier = NOW.minusSeconds(100);
        List<InfrastructureService.ProcessSample> procs = List.of(
                // two java pids: 0.30 + 0.10 of the host's CPU, 20% + 5% of its memory
                proc("i-mon", "process.cpu.utilization", "101", "java", 0.30, last),
                proc("i-mon", "process.cpu.utilization", "102", "java", 0.10, last),
                proc("i-mon", "process.memory.utilization", "101", "java", 20.0, last),
                proc("i-mon", "process.memory.utilization", "102", "java", 5.0, last),
                proc("i-mon", "process.cpu.utilization", "200", "nginx", 0.02, last),
                // ended before the latest scrape: not running now
                proc("i-mon", "process.cpu.utilization", "300", "cron-job", 0.50, earlier),
                // memory only (its CPU was under the T1 filter)
                proc("i-mon", "process.memory.utilization", "400", "redis-server", 3.0, last),
                // a host that stopped reporting shows no processes, not old ones
                proc("i-stale", "process.cpu.utilization", "1", "java", 0.9, NOW.minusSeconds(600)));
        Inputs in = new Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(), List.of(inv("EC2 Instance", "i-mon", "web-01", "running", "{}", null),
                inv("EC2 Instance", "i-stale", "api-01", "running", "{}", null)),
                List.of(agent("i-mon", "ACTIVE", NOW), agent("i-stale", "ACTIVE", NOW.minusSeconds(3600))),
                List.of(host("i-mon", NOW.minusSeconds(20), 50.0, "ACTIVE"), host("i-stale", NOW.minusSeconds(3600), null, "STALE")),
                List.of(), List.of(), Map.of(ACC + "/i-mon", "ap-south-1b"), procs, List.of());
        XpInfrastructure x = InfrastructureService.build(in);

        assertEquals(List.of("java", "nginx", "redis-server"), x.processes().stream().map(XpInfrastructure.Process::name).toList(),
                "busiest first; the ended cron job and the stale host's java are not shown");
        XpInfrastructure.Process java = x.processes().get(0);
        assertEquals(2, java.count());
        assertEquals(40.0, java.cpuPct());
        assertEquals(25.0, java.memPct());
        assertEquals(ACC + ":EC2_INSTANCE:i-mon", java.hostKey());
        assertNull(x.processes().get(2).cpuPct(), "CPU not reported is absent, never 0%");
        assertEquals(3.0, x.processes().get(2).memPct());
        assertEquals("ap-south-1b", byId(x).get("i-mon").availabilityZone());
        assertNull(byId(x).get("i-stale").availabilityZone(), "a zone the lookup did not return is not known");
    }

    @Test
    void processesOfTheSameNameInDifferentContainersAreDifferentGroups() {
        String svc = "bbbfbd3ba3e42bd960461e72b8306746f39b0bd17b25b311422ea062ad527a19";
        String billops = "b556090e73f882c92761cbf5f2dd3786900e6001167eb060c8861f0cce352afc";
        Instant t = NOW.minusSeconds(40);
        List<InfrastructureService.ProcessSample> procs = List.of(
                new InfrastructureService.ProcessSample(ACC, "i-mon", "process.cpu.utilization", "11", "java", "root", 0.41, t.getEpochSecond(), "0::/system.slice/docker-" + svc + ".scope"),
                new InfrastructureService.ProcessSample(ACC, "i-mon", "process.cpu.utilization", "12", "java", "root", 0.02, t.getEpochSecond(), "0::/system.slice/docker-" + billops + ".scope"),
                new InfrastructureService.ProcessSample(ACC, "i-mon", "process.cpu.utilization", "13", "upwind-agent", "root", 0.11, t.getEpochSecond(), "0::/system.slice/upwind-agent.service"));
        List<XpContainerRow> containers = List.of(new XpContainerRow(ACC, "i-mon", svc, "xamops-service", "img", 1.0, 1e8, 8e9, 0L, NOW.minusSeconds(30), true, 0L),
                new XpContainerRow(ACC, "i-mon", billops, "billops-service", "img", 1.0, 1e8, 8e9, 0L, NOW.minusSeconds(30), true, 0L));
        Inputs in = new Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(), List.of(inv("EC2 Instance", "i-mon", "uat-app", "running", "{}", null)),
                List.of(agent("i-mon", "ACTIVE", NOW)), List.of(host("i-mon", NOW.minusSeconds(20), 80.0, "ACTIVE")), containers, List.of(),
                Map.of(), procs, List.of());
        List<String> got = InfrastructureService.build(in).processes().stream()
                .map(p -> p.name() + "|" + p.container() + "|" + p.unit() + "|" + p.cpuPct()).toList();
        assertEquals(List.of("java|xamops-service|null|41.0", "upwind-agent|null|upwind-agent.service|11.0", "java|billops-service|null|2.0"), got);
    }

    @Test
    void openIncidentsAttachToTheInstancesTheyNameAndOthersAreLeftOut() {
        com.xammer.cloud.xampulse.dto.XpIncident inc = new com.xammer.cloud.xampulse.dto.XpIncident(7L, ACC, "Memory above 90%", "HIGH", "OPEN",
                NOW.minusSeconds(300), null, null, List.of(2L), List.of("i-mon", "i-not-here"), "", List.of());
        Inputs in = new Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(), List.of(inv("EC2 Instance", "i-mon", "web-01", "running", "{}", null)),
                List.of(), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of(inc));
        XpInfrastructure x = InfrastructureService.build(in);
        assertEquals(1, x.problems().size(), String.valueOf(x.problems()));
        assertEquals(new XpInfrastructure.Problem(ACC + ":EC2_INSTANCE:i-mon", 7L, "Memory above 90%", "HIGH", "OPEN", NOW.minusSeconds(300)), x.problems().get(0));
    }

    private static ObservedConnections.Sample conn(String instance, String dir, String process, String peer, int port, String peerProcess,
                                                   int count, Instant lastSeen) {
        return new ObservedConnections.Sample(ACC, instance, dir, process, peer, port, peerProcess, count, lastSeen);
    }

    @Test
    void connectionsNameTheirPeerFromTheInventoryAndInterfacesAndAreKeptOncePerFlow() {
        List<AwsCloudResource> inv = List.of(
                inv("VPC", "vpc-1", "main", "available", "{}", null),
                inv("EC2 Instance", "i-web", "web-01", "running", "{\"VPC ID\":\"vpc-1\",\"Private IP\":\"10.0.1.5\"}", null),
                inv("EC2 Instance", "i-api", "api-01", "running", "{\"VPC ID\":\"vpc-1\",\"Private IP\":\"10.0.1.6\"}", null),
                inv("EC2 Instance", "i-db", "legacy-db", "running", "{\"VPC ID\":\"vpc-1\",\"Private IP\":\"10.0.1.7\"}", null),
                inv("RDS Instance", "orders", "orders", "available", "{\"VPC ID\":\"vpc-1\",\"Engine\":\"postgres\"}", null),
                inv("Load Balancer", "b014d8e07a79aa45", "prod-alb", "active", "{}", null),
                inv("Network Interface", "eni-rds", "eni-rds", "in-use", "{\"Type\":\"interface\",\"VPC ID\":\"vpc-1\",\"Private IP\":\"10.0.1.50\"}", null),
                inv("Network Interface", "eni-alb", "eni-alb", "in-use", "{\"Type\":\"interface\",\"VPC ID\":\"vpc-1\",\"Private IP\":\"10.0.1.60\"}", null),
                inv("Network Interface", "eni-nat", "eni-nat", "in-use", "{\"Type\":\"nat_gateway\",\"VPC ID\":\"vpc-1\",\"Private IP\":\"10.0.1.70\"}", null));
        Instant live = NOW.minusSeconds(60);
        List<ObservedConnections.Sample> samples = List.of(
                conn("i-web", "out", "java", "10.0.1.50", 5432, "", 3, live),
                conn("i-web", "out", "java", "10.0.1.6", 8080, "", 2, live),
                conn("i-api", "in", "java", "10.0.1.5", 8080, "", 2, live), // the same flow, seen from the server
                conn("i-api", "in", "java", "10.0.1.60", 8080, "", 5, live),
                conn("i-web", "out", "curl", "public", 443, "", 1, live),
                conn("i-web", "out", "java", "local", 6379, "redis-server", 4, live),
                conn("i-web", "out", "java", "10.9.9.9", 22, "", 1, NOW.minusSeconds(5 * 3600)),
                conn("i-web", "out", "java", "10.0.1.7", 9000, "", 1, live),
                conn("i-api", "out", "java", "10.0.1.70", 443, "", 6, live),
                conn("i-web", "out", "java", "10.0.1.99", 1, "", 1, NOW.minusSeconds(80 * 3600))); // older than 72 hours
        Map<String, com.xammer.cloud.xampulse.service.aws.Ec2FactsService.EniOwner> enis = Map.of(
                ACC + "/10.0.1.50", new com.xammer.cloud.xampulse.service.aws.Ec2FactsService.EniOwner("10.0.1.50", "RDSNetworkInterface", "interface", "vpc-1", null),
                ACC + "/10.0.1.60", new com.xammer.cloud.xampulse.service.aws.Ec2FactsService.EniOwner("10.0.1.60", "ELB app/prod-alb/b014d8e07a79aa45", "interface", "vpc-1", null));
        Inputs in = new Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(), inv,
                List.of(agent("i-web", "ACTIVE", NOW), agent("i-api", "ACTIVE", NOW)),
                List.of(host("i-web", NOW.minusSeconds(20), 30.0, "ACTIVE"), host("i-api", NOW.minusSeconds(20), 40.0, "ACTIVE")),
                List.of(), List.of(), Map.of(), List.of(), List.of(), samples, enis);

        Map<String, Set<String>> lookUp = ObservedConnections.toLookUp(samples, ObservedConnections.inventoryIndex(inv),
                Map.of(ACC + "/i-web", "ap-south-1", ACC + "/i-api", "ap-south-1"));
        assertEquals(Map.of(ACC + "|ap-south-1", new java.util.TreeSet<>(List.of("10.0.1.50", "10.0.1.60", "10.0.1.70", "10.0.1.99", "10.9.9.9"))), lookUp,
                "only addresses the inventory names no resource for are looked up; instances are known by their private IP");

        XpInfrastructure x = InfrastructureService.build(in);
        String web = ACC + ":EC2_INSTANCE:i-web";
        String api = ACC + ":EC2_INSTANCE:i-api";
        List<String> got = x.connections().stream().map(c -> (c.clientProcess() == null ? "" : c.clientProcess() + "@") + c.clientLabel()
                + " -> " + (c.serverProcess() == null ? "" : c.serverProcess() + "@") + c.serverLabel() + ":" + c.port() + " x" + c.count()
                + (c.active() ? "" : " idle")).toList();
        assertEquals(List.of(
                "java@web-01 -> orders:5432 x3",
                "java@web-01 -> java@api-01:8080 x2",            // one entry for the flow both agents saw, with both processes
                "prod-alb -> java@api-01:8080 x5",               // the load balancer, named from its interface's description
                "curl@web-01 -> Internet:443 x1",
                "java@web-01 -> redis-server@web-01:6379 x4",
                "java@web-01 -> 10.9.9.9:22 x1 idle",            // nothing names it: the address, as an observed peer
                "java@web-01 -> legacy-db:9000 x1",
                "java@api-01 -> NAT gateway 10.0.1.70:443 x6"), got);
        assertTrue(x.connections().get(1).evidence().contains("sees it too"), x.connections().get(1).evidence());
        assertEquals(web, x.connections().get(4).serverKey(), "a process on the same host");

        Map<String, Resource> r = byId(x);
        assertEquals(Visibility.OBSERVED, r.get("orders").visibility(), "a database monitored hosts talk to is observed");
        assertTrue(r.get("orders").why().startsWith("Seen as a dependency: java on web-01 connects to it on port 5432"), r.get("orders").why());
        assertNull(r.get("orders").health(), "observed is not monitored: still no health");
        assertEquals(Visibility.OBSERVED, r.get("b014d8e07a79aa45").visibility());
        assertEquals(Visibility.DISCOVERED, r.get("i-db").visibility(), "an instance without an agent still needs one");
        Resource peer = r.get("10.9.9.9");
        assertEquals(Visibility.OBSERVED, peer.visibility());
        assertEquals(XpInfrastructure.Entity.DEPENDENCY, peer.entity());
        assertNull(r.get("10.0.1.99"), "a connection older than 72 hours is gone");

        List<String> rel = x.relations().stream().filter(e -> e.source().equals("OBSERVED_TRAFFIC"))
                .map(e -> e.from().replace(ACC + ":", "") + " -" + e.kind() + "-> " + e.to().replace(ACC + ":", "")).toList();
        assertTrue(rel.contains("EC2_INSTANCE:i-web -connects to :5432-> RDS_INSTANCE:orders"), String.valueOf(rel));
        assertTrue(rel.contains("LOAD_BALANCER:b014d8e07a79aa45 -connects to :8080-> EC2_INSTANCE:i-api"));
        assertEquals(1, rel.stream().filter(e -> e.equals("EC2_INSTANCE:i-web -connects to :8080-> EC2_INSTANCE:i-api")).count(), "no duplicate");
        assertTrue(rel.stream().noneMatch(e -> e.contains("i-web -connects to :6379-> EC2_INSTANCE:i-web")), "no relation from a host to itself");
        assertTrue(x.observation().available());
        assertEquals(1, cat(x, "DATABASES").observed());
        assertEquals(api, x.connections().get(2).serverKey());
    }

    @Test
    void aFlowBothAgentsSeeStillMergesWhenTheServerCannotNameItsProcess() {
        // Seen on UAT: a server's agent reported a connection without the process holding the socket (one in a
        // container it cannot look into), and merging it with the client's report failed the whole infrastructure view.
        List<AwsCloudResource> inv = List.of(
                inv("EC2 Instance", "i-web", "web-01", "running", "{\"Private IP\":\"10.0.1.5\"}", null),
                inv("EC2 Instance", "i-api", "api-01", "running", "{\"Private IP\":\"10.0.1.6\"}", null));
        Instant live = NOW.minusSeconds(60);
        List<ObservedConnections.Sample> samples = List.of(
                conn("i-web", "out", "java", "10.0.1.6", 6379, "", 2, live),
                conn("i-api", "in", "", "10.0.1.5", 6379, "", 2, live),      // the same flow; the server names no process
                conn("i-web", "out", "java", "10.0.1.6", 8080, "", 3, live),
                conn("i-api", "in", "", "10.0.1.5", 8080, "", 1, live),      // one report without a process...
                conn("i-api", "in", "nginx", "10.0.1.5", 8080, "", 2, live)); // ...and one with: the name is used
        Inputs in = new Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(), inv,
                List.of(agent("i-web", "ACTIVE", NOW), agent("i-api", "ACTIVE", NOW)),
                List.of(host("i-web", NOW.minusSeconds(20), 30.0, "ACTIVE"), host("i-api", NOW.minusSeconds(20), 40.0, "ACTIVE")),
                List.of(), List.of(), Map.of(), List.of(), List.of(), samples, Map.of());

        XpInfrastructure x = InfrastructureService.build(in);

        List<String> got = x.connections().stream().map(c -> (c.clientProcess() == null ? "" : c.clientProcess() + "@") + c.clientLabel()
                + " -> " + (c.serverProcess() == null ? "" : c.serverProcess() + "@") + c.serverLabel() + ":" + c.port() + " x" + c.count()).toList();
        assertEquals(List.of("java@web-01 -> api-01:6379 x2", "java@web-01 -> nginx@api-01:8080 x3"), got, "one entry per flow, as when the server names its process");
        assertTrue(x.connections().get(0).evidence().contains("sees it too"), x.connections().get(0).evidence());
    }

    @Test
    void containersOnOneHostAreNamedAtBothEndsAndEachFlowIsKept() {
        // UAT: containers reach PostgreSQL on the host; one is read from its own side, one only from the host's side.
        Instant live = NOW.minusSeconds(30);
        List<ObservedConnections.Sample> samples = List.of(
                new ObservedConnections.Sample(ACC, "i-uat", "out", "node", "local", 5432, "postgres", 3, live, "billops", ""),
                new ObservedConnections.Sample(ACC, "i-uat", "in", "postgres", "local", 5432, "", 2, live, "", "redis"));
        Inputs in = new Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(), List.of(inv("EC2 Instance", "i-uat", "uat-app", "running", "{}", null)),
                List.of(agent("i-uat", "ACTIVE", NOW)), List.of(host("i-uat", NOW.minusSeconds(20), 50.0, "ACTIVE")),
                List.of(), List.of(), Map.of(), List.of(), List.of(), samples, Map.of());
        XpInfrastructure x = InfrastructureService.build(in);
        List<String> got = x.connections().stream().map(c -> c.clientContainer() + "/" + c.clientProcess() + " -> " + c.serverContainer() + "/"
                + c.serverProcess() + ":" + c.port() + " x" + c.count()).toList();
        assertEquals(List.of("billops/node -> null/postgres:5432 x3", "redis/null -> null/postgres:5432 x2"), got,
                "two flows to the same port on the same host are two entries, never merged into one");
        assertTrue(x.connections().get(0).evidence().contains("node in container billops on uat-app"), x.connections().get(0).evidence());
        assertTrue(x.connections().get(1).evidence().contains("container redis on uat-app"), x.connections().get(1).evidence());
        assertTrue(x.relations().stream().noneMatch(r -> r.source().equals("OBSERVED_TRAFFIC")), "no relation from a host to itself");
    }

    @Test
    void aHostOrContainerPageListsWhatItTalksToAndWhatCallsItOnceEach() {
        List<AwsCloudResource> inv = List.of(
                inv("EC2 Instance", "i-web", "web-01", "running", "{\"Private IP\":\"10.0.1.5\"}", null),
                inv("EC2 Instance", "i-api", "api-01", "running", "{\"Private IP\":\"10.0.1.6\"}", null),
                inv("EC2 Instance", "i-quiet", "quiet-01", "running", "{\"Private IP\":\"10.0.1.8\"}", null));
        Instant live = NOW.minusSeconds(60);
        List<ObservedConnections.Sample> samples = List.of(
                new ObservedConnections.Sample(ACC, "i-web", "out", "java", "10.0.1.6", 8080, "", 2, live, "shop", ""),
                new ObservedConnections.Sample(ACC, "i-api", "in", "java", "10.0.1.5", 8080, "", 2, live, "api", ""), // same flow
                new ObservedConnections.Sample(ACC, "i-web", "out", "java", "local", 6379, "redis-server", 4, live, "shop", "cache"),
                new ObservedConnections.Sample(ACC, "i-web", "in", "nginx", "public", 443, "", 5, NOW.minusSeconds(3600), "edge", ""));
        Inputs in = new Inputs(NOW, Map.of(ACC, "605134457560"), Map.of(), inv,
                List.of(agent("i-web", "ACTIVE", NOW), agent("i-api", "ACTIVE", NOW), agent("i-quiet", "ACTIVE", NOW)),
                List.of(host("i-web", NOW.minusSeconds(20), 30.0, "ACTIVE"), host("i-api", NOW.minusSeconds(20), 40.0, "ACTIVE"),
                        host("i-quiet", NOW.minusSeconds(20), 5.0, "ACTIVE")),
                List.of(), List.of(), Map.of(), List.of(), List.of(), samples, Map.of());
        XpInfrastructure built = InfrastructureService.build(in);
        Function<List<com.xammer.cloud.xampulse.dto.XpConnections.Link>, List<String>> show = links -> links.stream()
                .map(l -> (l.container() == null ? "" : l.container() + "/") + l.process() + " ~ " + (l.peerContainer() == null ? "" : l.peerContainer() + "/")
                        + l.peerProcess() + "@" + l.peerLabel() + ":" + l.port() + " x" + l.count() + (l.sameHost() ? " same-host" : "") + (l.active() ? "" : " idle"))
                .toList();

        com.xammer.cloud.xampulse.dto.XpConnections web = InfrastructureService.connectionsOf(in, built, ACC, "i-web", null);
        assertTrue(web.reported());
        assertEquals(List.of("shop/java ~ cache/redis-server@web-01:6379 x4 same-host", "shop/java ~ api/java@api-01:8080 x2"), show.apply(web.talksTo()),
                "busiest first; the flow to the other host carries the process and container its own agent saw");
        assertEquals(List.of("edge/nginx ~ null@Internet:443 x5 idle"), show.apply(web.calledBy()),
                "a process-to-process flow on the host is listed once, under talks to");
        com.xammer.cloud.xampulse.dto.XpConnections.Link toApi = web.talksTo().get(1);
        assertEquals("EC2_INSTANCE", toApi.peerType());
        assertEquals("i-api", toApi.peerResourceId(), "an instance at the other end links to its host page");
        assertEquals(ACC, toApi.peerAccountId());

        com.xammer.cloud.xampulse.dto.XpConnections shop = InfrastructureService.connectionsOf(in, built, ACC, "i-web", "shop");
        assertEquals(List.of("java ~ cache/redis-server@web-01:6379 x4 same-host", "java ~ api/java@api-01:8080 x2"), show.apply(shop.talksTo()),
                "a container's own name is not repeated on each row");
        assertEquals(List.of(), shop.calledBy());
        com.xammer.cloud.xampulse.dto.XpConnections cache = InfrastructureService.connectionsOf(in, built, ACC, "i-web", "cache");
        assertEquals(List.of(), cache.talksTo());
        assertEquals(List.of("redis-server ~ shop/java@web-01:6379 x4 same-host"), show.apply(cache.calledBy()),
                "another container on the same host calls it");
        com.xammer.cloud.xampulse.dto.XpConnections api = InfrastructureService.connectionsOf(in, built, ACC, "i-api", "api");
        assertEquals(List.of("java ~ shop/java@web-01:8080 x2"), show.apply(api.calledBy()), "called from another host, named from that host's report");

        com.xammer.cloud.xampulse.dto.XpConnections quiet = InfrastructureService.connectionsOf(in, built, ACC, "i-quiet", null);
        assertFalse(quiet.reported(), "nothing reported from this host: empty lists mean not measured, not no connections");
        assertEquals(List.of(), quiet.talksTo());
    }

    @Test
    void softwareIsRecognisedFromTheImageRepositoryNotFromLookalikes() {
        assertEquals("Redis", InfrastructureService.Software.fromImage("bitnami/redis:7.2").label());
        assertEquals("PostgreSQL", InfrastructureService.Software.fromImage("postgres@sha256:abc").label());
        assertEquals("nginx", InfrastructureService.Software.fromImage("nginx:latest").label());
        assertNull(InfrastructureService.Software.fromImage("oliver006/redis_exporter:v1"), "an exporter is not the database");
        assertNull(InfrastructureService.Software.fromImage("ghcr.io/xamops/billops:latest"));
        assertNull(InfrastructureService.Software.fromImage(null));
        assertEquals("MySQL", InfrastructureService.Software.fromPort(3306).label());
        assertNull(InfrastructureService.Software.fromPort(8080));
    }

    @Test
    void anAzureVmThatAzureReportsNotRunningIsOfflineInAzuresWords() {
        String off = "az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d";
        String on = "az-00000000-0000-0000-0000-000000000002";
        XpHostRow offRow = new XpHostRow(ACC, off, "xp-test-1", "centralindia", "linux", "Standard_B2s", "deallocated", XpHealth.NO_DATA,
                null, null, null, null, null, null, null, null, List.of(), NOW.minusSeconds(7200), "STALE", "T1", Map.of());
        XpHostRow onRow = new XpHostRow(ACC, on, "xp-test-2", "centralindia", "linux", "Standard_B2s", "running", XpHealth.OK, 95, null,
                12.0, 40.0, 30.0, null, null, 0.2, List.of(), NOW.minusSeconds(20), "ACTIVE", "T1", Map.of());
        XpAgent a1 = agent(off, "ACTIVE", NOW.minusSeconds(7200));
        XpAgent a2 = agent(on, "ACTIVE", NOW.minusSeconds(20));
        Map<String, Resource> r = byId(run(List.of(), List.of(a1, a2), List.of(offRow, onRow), List.of(), List.of()));

        Resource vm = r.get(off);
        assertEquals(Visibility.OFFLINE, vm.visibility(), "deallocated is Azure's stopped");
        assertEquals("Azure reports the VM deallocated.", vm.why());
        assertEquals("STALE", vm.agentStatus(), "its agent is waiting, not broken");
        assertTrue(vm.telemetry().contains("Azure VM details (size, power state, tags)"));
        assertFalse(vm.telemetry().stream().anyMatch(t -> t.startsWith("AWS")), "nothing about an Azure VM is said to come from AWS");
        assertEquals("xp-test-1", vm.name());
        assertEquals(Visibility.MONITORED, r.get(on).visibility());
        assertFalse(r.get(on).telemetry().stream().anyMatch(t -> t.startsWith("AWS")));
    }

    @Test
    void theHostRowIsNamedForTheHostsItCounts() {
        XpAgent vm = agent("az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d", "ACTIVE", NOW.minusSeconds(20));
        XpAgent ec2 = agent("i-mon", "ACTIVE", NOW.minusSeconds(20));
        assertEquals("Azure VMs", cat(run(List.of(), List.of(vm), List.of(), List.of(), List.of()), "EC2").label());
        assertEquals("EC2 instances", cat(run(List.of(), List.of(ec2), List.of(), List.of(), List.of()), "EC2").label());
        assertEquals("Servers (EC2 instances and Azure VMs)", cat(run(List.of(), List.of(vm, ec2), List.of(), List.of(), List.of()), "EC2").label());
        assertEquals("EC2 instances", cat(run(List.of(), List.of(), List.of(), List.of(), List.of()), "EC2").label(), "no hosts yet");
    }
}
