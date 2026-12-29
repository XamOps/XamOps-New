package com.xammer.cloud.xamai.sre;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xamai.core.XamAiService;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.query.LogPatternService;
import com.xammer.cloud.xampulse.service.query.LogQueryService;
import com.xammer.cloud.xampulse.service.query.MetricQueryService;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Builds the SRE beans the way the application does: XamPulse on, and two ObjectMapper beans ("objectMapper" and
 * "redisObjectMapper"), which made UAT fail to start once. Unit tests that call constructors cannot catch that.
 */
class SreWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withPropertyValues("xampulse.enabled=true")
            .withBean("objectMapper", ObjectMapper.class, ObjectMapper::new)
            .withBean("redisObjectMapper", ObjectMapper.class, ObjectMapper::new)
            .withBean(XamAiService.class, () -> mock(XamAiService.class))
            .withBean(QueryScopeFactory.class, () -> mock(QueryScopeFactory.class))
            .withBean(MetricQueryService.class, () -> mock(MetricQueryService.class))
            .withBean(LogQueryService.class, () -> mock(LogQueryService.class))
            .withBean(LogPatternService.class, () -> mock(LogPatternService.class))
            .withBean(XpIncidentRepository.class, () -> mock(XpIncidentRepository.class))
            .withBean(XpIncidentEventRepository.class, () -> mock(XpIncidentEventRepository.class))
            .withBean(XamaiInvestigationRepository.class, () -> mock(XamaiInvestigationRepository.class))
            .withBean(IncidentService.class, () -> mock(IncidentService.class))
            .withBean(CloudAccountRepository.class, () -> mock(CloudAccountRepository.class))
            .withBean(CloudAccountAccessService.class, () -> mock(CloudAccountAccessService.class))
            .withUserConfiguration(SreTools.class, SreInvestigationService.class, SreController.class);

    @Test
    void startsWithTwoObjectMappersAsInTheApplication() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasBean("xamaiSreTools").hasBean("xamaiSreInvestigationService").hasBean("xamaiSreController");
        });
    }

    @Test
    void securityFlagOnAndOff() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(SreTools.class).securityEnabled()).isFalse();
        });
        runner.withPropertyValues("xamai.sre.security.enabled=false").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(SreTools.class).securityEnabled()).isFalse();
        });
        runner.withPropertyValues("xamai.sre.security.enabled=true", "xamai.sre.security.reserved-per-hour=5").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasBean("xamaiSreTools").hasBean("xamaiSreInvestigationService").hasBean("xamaiSreController");
            assertThat(ctx.getBean(SreTools.class).securityEnabled()).isTrue();
        });
    }
}
