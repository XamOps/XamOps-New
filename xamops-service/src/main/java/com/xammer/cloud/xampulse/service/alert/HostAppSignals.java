package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.Cgroups;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
/**
 * The application on a host that is still up and reporting: a TCP port that stopped listening, and a service (a
 * systemd unit, or a long-running process outside one) that has no process any more or keeps crashing and restarting.
 * Read each minute from data the agent already sends: listening sockets ({@code xp.net.listening}) and process scrapes
 * ({@code process.memory.utilization} with {@code process.cgroup}).
 *
 * <p>What "normally there" means is learned per host from the 24 hours ending 15 minutes ago and kept in memory per
 * account for 15 minutes; nothing is stored. A port or service must be gone for 5 consecutive scrapes covering 5
 * minutes, so a restart or deploy that is back within that opens nothing; a crash-loop is 3 restarts in 15 minutes.
 * A host whose agent is gone, not ACTIVE, or whose own data is older than 3 minutes is never judged ("Host down"
 * covers it). Processes in containers are left to the container alerts.
 */
@Service("xpHostAppSignals")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class HostAppSignals {
    private static final Logger log = LoggerFactory.getLogger(HostAppSignals.class);
    static final Duration LEARN = Duration.ofHours(24);
    /** The learned period ends this long ago, so a problem that just started is not learned as normal. */
    static final Duration LEARN_GAP = Duration.ofMinutes(15);
    static final Duration CACHE_FOR = Duration.ofMinutes(15);
    static final Duration PORT_WINDOW = Duration.ofHours(2);
    static final Duration PROCESS_WINDOW = Duration.ofMinutes(30);
    /** The host's own listening or process data must be this recent. */
    static final long FRESH_SEC = 180;
    /** Gone for at least this many consecutive host scrapes covering at least PERSIST_SEC. */
    static final int PERSIST_SCRAPES = 5;
    static final long PERSIST_SEC = 300;
    /** Learned: present in 90% of the host's 5-minute buckets, over at least 72 of them (6 hours). */
    static final double LEARN_SHARE = 0.90;
    static final int LEARN_MIN_BUCKETS = 72;
    /** A service had one pid that lived this long: cron jobs and other short runs get a new pid each time. */
    static final long LONG_LIVED_SEC = Duration.ofHours(6).toSeconds();
    /** Before it stopped it was present in 80% of the host's scrapes of the live window, over at least 10. */
    static final double RAN_BEFORE_SHARE = 0.80;
    static final int RAN_BEFORE_SCRAPES = 10;
    static final int CRASH_RESTARTS = 3;
    static final long CRASH_WINDOW_SEC = Duration.ofMinutes(15).toSeconds();
    /** A port is back when its last minute is within this of the host's latest one. */
    static final long BACK_SEC = 60;
    /** Linux's ephemeral range starts here: a listener above it is a client library's, not a service's port. */
    static final int EPHEMERAL = 32768;
    static final int MAX_HOSTS = 500;
    /** Above this many learned executables the live read is not narrowed by name (the bound list would be too long). */
    static final int MAX_NAMES = 500;
    /** The XamPulse agent's own ports (OTLP gRPC, OTLP HTTP, health check). */
    static final Set<Integer> AGENT_PORTS = Set.of(4317, 4318, 13133);
    static final List<String> AGENT_PREFIXES = List.of("otelcol", "xampulse", "xamops", "beyla");
    /**
     * The container runtime's helpers (one docker-proxy per published port, one shim per container, runc while one
     * starts): they live in docker.service or containerd.service and get new pids on every redeploy. Containers have
     * their own alerts.
     */
    static final List<String> RUNTIME_HELPER_PREFIXES = List.of("docker-proxy", "containerd-shim", "runc:");
    static final Set<String> RUNTIME_HELPERS = Set.of("runc");
    static final Set<String> IGNORED_UNITS = Set.of("xampulse-agent.service", "xampulse-beyla.service", "xamops-agent.service",
            "xamops-disk-agent.service");
    static final List<String> IGNORED_UNIT_PREFIXES = List.of("user@", "run-", "session-");
    /** A port the host listened on for the last 24 hours. bind: all, loopback or address; process: may be empty. */
    record LearnedPort(String instanceId, int port, String bind, String process, double share) {
        String resourceKey() {
            return instanceId + "|port:" + port + "/" + bind;
        }
    }
    /** A service (unit != null) or a long-running process outside any unit that ran for the last 24 hours. */
    record LearnedService(String instanceId, String unit, String name, double share) {
        String resourceKey() {
            return resourceKey(instanceId, unit, name);
        }
        static String resourceKey(String instanceId, String unit, String name) {
            return unit != null ? instanceId + "|svc:" + unit + "/" + name : instanceId + "|proc:" + name;
        }
        String label() {
            return unit != null ? "The " + unit + " service (" + name + ")" : "The " + name + " process";
        }
    }
    record PortDown(LearnedPort port, String process, Instant stoppedAt, long closedMinutes) {}
    record PortResult(List<PortDown> down, Map<String, String> healthy) {
        static final PortResult EMPTY = new PortResult(List.of(), Map.of());
    }
    record ServiceDown(LearnedService service, Instant stoppedAt, long goneMinutes) {}
    record CrashLoop(LearnedService service, int restarts, Instant lastRestart) {}
    record ServiceResult(List<ServiceDown> down, List<CrashLoop> loops, Map<String, String> healthy) {
        static final ServiceResult EMPTY = new ServiceResult(List.of(), List.of(), Map.of());
    }
    private record Learned<T>(Instant at, List<T> items) {}
    private final ClickHouseExecutor executor;
    private final XpAgentRepository agents;
    private final Clock clock;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private final Map<Long, Learned<LearnedPort>> learnedPorts = new ConcurrentHashMap<>();
    private final Map<Long, Learned<LearnedService>> learnedServices = new ConcurrentHashMap<>();
    @Autowired
    public HostAppSignals(ClickHouseExecutor executor, XpAgentRepository agents) {
        this(executor, agents, Clock.systemUTC());
    }
    HostAppSignals(ClickHouseExecutor executor, XpAgentRepository agents, Clock clock) {
        this.executor = executor;
        this.agents = agents;
        this.clock = clock;
    }
    /**
     * Every port-stopped and service-down hit of the account now, with the resources judged healthy. {@code on} says
     * whether an alert is switched on; only those are read, and one that fails to read is left out of judged.
     */
    AppSignals.Reading read(Long accountId, Instant now, Function<String, Boolean> on) {
        boolean wantPorts = Boolean.TRUE.equals(on.apply(PredefinedAlertCatalog.PORT_STOPPED));
        boolean wantServices = Boolean.TRUE.equals(on.apply(PredefinedAlertCatalog.SERVICE_DOWN));
        if (!wantPorts && !wantServices) {
            return new AppSignals.Reading(List.of(), Map.of(), Set.of());
        }
        List<String> hosts = hosts(accountId);
        Set<String> judged = new HashSet<>();
        PortResult ports = null;
        ServiceResult services = null;
        if (wantPorts) {
            try {
                ports = hosts.isEmpty() ? PortResult.EMPTY : ports(accountId, hosts, now);
                judged.add(PredefinedAlertCatalog.PORT_STOPPED);
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined {} failed for account {}: {}", PredefinedAlertCatalog.PORT_STOPPED, accountId, e.getClass().getSimpleName());
            }
        }
        if (wantServices) {
            try {
                services = hosts.isEmpty() ? ServiceResult.EMPTY : services(accountId, hosts, now);
                judged.add(PredefinedAlertCatalog.SERVICE_DOWN);
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined {} failed for account {}: {}", PredefinedAlertCatalog.SERVICE_DOWN, accountId, e.getClass().getSimpleName());
            }
        }
        return reading(ports, services, judged);
    }
    /** The account's hosts that can be judged: agent ACTIVE and not gone. */
    private List<String> hosts(Long accountId) {
        List<String> out = new ArrayList<>();
        for (XpAgent a : agents.findByCloudAccountId(accountId)) {
            if ("ACTIVE".equals(a.getState()) && a.getGoneAt() == null && a.getInstanceId() != null && !a.getInstanceId().isBlank()
                    && !out.contains(a.getInstanceId())) {
                out.add(a.getInstanceId());
            }
        }
        Collections.sort(out);
        return out.size() > MAX_HOSTS ? out.subList(0, MAX_HOSTS) : out;
    }
    private QueryScope scope(Long accountId, Instant from, Instant to, List<String> hosts) {
        return new QueryScope(List.of(accountId), from, to, List.of(), hosts, List.of(), List.of());
    }
    private PortResult ports(Long accountId, List<String> hosts, Instant now) {
        List<LearnedPort> learned = learned(learnedPorts, accountId, () -> {
            QueryScope s = scope(accountId, now.minus(LEARN).minus(LEARN_GAP), now.minus(LEARN_GAP), hosts);
            return learnPorts(executor.query(builder.listeningCoverage(s)), executor.query(builder.listeningHostCoverage(s)));
        });
        if (learned.isEmpty()) {
            return PortResult.EMPTY;
        }
        QueryScope live = scope(accountId, now.minus(PORT_WINDOW), now, hosts);
        return judgePorts(learned, executor.query(builder.listeningRecent(live)), executor.query(builder.listeningHostMinutes(live)), now);
    }
    private ServiceResult services(Long accountId, List<String> hosts, Instant now) {
        List<LearnedService> learned = learned(learnedServices, accountId, () -> {
            QueryScope s = scope(accountId, now.minus(LEARN).minus(LEARN_GAP), now.minus(LEARN_GAP), hosts);
            return learnServices(executor.query(builder.processCoverage(s)), executor.query(builder.processHostCoverage(s)));
        });
        if (learned.isEmpty()) {
            return ServiceResult.EMPTY;
        }
        // Only the hosts and executables that have a learned service are read; the host's own scrape times come apart.
        Set<String> current = new HashSet<>(hosts);
        TreeSet<String> learnedHosts = new TreeSet<>();
        TreeSet<String> names = new TreeSet<>();
        for (LearnedService s : learned) {
            if (current.contains(s.instanceId())) {
                learnedHosts.add(s.instanceId());
                names.add(s.name());
            }
        }
        if (learnedHosts.isEmpty()) {
            return ServiceResult.EMPTY;
        }
        QueryScope live = scope(accountId, now.minus(PROCESS_WINDOW), now, List.copyOf(learnedHosts));
        List<Map<String, Object>> scrapes = executor.query(builder.processScrapes(live, names.size() <= MAX_NAMES ? names : List.of()));
        List<Map<String, Object>> hostScrapes = executor.query(builder.processHostScrapes(live));
        if (scrapes.size() >= TenantScopedQueryBuilder.PROCESS_SCRAPES_LIMIT) {
            Cut cut = cut(scrapes, hostScrapes);
            log.warn("XamPulse predefined {} for account {}: process scrapes cut at {} rows; {} of {} hosts not judged this minute",
                    PredefinedAlertCatalog.SERVICE_DOWN, accountId, scrapes.size(), learnedHosts.size() - cut.judgedHosts(), learnedHosts.size());
            scrapes = cut.scrapes();
            hostScrapes = cut.hostScrapes();
        }
        return judgeServices(learned, scrapes, hostScrapes, now);
    }
    /** What is left to judge of a cut read, and how many hosts that is. */
    record Cut(List<Map<String, Object>> scrapes, List<Map<String, Object>> hostScrapes, int judgedHosts) {}
    /**
     * A read cut at the row limit (rows ordered by host, then time): the last host in it may be incomplete and the hosts
     * after it are missing, so only the hosts before the last one are judged; the others get neither hits nor recovery.
     */
    static Cut cut(List<Map<String, Object>> scrapes, List<Map<String, Object>> hostScrapes) {
        if (scrapes.isEmpty()) {
            return new Cut(List.of(), List.of(), 0);
        }
        String last = Rows.s(scrapes.get(scrapes.size() - 1), "instance_id");
        List<Map<String, Object>> kept = new ArrayList<>();
        Set<String> complete = new HashSet<>();
        for (Map<String, Object> r : scrapes) {
            String instance = Rows.s(r, "instance_id");
            if (!instance.equals(last)) {
                kept.add(r);
                complete.add(instance);
            }
        }
        List<Map<String, Object>> hostsKept = new ArrayList<>();
        for (Map<String, Object> r : hostScrapes) {
            if (complete.contains(Rows.s(r, "instance_id"))) {
                hostsKept.add(r);
            }
        }
        return new Cut(kept, hostsKept, complete.size());
    }
    private interface Learn<T> {
        List<T> get();
    }
    /** The account's learned set, read again when older than 15 minutes; a failed read is not cached. */
    private <T> List<T> learned(Map<Long, Learned<T>> cache, Long accountId, Learn<T> learn) {
        Instant at = clock.instant();
        Learned<T> c = cache.get(accountId);
        if (c != null && Duration.between(c.at(), at).compareTo(CACHE_FOR) < 0) {
            return c.items();
        }
        List<T> items = List.copyOf(learn.get());
        cache.put(accountId, new Learned<>(at, items));
        return items;
    }
    // ---- judging (static, over rows, so tests feed rows directly) ----
    /** Ports listening in 90% of the host's 5-minute buckets of the learned period (rows of listeningCoverage / listeningHostCoverage). */
    static List<LearnedPort> learnPorts(List<Map<String, Object>> coverageRows, List<Map<String, Object>> hostRows) {
        Map<String, Long> hostBuckets = new HashMap<>();
        for (Map<String, Object> r : hostRows) {
            hostBuckets.merge(Rows.s(r, "instance_id"), Rows.l(r, "buckets"), Math::max);
        }
        List<LearnedPort> out = new ArrayList<>();
        for (Map<String, Object> r : coverageRows) {
            String instance = Rows.s(r, "instance_id");
            Long hb = hostBuckets.get(instance);
            int port = port(Rows.s(r, "port"));
            String bind = Rows.s(r, "bind").isBlank() ? "address" : Rows.s(r, "bind");
            String process = Rows.s(r, "process");
            if (instance.isBlank() || hb == null || hb < LEARN_MIN_BUCKETS || port <= 0 || port >= EPHEMERAL || ignoredSocket(port, bind, process)) {
                continue;
            }
            double share = Math.min(1.0, (double) Rows.l(r, "buckets") / hb);
            if (share >= LEARN_SHARE) {
                out.add(new LearnedPort(instance, port, bind, process, share));
            }
        }
        return out;
    }
    static boolean ignoredSocket(int port, String bind, String process) {
        return AGENT_PORTS.contains(port) || agentName(process) || ("loopback".equals(bind) && port == 53);
    }
    /**
     * Learned ports gone for 5 host minutes covering 5 minutes after being there in 80% of the host's minutes before,
     * and those back (rows of listeningRecent / listeningHostMinutes over the live window).
     */
    static PortResult judgePorts(List<LearnedPort> learned, List<Map<String, Object>> recentRows, List<Map<String, Object>> hostMinuteRows, Instant now) {
        Map<String, TreeSet<Long>> hostMinutes = new HashMap<>();
        for (Map<String, Object> r : hostMinuteRows) {
            TreeSet<Long> set = hostMinutes.computeIfAbsent(Rows.s(r, "instance_id"), k -> new TreeSet<>());
            for (String m : Rows.s(r, "minutes").split(",")) {
                long v = number(m);
                if (v > 0) {
                    set.add(v);
                }
            }
        }
        Map<String, Map<String, Object>> recent = new HashMap<>();
        for (Map<String, Object> r : recentRows) {
            String bind = Rows.s(r, "bind").isBlank() ? "address" : Rows.s(r, "bind");
            recent.put(Rows.s(r, "instance_id") + "|port:" + port(Rows.s(r, "port")) + "/" + bind, r);
        }
        List<PortDown> down = new ArrayList<>();
        Map<String, String> healthy = new LinkedHashMap<>();
        long nowSec = now.getEpochSecond();
        for (LearnedPort p : learned) {
            TreeSet<Long> minutes = hostMinutes.get(p.instanceId());
            if (minutes == null || minutes.isEmpty() || minutes.last() < nowSec - FRESH_SEC) {
                continue; // no fresh listening data from the host: "Host down" covers it
            }
            Map<String, Object> row = recent.get(p.resourceKey());
            if (row == null) {
                continue; // not seen in the live window: nothing to compare against
            }
            long latest = minutes.last();
            long last = Rows.l(row, "last_ts");
            if (latest - last <= BACK_SEC) {
                healthy.put(AppSignals.healthKey(PredefinedAlertCatalog.PORT_STOPPED, p.resourceKey()), "Port " + p.port() + " is listening again.");
                continue;
            }
            java.util.NavigableSet<Long> after = minutes.tailSet(last, false);
            int before = minutes.headSet(last, true).size();
            if (after.size() >= PERSIST_SCRAPES && latest - last >= PERSIST_SEC && before >= RAN_BEFORE_SCRAPES
                    && Rows.l(row, "minutes") >= RAN_BEFORE_SHARE * before) {
                String process = Rows.s(row, "process").isBlank() ? p.process() : Rows.s(row, "process");
                down.add(new PortDown(p, process, Instant.ofEpochSecond(after.first()), (latest - last) / 60));
            }
        }
        return new PortResult(down, healthy);
    }
    /**
     * Services and long-running processes in 90% of the host's 5-minute process buckets of the learned period, one pid
     * of which lived 6 hours and never missing for 5 minutes or more while the host reported (more such gaps than the
     * host's own) (rows of processCoverage / processHostCoverage). Containers, the agent and the container runtime's
     * helpers are left out.
     */
    static List<LearnedService> learnServices(List<Map<String, Object>> coverageRows, List<Map<String, Object>> hostRows) {
        Map<String, Long> hostBuckets = new HashMap<>();
        Map<String, Long> hostGaps = new HashMap<>();
        for (Map<String, Object> r : hostRows) {
            hostBuckets.merge(Rows.s(r, "instance_id"), Rows.l(r, "buckets"), Math::max);
            hostGaps.merge(Rows.s(r, "instance_id"), Rows.l(r, "gaps"), Math::max);
        }
        Map<String, long[]> byIdentity = new LinkedHashMap<>(); // buckets, longest life, absences of 5 minutes or more
        Map<String, LearnedService> identities = new LinkedHashMap<>();
        for (Map<String, Object> r : coverageRows) {
            String instance = Rows.s(r, "instance_id");
            String name = Rows.s(r, "name");
            Cgroups.Where where = Cgroups.parse(Rows.s(r, "cg"));
            if (instance.isBlank() || name.isBlank() || where.containerId() != null || ignoredProcess(where.unit(), name)) {
                continue;
            }
            String key = LearnedService.resourceKey(instance, where.unit(), name);
            identities.putIfAbsent(key, new LearnedService(instance, where.unit(), name, 0));
            long[] v = byIdentity.computeIfAbsent(key, k -> new long[3]);
            v[0] = Math.max(v[0], Rows.l(r, "buckets"));
            v[1] = Math.max(v[1], Rows.l(r, "longest_life"));
            v[2] = Math.max(v[2], Rows.l(r, "gaps"));
        }
        List<LearnedService> out = new ArrayList<>();
        identities.forEach((key, s) -> {
            Long hb = hostBuckets.get(s.instanceId());
            long[] v = byIdentity.get(key);
            if (hb == null || hb < LEARN_MIN_BUCKETS || v[1] < LONG_LIVED_SEC) {
                return;
            }
            if (v[2] > hostGaps.getOrDefault(s.instanceId(), 0L)) {
                // Missing for 5 minutes or more while the host reported (a small process the T1 tier drops under 1%
                // memory): the alert would fire on it, so it is not a service to watch.
                return;
            }
            double share = Math.min(1.0, (double) v[0] / hb);
            if (share >= LEARN_SHARE) {
                out.add(new LearnedService(s.instanceId(), s.unit(), s.name(), share));
            }
        });
        return out;
    }
    static boolean ignoredProcess(String unit, String name) {
        if (agentName(name) || runtimeHelper(name)) {
            return true;
        }
        if (unit == null) {
            return false;
        }
        return IGNORED_UNITS.contains(unit) || IGNORED_UNIT_PREFIXES.stream().anyMatch(unit::startsWith);
    }
    /**
     * Learned services with no process for 5 host scrapes covering 5 minutes (after being in 80% of the host's scrapes
     * before), those restarted 3 times in 15 minutes (a restart: two consecutive scrapes of it with no pid in common),
     * and those running now (rows of processScrapes over the live window). Down wins over crash-looping.
     */
    static ServiceResult judgeServices(List<LearnedService> learned, List<Map<String, Object>> scrapeRows, Instant now) {
        return judgeServices(learned, scrapeRows, List.of(), now);
    }
    /** As above, with the host's own scrape times (rows of processHostScrapes) added to those seen in the scrape rows. */
    static ServiceResult judgeServices(List<LearnedService> learned, List<Map<String, Object>> scrapeRows, List<Map<String, Object>> hostScrapeRows,
                                       Instant now) {
        Map<String, TreeSet<Long>> hostScrapes = new HashMap<>();
        for (Map<String, Object> r : hostScrapeRows) {
            String instance = Rows.s(r, "instance_id");
            if (instance.isBlank()) {
                continue;
            }
            for (String t : Rows.s(r, "scrapes").split(",")) {
                long v = number(t);
                if (v > 0) {
                    hostScrapes.computeIfAbsent(instance, k -> new TreeSet<>()).add(v);
                }
            }
        }
        Map<String, TreeMap<Long, Set<String>>> seen = new HashMap<>();
        for (Map<String, Object> r : scrapeRows) {
            String instance = Rows.s(r, "instance_id");
            long t = Rows.l(r, "t");
            if (instance.isBlank() || t <= 0) {
                continue;
            }
            hostScrapes.computeIfAbsent(instance, k -> new TreeSet<>()).add(t);
            Cgroups.Where where = Cgroups.parse(Rows.s(r, "cg"));
            String name = Rows.s(r, "name");
            if (where.containerId() != null || name.isBlank()) {
                continue;
            }
            Set<String> pids = seen.computeIfAbsent(LearnedService.resourceKey(instance, where.unit(), name), k -> new TreeMap<>())
                    .computeIfAbsent(t, k -> new LinkedHashSet<>());
            for (String pid : Rows.s(r, "pids").split(",")) {
                if (!pid.isBlank()) {
                    pids.add(pid.trim());
                }
            }
        }
        List<ServiceDown> down = new ArrayList<>();
        List<CrashLoop> loops = new ArrayList<>();
        Map<String, String> healthy = new LinkedHashMap<>();
        long nowSec = now.getEpochSecond();
        for (LearnedService s : learned) {
            TreeSet<Long> scrapes = hostScrapes.get(s.instanceId());
            if (scrapes == null || scrapes.isEmpty() || scrapes.last() < nowSec - FRESH_SEC) {
                continue; // no fresh process data from the host
            }
            TreeMap<Long, Set<String>> mine = seen.get(s.resourceKey());
            if (mine == null || mine.isEmpty()) {
                continue; // not seen in the live window: nothing to compare against
            }
            long latest = scrapes.last();
            long last = mine.lastKey();
            java.util.NavigableSet<Long> after = scrapes.tailSet(last, false);
            int before = scrapes.headSet(last, true).size();
            if (after.size() >= PERSIST_SCRAPES && latest - last >= PERSIST_SEC && before >= RAN_BEFORE_SCRAPES
                    && mine.size() >= RAN_BEFORE_SHARE * before) {
                down.add(new ServiceDown(s, Instant.ofEpochSecond(after.first()), (latest - last) / 60));
                continue;
            }
            List<Long> restarts = new ArrayList<>();
            Set<String> previous = null;
            for (Map.Entry<Long, Set<String>> e : mine.entrySet()) {
                if (previous != null && Collections.disjoint(previous, e.getValue()) && e.getKey() > nowSec - CRASH_WINDOW_SEC) {
                    restarts.add(e.getKey());
                }
                previous = e.getValue();
            }
            if (restarts.size() >= CRASH_RESTARTS) {
                loops.add(new CrashLoop(s, restarts.size(), Instant.ofEpochSecond(restarts.get(restarts.size() - 1))));
            } else if (last == latest) {
                healthy.put(AppSignals.healthKey(PredefinedAlertCatalog.SERVICE_DOWN, s.resourceKey()), s.label() + " is running again.");
            }
        }
        return new ServiceResult(down, loops, healthy);
    }
    /** The hits with their text; a port's text names its service when that is down too, and the other way round. */
    static AppSignals.Reading reading(PortResult ports, ServiceResult services, Set<String> judged) {
        List<AppSignals.Hit> hits = new ArrayList<>();
        Map<String, String> healthy = new LinkedHashMap<>();
        if (ports != null) {
            for (PortDown d : ports.down()) {
                hits.add(new AppSignals.Hit(PredefinedAlertCatalog.PORT_STOPPED, d.port().resourceKey(), d.port().instanceId(),
                        portText(d) + serviceOfPort(d, services), d.stoppedAt(), true));
            }
            healthy.putAll(ports.healthy());
        }
        if (services != null) {
            for (ServiceDown d : services.down()) {
                hits.add(new AppSignals.Hit(PredefinedAlertCatalog.SERVICE_DOWN, d.service().resourceKey(), d.service().instanceId(),
                        serviceDownText(d) + portsOfService(d.service(), ports), d.stoppedAt(), true));
            }
            for (CrashLoop c : services.loops()) {
                hits.add(new AppSignals.Hit(PredefinedAlertCatalog.SERVICE_DOWN, c.service().resourceKey(), c.service().instanceId(),
                        crashLoopText(c), c.lastRestart(), true));
            }
            healthy.putAll(services.healthy());
        }
        return new AppSignals.Reading(hits, healthy, judged);
    }
    static String portText(PortDown d) {
        LearnedPort p = d.port();
        String process = d.process() == null || d.process().isBlank() ? "" : " (" + d.process() + ")";
        return "Port " + p.port() + process + " stopped listening " + bindWords(p.bind()) + " at " + AppSignals.hhmm(d.stoppedAt())
                + ": closed for " + minutes(d.closedMinutes()) + " (alert after 5 minutes; it was listening in " + pct(p.share())
                + " of the last 24 hours).";
    }
    static String serviceDownText(ServiceDown d) {
        return d.service().label() + " stopped at " + AppSignals.hhmm(d.stoppedAt()) + ": no process for " + minutes(d.goneMinutes())
                + " (alert after 5 minutes; it ran in " + pct(d.service().share()) + " of the last 24 hours).";
    }
    static String crashLoopText(CrashLoop c) {
        return c.service().label() + " crashed and restarted " + c.restarts() + " times in the last 15 minutes (alert at 3; it ran in "
                + pct(c.service().share()) + " of the last 24 hours); last restart at " + AppSignals.hhmm(c.lastRestart()) + ".";
    }
    private static String serviceOfPort(PortDown d, ServiceResult services) {
        if (services == null || d.process() == null || d.process().isBlank()) {
            return "";
        }
        for (ServiceDown s : services.down()) {
            if (s.service().instanceId().equals(d.port().instanceId()) && sameProcess(d.process(), s.service().name())) {
                return " " + s.service().label() + " stopped at " + AppSignals.hhmm(s.stoppedAt()) + ".";
            }
        }
        for (CrashLoop c : services.loops()) {
            if (c.service().instanceId().equals(d.port().instanceId()) && sameProcess(d.process(), c.service().name())) {
                return " " + c.service().label() + " crashed " + c.restarts() + " times in the last 15 minutes.";
            }
        }
        return "";
    }
    private static String portsOfService(LearnedService s, PortResult ports) {
        if (ports == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (PortDown d : ports.down()) {
            if (d.port().instanceId().equals(s.instanceId()) && d.process() != null && sameProcess(d.process(), s.name())) {
                out.append(" Port ").append(d.port().port()).append(" stopped listening at ").append(AppSignals.hhmm(d.stoppedAt())).append('.');
            }
        }
        return out.toString();
    }
    /** The socket's process name is the kernel's (at most 15 characters); the scrape's is the executable's full name. */
    static boolean sameProcess(String socketProcess, String executable) {
        if (socketProcess == null || executable == null || socketProcess.isBlank() || executable.isBlank()) {
            return false;
        }
        String a = socketProcess.toLowerCase(Locale.ROOT);
        String b = executable.toLowerCase(Locale.ROOT);
        return a.equals(b) || (a.length() == 15 && b.startsWith(a)) || (b.length() == 15 && a.startsWith(b));
    }
    private static String bindWords(String bind) {
        return switch (bind) {
            case "all" -> "on all addresses";
            case "loopback" -> "on loopback only";
            default -> "on one address";
        };
    }
    static boolean runtimeHelper(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        return RUNTIME_HELPERS.contains(n) || RUNTIME_HELPER_PREFIXES.stream().anyMatch(n::startsWith);
    }
    private static boolean agentName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        return AGENT_PREFIXES.stream().anyMatch(n::startsWith);
    }
    private static String minutes(long m) {
        return m == 1 ? "1 minute" : m + " minutes";
    }
    /** Rounded down, so a port missing from a few buckets never reads 100%. */
    private static String pct(double share) {
        return (long) Math.floor(share * 100.0) + "%";
    }
    private static int port(String s) {
        long v = number(s);
        return v > 0 && v <= 65535 ? (int) v : -1;
    }
    private static long number(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
