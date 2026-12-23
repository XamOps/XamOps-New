package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpApm;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * APM reads: services (their requests and jobs), the map between them, one service's page and whole traces, from the
 * spans apps send through the XamPulse agent on their host (V013). Every number is measured; a latency with no calls
 * behind it is null. The service-to-service part of the map joins client spans to their server children, so on long
 * ranges it reads one trace in N (the same traces on both sides) and says so.
 */
@Service("xpApmQueryService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ApmQueryService {

    /** The join behind the map reads at most this many hours of spans in full; longer ranges are sampled by trace. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ApmQueryService.class);

    static final long MAP_FULL_HOURS = 6;
    /** What traced a service is read from its spans in the last hour of the range. */
    static final Duration SDK_WINDOW = Duration.ofHours(1);
    /** Remote hosts drawn one by one; the rest of the long tail becomes one node. */
    static final int MAX_REMOTE_HOSTS = 8;
    /** Loopback ports kept one by one per account: they are rows of one card, not cards. */
    static final int MAX_LOOPBACK_PORTS = 12;
    /** A trace opened without a time hint is looked for in the last week. */
    static final Duration TRACE_LOOKBACK = Duration.ofDays(7);
    /** Around a known time (a log line, a list row), a trace is looked for this far either side. */
    static final Duration TRACE_AROUND = Duration.ofHours(1);
    private static final int[] STEPS = {60, 120, 300, 600, 900, 1800, 3600, 10800, 21600, 43200, 86400};

    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private ContainerNameService containerNames;

    public ApmQueryService(QueryScopeFactory scopes, ClickHouseExecutor executor) {
        this.scopes = scopes;
        this.executor = executor;
    }

    @Autowired(required = false)
    public void setContainerNames(ContainerNameService containerNames) {
        this.containerNames = containerNames;
    }

    private PrivateAddressNames addressNames;
    private com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService changes;

    /** What changed where a service runs (deploys, restarts, reboots, agent updates): the markers on its charts. */
    @Autowired(required = false)
    public void setChanges(com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService changes) {
        this.changes = changes;
    }

    /** Names the account's own private addresses (a stopped server, a load balancer) that the tracer saw by number. */
    @Autowired(required = false)
    public void setAddressNames(PrivateAddressNames addressNames) {
        this.addressNames = addressNames;
    }

    /** Optional: the EC2 Name tag and the Azure VM name, for a host outside the hosts in view. Without them, its id. */
    private com.xammer.cloud.xampulse.service.insight.TopologyService topology;
    private com.xammer.cloud.xampulse.service.azure.AzureHostFacts azureFacts;

    @Autowired(required = false)
    public void setTopology(com.xammer.cloud.xampulse.service.insight.TopologyService topology) {
        this.topology = topology;
    }

    @Autowired(required = false)
    public void setAzureFacts(com.xammer.cloud.xampulse.service.azure.AzureHostFacts azureFacts) {
        this.azureFacts = azureFacts;
    }

    // ---- services and the map ----

    public XpApm.Overview overview(ClientUserDetails user, List<Long> accountIds, Instant from, Instant to) {
        return overview(user, accountIds, from, to, List.of());
    }

    /**
     * The services, the map and the calls between them, on some hosts only (none: every host). A call from a host in
     * view to a service on one that is not becomes a call out to that host, and a request from one that is not comes
     * in as an entry point named by its host: what the hosts in view did, and nothing else counted.
     */
    public XpApm.Overview overview(ClientUserDetails user, List<Long> accountIds, Instant from, Instant to, List<String> instanceIds) {
        QueryScope scope = scopes.build(user, accountIds, from, to, null, hosts(instanceIds), null, null);
        double minutes = Math.max(1.0, scope.rangeSeconds() / 60.0);
        List<XpApm.Service> services = new ArrayList<>();
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope, builder::apmServices)) {
            for (Map<String, Object> r : tr.rows()) {
                services.add(service(tr.tenantId(), r, minutes));
            }
        }
        // What traced each service (an OpenTelemetry SDK, or an eBPF tracer such as Beyla), from its latest spans.
        if (!services.isEmpty()) {
            Map<String, String[]> sdks = new HashMap<>();
            QueryScope recent = scope.withRange(scope.to().minus(SDK_WINDOW).isAfter(scope.from()) ? scope.to().minus(SDK_WINDOW) : scope.from(), scope.to());
            for (ClickHouseExecutor.TenantRows tr : executor.queryEach(recent, builder::apmServiceSdks)) {
                for (Map<String, Object> r : tr.rows()) {
                    sdks.put(tr.tenantId() + "|" + Rows.s(r, "service"), new String[] {Rows.s(r, "sdk"), Rows.s(r, "lang")});
                }
            }
            services.replaceAll(s -> {
                String[] k = sdks.getOrDefault(s.accountId() + "|" + s.service(), new String[] {"", ""});
                return new XpApm.Service(s.accountId(), s.service(), s.calls(), s.errors(), s.errorPct(), s.perMinute(), s.p50Ms(), s.p95Ms(),
                        s.p99Ms(), s.maxMs(), s.hosts(), s.lastSeen(), ApmPeers.isSystem(s.service()), emptyToNull(k[0]), emptyToNull(k[1]));
            });
        }
        services.sort(Comparator.comparing(XpApm.Service::system).thenComparing(Comparator.comparingLong(XpApm.Service::calls).reversed()));

        long hours = Math.max(1, Duration.between(scope.from(), scope.to()).toHours());
        int sample = (int) Math.min(1000, Math.max(1, (hours + MAP_FULL_HOURS - 1) / MAP_FULL_HOURS));
        Map<String, XpApm.MapNode> nodes = new LinkedHashMap<>();
        Map<String, XpApm.MapEdge> edges = new LinkedHashMap<>();
        Map<Long, Set<String>> known = new HashMap<>();
        Map<String, String> places = new HashMap<>(); // remote host or entry point -> where it is (see XpApm.MapNode)
        Map<String, Map<String, Agg>> grouped = new LinkedHashMap<>(); // grouped node -> what it stands for
        Instant callersSince = null;
        for (XpApm.Service s : services) {
            known.computeIfAbsent(s.accountId(), k -> new HashSet<>()).add(s.service());
            nodes.put(svcId(s.accountId(), s.service()), new XpApm.MapNode(svcId(s.accountId(), s.service()), s.service(), "SERVICE",
                    s.accountId(), s.service(), s.calls(), s.errors(), s.p95Ms(), s.system(), List.of()));
        }
        // Instrumented callees: a client span answered by another service's server span.
        Set<String> answered = new HashSet<>(); // account|caller|peer
        Map<String, String> answeredBy = new HashMap<>(); // account|caller|peer -> the node that answered
        Map<String, String> byPort = new HashMap<>(); // account|caller|port -> the one node reached there ("" if several)
        // Narrowed to some hosts: a service that ran elsewhere is drawn as its host, an entry point when it called into
        // the view and a destination in the account's network when it answered a call out of it.
        Set<String> inView = scope.instanceIds().isEmpty() ? null : Set.copyOf(scope.instanceIds());
        Map<Long, Set<String>> elsewhere = new HashMap<>(); // hosts outside the view that the calls touched
        long[] folded = new long[2]; // destinations beyond each service's busiest, and their calls (not drawn one by one)
        Set<String> foldedBy = new java.util.TreeSet<>();
        if (!services.isEmpty()) {
            for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope, s -> builder.apmEdges(s, sample))) {
                for (Map<String, Object> r : tr.rows()) {
                    String caller = Rows.s(r, "caller");
                    String callee = Rows.s(r, "callee");
                    String callerHost = Rows.s(r, "caller_host");
                    String calleeHost = Rows.s(r, "callee_host");
                    boolean callerIn = inView == null || inView.contains(callerHost);
                    boolean calleeIn = inView == null || inView.contains(calleeHost);
                    if (!callerIn && !calleeIn) {
                        continue; // the query leaves these out: neither end is in view
                    }
                    long calls = Rows.l(r, "n_calls") * sample;
                    long errors = Rows.l(r, "n_errors") * sample;
                    String from1;
                    if (callerIn) {
                        from1 = svcId(tr.tenantId(), caller);
                        ensureService(nodes, tr.tenantId(), caller);
                    } else {
                        from1 = hostIn(tr.tenantId(), callerHost);
                        nodes.putIfAbsent(from1, new XpApm.MapNode(from1, callerHost, "ENTRY", tr.tenantId(), null, null, null, null, false, List.of(),
                                "Requests from services on this host, which is outside the hosts in view."));
                        places.put(from1, ApmPeers.NETWORK);
                        grouped.computeIfAbsent(from1, k -> new LinkedHashMap<>()).computeIfAbsent(caller, k -> new Agg())
                                .add(calls, errors, Rows.dOrNull(r, "p95"), null);
                        elsewhere.computeIfAbsent(tr.tenantId(), k -> new HashSet<>()).add(callerHost);
                    }
                    String to1;
                    if (calleeIn) {
                        to1 = svcId(tr.tenantId(), callee);
                        ensureService(nodes, tr.tenantId(), callee);
                    } else {
                        to1 = hostOut(tr.tenantId(), calleeHost);
                        nodes.putIfAbsent(to1, new XpApm.MapNode(to1, calleeHost, "EXTERNAL", tr.tenantId(), null, null, null, null, false, List.of(),
                                "Services on this host, which is outside the hosts in view: calls to them are counted here."));
                        places.put(to1, ApmPeers.NETWORK);
                        grouped.computeIfAbsent(to1, k -> new LinkedHashMap<>()).computeIfAbsent(callee, k -> new Agg())
                                .add(calls, errors, Rows.dOrNull(r, "p95"), null);
                        elsewhere.computeIfAbsent(tr.tenantId(), k -> new HashSet<>()).add(calleeHost);
                    }
                    if (callerIn) { // what the callers in view reached: their calls out below are matched against it
                        answered.add(tr.tenantId() + "|" + caller + "|" + Rows.s(r, "via"));
                        answeredBy.merge(tr.tenantId() + "|" + caller + "|" + Rows.s(r, "via"), to1, (a, b) -> a);
                        String port = Rows.s(r, "via_port");
                        if (!port.isEmpty()) {
                            byPort.merge(tr.tenantId() + "|" + caller + "|" + port, to1, (a, b) -> a.equals(b) ? a : "");
                        }
                    }
                    String key = from1 + ">" + to1;
                    XpApm.MapEdge prev = edges.get(key);
                    edges.put(key, prev == null
                            ? new XpApm.MapEdge(from1, to1, calls, errors, Rows.dOrNull(r, "p95"), sample == 1)
                            : new XpApm.MapEdge(from1, to1, prev.calls() + calls, prev.errors() + errors, max(prev.p95Ms(), Rows.dOrNull(r, "p95")), sample == 1));
                }
            }
            elsewhere.forEach((account, ids) -> hostNames(account, ids).forEach((id, name) -> {
                for (String nid : List.of(hostIn(account, id), hostOut(account, id))) {
                    nodes.computeIfPresent(nid, (k, n) -> new XpApm.MapNode(k, name, n.kind(), n.accountId(), null, null, null, null, false, n.members(), n.note()));
                }
            }));
            // What is not instrumented: databases, queues and remote hosts, from the client spans themselves (exact).
            Set<String> stats = new HashSet<>();
            Map<String, Map<String, Agg>> members = grouped;
            List<ClickHouseExecutor.TenantRows> callsOut = executor.queryEach(scope, builder::apmCallsOut);
            for (ClickHouseExecutor.TenantRows tr : callsOut) {
                for (Map<String, Object> r : tr.rows()) {
                    if (Rows.l(r, "other") == 1) { // drawn nowhere below: no destination, no kind
                        folded[0] += Rows.l(r, "n_folded");
                        folded[1] += Rows.l(r, "n_calls");
                        foldedBy.add(Rows.s(r, "service"));
                    }
                }
            }
            // Calls to an address nothing answered (a refused connection, a container's bare IP): if the caller always
            // reaches one service on that port, they are calls to that service, and their failures are its failures.
            Map<String, String> unansweredService = new HashMap<>(); // account|caller|peer -> service
            if (!byPort.isEmpty()) {
                for (ClickHouseExecutor.TenantRows tr : callsOut) {
                    java.util.Set<String> peers = new java.util.TreeSet<>();
                    for (Map<String, Object> r : tr.rows()) {
                        String peer = Rows.s(r, "peer");
                        if (!peer.isEmpty() && Rows.s(r, "db_system").isEmpty() && "CLIENT".equals(Rows.s(r, "kind")) && !ApmPeers.isLoopback(peer)
                                && ApmPeers.awsApi(peer) == null && !answered.contains(tr.tenantId() + "|" + Rows.s(r, "service") + "|" + peer)) {
                            peers.add(peer);
                        }
                    }
                    if (peers.isEmpty()) {
                        continue;
                    }
                    for (Map<String, Object> r : executor.query(builder.apmPeerPorts(scope.forTenant(tr.tenantId()), peers.stream().limit(500).toList()))) {
                        String caller = Rows.s(r, "service");
                        String callee = byPort.get(tr.tenantId() + "|" + caller + "|" + Rows.s(r, "port"));
                        if (callee != null && !callee.isEmpty() && !callee.equals(svcId(tr.tenantId(), caller))) {
                            unansweredService.put(tr.tenantId() + "|" + caller + "|" + Rows.s(r, "peer"), callee);
                        }
                    }
                }
            }
            // What each bare IP was looked up as on the callers' hosts (DNS answers the agent reads, 1.6.0+): an
            // HTTPS call an eBPF tracer saw only by address is then drawn as the API it was, one card per name.
            Map<Long, Map<String, DnsHit>> dns = new HashMap<>();
            Map<Long, Map<String, PrivateAddressNames.Owner>> owned = new HashMap<>(); // private address -> what owns it
            Map<String, PrivateAddressNames.Owner> servers = new HashMap<>(); // outside node named after an owner -> owner
            Map<Long, Set<String>> dnsNamed = new HashMap<>(); // names that some address of the account resolved to
            for (ClickHouseExecutor.TenantRows tr : callsOut) {
                List<String> ips = new ArrayList<>();
                for (Map<String, Object> r : tr.rows()) {
                    String peer = Rows.s(r, "peer");
                    if (ApmPeers.isIp(peer) && !answered.contains(tr.tenantId() + "|" + Rows.s(r, "service") + "|" + peer)
                            && !unansweredService.containsKey(tr.tenantId() + "|" + Rows.s(r, "service") + "|" + peer)) {
                        ips.add(peer);
                    }
                }
                Map<String, DnsHit> hits = new HashMap<>(dnsNames(scope.forTenant(tr.tenantId()), ips));
                // The account's own addresses DNS did not name: what owns them. A server that does not answer for
                // itself (stopped, or no agent reporting) becomes an outside service under its name, as the alerts
                // read it; every owner names the database nodes and the details.
                Map<String, PrivateAddressNames.Owner> own = owners(tr.tenantId(), tr.rows().stream().map(r -> Rows.s(r, "peer"))
                        .filter(p -> ApmPeers.isIp(p) && !hits.containsKey(p)).toList());
                owned.put(tr.tenantId(), own);
                own.forEach((ip, o) -> {
                    if (!o.reporting() && !hits.containsKey(ip) && ips.contains(ip)) {
                        hits.put(ip, new DnsHit(o.name(), List.of()));
                        servers.put("ext:" + tr.tenantId() + ":" + o.name(), o);
                    }
                });
                dns.put(tr.tenantId(), hits);
                hits.values().forEach(h -> dnsNamed.computeIfAbsent(tr.tenantId(), k -> new HashSet<>()).add(h.name()));
            }
            Map<String, Set<String>> otherNames = new HashMap<>(); // node -> other names its addresses also answered to
            // Where each caller's calls to a database system mostly go (the database itself, or the service that
            // answered them): calls whose address was recorded the wrong way round (an empty peer) go there too.
            Map<String, String> busiest = new HashMap<>();
            Map<String, Long> busiestCalls = new HashMap<>();
            for (ClickHouseExecutor.TenantRows tr : callsOut) {
                for (Map<String, Object> r : tr.rows()) {
                    String caller = Rows.s(r, "service");
                    String peer = Rows.s(r, "peer");
                    String db = Rows.s(r, "db_system");
                    if (db.isEmpty() || peer.isEmpty() || ApmPeers.isLoopback(peer)) {
                        continue;
                    }
                    String by = answeredBy.get(tr.tenantId() + "|" + caller + "|" + peer);
                    String target = by != null ? by : "db:" + tr.tenantId() + ":" + db + ":" + peer;
                    String k = tr.tenantId() + "|" + caller + "|" + db;
                    long c = busiestCalls.merge(k + "|" + target, Rows.l(r, "n_calls"), Long::sum);
                    if (c > busiestCalls.getOrDefault(k, -1L)) {
                        busiestCalls.put(k, c);
                        busiest.put(k, target);
                    }
                }
            }
            for (ClickHouseExecutor.TenantRows tr : callsOut) {
                for (Map<String, Object> r : tr.rows()) {
                    String caller = Rows.s(r, "service");
                    String peer = Rows.s(r, "peer");
                    String db = Rows.s(r, "db_system");
                    if (answered.contains(tr.tenantId() + "|" + caller + "|" + peer) || ApmPeers.isLoopback(peer)) {
                        continue; // its server spans are in the map already, or it called itself
                    }
                    if (!db.isEmpty() && peer.isEmpty() && busiest.containsKey(tr.tenantId() + "|" + caller + "|" + db)) {
                        // Ends the wrong way round: these are calls to the same database as the caller's others.
                        String to1 = busiest.get(tr.tenantId() + "|" + caller + "|" + db);
                        String from1 = svcId(tr.tenantId(), caller);
                        XpApm.MapEdge prev = edges.get(from1 + ">" + to1);
                        long calls = Rows.l(r, "n_calls");
                        long errors = Rows.l(r, "n_errors");
                        if (prev == null) {
                            ensureService(nodes, tr.tenantId(), caller);
                            if (to1.startsWith("db:")) { // the database node may come later in the rows
                                String at = to1.substring(("db:" + tr.tenantId() + ":" + db + ":").length());
                                nodes.putIfAbsent(to1, new XpApm.MapNode(to1, db + " on " + named(dns, owned, tr.tenantId(), at), "DATABASE", tr.tenantId(), null, null, null, null));
                            }
                        }
                        edges.put(from1 + ">" + to1, prev == null ? new XpApm.MapEdge(from1, to1, calls, errors, Rows.dOrNull(r, "p95"), true)
                                : new XpApm.MapEdge(from1, to1, prev.calls() + calls, prev.errors() + errors, prev.p95Ms(), prev.measured()));
                        continue;
                    }
                    String reached = unansweredService.get(tr.tenantId() + "|" + caller + "|" + peer);
                    if (reached != null) {
                        String from1 = svcId(tr.tenantId(), caller);
                        String to1 = reached; // a node the calls between services drew already
                        ensureService(nodes, tr.tenantId(), caller);
                        XpApm.MapEdge prev = edges.get(from1 + ">" + to1);
                        long calls = Rows.l(r, "n_calls");
                        long errors = Rows.l(r, "n_errors");
                        edges.put(from1 + ">" + to1, prev == null ? new XpApm.MapEdge(from1, to1, calls, errors, Rows.dOrNull(r, "p95"), true)
                                : new XpApm.MapEdge(from1, to1, prev.calls() + calls, prev.errors() + errors, prev.p95Ms(), prev.measured()));
                        continue;
                    }
                    DnsHit hit = dns.getOrDefault(tr.tenantId(), Map.of()).get(peer);
                    String callee = hit != null ? hit.name() : peer; // by name when the caller's host looked it up
                    ApmPeers.AwsApi aws = db.isEmpty() ? ApmPeers.awsApi(callee) : null;
                    String target;
                    if (aws != null) {
                        target = "aws:" + tr.tenantId();
                        nodes.putIfAbsent(target, new XpApm.MapNode(target, "AWS APIs", "EXTERNAL", tr.tenantId(), null, null, null, null));
                        places.put(target, AWS_PLACE);
                        members.computeIfAbsent(target, k -> new LinkedHashMap<>()).computeIfAbsent(aws.service(), k -> new Agg())
                                .add(Rows.l(r, "n_calls"), Rows.l(r, "n_errors"), Rows.dOrNull(r, "p95"), aws.region());
                    } else if (!db.isEmpty()) {
                        target = "db:" + tr.tenantId() + ":" + db + ":" + peer;
                        nodes.putIfAbsent(target, new XpApm.MapNode(target, db + (peer.isEmpty() ? " (address not seen)" : " on " + named(dns, owned, tr.tenantId(), peer)), "DATABASE", tr.tenantId(), null, null, null, null));
                    } else if (!peer.isEmpty() && known.getOrDefault(tr.tenantId(), Set.of()).contains(peer)) {
                        target = svcId(tr.tenantId(), peer); // compose-style host name = the service's name
                    } else if (!peer.isEmpty()) {
                        boolean queue = "PRODUCER".equals(Rows.s(r, "kind"));
                        target = (queue ? "queue:" : "ext:") + tr.tenantId() + ":" + callee;
                        nodes.putIfAbsent(target, new XpApm.MapNode(target, callee, queue ? "QUEUE" : "EXTERNAL", tr.tenantId(), null, null, null, null));
                        if (!queue) { // by the address it was reached at: a name it was looked up as says nothing about where it is
                            places.putIfAbsent(target, servers.containsKey(target) ? ApmPeers.NETWORK : ApmPeers.placeOf(peer));
                        }
                        if (dnsNamed.getOrDefault(tr.tenantId(), Set.of()).contains(callee)) {
                            // A named API lists the addresses it was reached at (and its name, for calls made by name).
                            members.computeIfAbsent(target, k -> new LinkedHashMap<>()).computeIfAbsent(peer, k -> new Agg())
                                    .add(Rows.l(r, "n_calls"), Rows.l(r, "n_errors"), Rows.dOrNull(r, "p95"), null);
                            if (hit != null) {
                                otherNames.computeIfAbsent(target, k -> new java.util.TreeSet<>()).addAll(hit.others());
                            }
                        }
                    } else {
                        continue; // a call out with no named target cannot be drawn
                    }
                    ensureService(nodes, tr.tenantId(), caller);
                    String from1 = svcId(tr.tenantId(), caller);
                    String key = from1 + ">" + target;
                    XpApm.MapEdge prev = edges.get(key);
                    if (prev != null && target.startsWith("svc:") && !stats.contains(key)) {
                        continue; // the join already counted these calls (through another address of the same service)
                    }
                    stats.add(key);
                    long calls = Rows.l(r, "n_calls");
                    long errors = Rows.l(r, "n_errors");
                    edges.put(key, prev == null
                            ? new XpApm.MapEdge(from1, target, calls, errors, Rows.dOrNull(r, "p95"), true)
                            : new XpApm.MapEdge(from1, target, prev.calls() + calls, prev.errors() + errors, max(prev.p95Ms(), Rows.dOrNull(r, "p95")), prev.measured()));
                }
            }
            foldLongTail(nodes, edges, members, places);
            callersSince = entryPoints(scope, nodes, edges, places, members);
            // A bare IP is all an eBPF tracer may know of an HTTPS API: name it when its paths give it away (Azure).
            Map<Long, List<String>> ipPeers = new HashMap<>();
            nodes.values().stream().filter(n -> n.id().startsWith("ext:") && ApmPeers.isIp(n.label()))
                    .forEach(n -> ipPeers.computeIfAbsent(n.accountId(), k -> new ArrayList<>()).add(n.label()));
            ipPeers.forEach((account, peers) -> {
                for (Map<String, Object> r : executor.query(builder.apmPeerSamples(scope.forTenant(account), peers))) {
                    String api = ApmPeers.recognizeApi(stringList(r.get("paths")));
                    String id = "ext:" + account + ":" + Rows.s(r, "peer");
                    XpApm.MapNode n = nodes.get(id);
                    if (api != null && n != null) {
                        nodes.put(id, new XpApm.MapNode(id, api + " · " + n.label(), n.kind(), n.accountId(), null, null, null, null, false, n.members()));
                    }
                }
            });
            members.forEach((id, m) -> {
                XpApm.MapNode n = nodes.get(id);
                if (n != null) {
                    List<XpApm.Member> list = m.entrySet().stream()
                            .map(e -> new XpApm.Member(e.getKey() + e.getValue().where(), e.getValue().calls, e.getValue().errors, e.getValue().p95))
                            .sorted(Comparator.comparingLong(XpApm.Member::calls).reversed()).toList();
                    String label = id.startsWith("aws:") ? "AWS APIs (" + list.size() + (list.size() == 1 ? " service)" : " services)") : n.label();
                    nodes.put(id, new XpApm.MapNode(id, label, n.kind(), n.accountId(), null, null, null, null, false, list, n.note()));
                }
            });
            // A shared address (a CDN, a load balancer in front of several APIs) answered to more than one name: its
            // calls may be to any of them, so the card says so.
            otherNames.forEach((id, alt) -> {
                XpApm.MapNode n = nodes.get(id);
                if (n == null) {
                    return;
                }
                alt.remove(n.label());
                if (!alt.isEmpty()) {
                    String label = n.label() + (alt.size() == 1 ? " (or " + alt.iterator().next() + ")" : " (or " + alt.size() + " other names)");
                    nodes.put(id, new XpApm.MapNode(id, label, n.kind(), n.accountId(), null, null, null, null, false, n.members()));
                }
            });
            // An outside node that is a server or resource of the account: its state in the label, what it is in a note.
            servers.forEach((id, o) -> {
                XpApm.MapNode n = nodes.get(id);
                if (n != null) {
                    nodes.put(id, new XpApm.MapNode(id, o.label(), n.kind(), n.accountId(), null, null, null, null, false, n.members(), ownerNote(o)));
                }
            });
        }
        places.forEach((id, where) -> nodes.computeIfPresent(id, (k, n) -> n.at(where)));
        List<String> notes = new ArrayList<>();
        if (!services.isEmpty() && callersSince != null && callersSince.isAfter(scope.from())) {
            notes.add(callersSince.isBefore(scope.to())
                    ? "Entry points are counted from " + CALLERS_SINCE.format(callersSince) + ": requests before that are in the services' numbers, "
                      + "but not on the entry side."
                    : "Entry points are counted from this version of XamPulse on, and none were recorded in this range yet.");
        }
        if (services.isEmpty()) {
            notes.add("No spans in this range. Apps send traces to the XamPulse agent on their host (agent 1.5.0 and later): "
                    + "see Setup, Application traces.");
        }
        if (folded[0] > 0) {
            notes.add(String.join(", ", foldedBy) + " also called " + folded[0]
                    + " more destinations (" + folded[1] + " calls) beyond the " + TenantScopedQueryBuilder.APM_MAX_PEERS
                    + " busiest of each service; those are counted in the service's own numbers but not drawn here.");
        }
        if (sample > 1 && !edges.isEmpty()) {
            notes.add("Calls between services are counted from one trace in " + sample + " for this range, then scaled up: "
                    + "narrow the range for exact numbers. Calls to databases and remote hosts are exact.");
        }
        return new XpApm.Overview(services, List.copyOf(nodes.values()), List.copyOf(edges.values()), sample > 1, notes);
    }

    // ---- one service ----

    /** What a service page compares with: the same window this long ago, when the range is no longer than that. */
    static final List<Map.Entry<String, Duration>> COMPARE = List.of(Map.entry("yesterday", Duration.ofDays(1)), Map.entry("last week", Duration.ofDays(7)));

    /** One service on some hosts only (none: every host it ran on). */
    public XpApm.ServiceDetail service(ClientUserDetails user, long accountId, String service, Instant from, Instant to, List<String> instanceIds) {
        if (service == null || service.isBlank()) {
            throw XamPulseException.notFound();
        }
        QueryScope scope = scopes.build(user, List.of(accountId), from, to, null, hosts(instanceIds), null, null);
        XpApm.Service summary = summary(scope, accountId, service);
        int step = stepFor(scope.rangeSeconds());
        List<XpApm.Point> series = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmSeries(scope, service, null, step))) {
            series.add(new XpApm.Point(Rows.l(r, "t") * 1000L, Rows.l(r, "n_calls") * 60.0 / step, Rows.l(r, "n_errors") * 60.0 / step,
                    Rows.dOrNull(r, "p50"), Rows.dOrNull(r, "p95"), Rows.dOrNull(r, "p99")));
        }
        List<Map<String, Object>> ops = executor.query(builder.apmOperations(scope, service));
        List<XpApm.Operation> endpoints = new ArrayList<>();
        List<XpApm.Operation> callsOut = new ArrayList<>();
        splitOperations(ops, endpoints, callsOut);
        Map<String, DnsHit> outNames = displayNames(scope, accountId, callsOut.stream().map(XpApm.Operation::peer).filter(java.util.Objects::nonNull).toList());
        if (!outNames.isEmpty()) {
            callsOut.replaceAll(o -> {
                DnsHit h = o.peer() == null ? null : outNames.get(o.peer());
                return h == null ? o : new XpApm.Operation(o.name(), o.kind(), o.entry(), o.dbSystem(), h.name() + " (" + o.peer() + ")", o.calls(),
                        o.errors(), o.errorPct(), o.timeMs(), o.timeSharePct(), o.p50Ms(), o.p95Ms(), o.p99Ms(), o.maxMs(), o.held(), o.fromItself(), o.folded(),
                        o.peer());
            });
        }
        List<XpApm.Host> hosts = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmServiceHosts(scope, service))) {
            hosts.add(new XpApm.Host(Rows.s(r, "instance_id"), Rows.l(r, "n_calls"), Rows.l(r, "n_errors")));
        }
        List<XpApm.TraceRow> slowest = traceRows(scope, accountId,
                new TenantScopedQueryBuilder.TraceFilter(service, null, false, null, null), TenantScopedQueryBuilder.TraceSort.SLOWEST, 10);
        List<XpApm.TraceRow> failed = traceRows(scope, accountId,
                new TenantScopedQueryBuilder.TraceFilter(service, null, true, null, null), TenantScopedQueryBuilder.TraceSort.RECENT, 10);
        if (summary == null && endpoints.isEmpty() && callsOut.isEmpty()) {
            throw XamPulseException.notFound();
        }
        return new XpApm.ServiceDetail(accountId, service, scope.from(), scope.to(), step, summary, series, endpoints, callsOut, hosts, slowest,
                failed, comparisons(scope, accountId, service));
    }

    /** The service's row of the services list for the scope, or null with no requests. */
    private XpApm.Service summary(QueryScope scope, long accountId, String service) {
        double minutes = Math.max(1.0, scope.rangeSeconds() / 60.0);
        for (Map<String, Object> r : executor.query(builder.apmServiceSummary(scope, service))) {
            if (service.equals(Rows.s(r, "service")) && Rows.l(r, "n_calls") > 0) {
                return service(accountId, r, minutes);
            }
        }
        return null;
    }

    /**
     * The same window yesterday and last week, for the offsets no shorter than the range (longer ranges would compare
     * with themselves). A comparison that cannot be read is left out: it never fails the page.
     */
    List<XpApm.Comparison> comparisons(QueryScope scope, long accountId, String service) {
        List<XpApm.Comparison> out = new ArrayList<>();
        for (Map.Entry<String, Duration> c : COMPARE) {
            if (scope.rangeSeconds() > c.getValue().getSeconds()) {
                continue;
            }
            QueryScope then = scope.withRange(scope.from().minus(c.getValue()), scope.to().minus(c.getValue()));
            try {
                List<XpApm.Operation> endpoints = new ArrayList<>();
                splitOperations(executor.query(builder.apmOperations(then, service)), endpoints, new ArrayList<>());
                out.add(new XpApm.Comparison(c.getKey(), c.getValue().getSeconds(), then.from(), then.to(), summary(then, accountId, service), endpoints));
            } catch (RuntimeException e) {
                log.debug("XamPulse APM: comparison with {} unavailable: {}", c.getKey(), e.getMessage());
            }
        }
        return out;
    }

    /** A service's operations: its endpoints and jobs (held open by design last), and its calls out. */
    static void splitOperations(List<Map<String, Object>> ops, List<XpApm.Operation> endpoints, List<XpApm.Operation> callsOut) {
        double entryTime = 0;
        for (Map<String, Object> r : ops) {
            if (Rows.l(r, "entry") == 1 && Rows.l(r, "held") == 0) {
                entryTime += Rows.d(r, "t_ms"); // time held open by design is waiting, not work
            }
        }
        for (Map<String, Object> r : ops) {
            String kind = Rows.s(r, "kind");
            boolean entry = Rows.l(r, "entry") == 1;
            XpApm.Operation op = operation(r, kind, entry, Rows.l(r, "held"), entryTime);
            if (entry) {
                endpoints.add(op);
            } else if ("CLIENT".equals(kind) || "PRODUCER".equals(kind)) {
                callsOut.add(op);
            }
        }
        endpoints.sort(Comparator.comparing(XpApm.Operation::held)); // held open by design: last
    }

    /** Failure groups an endpoint's page lists, most first. */
    static final int OPERATION_ERROR_GROUPS = 20;
    /** Slowest and latest failed requests an endpoint's page lists. */
    static final int OPERATION_EXAMPLES = 10;
    /** What a call out sent is read from its spans in the last hour of the range first (the whole range when it made none then). */
    static final Duration CALL_SAMPLE_WINDOW = Duration.ofHours(1);

    /**
     * One endpoint or job of a service, or one of its calls out (a row of its page): its numbers and series from the
     * per-minute rollup, and from its spans its failures grouped by what they say, the hosts and containers it ran in,
     * and examples. A call out also says what it sent, how many calls saw no response, and which of the service's
     * endpoints and jobs made it (from one trace in N on long ranges, as the map does).
     */
    public XpApm.OperationDetail operation(ClientUserDetails user, long accountId, String service, TenantScopedQueryBuilder.OperationKey key,
                                           Instant from, Instant to, List<String> instanceIds) {
        if (service == null || service.isBlank()) {
            throw XamPulseException.notFound();
        }
        QueryScope scope = scopes.build(user, List.of(accountId), from, to, null, hosts(instanceIds), null, null);
        XpApm.Operation summary = null;
        for (Map<String, Object> r : executor.query(builder.apmOperationSummary(scope, service, key))) {
            long calls = Rows.l(r, "n_calls");
            if (calls > 0) {
                long errors = Rows.l(r, "n_errors");
                summary = new XpApm.Operation(key.name(), key.kind(), !key.callOut(), emptyToNull(key.dbSystem()), emptyToNull(key.peer()), calls, errors,
                        pct(errors, calls), round(Rows.d(r, "t_ms")), 0.0, Rows.dOrNull(r, "p50"), Rows.dOrNull(r, "p95"), Rows.dOrNull(r, "p99"),
                        Rows.dOrNull(r, "mx_ms"), key.held() > 0, key.held() == 2, 0);
            }
        }
        if (summary == null) {
            throw XamPulseException.notFound();
        }
        int step = stepFor(scope.rangeSeconds());
        List<XpApm.Point> series = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmOperationSeries(scope, service, key, step))) {
            series.add(new XpApm.Point(Rows.l(r, "t") * 1000L, Rows.l(r, "n_calls") * 60.0 / step, Rows.l(r, "n_errors") * 60.0 / step,
                    Rows.dOrNull(r, "p50"), Rows.dOrNull(r, "p95"), Rows.dOrNull(r, "p99")));
        }
        Map<String, String> names = names(accountId);
        List<XpApm.ErrorGroup> errors = new ArrayList<>();
        if (summary.errors() > 0) {
            for (Map<String, Object> r : executor.query(builder.apmOperationErrors(scope, service, key, OPERATION_ERROR_GROUPS))) {
                int http = (int) Rows.l(r, "http_status");
                long first = Rows.l(r, "first_ms");
                long last = Rows.l(r, "last_ms");
                String cid = Rows.s(r, "top_container");
                errors.add(new XpApm.ErrorGroup(emptyToNull(Rows.s(r, "ex_type")), emptyToNull(Rows.s(r, "template")), emptyToNull(Rows.s(r, "sample")),
                        http == 0 ? null : http, Rows.l(r, "n"), (int) Rows.l(r, "n_hosts"), emptyToNull(Rows.s(r, "top_instance")),
                        cid.isEmpty() ? null : names.get(cid), first == 0 ? null : Instant.ofEpochMilli(first), last == 0 ? null : Instant.ofEpochMilli(last),
                        emptyToNull(Rows.s(r, "ex_trace")), last == 0 ? null : Instant.ofEpochMilli(last)));
            }
        }
        List<XpApm.Place> places = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmOperationPlaces(scope, service, key))) {
            String cid = Rows.s(r, "container_id");
            places.add(new XpApm.Place(Rows.s(r, "instance_id"), emptyToNull(cid), cid.isEmpty() ? null : names.get(cid), Rows.l(r, "n_calls"),
                    Rows.l(r, "n_errors"), Rows.dOrNull(r, "p95")));
        }
        if (!key.callOut()) {
            List<XpApm.TraceRow> slowest = traceRows(scope, accountId,
                    new TenantScopedQueryBuilder.TraceFilter(service, key.name(), false, null, null), TenantScopedQueryBuilder.TraceSort.SLOWEST, OPERATION_EXAMPLES);
            List<XpApm.TraceRow> failed = summary.errors() == 0 ? List.of() : traceRows(scope, accountId,
                    new TenantScopedQueryBuilder.TraceFilter(service, key.name(), true, null, null), TenantScopedQueryBuilder.TraceSort.RECENT, OPERATION_EXAMPLES);
            return new XpApm.OperationDetail(accountId, service, key.kind(), key.name(), key.held(), scope.from(), scope.to(), step, summary, series,
                    errors, places, slowest, failed);
        }
        List<XpApm.TraceRow> slowest = traceRowsOf(scope, accountId,
                executor.query(builder.apmCallSearch(scope, service, key, false, TenantScopedQueryBuilder.TraceSort.SLOWEST, OPERATION_EXAMPLES)));
        List<XpApm.TraceRow> failed = summary.errors() == 0 ? List.of() : traceRowsOf(scope, accountId,
                executor.query(builder.apmCallSearch(scope, service, key, true, TenantScopedQueryBuilder.TraceSort.RECENT, OPERATION_EXAMPLES)));
        long noResponse = 0;
        if ("CLIENT".equals(key.kind())) {
            for (Map<String, Object> r : executor.query(builder.apmCallNoResponse(scope, service, key))) {
                noResponse += Rows.l(r, "n");
            }
        }
        Instant recentFrom = scope.to().minus(CALL_SAMPLE_WINDOW);
        List<Map<String, Object>> sample = executor.query(builder.apmCallSample(recentFrom.isAfter(scope.from()) ? scope.withRange(recentFrom, scope.to()) : scope, service, key));
        if (sample.isEmpty() && recentFrom.isAfter(scope.from())) {
            sample = executor.query(builder.apmCallSample(scope, service, key));
        }
        Map<String, Object> s = sample.isEmpty() ? Map.of() : sample.get(0);
        XpApm.CallFacts facts = new XpApm.CallFacts(noResponse, emptyToNull(Rows.s(s, "statement")), emptyToNull(Rows.s(s, "path")),
                emptyToNull(Rows.s(s, "db_name")), emptyToNull(Rows.s(s, "messaging_system")));
        int callersSample = callerSample(scope);
        List<XpApm.Caller> callers = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmCallCallers(scope, service, key, callersSample))) {
            callers.add(new XpApm.Caller(emptyToNull(Rows.s(r, "e_kind")), emptyToNull(Rows.s(r, "e_name")), (int) Rows.l(r, "e_held"),
                    Rows.l(r, "n_calls") * callersSample, Rows.l(r, "n_errors") * callersSample, Rows.dOrNull(r, "p95")));
        }
        return new XpApm.OperationDetail(accountId, service, key.kind(), key.name(), key.held(), scope.from(), scope.to(), step, summary, series,
                errors, places, slowest, failed, key.dbSystem(), key.peer(), facts, callers, callersSample);
    }

    /** One trace in this many is read to match calls to their requests: every trace up to MAP_FULL_HOURS, as the map's join does. */
    static int callerSample(QueryScope scope) {
        long hours = Math.max(1, Duration.between(scope.from(), scope.to()).toHours());
        return (int) Math.min(1000, Math.max(1, (hours + MAP_FULL_HOURS - 1) / MAP_FULL_HOURS));
    }

    /**
     * What changed on the hosts and in the containers a service's requests ran in, in the range: deploys, container
     * restarts, reboots, data gaps, package changes, EC2 state and agent updates. Empty when change detection is off.
     */
    public List<com.xammer.cloud.xampulse.dto.XpChange> serviceChanges(ClientUserDetails user, long accountId, String service, Instant from, Instant to,
                                                                    List<String> instanceIds) {
        QueryScope scope = scopes.build(user, List.of(accountId), from, to, null, hosts(instanceIds), null, null);
        if (changes == null || service == null || service.isBlank()) {
            return List.of();
        }
        Set<String> hosts = new java.util.TreeSet<>();
        Set<String> containerIds = new HashSet<>();
        for (Map<String, Object> r : executor.query(builder.apmServicePlaces(scope, service))) {
            String host = Rows.s(r, "instance_id");
            if (!host.isEmpty()) {
                hosts.add(host);
            }
            String cid = Rows.s(r, "container_id");
            if (!cid.isEmpty()) {
                containerIds.add(cid);
            }
        }
        Map<String, String> names = names(accountId);
        Set<String> containers = new HashSet<>();
        containerIds.forEach(id -> {
            String n = names.get(id);
            if (n != null) {
                containers.add(n);
            }
        });
        return changes.changesForService(accountId, List.copyOf(hosts), containers, scope.from(), scope.to());
    }

    // ---- what was called on a remote address ----

    /** What callers asked of one or more remote addresses in the range (the panel of an outside node on the map). */
    public XpApm.PeerCalls peerCalls(ClientUserDetails user, long accountId, Instant from, Instant to, List<String> peers) {
        return peerCalls(user, accountId, from, to, peers, null);
    }

    public XpApm.PeerCalls peerCalls(ClientUserDetails user, long accountId, Instant from, Instant to, List<String> peers, String caller) {
        return peerCalls(user, accountId, from, to, peers, caller, List.of());
    }

    /** As above, made from some hosts only (none: every host), as the map in view counts them. */
    public XpApm.PeerCalls peerCalls(ClientUserDetails user, long accountId, Instant from, Instant to, List<String> peers, String caller,
                                     List<String> instanceIds) {
        QueryScope scope = scopes.build(user, List.of(accountId), from, to, null, hosts(instanceIds), null, null);
        // A name (an API named from DNS answers) also stands for the addresses it was looked up to, since an eBPF
        // tracer recorded those calls by address. What was asked comes first; at most 50 in all.
        java.util.LinkedHashSet<String> look = new java.util.LinkedHashSet<>(peers);
        List<String> names = peers.stream().filter(p -> !ApmPeers.isIp(p)).distinct().limit(50).toList();
        if (!names.isEmpty()) {
            try {
                for (Map<String, Object> r : executor.query(builder.apmDnsAddresses(scope, names))) {
                    look.add(Rows.s(r, "ip"));
                }
            } catch (RuntimeException e) {
                log.debug("XamPulse APM: DNS addresses unavailable: {}", e.getMessage());
            }
        }
        List<String> asked = look.stream().filter(p -> !p.isEmpty()).limit(50).toList();
        List<XpApm.PeerCall> calls = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmPeerCalls(scope, asked, caller))) {
            calls.add(peerCall(r, Map.of()));
        }
        String api = peers.stream().allMatch(ApmPeers::isIp) ? ApmPeers.recognizeApi(calls.stream().map(XpApm.PeerCall::request).toList()) : null;
        return new XpApm.PeerCalls(asked, api, calls);
    }

    /** The busiest endpoints of one AWS service that its calls are read from (region by region). */
    static final int MAX_AWS_ENDPOINTS = 50;

    /**
     * What a caller (or every caller) asked of one AWS service, endpoint by endpoint, so region by region: requests,
     * outcome and status codes, the latest failure's message, and an example (a failed one first) to open as a trace.
     * The endpoints are the map's for that service: its host names, and the addresses the callers' hosts looked up as
     * one of them. The busiest {@link #MAX_AWS_ENDPOINTS}.
     */
    public XpApm.PeerCalls awsCalls(ClientUserDetails user, long accountId, Instant from, Instant to, String awsService, String caller) {
        return awsCalls(user, accountId, from, to, awsService, caller, List.of());
    }

    public XpApm.PeerCalls awsCalls(ClientUserDetails user, long accountId, Instant from, Instant to, String awsService, String caller,
                                    List<String> instanceIds) {
        QueryScope scope = scopes.build(user, List.of(accountId), from, to, null, hosts(instanceIds), null, null);
        Map<String, Long> byPeer = new HashMap<>();
        for (Map<String, Object> r : executor.query(builder.apmCallsOut(scope))) {
            String peer = Rows.s(r, "peer");
            if (Rows.l(r, "other") == 1 || peer.isEmpty() || !Rows.s(r, "db_system").isEmpty() || (caller != null && !caller.equals(Rows.s(r, "service")))) {
                continue;
            }
            byPeer.merge(peer, Rows.l(r, "n_calls"), Long::sum);
        }
        Map<String, DnsHit> dns = dnsNames(scope, byPeer.keySet());
        List<String> peers = byPeer.entrySet().stream().filter(e -> {
            DnsHit h = dns.get(e.getKey());
            ApmPeers.AwsApi a = ApmPeers.awsApi(h != null ? h.name() : e.getKey());
            return a != null && a.service().equalsIgnoreCase(awsService);
        }).sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey).limit(MAX_AWS_ENDPOINTS).toList();
        if (peers.isEmpty()) {
            return new XpApm.PeerCalls(List.of(), "AWS " + awsService, List.of());
        }
        List<XpApm.PeerCall> calls = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmPeerCalls(scope, peers, caller, true))) {
            calls.add(peerCall(r, dns));
        }
        return new XpApm.PeerCalls(peers, "AWS " + awsService, calls);
    }

    /** A row of the peer-calls query; its address named from DNS answers when it has a peer column. */
    private static XpApm.PeerCall peerCall(Map<String, Object> r, Map<String, DnsHit> names) {
        long ex = Rows.l(r, "ex_ms");
        long last = Rows.l(r, "last_ms");
        String peer = Rows.s(r, "peer");
        return new XpApm.PeerCall(Rows.s(r, "service"), Rows.s(r, "request"), Rows.l(r, "n_calls"), Rows.l(r, "n_failed"),
                Rows.l(r, "n_noresp"), statusCodes(r.get("codes")), Rows.dOrNull(r, "p50"), Rows.dOrNull(r, "p95"),
                last == 0 ? null : Instant.ofEpochMilli(last), emptyToNull(Rows.s(r, "ex_trace")),
                ex == 0 ? null : Instant.ofEpochMilli(ex), Rows.l(r, "ex_failed") == 1, emptyToNull(withName(names, peer)),
                emptyToNull(Rows.s(r, "ex_msg")));
    }

    /** The concrete endpoints and operations seen between two service cards on the map. */
    public XpApm.ServiceCalls serviceCalls(ClientUserDetails user, long accountId, String caller, String callee, Instant from, Instant to) {
        return serviceCalls(user, accountId, caller, callee, from, to, List.of());
    }

    public XpApm.ServiceCalls serviceCalls(ClientUserDetails user, long accountId, String caller, String callee, Instant from, Instant to,
                                           List<String> instanceIds) {
        QueryScope scope = scopes.build(user, List.of(accountId), from, to, null, hosts(instanceIds), null, null);
        List<XpApm.ServiceCall> calls = new ArrayList<>();
        for (Map<String, Object> r : executor.query(builder.apmServiceCalls(scope, caller, callee))) {
            long ex = Rows.l(r, "ex_ms");
            long last = Rows.l(r, "last_ms");
            calls.add(new XpApm.ServiceCall(Rows.s(r, "request"), Rows.l(r, "n_calls"), Rows.l(r, "n_errors"),
                    statusCodes(r.get("codes")), Rows.dOrNull(r, "p50"), Rows.dOrNull(r, "p95"),
                    last == 0 ? null : Instant.ofEpochMilli(last), emptyToNull(Rows.s(r, "ex_trace")),
                    ex == 0 ? null : Instant.ofEpochMilli(ex), Rows.l(r, "ex_failed") == 1));
        }
        return new XpApm.ServiceCalls(accountId, caller, callee, calls);
    }

    private static List<Integer> statusCodes(Object value) {
        List<Integer> codes = new ArrayList<>();
        stringList(value).forEach(c -> {
            try {
                int v = Integer.parseInt(c);
                if (v > 0) {
                    codes.add(v);
                }
            } catch (NumberFormatException ignored) {
                // not a status
            }
        });
        return codes;
    }

    /** A ClickHouse array as strings (the JDBC driver returns a java.sql.Array, a List or an Object[]). */
    static List<String> stringList(Object o) {
        List<String> out = new ArrayList<>();
        Object v = o;
        if (v instanceof java.sql.Array a) {
            try {
                v = a.getArray();
            } catch (java.sql.SQLException e) {
                return out;
            }
        }
        if (v instanceof Object[] arr) {
            for (Object x : arr) {
                out.add(String.valueOf(x));
            }
        } else if (v instanceof Iterable<?> it) {
            it.forEach(x -> out.add(String.valueOf(x)));
        } else if (v != null && v.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(v);
            for (int i = 0; i < n; i++) {
                out.add(String.valueOf(java.lang.reflect.Array.get(v, i)));
            }
        }
        return out;
    }

    // ---- traces ----

    public List<XpApm.TraceRow> traces(ClientUserDetails user, long accountId, Instant from, Instant to,
                                       TenantScopedQueryBuilder.TraceFilter filter, TenantScopedQueryBuilder.TraceSort sort, int limit) {
        return traces(user, accountId, from, to, filter, sort, limit, List.of());
    }

    /** As above, with requests on some hosts only (none: every host). */
    public List<XpApm.TraceRow> traces(ClientUserDetails user, long accountId, Instant from, Instant to,
                                       TenantScopedQueryBuilder.TraceFilter filter, TenantScopedQueryBuilder.TraceSort sort, int limit,
                                       List<String> instanceIds) {
        QueryScope scope = scopes.build(user, List.of(accountId), from, to, null, hosts(instanceIds), null, null);
        return traceRows(scope, accountId, filter, sort, limit);
    }

    // ---- the hosts the APM page can be narrowed to ----

    /**
     * The hosts that sent spans in the range, busiest first, with how many services (not system processes) ran on each:
     * the APM page's host filter. Every host, whatever the page is narrowed to.
     */
    public List<XpApm.TracedHost> tracedHosts(ClientUserDetails user, List<Long> accountIds, Instant from, Instant to) {
        QueryScope scope = scopes.build(user, accountIds, from, to);
        List<XpApm.TracedHost> out = new ArrayList<>();
        for (ClickHouseExecutor.TenantRows tr : executor.queryEach(scope, builder::apmTracedHosts)) {
            for (Map<String, Object> r : tr.rows()) {
                int apps = (int) stringList(r.get("svcs")).stream().filter(n -> !ApmPeers.isSystem(n)).count();
                out.add(new XpApm.TracedHost(tr.tenantId(), Rows.s(r, "instance_id"), apps, Rows.l(r, "n_calls")));
            }
        }
        out.sort(java.util.Comparator.comparingLong(XpApm.TracedHost::calls).reversed().thenComparing(XpApm.TracedHost::instanceId));
        return out;
    }

    /** A host list as the scope takes it: null for every host. */
    private static List<String> hosts(List<String> instanceIds) {
        return instanceIds == null || instanceIds.isEmpty() ? null : instanceIds;
    }

    public XpApm.Trace trace(ClientUserDetails user, long accountId, String traceId, Instant at) {
        if (!TenantScopedQueryBuilder.isTraceId(traceId)) {
            throw XamPulseException.notFound();
        }
        Instant now = Instant.now();
        Instant from = at == null ? now.minus(TRACE_LOOKBACK) : at.minus(TRACE_AROUND);
        Instant to = at == null ? now.plusSeconds(60) : at.plus(TRACE_AROUND);
        QueryScope scope = scopes.build(user, List.of(accountId), from, to);
        List<Map<String, Object>> rows = executor.query(builder.trace(scope, traceId));
        if (rows.isEmpty()) {
            throw XamPulseException.notFound();
        }
        boolean truncated = rows.size() > TenantScopedQueryBuilder.TRACE_SPAN_LIMIT;
        if (truncated) {
            rows = rows.subList(0, TenantScopedQueryBuilder.TRACE_SPAN_LIMIT);
        }
        Map<String, String> names = names(accountId);
        Map<String, DnsHit> peerNames = displayNames(scope, accountId, rows.stream().map(r -> Rows.s(r, "peer")).toList());
        long startUs = Long.MAX_VALUE;
        long endUs = Long.MIN_VALUE;
        for (Map<String, Object> r : rows) {
            long ts = Rows.l(r, "ts_us");
            startUs = Math.min(startUs, ts);
            endUs = Math.max(endUs, ts + Rows.l(r, "duration_ns") / 1000L);
        }
        List<XpApm.Span> spans = new ArrayList<>();
        Set<String> services = new HashSet<>();
        Set<String> ids = new HashSet<>();
        int errors = 0;
        for (Map<String, Object> r : rows) {
            ids.add(Rows.s(r, "span_id"));
        }
        int orphans = 0;
        for (Map<String, Object> r : rows) {
            long ts = Rows.l(r, "ts_us");
            String cid = Rows.s(r, "container_id");
            String parent = Rows.s(r, "parent_span_id");
            if (!parent.isEmpty() && !ids.contains(parent)) {
                orphans++;
            }
            services.add(Rows.s(r, "service"));
            if ("ERROR".equals(Rows.s(r, "status"))) {
                errors++;
            }
            int http = (int) Rows.l(r, "http_status");
            spans.add(new XpApm.Span(Rows.s(r, "span_id"), emptyToNull(parent), Rows.s(r, "service"), Rows.s(r, "name"), Rows.s(r, "kind"),
                    Instant.ofEpochSecond(ts / 1_000_000L, (ts % 1_000_000L) * 1000L), (ts - startUs) / 1000.0, Rows.l(r, "duration_ns") / 1e6,
                    Rows.s(r, "status"), emptyToNull(Rows.s(r, "status_message")), emptyToNull(Rows.s(r, "instance_id")), emptyToNull(cid),
                    cid.isEmpty() ? null : names.get(cid),
                    emptyToNull(Rows.s(r, "http_method")), emptyToNull(Rows.s(r, "http_route")), http == 0 ? null : http,
                    emptyToNull(Rows.s(r, "url_path")), emptyToNull(withName(peerNames, Rows.s(r, "peer"))), emptyToNull(Rows.s(r, "db_system")),
                    emptyToNull(Rows.s(r, "db_name")), emptyToNull(Rows.s(r, "db_statement")), emptyToNull(Rows.s(r, "messaging_system")),
                    emptyToNull(Rows.s(r, "exception_type")), emptyToNull(Rows.s(r, "exception_message")), emptyToNull(Rows.s(r, "exception_stack")),
                    Rows.stringMap(r.get("attrs")), Rows.stringMap(r.get("resource"))));
        }
        List<String> notes = new ArrayList<>();
        if (truncated) {
            notes.add("This trace has more than " + TenantScopedQueryBuilder.TRACE_SPAN_LIMIT + " spans; the first "
                    + TenantScopedQueryBuilder.TRACE_SPAN_LIMIT + " by start time are shown.");
        }
        if (orphans > 0) {
            notes.add(orphans + (orphans == 1 ? " span's parent was" : " spans' parents were")
                    + " not received (an uninstrumented caller, or a span still in flight); "
                    + (orphans == 1 ? "it is" : "they are") + " shown at the top level.");
        }
        return new XpApm.Trace(accountId, traceId, Instant.ofEpochSecond(startUs / 1_000_000L, (startUs % 1_000_000L) * 1000L),
                (endUs - startUs) / 1000.0, services.size(), errors, spans, truncated, notes);
    }

    // ---- helpers ----

    /** What DNS answers say an address is: the name it was looked up as last, and other names it also answered to. */
    record DnsHit(String name, List<String> others) {}

    /**
     * The names the agents saw these addresses looked up as (agent 1.6.0+), by address. Loopback, link-local AWS
     * addresses and host names are skipped; empty when nothing is known. A failed lookup only loses the names.
     */
    Map<String, DnsHit> dnsNames(QueryScope scope, java.util.Collection<String> peers) {
        List<String> ips = peers.stream().filter(p -> ApmPeers.isIp(p) && !ApmPeers.isLoopback(p) && ApmPeers.awsApi(p) == null)
                .distinct().limit(500).toList();
        Map<String, DnsHit> out = new HashMap<>();
        if (ips.isEmpty()) {
            return out;
        }
        Map<String, List<String>> byIp = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : executor.query(builder.apmDnsNames(scope, ips))) {
                String ip = Rows.s(r, "ip");
                String name = Rows.s(r, "name");
                if (!ApmPeers.restatesAddress(name, ip)) { // ip-10-30-21-26.compute.internal names nothing
                    byIp.computeIfAbsent(ip, k -> new ArrayList<>()).add(name); // newest first
                }
            }
        } catch (RuntimeException e) {
            log.debug("XamPulse APM: DNS names unavailable: {}", e.getMessage());
            return out;
        }
        byIp.forEach((ip, n) -> {
            if (!n.isEmpty() && !n.get(0).isEmpty()) {
                out.put(ip, new DnsHit(n.get(0), List.copyOf(n.subList(1, n.size()))));
            }
        });
        return out;
    }

    /** What owns these private addresses in the account; empty when nothing names them or the lookup is off. */
    Map<String, PrivateAddressNames.Owner> owners(long accountId, java.util.Collection<String> peers) {
        if (addressNames == null || peers.isEmpty()) {
            return Map.of();
        }
        try {
            return addressNames.owners(accountId, peers);
        } catch (RuntimeException e) {
            log.debug("XamPulse APM: address owners unavailable: {}", e.getMessage());
            return Map.of();
        }
    }

    /** DNS names, then what owns the private addresses DNS did not name, with a server's state: for the details. */
    Map<String, DnsHit> displayNames(QueryScope scope, long accountId, java.util.Collection<String> peers) {
        Map<String, DnsHit> out = new HashMap<>(dnsNames(scope, peers));
        owners(accountId, peers.stream().filter(p -> p != null && !out.containsKey(p)).distinct().toList())
                .forEach((ip, o) -> out.put(ip, new DnsHit(o.label(), List.of())));
        return out;
    }

    /** What an outside node named after an owner is, in words. */
    static String ownerNote(PrivateAddressNames.Owner o) {
        if (o.instanceId() == null) {
            return "In this AWS account (named from its network interface). XamPulse sees it only through the calls made to it.";
        }
        String state = o.state() == null || o.state().isBlank() ? "" : ", " + o.state().toLowerCase(java.util.Locale.ROOT);
        return "EC2 server in this account (" + o.instanceId() + state + "). No XamPulse agent reports from it, so it is seen only "
                + "through the calls made to it.";
    }

    /** An address as "name (address)" when DNS answers name it, else as it is. */
    static String withName(Map<String, DnsHit> names, String peer) {
        DnsHit h = peer == null ? null : names.get(peer);
        return h == null ? peer : h.name() + " (" + peer + ")";
    }

    private static String named(Map<Long, Map<String, DnsHit>> dns, Map<Long, Map<String, PrivateAddressNames.Owner>> owned, long account, String peer) {
        DnsHit h = dns.getOrDefault(account, Map.of()).get(peer);
        if (h != null) {
            return h.name();
        }
        PrivateAddressNames.Owner o = owned.getOrDefault(account, Map.of()).get(peer);
        return o == null ? peer : o.name();
    }

    /** The address or name in a node id: "ext:&lt;account&gt;:&lt;peer&gt;" (an IPv6 peer has colons of its own). */
    static String peerOfId(String id) {
        int a = id.indexOf(':');
        int b = a < 0 ? -1 : id.indexOf(':', a + 1);
        return b < 0 ? id : id.substring(b + 1);
    }

    /** Calls to what a grouped node stands for: summed calls and errors, the worst p95, and the regions seen. */
    static final class Agg {
        long calls;
        long errors;
        Double p95;
        final Set<String> regions = new java.util.TreeSet<>();

        void add(long c, long e, Double p, String region) {
            calls += c;
            errors += e;
            p95 = max(p95, p);
            if (region != null) {
                regions.add(region);
            }
        }

        String where() {
            if (regions.isEmpty()) {
                return "";
            }
            return regions.size() == 1 ? " · " + regions.iterator().next() : " · " + regions.size() + " regions";
        }
    }

    /**
     * Remote hosts beyond the {@link #MAX_REMOTE_HOSTS} busiest of an account (loopback ports apart: they have
     * {@link #MAX_LOOPBACK_PORTS} of their own) become one "N other hosts" node per place, so a host of the account's
     * network and one on the internet are never folded together; their calls are moved onto it (one edge per caller) and
     * they are listed as its members. A place with a single host past the limit keeps it.
     */
    static void foldLongTail(Map<String, XpApm.MapNode> nodes, Map<String, XpApm.MapEdge> edges, Map<String, Map<String, Agg>> members,
                             Map<String, String> places) {
        Map<String, Long> callsTo = new HashMap<>();
        edges.values().forEach(e -> callsTo.merge(e.to(), e.calls(), Long::sum));
        // Hosts only system processes call (the agent's own endpoints, a security agent's backend) are hidden with them
        // by default: they neither take one of the places nor fold, so the apps' own APIs keep all of them.
        Map<String, Boolean> byApp = new HashMap<>();
        edges.values().forEach(e -> {
            XpApm.MapNode from = nodes.get(e.from());
            byApp.merge(e.to(), from == null || !from.system(), Boolean::logicalOr);
        });
        Map<String, List<String>> byPool = new HashMap<>(); // account|pool -> its remote hosts
        nodes.values().stream().filter(n -> n.id().startsWith("ext:") && byApp.getOrDefault(n.id(), true)).forEach(n -> {
            boolean loop = ApmPeers.SAME_HOST.equals(places.get(n.id()));
            byPool.computeIfAbsent(n.accountId() + "|" + (loop ? "loopback" : "hosts"), k -> new ArrayList<>()).add(n.id());
        });
        byPool.forEach((pool, ids) -> {
            long account = Long.parseLong(pool.substring(0, pool.indexOf('|')));
            int keep = pool.endsWith("|loopback") ? MAX_LOOPBACK_PORTS : MAX_REMOTE_HOSTS;
            if (ids.size() <= keep + 1) {
                return; // folding one host into "1 other host" helps nobody
            }
            ids.sort(Comparator.comparingLong((String id) -> callsTo.getOrDefault(id, 0L)).reversed().thenComparing(id -> id));
            Map<String, List<String>> tails = new LinkedHashMap<>();
            ids.subList(keep, ids.size()).forEach(id -> tails.computeIfAbsent(places.getOrDefault(id, ApmPeers.INTERNET), k -> new ArrayList<>()).add(id));
            tails.forEach((where, tail) -> {
                if (tail.size() < 2) {
                    return;
                }
                String other = "ext-more:" + account + ":" + where;
                nodes.put(other, new XpApm.MapNode(other, tail.size() + (ApmPeers.SAME_HOST.equals(where) ? " other ports" : " other hosts"),
                        "EXTERNAL", account, null, null, null, null));
                places.put(other, where);
                foldInto(other, tail, nodes, edges, members.computeIfAbsent(other, k -> new LinkedHashMap<>()));
            });
        });
    }

    /** Moves the calls to {@code tail} onto {@code other} (one edge per caller) and lists the tail as its members. */
    private static void foldInto(String other, List<String> tail, Map<String, XpApm.MapNode> nodes, Map<String, XpApm.MapEdge> edges, Map<String, Agg> list) {
        Set<String> folded = new HashSet<>(tail);
        for (String id : tail) {
            list.computeIfAbsent(peerOfId(id), k -> new Agg());
            nodes.remove(id);
        }
        for (String key : new ArrayList<>(edges.keySet())) {
            XpApm.MapEdge e = edges.get(key);
            boolean into = folded.contains(e.to());
            if (!into && !folded.contains(e.from())) {
                continue;
            }
            edges.remove(key);
            String from = into ? e.from() : other;
            String to = into ? other : e.to();
            list.get(peerOfId(into ? e.to() : e.from())).add(e.calls(), e.errors(), e.p95Ms(), null);
            String k2 = from + ">" + to;
            XpApm.MapEdge prev = edges.get(k2);
            edges.put(k2, prev == null ? new XpApm.MapEdge(from, to, e.calls(), e.errors(), e.p95Ms(), e.measured())
                    : new XpApm.MapEdge(from, to, prev.calls() + e.calls(), prev.errors() + e.errors(), max(prev.p95Ms(), e.p95Ms()), prev.measured()));
        }
    }

    /** Entry points kept one by one per account; the quietest addresses of the account's network beyond them fold into one. */
    static final int MAX_ENTRY_POINTS = 8;
    static final String AWS_PLACE = "AWS";
    private static final java.time.format.DateTimeFormatter CALLERS_SINCE =
            java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'UTC'", java.util.Locale.ENGLISH).withZone(java.time.ZoneOffset.UTC);

    /**
     * The entry points: who sent the services on the map the requests that no traced service made (the callers table,
     * V015), as ENTRY nodes with a line to each service. A private address is named after what owns it, one card per
     * owner listing the addresses it called from (a load balancer has one in each zone); an address nothing names stays
     * as it is. Public addresses are one "Internet" card. The quietest addresses beyond {@link #MAX_ENTRY_POINTS} fold
     * into "N other addresses". Returns the first minute callers were recorded for every account on the map (the range
     * after now when one has none yet), or null when they cannot be read (a store without V015): then nothing is drawn.
     */
    private Instant entryPoints(QueryScope scope, Map<String, XpApm.MapNode> nodes, Map<String, XpApm.MapEdge> edges, Map<String, String> places,
                                Map<String, Map<String, Agg>> members) {
        List<ClickHouseExecutor.TenantRows> rows;
        List<ClickHouseExecutor.TenantRows> since;
        try {
            rows = executor.queryEach(scope, builder::apmCallers);
            since = executor.queryEach(scope.onEveryHost(), builder::apmCallersSince); // when counting began: account-wide
        } catch (RuntimeException e) {
            log.debug("XamPulse APM: callers unavailable: {}", e.getMessage());
            return null;
        }
        Instant first = Instant.EPOCH;
        for (ClickHouseExecutor.TenantRows tr : since) {
            if (tr.rows().isEmpty()) {
                continue; // an aggregate always answers one row: none means the store said nothing, so nothing is known
            }
            Map<String, Object> r = tr.rows().get(0);
            Instant t = Rows.l(r, "n_rows") > 0 ? Instant.ofEpochSecond(Rows.l(r, "first_min")) : scope.to().plusSeconds(60);
            first = t.isAfter(first) ? t : first;
        }
        for (ClickHouseExecutor.TenantRows tr : rows) {
            long account = tr.tenantId();
            Map<String, PrivateAddressNames.Owner> own = owners(account, tr.rows().stream().map(r -> Rows.s(r, "caller"))
                    .filter(c -> ApmPeers.isIp(c) && ApmPeers.isPrivate(c)).distinct().toList());
            for (Map<String, Object> r : tr.rows()) {
                String to = svcId(account, Rows.s(r, "service"));
                if (!nodes.containsKey(to)) {
                    continue; // a service beyond those the map lists
                }
                String caller = Rows.s(r, "caller");
                Entry in = entry(caller, own.get(caller));
                String id = "in:" + account + ":" + in.key();
                nodes.putIfAbsent(id, new XpApm.MapNode(id, in.label(), "ENTRY", account, null, null, null, null, false, List.of(), in.note()));
                places.put(id, in.place());
                long calls = Rows.l(r, "n_calls");
                long errors = Rows.l(r, "n_errors");
                Double p95 = Rows.dOrNull(r, "p95");
                if (in.member()) {
                    members.computeIfAbsent(id, k -> new LinkedHashMap<>()).computeIfAbsent(caller, k -> new Agg()).add(calls, errors, p95, null);
                }
                XpApm.MapEdge prev = edges.get(id + ">" + to);
                edges.put(id + ">" + to, prev == null ? new XpApm.MapEdge(id, to, calls, errors, p95, true)
                        : new XpApm.MapEdge(id, to, prev.calls() + calls, prev.errors() + errors, max(prev.p95Ms(), p95), true));
            }
            // The quietest addresses of the account's network beyond the busiest entry points fold into one card.
            Map<String, Long> sent = new HashMap<>();
            edges.values().stream().filter(e -> e.from().startsWith("in:" + account + ":")).forEach(e -> sent.merge(e.from(), e.calls(), Long::sum));
            if (sent.size() > MAX_ENTRY_POINTS + 1) {
                List<String> byCalls = sent.keySet().stream()
                        .sorted(Comparator.comparingLong((String id) -> sent.get(id)).reversed().thenComparing(id -> id)).toList();
                List<String> tail = byCalls.subList(MAX_ENTRY_POINTS, byCalls.size()).stream()
                        .filter(id -> ApmPeers.NETWORK.equals(places.get(id))).toList();
                if (tail.size() >= 2) {
                    String other = "in-more:" + account;
                    nodes.put(other, new XpApm.MapNode(other, tail.size() + " other addresses", "ENTRY", account, null, null, null, null, false, List.of(),
                            "The quietest callers in the account's network, folded into one card."));
                    places.put(other, ApmPeers.NETWORK);
                    Map<String, Agg> list = members.computeIfAbsent(other, k -> new LinkedHashMap<>());
                    for (String id : tail) {
                        XpApm.MapNode n = nodes.get(id);
                        members.remove(id);
                        list.computeIfAbsent(n.label(), k -> new Agg());
                        nodes.remove(id);
                        places.remove(id);
                        for (String key : new ArrayList<>(edges.keySet())) {
                            XpApm.MapEdge e = edges.get(key);
                            if (!e.from().equals(id)) {
                                continue;
                            }
                            edges.remove(key);
                            list.get(n.label()).add(e.calls(), e.errors(), e.p95Ms(), null);
                            XpApm.MapEdge prev = edges.get(other + ">" + e.to());
                            edges.put(other + ">" + e.to(), prev == null ? new XpApm.MapEdge(other, e.to(), e.calls(), e.errors(), e.p95Ms(), true)
                                    : new XpApm.MapEdge(other, e.to(), prev.calls() + e.calls(), prev.errors() + e.errors(), max(prev.p95Ms(), e.p95Ms()), true));
                        }
                    }
                }
            }
        }
        return first;
    }

    /** One entry point: its key in the node id, label, place and note; member: its card lists the addresses it called from. */
    record Entry(String key, String label, String place, String note, boolean member) {}

    /** What sent requests, from the caller the callers table recorded and, for a private address, what owns it. */
    static Entry entry(String caller, PrivateAddressNames.Owner owner) {
        if (caller.isEmpty()) {
            return new Entry("unrecorded", "Caller not recorded", "UNRECORDED",
                    "Requests whose span has no caller address (some tracers and SDKs do not record it).", false);
        }
        if (caller.equals("internet")) {
            return new Entry("internet", "Internet", ApmPeers.INTERNET,
                    "Requests from public addresses, all on one card: browsers, apps and other clients that reached the services "
                    + "without passing through anything that replaces their address.", false);
        }
        if (caller.equals("job")) {
            return new Entry("job", "Jobs and timers", "JOB",
                    "Work that no request started: scheduled jobs, timers and startup tasks, traced from their own first span.", false);
        }
        if (caller.startsWith("queue:")) {
            String system = caller.substring("queue:".length());
            return new Entry(caller, "unknown".equals(system) ? "Messages" : "Messages from " + system, "QUEUE",
                    "Messages the services took from a queue or topic.", false);
        }
        if (owner != null) {
            String note = owner.loadBalancer() ? "Load balancer in this AWS account (named from its network interface): the requests it passed on."
                    : owner.instanceId() == null ? "In this AWS account (named from its network interface)."
                    : "EC2 server in this account (" + owner.instanceId() + "). The requests came from a process there that sent no "
                      + "trace context: one the tracer does not trace, or one whose calls it could not link to the service.";
            return new Entry("own:" + owner.name(), owner.label(), owner.loadBalancer() ? "LOAD_BALANCER" : ApmPeers.NETWORK, note, true);
        }
        String where = ApmPeers.placeOf(caller);
        return new Entry("addr:" + caller, caller, where,
                ApmPeers.isIp(caller) ? "A private address that nothing in the account's AWS inventory or network interfaces names "
                        + "(a container network on the host, a peered network or another account)." : null, false);
    }

    private List<XpApm.TraceRow> traceRows(QueryScope scope, long accountId, TenantScopedQueryBuilder.TraceFilter filter,
                                           TenantScopedQueryBuilder.TraceSort sort, int limit) {
        return traceRowsOf(scope, accountId, executor.query(builder.traceSearch(scope, filter, sort, limit)));
    }

    /** Span rows (a trace search's or a call search's columns) as list rows, with how big each one's trace is. */
    private List<XpApm.TraceRow> traceRowsOf(QueryScope scope, long accountId, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, long[]> size = new HashMap<>();
        List<String> ids = rows.stream().map(r -> Rows.s(r, "trace_id")).distinct().toList();
        // A trace's other spans can start just after the range ends.
        QueryScope around = scope.withRange(scope.from(), scope.to().plus(Duration.ofMinutes(5)));
        for (Map<String, Object> r : executor.query(builder.traceSummaries(around, ids))) {
            size.put(Rows.s(r, "trace_id"), new long[] {Rows.l(r, "n_spans"), Rows.l(r, "n_services")});
        }
        Map<String, String> names = names(accountId);
        List<XpApm.TraceRow> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            long ts = Rows.l(r, "ts_us");
            String cid = Rows.s(r, "container_id");
            long[] sz = size.get(Rows.s(r, "trace_id"));
            int http = (int) Rows.l(r, "http_status");
            out.add(new XpApm.TraceRow(accountId, Rows.s(r, "trace_id"), Rows.s(r, "span_id"),
                    Instant.ofEpochSecond(ts / 1_000_000L, (ts % 1_000_000L) * 1000L), Rows.s(r, "service"), Rows.s(r, "name"),
                    Rows.l(r, "duration_ns") / 1e6, Rows.s(r, "status"), http == 0 ? null : http, emptyToNull(Rows.s(r, "instance_id")),
                    cid.isEmpty() ? null : names.get(cid), emptyToNull(Rows.s(r, "exception_type")),
                    sz == null ? null : (int) sz[0], sz == null ? null : (int) sz[1]));
        }
        return out;
    }

    private static XpApm.Service service(long accountId, Map<String, Object> r, double minutes) {
        long calls = Rows.l(r, "n_calls");
        long errors = Rows.l(r, "n_errors");
        long last = Rows.l(r, "last_min");
        return new XpApm.Service(accountId, Rows.s(r, "service"), calls, errors, pct(errors, calls), round(calls / minutes),
                calls == 0 ? null : Rows.dOrNull(r, "p50"), calls == 0 ? null : Rows.dOrNull(r, "p95"),
                calls == 0 ? null : Rows.dOrNull(r, "p99"), calls == 0 ? null : Rows.dOrNull(r, "mx_ms"),
                (int) Rows.l(r, "n_hosts"), last == 0 ? null : Instant.ofEpochSecond(last + 60));
    }

    private static XpApm.Operation operation(Map<String, Object> r, String kind, boolean entry, long heldKind, double entryTime) {
        boolean held = heldKind > 0;
        long calls = Rows.l(r, "n_calls");
        long errors = Rows.l(r, "n_errors");
        double time = Rows.d(r, "t_ms");
        int folded = Rows.l(r, "other") == 1 ? (int) Math.max(1, Rows.l(r, "n_folded")) : 0;
        String name = folded > 0 ? foldedName(folded, kind, entry) : Rows.s(r, "name");
        return new XpApm.Operation(name, kind, entry, emptyToNull(Rows.s(r, "db_system")), emptyToNull(Rows.s(r, "peer")),
                calls, errors, pct(errors, calls), round(time), held || entryTime <= 0 ? 0.0 : Math.min(100.0, round(time * 100.0 / entryTime)),
                calls == 0 ? null : Rows.dOrNull(r, "p50"), calls == 0 ? null : Rows.dOrNull(r, "p95"),
                calls == 0 ? null : Rows.dOrNull(r, "p99"), calls == 0 ? null : Rows.dOrNull(r, "mx_ms"), held, heldKind == 2, folded);
    }

    /** "37 more endpoints": the least busy operations of one kind, beyond what the page lists one by one. */
    static String foldedName(int n, String kind, boolean entry) {
        String what = entry ? ("SERVER".equals(kind) ? "endpoint" : "CONSUMER".equals(kind) ? "message handler" : "job")
                : "CLIENT".equals(kind) || "PRODUCER".equals(kind) ? "call" : "operation";
        return n + " more " + what + (n == 1 ? "" : "s") + " (fewest by time, together)";
    }

    private Map<String, String> names(long accountId) {
        if (containerNames == null) {
            return Map.of();
        }
        try {
            return containerNames.names(accountId);
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private static void ensureService(Map<String, XpApm.MapNode> nodes, long accountId, String service) {
        nodes.putIfAbsent(svcId(accountId, service), new XpApm.MapNode(svcId(accountId, service), service, "SERVICE", accountId, service,
                null, null, null, ApmPeers.isSystem(service), List.of()));
    }

    static String svcId(long accountId, String service) {
        return "svc:" + accountId + ":" + service;
    }

    /** A host outside the hosts in view, as the entry point its services' requests came from. */
    static String hostIn(long accountId, String instanceId) {
        return "in:" + accountId + ":host:" + instanceId;
    }

    /** A host outside the hosts in view, as the destination of the calls its services answered. */
    static String hostOut(long accountId, String instanceId) {
        return "host:" + accountId + ":" + instanceId;
    }

    /** What the Hosts page calls each host: its VM's name or EC2 Name tag, else its id. Never throws. */
    private Map<String, String> hostNames(long accountId, Collection<String> instanceIds) {
        Map<String, String> out = new HashMap<>();
        try {
            Map<String, com.xammer.cloud.xampulse.service.aws.Ec2FactsService.PeerKey> ec2 = topology == null ? Map.of() : topology.keys(accountId, instanceIds);
            Map<String, com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.AzureVm> azure = azureFacts == null
                    || instanceIds.stream().noneMatch(com.xammer.cloud.xampulse.service.platform.HostIds::isAzure) ? Map.of() : azureFacts.byHostId(accountId);
            for (String id : instanceIds) {
                out.put(id, HostQueryService.hostName(azure.get(id), ec2.get(id), id));
            }
        } catch (RuntimeException e) {
            log.debug("XamPulse APM: host names unavailable: {}", e.getMessage());
        }
        return out;
    }

    /** About 120 points across the range, on a step the queries accept. */
    static int stepFor(long rangeSeconds) {
        long want = Math.max(60, rangeSeconds / 120);
        for (int s : STEPS) {
            if (s >= want) {
                return s;
            }
        }
        return STEPS[STEPS.length - 1];
    }

    /**
     * The larger of two latencies, either of which may be unknown. Not a conditional expression: mixing Double and the
     * double of Math.max there unboxes the null branch (a NullPointerException on a line with no latency).
     */
    static Double max(Double a, Double b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return Math.max(a, b);
    }

    private static double pct(long part, long whole) {
        return whole == 0 ? 0.0 : round(part * 100.0 / whole);
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
