package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
/** Port stopped and service crashed on a host that is still up, judged from rows built here. */
class HostAppSignalsTest {
    private static final Instant NOW = Instant.parse("2026-02-01T10:48:00Z");
    private static final long N = NOW.getEpochSecond();
    private static final String UNIT_CG = "0::/system.slice/checkout.service";
    private static final String CONTAINER_CG = "0::/system.slice/docker-" + "a".repeat(64) + ".scope";
    private static final HostAppSignals.LearnedPort PORT = new HostAppSignals.LearnedPort("i-1", 8080, "all", "java", 0.995);
    private static final HostAppSignals.LearnedService SERVICE = new HostAppSignals.LearnedService("i-1", "checkout.service", "java", 0.995);
    // ---- rows ----
    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
    /** The host's listening minutes from {@code fromAgo} to {@code toAgo} seconds before now, one a minute. */
    private static Map<String, Object> hostMinutes(String instance, long fromAgo, long toAgo) {
        StringJoiner j = new StringJoiner(",");
        for (long t = N - fromAgo; t <= N - toAgo; t += 60) {
            j.add(Long.toString(t));
        }
        return row("instance_id", instance, "minutes", j.toString());
    }
    /** A port last seen {@code lastAgo} seconds before now, present every minute of the window until then. */
    private static Map<String, Object> recent(String instance, int port, String bind, long lastAgo, String process) {
        long minutes = (7140 - lastAgo) / 60 + 1;
        return row("instance_id", instance, "port", Integer.toString(port), "bind", bind, "last_ts", N - lastAgo, "minutes", minutes, "process", process);
    }
    private static List<Map<String, Object>> scrapes(String instance, String cg, String name, long fromAgo, long toAgo, String pids) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (long t = N - fromAgo; t <= N - toAgo; t += 30) {
            out.add(row("instance_id", instance, "cg", cg, "name", name, "t", t, "pids", pids));
        }
        return out;
    }
    /** Every scrape of the host carries some process: sshd, the whole 30 minutes. */
    private static List<Map<String, Object>> hostScrapes(String instance, long toAgo) {
        return scrapes(instance, "0::/system.slice/ssh.service", "sshd", 1800, toAgo, "1");
    }
    private static HostAppSignals.PortResult ports(long lastAgo) {
        return HostAppSignals.judgePorts(List.of(PORT), List.of(recent("i-1", 8080, "all", lastAgo, "java")), List.of(hostMinutes("i-1", 7140, 0)), NOW);
    }
    // ---- port stopped ----
    @Test
    void aLearnedPortGoneForFiveMinutesFiresWithItsNumbersInTheText() {
        HostAppSignals.PortResult r = ports(300);
        assertEquals(1, r.down().size());
        HostAppSignals.PortDown d = r.down().get(0);
        assertEquals(NOW.minusSeconds(240), d.stoppedAt(), "the first host minute without it");
        AppSignals.Reading reading = HostAppSignals.reading(r, null, Set.of(PredefinedAlertCatalog.PORT_STOPPED));
        AppSignals.Hit hit = reading.hits().get(0);
        assertEquals(PredefinedAlertCatalog.PORT_STOPPED, hit.key());
        assertEquals("i-1|port:8080/all", hit.resourceKey());
        assertEquals("i-1", hit.instanceId());
        assertTrue(hit.immediate());
        assertEquals("Port 8080 (java) stopped listening on all addresses at 10:44 UTC: closed for 5 minutes (alert after 5 minutes;"
                + " it was listening in 99% of the last 24 hours).", hit.text());
        assertTrue(r.healthy().isEmpty());
    }
    @Test
    void aPortBackWithinFiveMinutesOpensNothingAndOneBackIsHealthy() {
        HostAppSignals.PortResult four = ports(240);
        assertTrue(four.down().isEmpty(), "a deploy that is back within the window");
        assertTrue(four.healthy().isEmpty(), "not back yet either");
        HostAppSignals.PortResult back = ports(0);
        assertTrue(back.down().isEmpty());
        assertEquals("Port 8080 is listening again.", back.healthy().get(AppSignals.healthKey(PredefinedAlertCatalog.PORT_STOPPED, "i-1|port:8080/all")));
    }
    @Test
    void aStaleHostOrAPortNeverSeenInTheWindowIsNotJudged() {
        HostAppSignals.PortResult stale = HostAppSignals.judgePorts(List.of(PORT), List.of(recent("i-1", 8080, "all", 900, "java")),
                List.of(hostMinutes("i-1", 7140, 240)), NOW);
        assertTrue(stale.down().isEmpty());
        assertTrue(stale.healthy().isEmpty());
        HostAppSignals.PortResult unseen = HostAppSignals.judgePorts(List.of(PORT), List.of(), List.of(hostMinutes("i-1", 7140, 0)), NOW);
        assertTrue(unseen.down().isEmpty());
        HostAppSignals.PortResult unlearned = HostAppSignals.judgePorts(List.of(PORT), List.of(recent("i-1", 9090, "all", 600, "java"),
                recent("i-1", 8080, "all", 0, "java")), List.of(hostMinutes("i-1", 7140, 0)), NOW);
        assertTrue(unlearned.down().isEmpty(), "9090 was never learned");
    }
    @Test
    void aPortThatWasNotRunningBeforeItStoppedDoesNotFire() {
        Map<String, Object> flaky = recent("i-1", 8080, "all", 600, "java");
        flaky.put("minutes", 40L); // 40 of the host's 110 minutes up to its last sighting
        assertTrue(HostAppSignals.judgePorts(List.of(PORT), List.of(flaky), List.of(hostMinutes("i-1", 7140, 0)), NOW).down().isEmpty());
    }
    @Test
    void onlySteadyTcpPortsOfTheApplicationAreLearned() {
        List<Map<String, Object>> hosts = List.of(row("instance_id", "i-1", "buckets", 288L), row("instance_id", "i-2", "buckets", 60L));
        List<HostAppSignals.LearnedPort> learned = HostAppSignals.learnPorts(List.of(
                row("instance_id", "i-1", "port", "8080", "bind", "all", "buckets", 288L, "process", "java"),
                row("instance_id", "i-1", "port", "3000", "bind", "loopback", "buckets", 287L, "process", "node"),
                row("instance_id", "i-1", "port", "9000", "bind", "all", "buckets", 200L, "process", "php-fpm"),
                row("instance_id", "i-1", "port", "40000", "bind", "all", "buckets", 288L, "process", "java"),
                row("instance_id", "i-1", "port", "4318", "bind", "all", "buckets", 288L, "process", ""),
                row("instance_id", "i-1", "port", "8888", "bind", "all", "buckets", 288L, "process", "otelcol-contrib"),
                row("instance_id", "i-1", "port", "53", "bind", "loopback", "buckets", 288L, "process", "systemd-resolve"),
                row("instance_id", "i-2", "port", "80", "bind", "all", "buckets", 60L, "process", "nginx")), hosts);
        assertEquals(List.of("i-1|port:8080/all", "i-1|port:3000/loopback"), learned.stream().map(HostAppSignals.LearnedPort::resourceKey).toList());
        HostAppSignals.PortResult r = HostAppSignals.judgePorts(learned, List.of(recent("i-1", 8080, "all", 0, "java"),
                recent("i-1", 3000, "loopback", 360, "node")), List.of(hostMinutes("i-1", 7140, 0)), NOW);
        assertEquals(1, r.down().size(), "the app behind nginx on loopback still alerts");
        assertTrue(HostAppSignals.portText(r.down().get(0)).startsWith("Port 3000 (node) stopped listening on loopback only at 10:43 UTC"));
    }
    // ---- service down / crash-looping ----
    @Test
    void aLearnedServiceWithNoProcessForFiveMinutesFires() {
        List<Map<String, Object>> rows = new ArrayList<>(hostScrapes("i-1", 0));
        rows.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 300, "100"));
        HostAppSignals.ServiceResult r = HostAppSignals.judgeServices(List.of(SERVICE), rows, NOW);
        assertEquals(1, r.down().size());
        assertEquals(NOW.minusSeconds(270), r.down().get(0).stoppedAt());
        AppSignals.Hit hit = HostAppSignals.reading(null, r, Set.of(PredefinedAlertCatalog.SERVICE_DOWN)).hits().get(0);
        assertEquals("i-1|svc:checkout.service/java", hit.resourceKey());
        assertEquals("The checkout.service service (java) stopped at 10:43 UTC: no process for 5 minutes (alert after 5 minutes;"
                + " it ran in 99% of the last 24 hours).", hit.text());
        // 4.5 minutes is not yet enough
        List<Map<String, Object>> shorter = new ArrayList<>(hostScrapes("i-1", 0));
        shorter.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 270, "100"));
        assertTrue(HostAppSignals.judgeServices(List.of(SERVICE), shorter, NOW).down().isEmpty());
    }
    @Test
    void oneRestartThatComesBackIsHealthyAndThreeAreACrashLoop() {
        List<Map<String, Object>> once = new ArrayList<>(hostScrapes("i-1", 0));
        once.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 600, "100"));
        once.addAll(scrapes("i-1", UNIT_CG, "java", 540, 0, "200"));
        HostAppSignals.ServiceResult r1 = HostAppSignals.judgeServices(List.of(SERVICE), once, NOW);
        assertTrue(r1.down().isEmpty());
        assertTrue(r1.loops().isEmpty());
        assertEquals("The checkout.service service (java) is running again.",
                r1.healthy().get(AppSignals.healthKey(PredefinedAlertCatalog.SERVICE_DOWN, "i-1|svc:checkout.service/java")));
        List<Map<String, Object>> loop = new ArrayList<>(hostScrapes("i-1", 0));
        loop.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 720, "100"));
        loop.addAll(scrapes("i-1", UNIT_CG, "java", 690, 480, "101"));
        loop.addAll(scrapes("i-1", UNIT_CG, "java", 450, 240, "102"));
        loop.addAll(scrapes("i-1", UNIT_CG, "java", 210, 0, "103"));
        HostAppSignals.ServiceResult r3 = HostAppSignals.judgeServices(List.of(SERVICE), loop, NOW);
        assertEquals(1, r3.loops().size());
        assertTrue(r3.healthy().isEmpty(), "a crash-looping service is not healthy");
        AppSignals.Hit hit = HostAppSignals.reading(null, r3, Set.of(PredefinedAlertCatalog.SERVICE_DOWN)).hits().get(0);
        assertEquals(NOW.minusSeconds(210), hit.sourceAt(), "the latest restart");
        assertEquals("The checkout.service service (java) crashed and restarted 3 times in the last 15 minutes (alert at 3;"
                + " it ran in 99% of the last 24 hours); last restart at 10:44 UTC.", hit.text());
    }
    @Test
    void aWorkerPidChangingUnderAMasterThatStaysIsNoRestart() {
        List<Map<String, Object>> rows = new ArrayList<>(hostScrapes("i-1", 0));
        rows.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 600, "1,100"));
        rows.addAll(scrapes("i-1", UNIT_CG, "java", 570, 300, "1,101"));
        rows.addAll(scrapes("i-1", UNIT_CG, "java", 270, 0, "1,102"));
        HostAppSignals.ServiceResult r = HostAppSignals.judgeServices(List.of(SERVICE), rows, NOW);
        assertTrue(r.loops().isEmpty());
        assertFalse(r.healthy().isEmpty());
    }
    @Test
    void aStaleHostIsNotJudgedForServices() {
        List<Map<String, Object>> rows = new ArrayList<>(hostScrapes("i-1", 240));
        rows.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 900, "100"));
        HostAppSignals.ServiceResult r = HostAppSignals.judgeServices(List.of(SERVICE), rows, NOW);
        assertTrue(r.down().isEmpty());
        assertTrue(r.healthy().isEmpty());
    }
    @Test
    void cronJobsContainersAndTheAgentAreNeverLearned() {
        List<Map<String, Object>> hosts = List.of(row("instance_id", "i-1", "buckets", 288L));
        long day = 86_400;
        List<HostAppSignals.LearnedService> learned = HostAppSignals.learnServices(List.of(
                row("instance_id", "i-1", "cg", UNIT_CG, "name", "java", "buckets", 288L, "longest_life", day),
                row("instance_id", "i-1", "cg", "0::/system.slice/backup.service", "name", "backup", "buckets", 288L, "longest_life", 300L),
                row("instance_id", "i-1", "cg", CONTAINER_CG, "name", "node", "buckets", 288L, "longest_life", day),
                row("instance_id", "i-1", "cg", "0::/system.slice/xampulse-agent.service", "name", "xampulse-agent", "buckets", 288L, "longest_life", day),
                row("instance_id", "i-1", "cg", "0::/user.slice/user-1000.slice/user@1000.service/app.slice", "name", "pipewire", "buckets", 288L, "longest_life", day),
                row("instance_id", "i-1", "cg", "0::/system.slice/otel.service", "name", "otelcol-contrib", "buckets", 288L, "longest_life", day),
                row("instance_id", "i-1", "cg", "0::/system.slice/flaky.service", "name", "flaky", "buckets", 100L, "longest_life", day),
                row("instance_id", "i-1", "cg", "", "name", "redis-server", "buckets", 280L, "longest_life", day)), hosts);
        assertEquals(List.of("i-1|svc:checkout.service/java", "i-1|proc:redis-server"),
                learned.stream().map(HostAppSignals.LearnedService::resourceKey).toList());
        assertEquals("The redis-server process", learned.get(1).label());
    }
    @Test
    void aContainerProcessIsLeftToTheContainerAlerts() {
        HostAppSignals.LearnedService proc = new HostAppSignals.LearnedService("i-1", null, "node", 1.0);
        List<Map<String, Object>> rows = new ArrayList<>(hostScrapes("i-1", 0));
        rows.addAll(scrapes("i-1", CONTAINER_CG, "node", 1800, 0, "300"));
        HostAppSignals.ServiceResult r = HostAppSignals.judgeServices(List.of(proc), rows, NOW);
        assertTrue(r.down().isEmpty());
        assertTrue(r.healthy().isEmpty(), "the container's node is not this host's node process");
    }
    @Test
    void aPortAndItsServiceDownTogetherNameEachOther() {
        List<Map<String, Object>> rows = new ArrayList<>(hostScrapes("i-1", 0));
        rows.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 360, "100"));
        HostAppSignals.ServiceResult services = HostAppSignals.judgeServices(List.of(SERVICE), rows, NOW);
        AppSignals.Reading r = HostAppSignals.reading(ports(360), services, Set.of(PredefinedAlertCatalog.PORT_STOPPED, PredefinedAlertCatalog.SERVICE_DOWN));
        assertEquals(2, r.hits().size());
        assertTrue(r.hits().get(0).text().endsWith(" The checkout.service service (java) stopped at 10:42 UTC."), r.hits().get(0).text());
        assertTrue(r.hits().get(1).text().endsWith(" Port 8080 stopped listening at 10:43 UTC."), r.hits().get(1).text());
    }
    // ---- reading an account ----
    private final List<ScopedSql> executed = new ArrayList<>();
    private ClickHouseExecutor executor;
    private XpAgentRepository agents;
    @BeforeEach
    void setUp() {
        executor = mock(ClickHouseExecutor.class);
        agents = mock(XpAgentRepository.class);
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent(7L, "i-1", "ACTIVE", null)));
        when(agents.findByCloudAccountId(8L)).thenReturn(List.of(agent(8L, "i-1", "ACTIVE", null)));
        // Rows exist only for account 7: i-1's port 8080 and checkout.service stopped 6 minutes ago.
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            executed.add(q);
            if (!q.tenantIds().equals(List.of(7L))) {
                return List.of();
            }
            String sql = q.sql();
            if (sql.contains("FROM xp_metrics_5m")) {
                return sql.contains(" AS port") ? List.of(row("instance_id", "i-1", "port", "8080", "bind", "all", "buckets", 288L, "process", "java"))
                        : List.of(row("instance_id", "i-1", "buckets", 288L));
            }
            if (sql.contains("last_ts")) {
                return List.of(recent("i-1", 8080, "all", 360, "java"));
            }
            if (sql.contains("FROM xp_metrics_1m")) {
                return List.of(hostMinutes("i-1", 7140, 0));
            }
            if (sql.contains("longest_life")) {
                return List.of(row("instance_id", "i-1", "cg", UNIT_CG, "name", "java", "buckets", 288L, "longest_life", 86_400L));
            }
            if (sql.contains("uniqExact(toStartOfFiveMinutes(ts))")) {
                return List.of(row("instance_id", "i-1", "buckets", 288L));
            }
            List<Map<String, Object>> rows = new ArrayList<>(hostScrapes("i-1", 0));
            rows.addAll(scrapes("i-1", UNIT_CG, "java", 1800, 360, "100"));
            return rows;
        });
    }
    private static XpAgent agent(Long account, String instance, String state, Instant goneAt) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(account);
        a.setInstanceId(instance);
        a.setState(state);
        a.setGoneAt(goneAt);
        return a;
    }
    private HostAppSignals signals() {
        return new HostAppSignals(executor, agents, Clock.fixed(NOW, ZoneOffset.UTC));
    }
    @Test
    void anAccountReadingCarriesBothHitsAndOnlyReadsWhatIsOn() {
        AppSignals.Reading r = signals().read(7L, NOW, key -> true);
        assertEquals(Set.of(PredefinedAlertCatalog.PORT_STOPPED, PredefinedAlertCatalog.SERVICE_DOWN), r.judged());
        assertEquals(List.of("i-1|port:8080/all", "i-1|svc:checkout.service/java"), r.hits().stream().map(AppSignals.Hit::resourceKey).toList());
        for (ScopedSql q : executed) {
            if (q.sql().contains("AS port")) {
                assertTrue(q.params().contains("protocol=tcp"), "UDP sockets are never read: " + q.params());
            }
            assertTrue(q.params().contains("i-1"), "only the account's active hosts: " + q.params());
        }
        executed.clear();
        AppSignals.Reading portsOnly = signals().read(7L, NOW, PredefinedAlertCatalog.PORT_STOPPED::equals);
        assertEquals(Set.of(PredefinedAlertCatalog.PORT_STOPPED), portsOnly.judged());
        assertTrue(executed.stream().noneMatch(q -> q.sql().contains("xp_metric_points")));
        executed.clear();
        AppSignals.Reading none = signals().read(7L, NOW, key -> false);
        assertTrue(none.hits().isEmpty());
        assertTrue(executed.isEmpty());
    }
    @Test
    void aGoneOrInactiveAgentIsNeverJudged() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent(7L, "i-1", "ACTIVE", NOW.minusSeconds(60)), agent(7L, "i-2", "STALE", null)));
        AppSignals.Reading r = signals().read(7L, NOW, key -> true);
        assertTrue(r.hits().isEmpty());
        assertTrue(r.healthy().isEmpty());
        assertTrue(executed.isEmpty(), "no host to read");
    }
    @Test
    void aFailedReadLeavesTheKeyOutOfJudged() {
        when(executor.query(any(ScopedSql.class))).thenThrow(new IllegalStateException("clickhouse down"));
        AppSignals.Reading r = signals().read(7L, NOW, key -> true);
        assertTrue(r.judged().isEmpty());
        assertTrue(r.hits().isEmpty());
    }
    @Test
    void anotherAccountNeverSeesTheseRowsOrThisLearnedCache() {
        HostAppSignals signals = signals();
        assertEquals(2, signals.read(7L, NOW, key -> true).hits().size());
        long learnQueries = executed.stream().filter(q -> q.sql().contains("FROM xp_metrics_5m") || q.sql().contains("longest_life")).count();
        assertEquals(3, learnQueries, "ports (2) and services coverage (1) learned once");
        executed.clear();
        AppSignals.Reading other = signals.read(8L, NOW, key -> true);
        assertTrue(other.hits().isEmpty());
        assertTrue(other.healthy().isEmpty());
        assertFalse(executed.isEmpty());
        for (ScopedSql q : executed) {
            assertEquals(List.of(8L), q.tenantIds(), q.sql());
            assertEquals(8L, q.params().get(0));
        }
        assertTrue(executed.stream().anyMatch(q -> q.sql().contains("FROM xp_metrics_5m")), "account 8 learns its own ports");
        executed.clear();
        assertEquals(2, signals.read(7L, NOW, key -> true).hits().size());
        assertTrue(executed.stream().noneMatch(q -> q.sql().contains("FROM xp_metrics_5m")), "account 7's cache is still used for 7");
    }
}
