package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
/** The crypto-mining rules over rows built here: what fires, what never does, persistence, recovery, sourceAt and tenants. */
class CryptoMiningSignalsTest {
    /** 10:00:30, so the judged window is the 15 complete minutes 09:45 to 09:59. */
    private static final Instant NOW = Instant.parse("2026-02-01T10:00:30Z");
    private static final long T = Instant.parse("2026-02-01T10:00:00Z").getEpochSecond();
    private static final String SESSION = "0::/user.slice/user-1000.slice/session-3.scope";
    private static final String APP = "0::/system.slice/app.service";
    private static final List<String> HOSTS = List.of("i-1");
    private List<Map<String, Object>> fresh;
    private List<Map<String, Object>> cores;
    private List<Map<String, Object>> cpu;
    private List<Map<String, Object>> miners;
    private List<Map<String, Object>> conns;
    private List<Map<String, Object>> lookups;
    private List<Map<String, Object>> history;
    @BeforeEach
    void setUp() {
        fresh = new ArrayList<>(List.of(row("instance_id", "i-1", "scrapes", (NOW.getEpochSecond() - 60) + "," + (NOW.getEpochSecond() - 30))));
        cores = new ArrayList<>(cores("i-1", 4));
        cpu = new ArrayList<>();
        miners = new ArrayList<>();
        conns = new ArrayList<>();
        lookups = new ArrayList<>();
        history = new ArrayList<>();
    }
    // ---- rows ----
    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
    private static List<Map<String, Object>> cores(String host, int n) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(row("instance_id", host, "metric", "xp.cpu.core.utilization", "labels_key", "cpu=cpu" + i + ",state=user", "v", 0.5));
        }
        return out;
    }
    /** Minutes ago 1..n (the newest n complete minutes). */
    private static int[] last(int n) {
        return IntStream.rangeClosed(1, n).toArray();
    }
    private static int[] range(int from, int to) {
        return IntStream.rangeClosed(from, to).toArray();
    }
    /** A process busy at {@code v} of the whole host in each minute {@code ago} minutes before 10:00. */
    private void busy(String cg, String name, double v, int... ago) {
        for (int a : ago) {
            cpu.add(row("instance_id", "i-1", "cg", cg, "name", name, "m", T - a * 60L, "v", v));
        }
    }
    private void conn(String peer, int port, String process, int... ago) {
        connLabels("direction=out,peer=" + peer + ",port=" + port + ",process=" + process, ago);
    }
    /** A connection series with exactly these labels (no process label unless given). */
    private void connLabels(String labelsKey, int... ago) {
        StringBuilder minutes = new StringBuilder();
        for (int a : ago) {
            minutes.append(minutes.length() == 0 ? "" : ",").append(T - a * 60L);
        }
        conns.add(row("instance_id", "i-1", "labels_key", labelsKey, "minutes", minutes.toString()));
    }
    private void lookup(String name, Instant at) {
        lookups.add(row("instance_id", "i-1", "name", name, "seen_ms", at.toEpochMilli()));
    }
    private void miner(String name) {
        miners.add(row("instance_id", "i-1", "cg", SESSION, "name", name, "last_ts", NOW.getEpochSecond() - 30));
    }
    private void hours(String cg, String name, long h) {
        history.add(row("instance_id", "i-1", "cg", cg, "name", name, "hours", h));
    }
    private CryptoMiningSignals.Judgement judge() {
        return CryptoMiningSignals.judge(HOSTS, fresh, cores, cpu, miners, conns, lookups, history, NOW);
    }
    private static String healthKey() {
        return AppSignals.healthKey(PredefinedAlertCatalog.CRYPTO_MINING, "i-1|mining");
    }
    private void assertFires(String rule) {
        CryptoMiningSignals.Judgement j = judge();
        assertEquals(1, j.hits().size(), String.valueOf(j));
        assertEquals("i-1", j.hits().get(0).instanceId());
        assertTrue(j.hits().get(0).text().contains(rule), j.hits().get(0).text());
        assertTrue(j.healthy().isEmpty());
    }
    private void assertQuiet() {
        assertTrue(judge().hits().isEmpty(), String.valueOf(judge().hits()));
    }
    // ---- fires ----
    @Test
    void r1AKnownMinerWithSustainedCpu() {
        busy(SESSION, "xmrig", 0.97, last(15));
        miner("xmrig");
        CryptoMiningSignals.Judgement j = judge();
        assertEquals(1, j.hits().size());
        assertEquals("Possible crypto mining on i-1: process xmrig (no service; new on this host) has used 3.9 CPU cores (97% of the server)"
                + " since 09:45 UTC. Rule matched: known miner name with sustained CPU.", j.hits().get(0).text());
    }
    @Test
    void theTextNamesTheProcessItsPlaceCpuSincePortDomainAndRulesAndNoAddress() {
        busy(SESSION, "xmrig", 0.97, last(15));
        miner("xmrig");
        conn("public", 3333, "xmrig", last(14));
        lookup("pool.supportxmr.com", Instant.parse("2026-02-01T09:40:20Z"));
        String text = judge().hits().get(0).text();
        assertEquals("Possible crypto mining on i-1: process xmrig (no service; new on this host) has used 3.9 CPU cores (97% of the server)"
                + " since 09:45 UTC, with an outbound connection to a public address on port 3333 (a mining pool port) from xmrig in 14 of the"
                + " last 15 minutes; this server looked up pool.supportxmr.com (a mining pool) at 09:40 UTC. Rule matched: known miner name with"
                + " sustained CPU; mining pool port with sustained CPU; mining pool lookup with sustained CPU. The agent records neither internet"
                + " addresses nor command lines, so the pool's address is not known.", text);
        assertFalse(text.matches("(?s).*\\b\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\b.*"), "no IP address: " + text);
        assertFalse(text.contains(CryptoMiningCatalog.NEXT_STEPS.trim()), "the evaluator adds the next steps");
    }
    @Test
    void r2AnUnestablishedProcessAtOneCoreWithAPoolPortConnection() {
        busy(SESSION, "kworkerds", 0.25, last(15));
        conn("public", 3333, "kworkerds", last(12));
        assertFires(CryptoMiningSignals.R2);
        String text = judge().hits().get(0).text();
        assertTrue(text.contains("process kworkerds (no service; new on this host) has used 1.0 CPU cores (25% of the server)"), text);
        assertTrue(text.contains("from kworkerds in 12 of the last 15 minutes"), text);
        assertFalse(text.contains(CryptoMiningSignals.R1), text);
    }
    /**
     * An established busy service fires R2 only because the agent ties the pool-port connection to that very process:
     * 4444, 5555 and 7777 have legitimate uses and the peer's address is not stored, so a connection from some other process,
     * or from a process the agent could not name, says nothing about an established service.
     */
    @Test
    void r2AnEstablishedBusyServiceFiresOnlyWithThePoolConnectionFromItself() {
        busy(APP, "java", 0.5, last(15));
        hours(APP, "java", 120);
        conn("public", 4444, "java", last(15));
        assertFires(CryptoMiningSignals.R2);
        String text = judge().hits().get(0).text();
        assertTrue(text.contains("process java (service app.service; seen on this host before) has used 2.0 CPU cores"), text);
        assertTrue(text.contains("on port 4444 (a mining pool port) from java in 15 of the last 15 minutes"), text);
    }
    @Test
    void r2AProcessInAContainerWithTheConnectionFromItsContainer() {
        String cg = "0::/system.slice/docker-" + "ab".repeat(32) + ".scope";
        busy(cg, "kworkerds", 0.25, last(15));
        connLabels("container=web,direction=out,peer=public,port=3333,process=kworkerds", last(15));
        assertFires(CryptoMiningSignals.R2);
    }
    @Test
    void r2ANewProcessWithAPoolConnectionTheAgentCouldNotTieToAProcess() {
        busy(SESSION, "kworkerds", 0.25, last(15));
        connLabels("direction=out,peer=public,port=3333", last(15));
        assertFires(CryptoMiningSignals.R2);
        assertTrue(judge().hits().get(0).text().contains("from an unnamed process in 15 of the last 15 minutes"), judge().hits().get(0).text());
    }
    @Test
    void r3ANewProcessAndAPoolLookupJustBeforeItsRun() {
        busy(SESSION, "kthreadx", 0.9, last(14));
        lookup("pool.supportxmr.com", Instant.parse("2026-02-01T09:41:05Z"));
        assertFires(CryptoMiningSignals.R3);
        String text = judge().hits().get(0).text();
        assertTrue(text.contains("since 09:46 UTC"), text);
        assertTrue(text.contains("this server looked up pool.supportxmr.com (a mining pool) at 09:41 UTC"), text);
    }
    @Test
    void aContainerProcessIsNamedByItsShortId() {
        String id = "1a2b3c4d5e6f" + "0".repeat(52);
        busy("0::/system.slice/docker-" + id + ".scope", "xmrig", 0.97, last(15));
        assertTrue(judge().hits().get(0).text().contains("process xmrig (container 1a2b3c4d5e6f; new on this host)"));
    }
    @Test
    void aRunThatReachesTheReadStartSaysForMoreThanAnHour() {
        busy(SESSION, "xmrig", 0.97, last(60));
        assertTrue(judge().hits().get(0).text().contains("97% of the server) for more than an hour."), judge().hits().get(0).text());
    }
    // ---- never fires ----
    @Test
    void highCpuAloneNeverFires() {
        busy(APP, "java", 1.0, last(15));
        assertQuiet();
        assertEquals(Map.of(healthKey(), "No crypto mining signs on i-1 any more: no miner process, no mining pool connection and no sustained"
                + " unexplained CPU."), judge().healthy());
    }
    @Test
    void aBuildJobAtFullCpuNeverFires() {
        busy(SESSION, "cc1plus", 1.0, last(15));
        busy(SESSION, "gradle", 1.0, last(15));
        assertQuiet();
    }
    @Test
    void aMinerLikeNameOffTheListNeverFires() {
        busy(SESSION, "xmrigger", 1.0, last(15));
        assertQuiet();
    }
    @Test
    void aMinerNameWithoutSustainedCpuNeverFiresAndIsNotHealthy() {
        busy(SESSION, "xmrig", 0.075, last(15)); // 0.3 cores
        miner("xmrig");
        assertQuiet();
        assertTrue(judge().healthy().isEmpty(), "a miner process is still sampled");
    }
    @Test
    void aPoolConnectionOrLookupWithoutAHighCpuProcessNeverFires() {
        conn("public", 3333, "curl", last(15));
        assertQuiet();
        assertTrue(judge().healthy().isEmpty(), "a pool connection in the last 5 minutes");
        conns.clear();
        lookup("xmr-eu1.nanopool.org", NOW.minus(Duration.ofMinutes(20)));
        assertQuiet();
    }
    @Test
    void poolPortsToPrivateAddressesNeverCount() {
        busy(SESSION, "kworkerds", 0.25, last(15));
        conn("10.0.0.5", 3333, "kworkerds", last(15));
        conn("local", 4444, "kworkerds", last(15));
        assertQuiet();
        assertEquals(Set.of(healthKey()), judge().healthy().keySet(), "a private pool port is no mining sign");
    }
    @Test
    void anEstablishedBusyServiceAndAnotherProcessOnAPoolPortNeverFires() {
        busy(APP, "java", 0.5, last(15));
        hours(APP, "java", 120);
        conn("public", 4444, "chromedriver", last(15));
        assertQuiet();
        assertTrue(judge().healthy().isEmpty(), "the pool-port connection is recent");
    }
    @Test
    void anEstablishedBusyServiceAndAPoolPortConnectionWithoutAProcessNeverFires() {
        busy(APP, "java", 0.5, last(15));
        hours(APP, "java", 120);
        connLabels("direction=out,peer=public,port=4444", last(15));
        assertQuiet();
    }
    @Test
    void aNewBusyProcessAndAPoolPortConnectionFromAnotherProcessNeverFires() {
        busy(SESSION, "kworkerds", 0.25, last(15));
        conn("public", 3333, "curl", last(15));
        assertQuiet();
    }
    @Test
    void aConnectionFromAContainerNeverCountsForTheSameNameOnTheHost() {
        busy(SESSION, "kworkerds", 0.25, last(15));
        connLabels("container=web,direction=out,peer=public,port=3333,process=kworkerds", last(15));
        assertQuiet();
    }
    @Test
    void anEstablishedProcessWithALookupHoursBeforeItsRunNeverFires() {
        busy(APP, "java", 0.5, last(15));
        hours(APP, "java", 120);
        lookup("pool.supportxmr.com", NOW.minus(Duration.ofHours(5)));
        assertQuiet();
    }
    @Test
    void theAgentsOwnProcessNeverFires() {
        busy(SESSION, "otelcol-contrib", 1.0, last(15));
        conn("public", 3333, "otelcol-contrib", last(15));
        assertQuiet();
    }
    @Test
    void withCoresUnknownTheBarIsEightyPercentOfTheHost() {
        cores.clear();
        busy(SESSION, "kworkerds", 0.5, last(15));
        conn("public", 3333, "kworkerds", last(15));
        assertQuiet();
        cpu.clear();
        busy(SESSION, "kworkerds", 0.85, last(15));
        assertFires(CryptoMiningSignals.R2);
        assertTrue(judge().hits().get(0).text().contains("has used 85% of the server's CPU since"), judge().hits().get(0).text());
    }
    // ---- persistence ----
    @Test
    void r2NeedsTenCombinedMinutes() {
        busy(SESSION, "kworkerds", 0.25, last(15));
        conn("public", 3333, "kworkerds", range(7, 15)); // 9 minutes, none in the last 5
        assertQuiet();
        conns.clear();
        conn("public", 3333, "kworkerds", range(6, 15)); // 10 minutes
        assertFires(CryptoMiningSignals.R2);
    }
    @Test
    void sustainedNeedsThirteenHighMinutesOneOfThemAmongTheNewestTwo() {
        busy(SESSION, "xmrig", 0.97, last(12));
        assertQuiet();
        cpu.clear();
        busy(SESSION, "xmrig", 0.97, last(13));
        assertFires(CryptoMiningSignals.R1);
        cpu.clear();
        busy(SESSION, "xmrig", 0.97, range(3, 15)); // 13 minutes, but none in the newest 2
        assertQuiet();
    }
    // ---- recovery ----
    @Test
    void aHostWithNothingLeftIsHealthy() {
        assertEquals(Map.of(healthKey(), "No crypto mining signs on i-1 any more: no miner process, no mining pool connection and no sustained"
                + " unexplained CPU."), judge().healthy());
        assertTrue(judge().hits().isEmpty());
    }
    @Test
    void aRecentPoolConnectionOrMinerProcessKeepsTheHostFromHealthy() {
        conn("public", 3333, "x", 3);
        assertTrue(judge().healthy().isEmpty());
        conns.clear();
        conn("public", 3333, "x", 0); // the current minute
        assertTrue(judge().healthy().isEmpty());
        conns.clear();
        conn("public", 3333, "x", 7);
        assertFalse(judge().healthy().isEmpty(), "older than 5 minutes");
        conns.clear();
        miner("kinsing");
        assertTrue(judge().healthy().isEmpty());
    }
    @Test
    void aStaleHostGetsNeitherHitsNorHealthy() {
        fresh.clear();
        fresh.add(row("instance_id", "i-1", "scrapes", String.valueOf(NOW.getEpochSecond() - 400)));
        busy(SESSION, "xmrig", 0.97, last(15));
        CryptoMiningSignals.Judgement j = judge();
        assertTrue(j.hits().isEmpty());
        assertTrue(j.healthy().isEmpty());
    }
    @Test
    void aCpuReadCutAtItsLimitGivesHitsButNoHealthy() {
        busy(SESSION, "xmrig", 0.97, last(15));
        while (cpu.size() < TenantScopedQueryBuilder.PROCESS_CPU_MINUTES_LIMIT) {
            cpu.add(row("instance_id", "i-9", "cg", "", "name", "java", "m", T - 60, "v", 0.9));
        }
        List<String> hosts = List.of("i-1", "i-2");
        fresh.add(row("instance_id", "i-2", "scrapes", String.valueOf(NOW.getEpochSecond() - 30)));
        CryptoMiningSignals.Judgement j = CryptoMiningSignals.judge(hosts, fresh, cores, cpu, miners, conns, lookups, history, NOW);
        assertEquals(1, j.hits().size());
        assertTrue(j.healthy().isEmpty());
    }
    @Test
    void evidenceSaysWhetherTheExtraCpuIsExplainedByTraffic() {
        assertEquals(" Server CPU was 97% busy over the last 15 minutes against 12% at the same time yesterday. Traced requests on this server:"
                + " 1000 over the last 15 minutes against 990 at the same time yesterday. The extra CPU is not explained by more traffic.",
                CryptoMiningSignals.evidence(0.97, 0.12, true, 1000L, 990L));
        assertFalse(CryptoMiningSignals.evidence(0.97, 0.12, true, 5000L, 990L).contains("not explained"), "traffic rose");
        assertFalse(CryptoMiningSignals.evidence(0.40, 0.30, true, 0L, 0L).contains("not explained"), "CPU rose less than 30 points");
        assertTrue(CryptoMiningSignals.evidence(0.90, 0.10, true, 0L, 0L).endsWith(" The extra CPU is not explained by more traffic."));
        assertEquals(" Server CPU was 90% busy over the last 15 minutes against 10% at the same time yesterday. There are no traced requests on"
                + " this server to compare.", CryptoMiningSignals.evidence(0.90, 0.10, true, null, null));
        assertEquals("", CryptoMiningSignals.evidence(null, null, false, null, null));
    }
    // ---- retention: the established bar follows the raw points the tenant keeps ----
    @Test
    void theEstablishedBarIsTheSameShareOfTheHistoryTheTenantKeepsAndNeverAbove24Hours() {
        assertEquals(24, CryptoMiningSignals.establishedHours(14));
        assertEquals(24, CryptoMiningSignals.establishedHours(30));
        assertEquals(24, CryptoMiningSignals.establishedHours(7));
        assertEquals(20, CryptoMiningSignals.establishedHours(6)); // 120 of the 144 hours kept
        assertEquals(8, CryptoMiningSignals.establishedHours(3)); // 48 hours kept
        assertEquals(4, CryptoMiningSignals.establishedHours(2));
        assertEquals(0, CryptoMiningSignals.establishedHours(1)); // nothing kept: the cgroup alone decides
        assertEquals(0, CryptoMiningSignals.establishedHours(0));
    }
    private CryptoMiningSignals.Judgement judge(int establishedHours) {
        return CryptoMiningSignals.judge(HOSTS, fresh, cores, cpu, miners, conns, lookups, CryptoMiningSignals.hours(history), Set.of(),
                establishedHours, NOW);
    }
    @Test
    void aShortRetentionStillLetsALongRunningServiceBeEstablished() {
        busy(APP, "java", 0.5, last(15));
        hours(APP, "java", 10); // all a 3-day tenant can show for a service that runs a few hours a day
        lookup("pool.supportxmr.com", NOW.minus(Duration.ofHours(5)));
        assertEquals(1, judge(24).hits().size(), "with 7 days kept, 10 hours is new on this host");
        assertTrue(judge(CryptoMiningSignals.establishedHours(3)).hits().isEmpty(), "with 3 days kept, 10 of 48 hours is established");
        assertTrue(judge(0).hits().isEmpty(), "nothing kept: a long-running service is established by its cgroup");
        cpu.clear();
        busy(SESSION, "java", 0.5, last(15));
        assertEquals(1, judge(0).hits().size(), "a session process is never established");
    }
    // ---- through read(): sourceAt, failures, tenants ----
    private final List<ScopedSql> executed = new ArrayList<>();
    private ClickHouseExecutor executor;
    private XpAgentRepository agents;
    private XpAccountConfigRepository configs;
    private Set<Long> answering;
    private boolean fail;
    private CryptoMiningSignals signals() {
        executor = mock(ClickHouseExecutor.class);
        agents = mock(XpAgentRepository.class);
        configs = mock(XpAccountConfigRepository.class);
        when(configs.findByCloudAccountId(any())).thenReturn(Optional.empty());
        answering = new java.util.HashSet<>(Set.of(7L));
        for (long account : List.of(7L, 8L)) {
            XpAgent a = new XpAgent();
            a.setCloudAccountId(account);
            a.setInstanceId("i-1");
            a.setState("ACTIVE");
            when(agents.findByCloudAccountId(account)).thenReturn(List.of(a));
        }
        when(executor.query(any(ScopedSql.class))).thenAnswer(inv -> {
            ScopedSql q = inv.getArgument(0);
            executed.add(q);
            if (fail) {
                throw new IllegalStateException("store down");
            }
            if (q.tenantIds().size() != 1 || !answering.contains(q.tenantIds().get(0))) {
                return List.of();
            }
            String sql = q.sql();
            if (sql.contains("AS scrapes")) return fresh;
            if (sql.contains("argMaxMerge(last_state) AS v")) return cores;
            if (sql.contains("avg(sv) AS v")) return cpuAnswer(q);
            if (sql.contains("match(lower(")) return miners;
            if (sql.contains("FROM xp_dns_names")) return lookups;
            if (sql.contains("AS hours")) return history;
            if (sql.contains("labels_key, arrayStringConcat")) return conns;
            return List.of();
        });
        return new CryptoMiningSignals(executor, agents, configs, Clock.fixed(NOW, ZoneOffset.UTC));
    }
    /** Hosts that each have more process CPU rows than the cap (made up when read). */
    private final Set<String> flood = new java.util.HashSet<>();
    /**
     * As ClickHouse would answer processCpuMinutes: the statement's hosts, each at its bound floor or more, by host, up to
     * the limit; a host in {@link #flood} fills whatever is left.
     */
    private List<Map<String, Object>> cpuAnswer(ScopedSql q) {
        List<Object> p = q.params();
        Map<String, Double> floors = new HashMap<>();
        for (int i = 0; i + 1 < p.size(); i++) {
            if (p.get(i) instanceof String host && p.get(i + 1) instanceof Double floor) {
                floors.put(host, floor);
            }
        }
        int limit = (Integer) p.get(p.size() - 1);
        List<Map<String, Object>> out = new ArrayList<>(cpu.stream()
                .filter(r -> floors.containsKey((String) r.get("instance_id")) && (Double) r.get("v") >= floors.get((String) r.get("instance_id")))
                .sorted(Comparator.comparing(r -> (String) r.get("instance_id")))
                .toList());
        for (String host : new java.util.TreeSet<>(floors.keySet())) {
            if (flood.contains(host)) {
                int at = (int) out.stream().filter(r -> ((String) r.get("instance_id")).compareTo(host) <= 0).count();
                Map<String, Object> filler = row("instance_id", host, "cg", APP, "name", "worker", "m", T - 60, "v", 1.0);
                out.addAll(at, java.util.Collections.nCopies(limit, filler));
            }
        }
        return out.size() > limit ? out.subList(0, limit) : out;
    }
    private List<String> fleet(int n) {
        List<XpAgent> list = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        fresh.clear();
        cores.clear();
        for (int i = 1; i <= n; i++) {
            String id = String.format("i-%03d", i);
            XpAgent a = new XpAgent();
            a.setCloudAccountId(7L);
            a.setInstanceId(id);
            a.setState("ACTIVE");
            list.add(a);
            ids.add(id);
            fresh.add(row("instance_id", id, "scrapes", String.valueOf(NOW.getEpochSecond() - 30)));
            cores.addAll(cores(id, 4));
        }
        when(agents.findByCloudAccountId(7L)).thenReturn(list);
        return ids;
    }
    private static List<Map<String, Object>> hostCores(List<Map<String, Object>> all, String host, int n) {
        all.removeIf(r -> host.equals(r.get("instance_id")));
        all.addAll(cores(host, n));
        return all;
    }
    @Test
    void aHostThatFillsTheCpuCapIsCutAloneAndEveryOtherHostIsStillJudgedAndRecovers() {
        CryptoMiningSignals s = signals();
        List<String> ids = fleet(60);
        hostCores(cores, "i-007", 64);
        for (int a : last(15)) {
            cpu.add(row("instance_id", "i-001", "cg", SESSION, "name", "xmrig", "m", T - a * 60L, "v", 0.97));
        }
        miners.add(row("instance_id", "i-001", "cg", SESSION, "name", "xmrig", "last_ts", NOW.getEpochSecond() - 30));
        for (int p = 0; p < 400; p++) { // 400 workers at 1.3 cores each (of 64) for the hour: 24,000 rows, over the cap
            for (int a : last(60)) {
                cpu.add(row("instance_id", "i-007", "cg", APP, "name", "worker" + p, "m", T - a * 60L, "v", 0.02));
            }
        }
        AppSignals.Reading r = s.read(7L, NOW, on(true));
        assertEquals(List.of("i-001"), r.hits().stream().map(AppSignals.Hit::instanceId).toList());
        Set<String> healthy = new java.util.HashSet<>();
        for (String id : ids) {
            if (r.healthy().containsKey(AppSignals.healthKey(PredefinedAlertCatalog.CRYPTO_MINING, id + "|mining"))) {
                healthy.add(id);
            }
        }
        Set<String> expected = new java.util.HashSet<>(ids);
        expected.removeAll(Set.of("i-001", "i-007"));
        assertEquals(expected, healthy, "only the host that filled the cap is withheld; hosts after it in its batch and the next batch recover");
        long cpuReads = executed.stream().filter(q -> q.sql().contains("avg(sv) AS v")).count();
        assertEquals(4, cpuReads, "two batches, then the rest of the first batch and the host that filled it, each read again once");
    }
    @Test
    void aCappedReadThatCannotBeNarrowedWithholdsRecoveryOnlyForTheHostsOfItsBatch() {
        CryptoMiningSignals s = signals();
        List<String> ids = fleet(60);
        flood.addAll(ids.subList(0, 20)); // more hosts filling the cap than the extra reads of a minute can single out
        AppSignals.Reading r = s.read(7L, NOW, on(true));
        assertTrue(r.hits().isEmpty());
        Set<String> healthy = new java.util.HashSet<>();
        for (String id : ids) {
            if (r.healthy().containsKey(AppSignals.healthKey(PredefinedAlertCatalog.CRYPTO_MINING, id + "|mining"))) {
                healthy.add(id);
            }
        }
        assertEquals(Set.copyOf(ids.subList(50, 60)), healthy, "the first batch is withheld, the second recovers");
        assertEquals(2 + CryptoMiningSignals.MAX_CPU_REREADS, executed.stream().filter(q -> q.sql().contains("avg(sv) AS v")).count(),
                "the extra reads are bounded");
    }
    @Test
    void aManyCoreHostDoesNotLowerTheFloorOfASmallHost() {
        CryptoMiningSignals s = signals();
        fleet(2);
        hostCores(cores, "i-002", 64);
        s.read(7L, NOW, on(true));
        ScopedSql q = executed.stream().filter(x -> x.sql().contains("avg(sv) AS v")).findFirst().orElseThrow();
        List<Object> p = q.params();
        assertEquals(0.2, p.get(p.lastIndexOf("i-001") + 1), "0.80 of a core on 4 cores: " + p);
        assertEquals(0.0125, p.get(p.lastIndexOf("i-002") + 1), "0.80 of a core on 64 cores: " + p);
    }
    @Test
    void aThreeDayTenantJudgesEstablishedWithTheScaledBar() {
        CryptoMiningSignals s = signals();
        XpAccountConfig config = new XpAccountConfig();
        config.setHotDays(3);
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(config));
        busy(APP, "java", 0.5, range(-2, 15));
        fresh.add(row("instance_id", "i-1", "scrapes", String.valueOf(NOW.getEpochSecond() + 170)));
        hours(APP, "java", 10);
        lookup("pool.supportxmr.com", NOW.minus(Duration.ofHours(5)));
        assertTrue(s.read(7L, NOW, on(true)).hits().isEmpty(), "10 of the 48 hours a 3-day tenant keeps: established");
        config.setHotDays(14);
        assertEquals(1, s.read(7L, NOW, on(true)).hits().size(), "10 of 144 hours: new on this host");
    }
    private static java.util.function.Function<String, Boolean> on(boolean value) {
        return key -> value;
    }
    @Test
    void sourceAtStaysWhileTheHitHoldsAndStartsOverAfterTheHostWasHealthy() {
        CryptoMiningSignals s = signals();
        busy(SESSION, "xmrig", 0.97, last(15));
        fresh.add(row("instance_id", "i-1", "scrapes", String.valueOf(NOW.getEpochSecond() + 170)));
        AppSignals.Reading first = s.read(7L, NOW, on(true));
        assertEquals(1, first.hits().size());
        AppSignals.Hit hit = first.hits().get(0);
        assertEquals(PredefinedAlertCatalog.CRYPTO_MINING, hit.key());
        assertEquals("i-1|mining", hit.resourceKey());
        assertEquals("i-1", hit.instanceId());
        assertTrue(hit.immediate());
        assertEquals(NOW, hit.sourceAt());
        assertEquals(Set.of(PredefinedAlertCatalog.CRYPTO_MINING), first.judged());
        // the same rows a minute later (times as of then): the same sourceAt
        Instant later = NOW.plusSeconds(60);
        assertEquals(NOW, s.read(7L, later, on(true)).hits().stream().findFirst().map(AppSignals.Hit::sourceAt).orElse(null));
        // healthy, then back: a new sourceAt
        cpu.clear();
        AppSignals.Reading clean = s.read(7L, NOW.plusSeconds(120), on(true));
        assertTrue(clean.hits().isEmpty());
        assertTrue(clean.healthy().containsKey(healthKey()), String.valueOf(clean.healthy()));
        busy(SESSION, "xmrig", 0.97, range(-2, 15)); // busy up to 10:02, so sustained as of 10:03
        assertEquals(NOW.plusSeconds(180), s.read(7L, NOW.plusSeconds(180), on(true)).hits().get(0).sourceAt());
    }
    @Test
    void aFailedReadJudgesNothingAndSwitchedOffReadsNothing() {
        CryptoMiningSignals s = signals();
        fail = true;
        AppSignals.Reading failed = s.read(7L, NOW, on(true));
        assertTrue(failed.hits().isEmpty());
        assertTrue(failed.healthy().isEmpty());
        assertTrue(failed.judged().isEmpty(), "a failed read is never healthy");
        fail = false;
        executed.clear();
        AppSignals.Reading off = s.read(7L, NOW, on(false));
        assertTrue(off.judged().isEmpty());
        assertTrue(executed.isEmpty(), "nothing read while switched off");
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of());
        assertEquals(Set.of(PredefinedAlertCatalog.CRYPTO_MINING), s.read(7L, NOW, on(true)).judged(), "no host: judged, nothing to say");
    }
    @Test
    void theContextIsEmptyWhenNothingCanBeRead() {
        CryptoMiningSignals s = signals();
        fail = true;
        assertEquals("", s.context(7L, "i-1", NOW));
    }
    @Test
    void anotherAccountNeverSeesTheseRowsHitsOrCaches() {
        CryptoMiningSignals s = signals();
        busy(SESSION, "xmrig", 0.97, range(-2, 15)); // busy up to 10:02, so sustained in every read below
        fresh.add(row("instance_id", "i-1", "scrapes", String.valueOf(NOW.getEpochSecond() + 170)));
        miner("xmrig");
        assertEquals(1, s.read(7L, NOW, on(true)).hits().size());
        assertTrue(executed.stream().anyMatch(q -> q.sql().contains("AS hours")), "account 7's history read");
        executed.clear();
        AppSignals.Reading eight = s.read(8L, NOW.plusSeconds(60), on(true));
        assertTrue(eight.hits().isEmpty());
        assertFalse(executed.isEmpty());
        assertTrue(executed.stream().allMatch(q -> q.tenantIds().equals(List.of(8L))), "every statement for account 8 is scoped to 8");
        // account 8 gets the same rows of its own: its own first-seen time and its own history read, not account 7's
        answering.add(8L);
        executed.clear();
        AppSignals.Reading own = s.read(8L, NOW.plusSeconds(120), on(true));
        assertEquals(NOW.plusSeconds(120), own.hits().get(0).sourceAt());
        assertTrue(executed.stream().anyMatch(q -> q.sql().contains("AS hours") && q.tenantIds().equals(List.of(8L))));
        assertTrue(executed.stream().allMatch(q -> q.tenantIds().equals(List.of(8L))));
        assertEquals(NOW, s.read(7L, NOW.plusSeconds(180), on(true)).hits().get(0).sourceAt(), "account 7 keeps its own");
    }
}
