package com.xammer.cloud.xampulse.service.alert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.security.SecurityFindingIngestService;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpAlertRuleRepository;
import com.xammer.cloud.xampulse.repository.XpAlertStateRepository;
import com.xammer.cloud.xampulse.repository.XpLogSourceRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.security.HostSecurityAllowListService;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;
/**
 * Builds the host-rules bean the way the application does: XamPulse on or off, two ObjectMapper beans ("objectMapper"
 * and "redisObjectMapper"), the host-rules flag on or off; and checks where the per-minute evaluator runs it.
 */
class HostSecurityWiringTest {
    private static final Instant NOW = Instant.parse("2026-01-05T10:30:00Z");
    private ApplicationContextRunner runner(boolean xampulse, boolean hostRules) {
        return new ApplicationContextRunner()
                .withPropertyValues("xampulse.enabled=" + xampulse, "xampulse.security.host-rules.enabled=" + hostRules)
                .withBean("objectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean("redisObjectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean(ClickHouseExecutor.class, () -> mock(ClickHouseExecutor.class))
                .withBean(XpAccountConfigRepository.class, () -> mock(XpAccountConfigRepository.class))
                .withBean(XpAgentRepository.class, () -> mock(XpAgentRepository.class))
                .withBean(CloudAccountRepository.class, () -> mock(CloudAccountRepository.class))
                .withBean(XpLogSourceRepository.class, () -> mock(XpLogSourceRepository.class))
                .withBean(HostSecurityAllowListService.class, () -> mock(HostSecurityAllowListService.class))
                .withBean(SecurityFindingIngestService.class, () -> mock(SecurityFindingIngestService.class))
                .withUserConfiguration(HostSecuritySignals.class);
    }
    @Test
    void xamPulseOnCreatesTheBeanAndTheRulesFlagTurnsItOn() {
        runner(true, true).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasBean("xpHostSecuritySignals");
            HostSecuritySignals signals = ctx.getBean(HostSecuritySignals.class);
            assertThat(signals.rulesEnabled()).isTrue();
            signals.evaluateAll(NOW);
            verify(ctx.getBean(XpAccountConfigRepository.class)).findAll();
        });
    }
    @Test
    void rulesFlagOffTouchesNothing() {
        runner(true, false).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            HostSecuritySignals signals = ctx.getBean(HostSecuritySignals.class);
            assertThat(signals.rulesEnabled()).isFalse();
            signals.evaluateAll(NOW);
            verifyNoInteractions(ctx.getBean(ClickHouseExecutor.class), ctx.getBean(XpAccountConfigRepository.class),
                    ctx.getBean(XpAgentRepository.class));
            // The ingest mock only received Spring's own setter injection.
            verify(ctx.getBean(SecurityFindingIngestService.class), never()).ingestHostFinding(any(), any(), anyBoolean());
        });
    }
    @Test
    void xamPulseOffLeavesTheBeanOut() {
        runner(false, true).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean("xpHostSecuritySignals").doesNotHaveBean(HostSecuritySignals.class);
        });
    }
    @Test
    void theEvaluatorRunsHostRulesAfterThePredefinedAlertsAndBeforeAutoResolveAndSurvivesTheirFailure() {
        XpAlertRuleRepository rules = mock(XpAlertRuleRepository.class);
        when(rules.findAllEnabledForScheduler()).thenReturn(List.of());
        AlertEvaluator scheduler = new AlertEvaluator(rules, mock(XpAlertStateRepository.class), mock(ConditionEvaluator.class),
                mock(IncidentService.class), mock(IncidentCorrelator.class), mock(SilenceService.class), mock(NotificationRouter.class),
                mock(SchedulingEnvironmentConfig.class), new ObjectMapper());
        PredefinedAlertEvaluator predefined = mock(PredefinedAlertEvaluator.class);
        HostSecuritySignals host = mock(HostSecuritySignals.class);
        IncidentAutoResolver resolver = mock(IncidentAutoResolver.class);
        doThrow(new IllegalStateException("clickhouse down")).when(host).evaluateAll(NOW);
        scheduler.setPredefinedAlertEvaluator(predefined);
        scheduler.setHostSecuritySignals(host);
        scheduler.setIncidentAutoResolver(resolver);
        scheduler.evaluateAll(NOW);
        InOrder order = inOrder(predefined, host, resolver);
        order.verify(predefined).evaluateAll(NOW);
        order.verify(host).evaluateAll(NOW);
        order.verify(resolver).resolveAll(NOW);
        scheduler.shutdown();
    }
    @Test
    void theEvaluatorRunsWithoutTheHostRulesBean() {
        XpAlertRuleRepository rules = mock(XpAlertRuleRepository.class);
        when(rules.findAllEnabledForScheduler()).thenReturn(List.of());
        AlertEvaluator scheduler = new AlertEvaluator(rules, mock(XpAlertStateRepository.class), mock(ConditionEvaluator.class),
                mock(IncidentService.class), mock(IncidentCorrelator.class), mock(SilenceService.class), mock(NotificationRouter.class),
                mock(SchedulingEnvironmentConfig.class), new ObjectMapper());
        IncidentAutoResolver resolver = mock(IncidentAutoResolver.class);
        scheduler.setIncidentAutoResolver(resolver);
        scheduler.evaluateAll(NOW);
        verify(resolver).resolveAll(NOW);
        scheduler.shutdown();
    }
}
