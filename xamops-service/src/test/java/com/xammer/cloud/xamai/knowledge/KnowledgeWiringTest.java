package com.xammer.cloud.xamai.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.TicketRepository;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.TicketService;
import com.xammer.cloud.xamai.core.XamAiService;
import com.xammer.cloud.xamai.sre.XamaiInvestigationRepository;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Builds the knowledge beans the way the application does, with two ObjectMapper beans ("objectMapper" and
 * "redisObjectMapper"), with XamPulse on and off.
 */
class KnowledgeWiringTest {

    private ApplicationContextRunner runner(boolean xampulse) {
        return new ApplicationContextRunner()
                .withPropertyValues("xampulse.enabled=" + xampulse)
                .withBean("objectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean("redisObjectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean(XamAiService.class, () -> mock(XamAiService.class))
                .withBean(KnowledgeEntryRepository.class, () -> mock(KnowledgeEntryRepository.class))
                .withBean(XpIncidentRepository.class, () -> mock(XpIncidentRepository.class))
                .withBean(XpIncidentEventRepository.class, () -> mock(XpIncidentEventRepository.class))
                .withBean(XpAccountConfigRepository.class, () -> mock(XpAccountConfigRepository.class))
                .withBean(XamaiInvestigationRepository.class, () -> mock(XamaiInvestigationRepository.class))
                .withBean(TicketRepository.class, () -> mock(TicketRepository.class))
                // TicketService uses field injection; a registered singleton is not post-processed, so its fields stay empty.
                .withInitializer(ctx -> ctx.getBeanFactory().registerSingleton("ticketService", mock(TicketService.class)))
                .withBean(CloudAccountRepository.class, () -> mock(CloudAccountRepository.class))
                .withBean(CloudAccountAccessService.class, () -> mock(CloudAccountAccessService.class))
                .withBean(SchedulingEnvironmentConfig.class, () -> mock(SchedulingEnvironmentConfig.class))
                .withBean(IncidentService.class, () -> mock(IncidentService.class))
                .withUserConfiguration(IncidentKnowledgeSource.class, TicketKnowledgeSource.class, KnowledgeDrafter.class,
                        KnowledgeDraftSweeper.class, KnowledgeService.class, KnowledgeController.class);
    }

    @Test
    void startsWithXamPulseOnIncludingTheIncidentSource() {
        runner(true).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasBean("xamaiKnowledgeService").hasBean("xamaiKnowledgeController")
                    .hasBean("xamaiKnowledgeDrafter").hasBean("xamaiKnowledgeDraftSweeper")
                    .hasBean("xamaiTicketKnowledgeSource").hasBean("xamaiIncidentKnowledgeSource");
        });
    }

    @Test
    void startsWithXamPulseOffWithoutTheIncidentSource() {
        runner(false).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasBean("xamaiKnowledgeService").hasBean("xamaiKnowledgeController")
                    .hasBean("xamaiKnowledgeDrafter").hasBean("xamaiKnowledgeDraftSweeper")
                    .hasBean("xamaiTicketKnowledgeSource").doesNotHaveBean("xamaiIncidentKnowledgeSource");
        });
    }
}
