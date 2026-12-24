package com.xammer.cloud.xamai.providers.azure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.ModelProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The runtime switch, through Spring, with both of the app's ObjectMapper beans present (an ambiguous mapper took
 * UAT down once). Exactly one Azure model provider exists for each runtime value.
 */
class FoundryAgentModelProviderSpringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean("objectMapper", ObjectMapper.class, ObjectMapper::new)
            .withBean("redisObjectMapper", ObjectMapper.class, ObjectMapper::new)
            .withUserConfiguration(AzureOpenAiModelProvider.class, FoundryAgentModelProvider.class);

    @Test
    void chatIsTheDefaultRuntime() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed().hasSingleBean(ModelProvider.class);
            assertThat(ctx.getBean(ModelProvider.class)).isInstanceOf(AzureOpenAiModelProvider.class);
        });
    }

    @Test
    void foundryAgentRuntimeReplacesDirectChat() {
        runner.withPropertyValues("xamai.azure.runtime=foundry-agent",
                        "xamai.azure.project-endpoint=https://x.services.ai.azure.com/api/projects/p",
                        "xamai.azure.endpoint=https://x.cognitiveservices.azure.com/",
                        "xamai.azure.deployment=xamai-chat",
                        "xamai.azure.tenant-id=t", "xamai.azure.client-id=c", "xamai.azure.client-secret=s")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed().hasSingleBean(ModelProvider.class);
                    assertThat(ctx.getBean(ModelProvider.class)).isInstanceOf(FoundryAgentModelProvider.class);
                });
    }

    @Test
    void anotherProviderGetsNeither() {
        runner.withPropertyValues("xamai.provider=bedrock", "xamai.azure.runtime=foundry-agent")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(ModelProvider.class));
    }
}
