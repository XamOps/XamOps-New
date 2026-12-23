package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAlertRule;
import com.xammer.cloud.xampulse.dto.XpAlertScope;
import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.insight.ForecastService;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.insight.XamPulseAnomalyDetector;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The servers an alert check covers: a server the incident cleanup marked gone is never among them. */
class ConditionEvaluatorUniverseTest {

    private XpAgentRepository agents;
    private ConditionEvaluator evaluator;

    @BeforeEach
    void setUp() {
        agents = mock(XpAgentRepository.class);
        evaluator = new ConditionEvaluator(mock(RuleCompiler.class), mock(ClickHouseExecutor.class), agents,
                mock(ForecastService.class), mock(XamPulseAnomalyDetector.class));
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(
                agent("i-active", "ACTIVE", null),
                agent("i-gone", "ACTIVE", Instant.parse("2026-01-01T00:00:00Z")),
                agent("i-paused", "PAUSED", null)));
    }

    @Test
    void allServersRule_coversActiveServersThatAreNotGone() {
        assertEquals(List.of("i-active"), evaluator.universe(7L, rule(null)));
        assertEquals(List.of("i-active"), evaluator.universe(7L, rule(List.of())));
    }

    @Test
    void pickedServersRule_dropsGoneServersAndKeepsTheRestAsPicked() {
        // A picked server without an agent yet (still installing) stays in, as before.
        assertEquals(List.of("i-active", "i-new"), evaluator.universe(7L, rule(List.of("i-active", "i-gone", "i-new"))));
    }

    @Test
    void aGoneServerRaisesNoHostDown_andComesBackOnceItsMarkIsCleared() {
        assertEquals(List.of(), ConditionEvaluator.heartbeat(List.of(), evaluator.universe(7L, rule(List.of("i-gone"))), null,
                Instant.now()));

        XpAgent back = agent("i-gone", "ACTIVE", null); // the agent checked in: the heartbeat cleared the mark
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(back));

        List<ConditionEvaluator.Observation> down = ConditionEvaluator.heartbeat(List.of(),
                evaluator.universe(7L, rule(null)), null, Instant.now());
        assertEquals(1, down.size());
        assertEquals("i-gone", down.get(0).group());
    }

    @Test
    void aGoneServerGetsNoMemoryOrDiskForecast_andComesBackOnceItsMarkIsCleared() {
        // The deleted server's 14 days of history still rise toward full: without the mark it kept forecasting, and
        // every cleanup run that resolved its incident was followed by a new incident and email.
        ClickHouseExecutor store = mock(ClickHouseExecutor.class);
        when(store.query(any())).thenReturn(risingToEightyFive("i-active", "i-gone"));
        ConditionEvaluator forecasting = new ConditionEvaluator(new RuleCompiler(), store, agents, new ForecastService(),
                mock(XamPulseAnomalyDetector.class));
        PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(mock(HealthScoreService.class));

        for (String key : List.of(PredefinedAlertCatalog.MEMORY_FORECAST, PredefinedAlertCatalog.DISK_FORECAST)) {
            List<ConditionEvaluator.Observation> seen = forecasting.observe(7L, catalog.rule(7L, catalog.definition(key)), Instant.now());
            assertEquals(List.of("i-active|"), groups(seen), key);
            assertTrue(seen.get(0).breaching(), key + ": about 3 days to full, inside the 7-day horizon");
        }

        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(
                agent("i-active", "ACTIVE", null), agent("i-gone", "ACTIVE", null))); // the agent checked in again
        assertEquals(List.of("i-active|", "i-gone|"), groups(forecasting.observe(7L,
                catalog.rule(7L, catalog.definition(PredefinedAlertCatalog.MEMORY_FORECAST)), Instant.now())));
    }

    /** Six daily points per server, rising 5 points a day from 60% to 85%. */
    private static List<Map<String, Object>> risingToEightyFive(String... instanceIds) {
        long day0 = Instant.parse("2026-01-01T00:00:00Z").getEpochSecond();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String instanceId : instanceIds) {
            for (int day = 0; day < 6; day++) {
                rows.add(Map.of("t", day0 + day * 86_400L, "g0", instanceId, "g1", "", "v", 0.60 + 0.05 * day));
            }
        }
        return rows;
    }

    private static List<String> groups(List<ConditionEvaluator.Observation> observations) {
        return observations.stream().map(ConditionEvaluator.Observation::group).sorted().toList();
    }

    private static XpAgent agent(String instanceId, String state, Instant goneAt) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(7L);
        a.setInstanceId(instanceId);
        a.setState(state);
        a.setGoneAt(goneAt);
        return a;
    }

    private static XpAlertRule rule(List<String> instanceIds) {
        return new XpAlertRule(1L, 0L, "Host down or unreachable", true, "CRITICAL",
                new XpAlertScope(List.of(7L), instanceIds, null),
                new XpCondition("HEARTBEAT_MISSING", null, null, null, null, "5m", null, null, "0m", "ALERT", null),
                null, null);
    }
}
