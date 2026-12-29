package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.xampulse.controller.XamPulseChangeFeedController;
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

    static final Map<String, Class<?>> BEANS = Map.ofEntries(
            Map.entry("xpChangeWriter", ChangeWriter.class),
            Map.entry("xpChangeIngestTokenService", ChangeIngestTokenService.class),
            Map.entry("xpChangeIngestRateLimiter", ChangeIngestRateLimiter.class),
            Map.entry("xpChangeIngestService", ChangeIngestService.class),
            Map.entry("xpChangeIngestController", XamPulseChangeIngestController.class),
            Map.entry("xpChangeTokensController", XamPulseChangeTokensController.class),
            Map.entry("xpChangeQueryService", ChangeQueryService.class),
            Map.entry("xpChangeRankingService", ChangeRankingService.class),
            Map.entry("xpIncidentChangesController", XamPulseIncidentChangesController.class),
            Map.entry("xpRecentChangeLineService", RecentChangeLineService.class),
            Map.entry("xpChangeFeedService", ChangeFeedService.class),
            Map.entry("xpChangeFeedController", XamPulseChangeFeedController.class),
            Map.entry("xpChangeSourceReader", ChangeSourceReader.class),
            Map.entry("xpCloudTrailChangeSource", com.xammer.cloud.xampulse.service.aws.CloudTrailChangeSource.class));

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
    @Test
    void withXamPulseOnTheCloudTrailSourceIsWiredIntoTheReaderAndTheRanking() {
        new ApplicationContextRunner()
                .withPropertyValues("xampulse.enabled=true")
                .withBean("xpCloudTrailLookupService", com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.class,
                        () -> org.mockito.Mockito.mock(com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.class))
                .withBean(ChangeWriter.class, () -> org.mockito.Mockito.mock(ChangeWriter.class))
                .withUserConfiguration(ChangeSourceReader.class, com.xammer.cloud.xampulse.service.aws.CloudTrailChangeSource.class)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(ChangeSourceReader.class).hasBean("xpChangeSourceReader")
                            .hasBean("xpCloudTrailChangeSource");
                    assertThat(ctx.getBeansOfType(ChangeSource.class)).containsOnlyKeys("xpCloudTrailChangeSource");
                    var field = ChangeSourceReader.class.getDeclaredField("sources");
                    field.setAccessible(true);
                    assertThat((List<?>) field.get(ctx.getBean(ChangeSourceReader.class))).hasSize(1);
                });
    }
}
