package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.domain.AwsCloudResource;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Connection;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Entity;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Relation;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Resource;
import com.xammer.cloud.xampulse.dto.XpInfrastructure.Visibility;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService.EniOwner;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Observed dependencies: the TCP connections agents report ({@code xp.net.connections}), with the other end named
 * from what XamOps already knows about the same account, in this order: the AWS inventory (an instance's private IP,
 * a network interface's attachment or type), then the network interface lookup (its description names the load
 * balancer, cache, database or Lambda function), then nothing: the bare address. Addresses are never matched across
 * accounts, so overlapping private ranges cannot mix tenants. Each connection is kept as client to server.
 */
final class ObservedConnections {

    static final String METRIC = "xp.net.connections";
    static final Duration ACTIVE = Duration.ofMinutes(15);
    static final Duration WINDOW = Duration.ofHours(72);

    private ObservedConnections() {}

    /** One xp.net.connections series: its labels, latest value, and when it was last seen. */
    record Sample(Long accountId, String instanceId, String direction, String process, String peer, int port, String peerProcess,
                  int count, Instant lastSeen, String container, String peerContainer) {
        /** Without containers (agents before 1.4.1, and tests). */
        Sample(Long accountId, String instanceId, String direction, String process, String peer, int port, String peerProcess,
               int count, Instant lastSeen) {
            this(accountId, instanceId, direction, process, peer, port, peerProcess, count, lastSeen, "", "");
        }
    }

    /** What a peer address is: a resource (key), or words for it when no resource matches. */
    record Peer(String key, String label) {}

    static final Map<String, String> ENI_TYPES = Map.of("nat_gateway", "NAT gateway", "vpc_endpoint", "VPC endpoint",
            "efs", "EFS file system", "network_load_balancer", "Network Load Balancer", "gateway_load_balancer", "Gateway Load Balancer",
            "ec2_instance_connect_endpoint", "EC2 Instance Connect endpoint", "lambda", "Lambda function");

    /** {@code accountId/ip} to what the inventory says owns it: instances, and network interfaces with their attachment. */
    static Map<String, Peer> inventoryIndex(List<AwsCloudResource> inventory) {
        Map<String, Peer> out = new HashMap<>();
        for (AwsCloudResource r : inventory) {
            Map<String, String> d = InfrastructureService.parseMap(r.getDetails());
            String ip = d.get("Private IP");
            if (ip == null || ip.isBlank()) {
                continue;
            }
            String k = r.getCloudAccountId() + "/" + ip.trim();
            if ("EC2 Instance".equals(r.getDisplayType())) {
                out.put(k, new Peer(InfrastructureService.key(r.getCloudAccountId(), "EC2_INSTANCE", r.getResourceId()), null));
            } else if ("Network Interface".equals(r.getDisplayType())) {
                String attached = d.get("Attached to");
                if (attached != null && attached.startsWith("i-")) {
                    out.putIfAbsent(k, new Peer(InfrastructureService.key(r.getCloudAccountId(), "EC2_INSTANCE", attached), null));
                } else {
                    out.putIfAbsent(k, new Peer(null, ENI_TYPES.get(String.valueOf(d.get("Type")))));
                }
            }
        }
        return out;
    }

