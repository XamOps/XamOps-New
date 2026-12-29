package com.xammer.cloud.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.DbAgentConfig;
import com.xammer.cloud.domain.DbAgentDataCache;
import com.xammer.cloud.domain.DbAgentMetricsHistory;
import com.xammer.cloud.dto.dbops.AgentActiveSessionMinuteDto;
import com.xammer.cloud.dto.dbops.AgentActiveSessionsDto;
import com.xammer.cloud.dto.dbops.AgentQueryStatDto;
import com.xammer.cloud.dto.dbops.QueryStatCounter;
import com.xammer.cloud.repository.DbAgentConfigRepository;
import com.xammer.cloud.repository.DbAgentDataCacheRepository;
import com.xammer.cloud.repository.DbAgentMetricsHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DbOpsWorkloadServiceTest {

    private final ObjectMapper json = new ObjectMapper();
    private DbAgentConfigRepository agents;
    private DbAgentDataCacheRepository cache;
    private DbAgentMetricsHistoryRepository history;
    private DbOpsWorkloadService service;
    private CloudAccount account;
    private final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        agents = mock(DbAgentConfigRepository.class);
        cache = mock(DbAgentDataCacheRepository.class);
        history = mock(DbAgentMetricsHistoryRepository.class);
        service = new DbOpsWorkloadService(agents, cache, history);
        account = new CloudAccount();
        account.setId(1L);
        DbAgentConfig agent = new DbAgentConfig();
        agent.setId(7L);
        agent.setAgentName("prod-pg");
        when(agents.findByCloudAccountId(1L)).thenReturn(List.of(agent));
    }

    private static AgentQueryStatDto stat(String id, long calls, double total) {
        AgentQueryStatDto s = new AgentQueryStatDto();
        s.setDsnAlias("db-0");
        s.setDbEngine("postgres");
        s.setQueryId(id);
        s.setQueryDigest("SELECT " + id);
        s.setCallCount(calls);
        s.setTotalTimeSeconds(total);
        return s;
    }

    private DbAgentMetricsHistory row(String type, Object items, LocalDateTime at) throws Exception {
        DbAgentMetricsHistory h = new DbAgentMetricsHistory();
        h.setDbAgentId(7L);
        h.setDataType(type);
        h.setDataJson(json.writeValueAsString(items));
        h.setCollectedAt(at);
        return h;
    }

    private void latest(List<AgentQueryStatDto> stats) throws Exception {
        DbAgentDataCache c = new DbAgentDataCache();
        c.setDataJson(json.writeValueAsString(stats));
        c.setCollectedAt(now.minusMinutes(2));
        when(cache.findByDbAgentIdAndDataType(7L, "db-query-stats")).thenReturn(Optional.of(c));
    }

    @Test
    void windowIsTheChangeSinceTheBaselineAndDropsIdleStatements() throws Exception {
        latest(List.of(stat("1", 150, 30.0), stat("2", 40, 4.0)));
        List<QueryStatCounter> base = List.of(QueryStatCounter.of(stat("1", 100, 20.0)), QueryStatCounter.of(stat("2", 40, 4.0)));
        when(history.findFirstByDbAgentIdAndDataTypeAndCollectedAtLessThanEqualOrderByCollectedAtDesc(eq(7L), eq(QueryStatCounter.HISTORY_TYPE), any()))
                .thenReturn(Optional.of(row(QueryStatCounter.HISTORY_TYPE, base, now.minusHours(25))));

        List<AgentQueryStatDto> out = service.getQueryStatsWindow(account, 24);

        assertThat(out).hasSize(1);
        AgentQueryStatDto w = out.get(0);
        assertThat(w.getQueryId()).isEqualTo("1");
        assertThat(w.getCallCount()).isEqualTo(50);
        assertThat(w.getTotalTimeSeconds()).isEqualTo(10.0);
        assertThat(w.getAvgTimeSeconds()).isEqualTo(0.2);
        assertThat(w.isWindowPartial()).isFalse();
        assertThat(w.getWindowStart()).endsWith("Z");
    }

    @Test
    void aResetCounterFallsBackToTheTotalsAndSaysSo() throws Exception {
        latest(List.of(stat("1", 10, 1.0)));
        when(history.findFirstByDbAgentIdAndDataTypeAndCollectedAtLessThanEqualOrderByCollectedAtDesc(eq(7L), eq(QueryStatCounter.HISTORY_TYPE), any()))
                .thenReturn(Optional.of(row(QueryStatCounter.HISTORY_TYPE, List.of(QueryStatCounter.of(stat("1", 500, 50.0))), now.minusHours(25))));

        AgentQueryStatDto w = service.getQueryStatsWindow(account, 24).get(0);

        assertThat(w.getCallCount()).isEqualTo(10);
        assertThat(w.isCounterReset()).isTrue();
        assertThat(w.isWindowPartial()).isTrue();
    }

    @Test
    void shortHistoryUsesTheFirstRowInTheWindowAndIsPartial() throws Exception {
        latest(List.of(stat("1", 30, 3.0)));
        when(history.findFirstByDbAgentIdAndDataTypeAndCollectedAtLessThanEqualOrderByCollectedAtDesc(eq(7L), eq(QueryStatCounter.HISTORY_TYPE), any()))
                .thenReturn(Optional.empty());
        when(history.findByDbAgentIdAndDataTypeAndCollectedAtAfterOrderByCollectedAtAsc(eq(7L), eq(QueryStatCounter.HISTORY_TYPE), any()))
                .thenReturn(List.of(row(QueryStatCounter.HISTORY_TYPE, List.of(QueryStatCounter.of(stat("1", 10, 1.0))), now.minusHours(3))));

        AgentQueryStatDto w = service.getQueryStatsWindow(account, 24).get(0);

        assertThat(w.getCallCount()).isEqualTo(20);
        assertThat(w.isWindowPartial()).isTrue();
    }

    private static AgentActiveSessionMinuteDto minute(String iso, int samples, double cpu, double io, Map<String, Double> byQuery) {
        AgentActiveSessionMinuteDto m = new AgentActiveSessionMinuteDto();
        m.setDsnAlias("db-0");
        m.setDbEngine("postgres");
        m.setMinute(iso);
        m.setSamples(samples);
        m.setTotal(cpu + io);
        m.setByWait(Map.of("CPU", cpu, "IO", io));
        m.setByQuery(byQuery);
        return m;
    }

    @Test
    void downsampleWeightsMinutesByTheirReads() {
        List<AgentActiveSessionMinuteDto> minutes = List.of(
                minute("2026-12-29T10:00:00Z", 6, 1.0, 0.0, Map.of("a", 1.0)),
                minute("2026-12-29T10:01:00Z", 2, 3.0, 2.0, Map.of("b", 5.0)));

        List<AgentActiveSessionMinuteDto> points = DbOpsWorkloadService.downsample(minutes, 2);

        assertThat(points).hasSize(1);
        AgentActiveSessionMinuteDto p = points.get(0);
        assertThat(p.getMinute()).isEqualTo("2026-12-29T10:00:00Z");
        assertThat(p.getSamples()).isEqualTo(8);
        assertThat(p.getByWait().get("CPU")).isEqualTo(1.5);
        assertThat(p.getByWait().get("IO")).isEqualTo(0.5);
        assertThat(p.getTotal()).isEqualTo(2.0);
        assertThat(p.getByQuery()).containsEntry("a", 0.75).containsEntry("b", 1.25);
    }

    @Test
    void downsampleKeepsTheTopStatementsAndFoldsTheRest() {
        List<AgentActiveSessionMinuteDto> minutes = new ArrayList<>();
        Map<String, Double> q = new java.util.HashMap<>();
        for (int i = 0; i < 14; i++) q.put("q" + i, 14.0 - i);
        minutes.add(minute("2026-12-29T10:00:00Z", 1, 1, 0, q));

        AgentActiveSessionMinuteDto p = DbOpsWorkloadService.downsample(minutes, 1).get(0);

        assertThat(p.getByQuery()).hasSize(DbOpsWorkloadService.TOP_SERIES + 1);
        assertThat(p.getByQuery().get("(other)")).isEqualTo(1.0 + 2.0 + 3.0 + 4.0);
    }

    @Test
    void activeSessionsAreReadPerDatabaseAndSkipOldMinutes() throws Exception {
        String recent = now.minusMinutes(5).withSecond(0).withNano(0).toString() + ":00Z";
        String old = now.minusDays(3).withSecond(0).withNano(0).toString() + ":00Z";
        AgentActiveSessionMinuteDto a = minute(recent, 6, 1, 0, Map.of());
        AgentActiveSessionMinuteDto b = minute(recent, 6, 2, 0, Map.of());
        b.setDsnAlias("db-1");
        AgentActiveSessionMinuteDto stale = minute(old, 6, 9, 0, Map.of());
        when(history.findByDbAgentIdAndDataTypeAndCollectedAtAfterOrderByCollectedAtAsc(eq(7L), eq(DbOpsWorkloadService.ACTIVE_SESSIONS_TYPE), any()))
                .thenReturn(List.of(row(DbOpsWorkloadService.ACTIVE_SESSIONS_TYPE, List.of(stale, a, b), now.minusMinutes(1))));

        List<AgentActiveSessionsDto> out = service.getActiveSessions(account, 1);

        assertThat(out).extracting(AgentActiveSessionsDto::getDsnAlias).containsExactly("db-0", "db-1");
        assertThat(out.get(0).getPoints()).hasSize(1);
        assertThat(out.get(0).getPoints().get(0).getTotal()).isEqualTo(1.0);
        assertThat(out.get(0).getBucketMinutes()).isEqualTo(1);
    }
}
