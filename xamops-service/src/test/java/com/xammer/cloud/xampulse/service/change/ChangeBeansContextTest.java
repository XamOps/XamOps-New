package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.xampulse.controller.XamPulseChangeTokensController;
import com.xammer.cloud.xampulse.controller.XamPulseIncidentChangesController;
import com.xammer.cloud.xampulse.controller.agent.XamPulseChangeIngestController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Change awareness beans exist only with xampulse.enabled=true, each under its explicit xp-prefixed name. */
class ChangeBeansContextTest {

    static final Map<String, Class<?>> BEANS = Map.of(
            "xpChangeWriter", ChangeWriter.class,
            "xpChangeIngestTokenService", ChangeIngestTokenService.class,
            "xpChangeIngestRateLimiter", ChangeIngestRateLimiter.class,
            "xpChangeIngestService", ChangeIngestService.class,
            "xpChangeIngestController", XamPulseChangeIngestController.class,
            "xpChangeTokensController", XamPulseChangeTokensController.class,
            "xpChangeQueryService", ChangeQueryService.class,
            "xpChangeRankingService", ChangeRankingService.class,
            "xpIncidentChangesController", XamPulseIncidentChangesController.class,
            "xpRecentChangeLineService", RecentChangeLineService.class);

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(BEANS.values().toArray(Class<?>[]::new));

    @Test
    void noChangeBeanExistsWhenXamPulseIsOff() {
        for (List<String> props : List.of(List.<String>of(), List.of("xampulse.enabled=false"))) {
            runner.withPropertyValues(props.toArray(String[]::new)).run(ctx -> {
                assertThat(ctx).hasNotFailed();
                for (var e : BEANS.entrySet()) {
                    assertThat(ctx).doesNotHaveBean(e.getKey()).doesNotHaveBean(e.getValue());
                }
            });
        }
    }

    @Test
    void everyBeanHasItsExplicitName() {
        var registry = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        BEANS.forEach((name, type) -> assertThat(org.springframework.context.annotation.AnnotationBeanNameGenerator.INSTANCE
                .generateBeanName(new org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition(type), registry))
                .as(type.getSimpleName()).isEqualTo(name));
    }
}