    /** Peer addresses the inventory does not name a resource for, by {@code accountId|region} of the host that saw them. */
    static Map<String, Set<String>> toLookUp(List<Sample> samples, Map<String, Peer> index, Map<String, String> regionOfHost) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (Sample s : samples) {
            if (!isAddress(s.peer())) {
                continue;
            }
            Peer p = index.get(s.accountId() + "/" + s.peer());
            String region = regionOfHost.get(s.accountId() + "/" + s.instanceId());
            if ((p == null || p.key() == null) && region != null) {
                out.computeIfAbsent(s.accountId() + "|" + region, k -> new TreeSet<>()).add(s.peer());
            }
        }
        return out;
    }

    static boolean isAddress(String peer) {
        return peer != null && !peer.isBlank() && !"public".equals(peer) && !"local".equals(peer);
    }

    /**
     * Turns the samples into connections (client to server, one entry where both ends reported the same flow),
     * resource-level relations, an OBSERVED visibility for discovered resources something connects to, and an
     * "unknown peer" resource for each private address nothing names.
     */
    static List<Connection> apply(Instant now, List<Sample> samples, Map<String, Peer> index, Map<String, EniOwner> enis,
                                  Map<String, Resource> out, List<Relation> relations) {
        List<Reported> raw = new ArrayList<>();
        Map<String, List<String>> seenBy = new LinkedHashMap<>(); // resource key -> what connects to it, for its "why"
        for (Sample s : samples) {
            String hostKey = InfrastructureService.key(s.accountId(), "EC2_INSTANCE", s.instanceId());
            Resource host = out.get(hostKey);
            if (host == null || s.lastSeen() == null || s.lastSeen().isBefore(now.minus(WINDOW))) {
                continue;
            }
            boolean active = !s.lastSeen().isBefore(now.minus(ACTIVE));
            String process = blankToNull(s.process());
            String container = blankToNull(s.container());
            Peer peer;
            String peerProcess = null;
            String peerContainer = null;
            if ("local".equals(s.peer())) {
                peerProcess = blankToNull(s.peerProcess());
                peerContainer = blankToNull(s.peerContainer());
                peer = new Peer(hostKey, host.name()); // the process at the other end is serverProcess
            } else if ("public".equals(s.peer())) {
                peer = new Peer(null, "Internet");
            } else {
                peer = resolve(s.accountId(), s.peer(), host, index, enis, out);
            }
            boolean outbound = !"in".equals(s.direction());
            String who = describe(process, container, host.name());
            String other = "local".equals(s.peer()) ? describe(peerProcess, peerContainer, peer.label()) : peer.label();
            String evidence = "Seen by the agent on " + host.name() + ": " + (outbound
                    ? who + " has " + plural(s.count(), "connection") + " to " + other + " on port " + s.port()
                    : other + " has " + plural(s.count(), "connection") + " to " + who + " on port " + s.port())
                    + (active ? "." : ", last seen " + s.lastSeen() + ".");
            Connection c = outbound
                    ? new Connection(hostKey, process, container, host.name(), peer.key(), peerProcess, peerContainer, peer.label(), s.port(),
                            s.count(), s.lastSeen(), active, evidence)
                    : new Connection(peer.key(), peerProcess, peerContainer, peer.label(), hostKey, process, container, host.name(), s.port(),
                            s.count(), s.lastSeen(), active, evidence);
            raw.add(new Reported(c, outbound));
        }

        List<Connection> merged = merge(raw);
        for (Connection c : merged) {
            if (c.clientKey() != null && c.serverKey() != null && !c.clientKey().equals(c.serverKey())
                    && out.containsKey(c.clientKey()) && out.containsKey(c.serverKey())) {
                addRelation(relations, new Relation(c.clientKey(), c.serverKey(), "connects to :" + c.port(), "OBSERVED_TRAFFIC", c.evidence()));
            }
            if (c.serverKey() != null && !c.serverKey().equals(c.clientKey())) {
                seenBy.computeIfAbsent(c.serverKey(), x -> new ArrayList<>())
                        .add(describe(c.clientLabel(), c.clientProcess()) + " connects to it on port " + c.port());
            }
            if (c.clientKey() != null && !c.clientKey().equals(c.serverKey())) {
                seenBy.computeIfAbsent(c.clientKey(), x -> new ArrayList<>())
                        .add("it connects to " + describe(c.serverLabel(), c.serverProcess()) + " on port " + c.port());
            }
        }
        // A discovered managed resource (database, cache, load balancer...) that monitored hosts talk to is observed.
        // An instance without an agent stays discovered: it still needs an agent to be monitored.
        seenBy.forEach((k, what) -> {
            Resource r = out.get(k);
            if (r != null && !"EC2_INSTANCE".equals(r.resourceType()) && (r.visibility() == Visibility.DISCOVERED || r.visibility() == Visibility.UNKNOWN)) {
                List<String> telemetry = new ArrayList<>(r.telemetry());
                telemetry.add("Connections seen by agents");
                out.put(k, new Resource(r.key(), r.accountId(), r.awsAccountId(), r.resourceId(), r.name(), r.resourceType(), r.entity(),
                        r.region(), r.availabilityZone(), r.awsState(), Visibility.OBSERVED, r.agentStatus(), null, null, null, r.lastSeen(),
                        r.telemetryAvailable(), telemetry, r.missing(), "Seen as a dependency: " + String.join("; ", what.stream().distinct().limit(3).toList()) + ".",
                        r.discoveredAt(), r.parentKey(), r.instanceType(), r.vpcId(), r.tags(), r.details(), r.ssmOnline(), r.source()));
            }
        });
        return merged;
    }

    /** A connection and which side's agent reported it. */
    record Reported(Connection c, boolean byClient) {}

    /**
     * Where both ends are monitored, each agent reports the same flow (one as out, one as in). The client's report is
     * kept, and the server's process and container (one listens on a port) are copied onto it; the server's report is
     * dropped. A connection within one host is never merged: its agent already counted it once. A server agent that
     * could not name the process holding the socket (one in a container it cannot look into) adds no name.
     */
    static List<Connection> merge(List<Reported> raw) {
        Map<String, List<Reported>> groups = new LinkedHashMap<>();
        int i = 0;
        for (Reported r : raw) {
            Connection c = r.c();
            String g = c.clientKey() != null && c.clientKey().equals(c.serverKey()) ? "self#" + i
                    : (c.clientKey() == null ? "~" + c.clientLabel() : c.clientKey()) + "|" + (c.serverKey() == null ? "~" + c.serverLabel() : c.serverKey()) + "|" + c.port();
            groups.computeIfAbsent(g, k -> new ArrayList<>()).add(r);
            i++;
        }
        List<Connection> out = new ArrayList<>();
        groups.values().forEach(group -> {
            List<Connection> list = group.stream().map(Reported::c).toList();
            List<Connection> fromClient = group.stream().filter(Reported::byClient).map(Reported::c).toList();
            List<Connection> fromServer = group.stream().filter(r -> !r.byClient()).map(Reported::c).toList();
            if (fromClient.isEmpty() || fromServer.isEmpty() || list.get(0).clientKey() == null || list.get(0).serverKey() == null) {
                out.addAll(list);
                return;
            }
            TreeSet<String> serverProcs = new TreeSet<>(fromServer.stream().map(Connection::serverProcess).filter(java.util.Objects::nonNull).toList());
            TreeSet<String> serverContainers = new TreeSet<>(fromServer.stream().map(Connection::serverContainer).filter(java.util.Objects::nonNull).toList());
            boolean serverActive = fromServer.stream().anyMatch(Connection::active);
            for (Connection c : fromClient) {
                String sp = c.serverProcess() != null ? c.serverProcess() : serverProcs.size() == 1 ? serverProcs.first() : null;
                String sc = c.serverContainer() != null ? c.serverContainer() : serverContainers.size() == 1 ? serverContainers.first() : null;
                out.add(new Connection(c.clientKey(), c.clientProcess(), c.clientContainer(), c.clientLabel(), c.serverKey(), sp, sc, c.serverLabel(),
                        c.port(), c.count(), c.lastSeen(), c.active() || serverActive, c.evidence() + " The agent on " + c.serverLabel() + " sees it too."));
            }
        });
        return out;
    }

    private static Peer resolve(Long acct, String ip, Resource host, Map<String, Peer> index, Map<String, EniOwner> enis, Map<String, Resource> out) {
        Peer p = index.get(acct + "/" + ip);
        if (p != null && p.key() != null && out.containsKey(p.key())) {
            return new Peer(p.key(), out.get(p.key()).name());
        }
        EniOwner e = enis.get(acct + "/" + ip);
        if (e != null) {
            Peer q = fromInterface(acct, e, out);
            if (q != null) {
                return q;
            }
        }
        if (p != null && p.label() != null) {
            return new Peer(null, p.label() + " " + ip);
        }
        // Nothing names it: another account, a peered network, on-premises. Shown as itself, never guessed.
        String k = InfrastructureService.key(acct, "PEER", ip);
        out.putIfAbsent(k, new Resource(k, acct, host.awsAccountId(), ip, ip, "PEER", Entity.DEPENDENCY, host.region(), null, null,
                Visibility.OBSERVED, null, null, null, null, null, false, List.of("Connections seen by agents"),
                List.of("Everything else: XamPulse does not know what this address is"),
                "Seen as a peer of monitored hosts; the address is not in this account's AWS inventory or network interfaces"
                        + " (another account, a peered network or on-premises).",
                null, null, null, null, Map.of(), Map.of("Address", ip), null, "AGENT"));
        return new Peer(k, ip);
    }

    /** The resource a network interface's description names, or words for it. */
    static Peer fromInterface(Long acct, EniOwner e, Map<String, Resource> out) {
        if (e.instanceId() != null) {
            String k = InfrastructureService.key(acct, "EC2_INSTANCE", e.instanceId());
            return out.containsKey(k) ? new Peer(k, out.get(k).name()) : new Peer(null, "Instance " + e.instanceId());
        }
        String d = e.description() == null ? "" : e.description().trim();
        if (d.startsWith("ELB ")) { // ELB app/<name>/<id>, ELB net/..., ELB gwy/...
            String[] parts = d.substring(4).split("/");
            String name = parts.length > 1 ? parts[1] : d;
            String id = parts.length > 2 ? parts[2] : "";
            Resource lb = find(out, acct, "LOAD_BALANCER", r -> r.resourceId().equals(id) || r.name().equals(name));
            return lb != null ? new Peer(lb.key(), lb.name()) : new Peer(null, "Load balancer " + name);
        }
        if (d.equals("RDSNetworkInterface")) {
            List<Resource> dbs = out.values().stream().filter(r -> acct.equals(r.accountId()) && "RDS_INSTANCE".equals(r.resourceType())
                    && e.vpcId() != null && e.vpcId().equals(r.vpcId())).toList();
            return dbs.size() == 1 ? new Peer(dbs.get(0).key(), dbs.get(0).name())
                    : new Peer(null, dbs.isEmpty() ? "An RDS database" : "One of " + dbs.size() + " RDS databases in " + e.vpcId());
        }
        if (d.startsWith("ElastiCache ")) {
            String id = d.substring("ElastiCache ".length()).trim();
            Resource c = find(out, acct, "ELASTICACHE", r -> id.equalsIgnoreCase(r.resourceId()) || id.startsWith(r.resourceId() + "-"));
            return c != null ? new Peer(c.key(), c.name()) : new Peer(null, "ElastiCache " + id);
        }
        if (d.startsWith("AWS Lambda VPC ENI-")) {
            String rest = d.substring("AWS Lambda VPC ENI-".length());
            Resource f = find(out, acct, "LAMBDA_FUNCTION", r -> rest.startsWith(r.resourceId() + "-") || rest.equals(r.resourceId()));
            return f != null ? new Peer(f.key(), f.name()) : new Peer(null, "A Lambda function");
        }
        if (d.startsWith("Amazon EKS ")) {
            String cluster = d.substring("Amazon EKS ".length()).trim();
            Resource k = find(out, acct, "EKS_CLUSTER", r -> r.resourceId().equals(cluster));
            return k != null ? new Peer(k.key(), k.name()) : new Peer(null, "EKS cluster " + cluster);
        }
        if (d.startsWith("EFS mount target for ")) {
            return new Peer(null, "EFS " + d.substring("EFS mount target for ".length()).split(" ")[0]);
        }
        String type = ENI_TYPES.get(String.valueOf(e.interfaceType()));
        if (type != null) {
            return new Peer(null, type);
        }
        return d.isEmpty() ? null : new Peer(null, d);
    }

    private static Resource find(Map<String, Resource> out, Long acct, String type, java.util.function.Predicate<Resource> p) {
        return out.values().stream().filter(r -> acct.equals(r.accountId()) && type.equals(r.resourceType()) && p.test(r)).findFirst().orElse(null);
    }

    private static void addRelation(List<Relation> relations, Relation r) {
        if (relations.stream().noneMatch(x -> x.from().equals(r.from()) && x.to().equals(r.to()) && x.kind().equals(r.kind()))) {
            relations.add(r);
        }
    }

    private static String describe(String label, String process) {
        return process == null ? label : process + " on " + label;
    }

    /** "java in container billops on uat-app", leaving out what is not known. */
    private static String describe(String process, String container, String host) {
        return (process == null ? container == null ? "a process" : "container " + container : process + (container == null ? "" : " in container " + container))
                + " on " + host;
    }

    private static String plural(int n, String one) {
        return n + " " + one + (n == 1 ? "" : "s");
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
