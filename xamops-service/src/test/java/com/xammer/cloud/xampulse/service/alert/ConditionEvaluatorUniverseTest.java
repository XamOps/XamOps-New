package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAlertRule;
import com.xammer.cloud.xampulse.dto.XpAlertScope;
import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.insight.ForecastService;
import com.xammer.cloud.xampulse.service.insight.XamPulseAnomalyDetector;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
