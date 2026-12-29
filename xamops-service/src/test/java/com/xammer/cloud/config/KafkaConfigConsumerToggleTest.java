package com.xammer.cloud.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.test.util.ReflectionTestUtils;

class KafkaConfigConsumerToggleTest {

    private ConcurrentKafkaListenerContainerFactory<String, String> factory(boolean enabled) {
        KafkaConfig config = new KafkaConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(config, "consumerEnabled", enabled);
        return config.sreKafkaListenerContainerFactory();
    }

    @Test
    void consumerStartsByDefault() {
        assertThat(ReflectionTestUtils.getField(factory(true), "autoStartup")).isEqualTo(true);
    }

    @Test
    void consumerDoesNotStartWhenDisabled() {
        assertThat(ReflectionTestUtils.getField(factory(false), "autoStartup")).isEqualTo(false);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"uat", "preprod", "prod"})
    void deployedProfilesDisableTheConsumer(String profile) throws Exception {
        Properties p = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/application-" + profile + ".properties")) {
            p.load(in);
        }
        assertThat(p.getProperty("sre.kafka.consumer.enabled")).isEqualTo("false");
    }
}
