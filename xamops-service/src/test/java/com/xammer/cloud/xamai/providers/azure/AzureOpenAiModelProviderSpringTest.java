package com.xammer.cloud.xamai.providers.azure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.ModelProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the provider the way the application does, through Spring. A unit test that calls a constructor
 * directly cannot catch Spring failing to choose one, which took UAT down once.
 */
class AzureOpenAiModelProviderSpringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withUserConfiguration(AzureOpenAiModelProvider.class);

    @Test
    void startsWithNoSettingsAtAll() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(ModelProvider.class).id()).isEqualTo("azure");
        });
    }

    @Test
    void startsWithAServicePrincipalConfigured() {
        runner.withPropertyValues(
                        "xamai.azure.endpoint=https://example.cognitiveservices.azure.com/",
                        "xamai.azure.deployment=xamai-chat",
                        "xamai.azure.tenant-id=t", "xamai.azure.client-id=c", "xamai.azure.client-secret=s")
                .run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(ModelProvider.class));
    }

    @Test
    void isNotCreatedWhenAnotherProviderIsSelected() {
        runner.withPropertyValues("xamai.provider=bedrock")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(ModelProvider.class));
    }
}
