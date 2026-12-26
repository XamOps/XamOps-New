package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
/**
 * Service learning that matches what the alert waits for (a process the T1 tier drops for 5 minutes is not a service),
 * the container runtime's helpers left out, and a live read that is narrowed to the learned services and judges what it
 * can when it hits the row cap.
 */
class HostAppSignalsLearningTest {
    private static final Instant NOW = Instant.parse("2026-02-01T10:48:00Z");
    private static final long N = NOW.getEpochSecond();
    private static final String UNIT_CG = "0::/system.slice/checkout.service";
    private static final HostAppSignals.LearnedService SERVICE = new HostAppSignals.LearnedService("i-1", "checkout.service", "java", 0.995);
    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
    private static Map<String, Object> identity(String instance, String cg, String name, long gaps) {
        return row("instance_id", instance, "cg", cg, "name", name, "buckets", 288L, "longest_life", 86_400L, "gaps", gaps);
    }
    private static List<Map<String, Object>> host(String instance, long gaps) {
        return List.of(row("instance_id", instance, "buckets", 288L, "gaps", gaps));
    }
    private static List<Map<String, Object>> scrapes(String instance, String cg, String name, long fromAgo, long toAgo, String pids) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (long t = N - fromAgo; t <= N - toAgo; t += 30) {
            out.add(row("instance_id", instance, "cg", cg, "name", name, "t", t, "pids", pids));
        }
        return out;
    }
    /** The host's own process scrape times, every 30 seconds over the last 30 minutes. */
    private static Map<String, Object> hostScrapes(String instance) {
        StringJoiner j = new StringJoiner(",");
        for (long t = N - 1800; t <= N; t += 30) {
            j.add(Long.toString(t));
        }
        return row("instance_id", instance, "scrapes", j.toString());
    }
    private static List<String> keys(List<HostAppSignals.LearnedService> learned) {
        return learned.stream().map(HostAppSignals.LearnedService::resourceKey).toList();
    }
    @Test
    void theGapLengthIsTheAlertsWait() {
        assertEquals(HostAppSignals.PERSIST_SEC, TenantScopedQueryBuilder.PROCESS_GAP_SEC);
    }
    @Test
    void aProcessMissingForFiveMinutesWhileTheHostReportedIsNotLearned() {
        List<HostAppSignals.LearnedService> learned = HostAppSignals.learnServices(List.of(
                identity("i-1", UNIT_CG, "java", 0),
                identity("i-1", "0::/system.slice/tiny.service", "tiny", 3)), host("i-1", 0));
        assertEquals(List.of("i-1|svc:checkout.service/java"), keys(learned), "tiny dropped out under 1% memory 3 times");
    }
    @Test
    void aGapTheHostHadTooIsNotHeldAgainstTheService() {
        assertEquals(1, HostAppSignals.learnServices(List.of(identity("i-1", UNIT_CG, "java", 1)), host("i-1", 1)).size(), "the host rebooted");
        assertTrue(HostAppSignals.learnServices(List.of(identity("i-1", UNIT_CG, "java", 2)), host("i-1", 1)).isEmpty(), "and was gone once more");
    }
    @Test
    void theContainerRuntimesHelpersAreNeverLearned() {
        List<HostAppSignals.LearnedService> learned = HostAppSignals.learnServices(List.of(
                identity("i-1", "0::/system.slice/docker.service", "docker-proxy", 0),
                identity("i-1", "0::/system.slice/containerd.service", "containerd-shim-runc-v2", 0),
                identity("i-1", "0::/system.slice/containerd.service", "runc", 0),
                identity("i-1", "0::/system.slice/containerd.service", "runc:[2:INIT]", 0),
                identity("i-1", "0::/system.slice/docker.service", "dockerd", 0),
                identity("i-1", "0::/system.slice/containerd.service", "containerd", 0)), host("i-1", 0));
        assertEquals(List.of("i-1|svc:docker.service/dockerd", "i-1|svc:containerd.service/containerd"), keys(learned));
    }
    @Test
    void redeploysThatReplaceEveryHelperPidAreNoCrashLoop() {
        List<HostAppSignals.LearnedService> learned = HostAppSignals.learnServices(List.of(
                identity("i-1", "0::/system.slice/docker.service", "docker-proxy", 0),
                identity("i-1", "0::/system.slice/docker.service", "dockerd", 0)), host("i-1", 0));
        List<Map<String, Object>> rows = new ArrayList<>(scrapes("i-1", "0::/system.slice/docker.service", "dockerd", 1800, 0, "900"));
        // four redeploys in the last 15 minutes, each with a new docker-proxy
        rows.addAll(scrapes("i-1", "0::/system.slice/docker.service", "docker-proxy", 1800, 720, "1001"));
        rows.addAll(scrapes("i-1", "0::/system.slice/docker.service", "docker-proxy", 690, 480, "1002"));
        rows.addAll(scrapes("i-1", "0::/system.slice/docker.service", "docker-proxy", 450, 300, "1003"));
        rows.addAll(scrapes("i-1", "0::/system.slice/docker.service", "docker-proxy", 270, 120, "1004"));
        rows.addAll(scrapes("i-1", "0::/system.slice/docker.service", "docker-proxy", 90, 0, "1005"));
        HostAppSignals.ServiceResult r = HostAppSignals.judgeServices(learned, rows, NOW);
        assertTrue(r.loops().isEmpty());
        assertTrue(r.down().isEmpty());
        assertEquals(Set.of(AppSignals.healthKey(PredefinedAlertCatalog.SERVICE_DOWN, "i-1|svc:docker.service/dockerd")), r.healthy().keySet());
    }
    @Test
    void theHostsOwnScrapeTimesSayItIsFreshWhenItsOnlyServiceIsGone() {
        List<Map<String, Object>> rows = scrapes("i-1", UNIT_CG, "java", 1800, 360, "100");
        assertTrue(HostAppSignals.judgeServices(List.of(SERVICE), rows, NOW).down().isEmpty(), "without them the host looks stale");
        HostAppSignals.ServiceResult r = HostAppSignals.judgeServices(List.of(SERVICE), rows, List.of(hostScrapes("i-1")), NOW);
        assertEquals(1, r.down().size());
        assertEquals(NOW.minusSeconds(330), r.down().get(0).stoppedAt());
    }
    @Test
    void aCutReadDropsTheLastHostAndKeepsTheOthers() {
        List<Map<String, Object>> rows = new ArrayList<>(scrapes("i-1", UNIT_CG, "java", 120, 0, "100"));
        rows.addAll(scrapes("i-2", UNIT_CG, "java", 120, 60, "200"));
        HostAppSignals.Cut cut = HostAppSignals.cut(rows, List.of(hostScrapes("i-1"), hostScrapes("i-2")));
        assertEquals(1, cut.judgedHosts());
        assertTrue(cut.scrapes().stream().allMatch(r -> "i-1".equals(r.get("instance_id"))));
        assertEquals(List.of("i-1"), cut.hostScrapes().stream().map(r -> r.get("instance_id")).toList());
    }
    // ---- reading an account ----
    private static XpAgent agent(String instance) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(7L);
        a.setInstanceId(instance);
        a.setState("ACTIVE");
        return a;
    }
    @Test
    void theLiveReadIsNarrowedToLearnedServicesAndACutReadStillJudgesTheHostsItHas() {
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        XpAgentRepository agents = mock(XpAgentRepository.class);
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-1"), agent("i-2"), agent("i-3")));
        List<ScopedSql> executed = new ArrayList<>();
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            executed.add(q);
            String sql = q.sql();
            if (sql.contains("longest_life")) {
                return List.of(identity("i-1", UNIT_CG, "java", 0), identity("i-2", UNIT_CG, "java", 0));
            }
            if (sql.contains("uniqExact(toStartOfFiveMinutes(ts))")) {
                List<Map<String, Object>> hosts = new ArrayList<>(host("i-1", 0));
                hosts.addAll(host("i-2", 0));
                hosts.addAll(host("i-3", 0));
                return hosts;
            }
            if (sql.contains(" AS scrapes")) {
                return List.of(hostScrapes("i-1"), hostScrapes("i-2"));
            }
            // i-1's java stopped 6 minutes ago; i-2's rows run to the cap, so the read is cut inside them and its java
            // would look as if it had stopped 10 minutes ago.
            List<Map<String, Object>> rows = new ArrayList<>(scrapes("i-1", UNIT_CG, "java", 1800, 360, "100"));
            List<Map<String, Object>> i2 = scrapes("i-2", UNIT_CG, "java", 1800, 600, "200");
            rows.addAll(i2);
            rows.addAll(Collections.nCopies(TenantScopedQueryBuilder.PROCESS_SCRAPES_LIMIT - rows.size(), i2.get(i2.size() - 1)));
            return rows;
        });
        HostAppSignals signals = new HostAppSignals(executor, agents, Clock.fixed(NOW, ZoneOffset.UTC));
        AppSignals.Reading r = signals.read(7L, NOW, PredefinedAlertCatalog.SERVICE_DOWN::equals);
        assertEquals(Set.of(PredefinedAlertCatalog.SERVICE_DOWN), r.judged(), "a cut read is still a read");
        assertEquals(List.of("i-1|svc:checkout.service/java"), r.hits().stream().map(AppSignals.Hit::resourceKey).toList(), "i-2 is not judged");
        assertTrue(r.healthy().isEmpty());
        ScopedSql live = executed.stream().filter(q -> q.sql().contains(" AS pids")).findFirst().orElseThrow();
        assertTrue(live.params().containsAll(List.of("i-1", "i-2", "java")), String.valueOf(live.params()));
        assertFalse(live.params().contains("i-3"), "i-3 has no learned service");
        ScopedSql hostTimes = executed.stream().filter(q -> q.sql().contains(" AS scrapes")).findFirst().orElseThrow();
        assertFalse(hostTimes.params().contains("i-3"));
        for (ScopedSql q : executed) {
            assertEquals(List.of(7L), q.tenantIds());
        }
    }
}
