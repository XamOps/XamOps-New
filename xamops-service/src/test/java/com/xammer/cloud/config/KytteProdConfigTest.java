package com.xammer.cloud.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.io.IOException;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Kytte settings in the prod profile resolve from AWS Secrets Manager the way prod loads it: the
 * keys of prod/xamops_app become properties, and application-prod.properties reads them by name.
 */
class KytteProdConfigTest {

    private static StandardEnvironment prodWith(Map<String, Object> secret) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        Properties base = PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));
        Properties prod = PropertiesLoaderUtils.loadProperties(new ClassPathResource("application-prod.properties"));
        // Highest precedence first, as Spring orders them: the imported secret, the prod file, the base file.
        env.getPropertySources().addFirst(new MapPropertySource("secret", secret));
        env.getPropertySources().addLast(new MapPropertySource("prod", Map.copyOf((Map) prod)));
        env.getPropertySources().addLast(new MapPropertySource("base", Map.copyOf((Map) base)));
        return env;
    }

    @Test
    void theKeyComesFromTheUppercaseSecretKey() throws IOException {
        assertThat(prodWith(Map.of("KYTTE_API_KEY", "k-upper")).resolvePlaceholders("${kytte.api.key}"))
                .isEqualTo("k-upper");
    }

    @Test
    void theLowercaseSecretKeyWorksToo() throws IOException {
        assertThat(prodWith(Map.of("kytte_api_key", "k-lower")).resolvePlaceholders("${kytte.api.key}"))
                .isEqualTo("k-lower");
    }

    @Test
    void withNoKeyInTheSecretTheValueIsBlankAndStartupIsNotBlocked() throws IOException {
        assertThat(prodWith(Map.of()).resolvePlaceholders("${kytte.api.key}")).isEmpty();
    }

    @Test
    void theXammerAccountListDefaultsAndCanBeOverriddenFromTheSecret() throws IOException {
        assertThat(prodWith(Map.of()).resolvePlaceholders("${kytte.allowed-aws-account-ids}")).isEqualTo("605134457560");
        assertThat(prodWith(Map.of("kytte_allowed_aws_account_ids", "111111111111,222222222222"))
                .resolvePlaceholders("${kytte.allowed-aws-account-ids}")).isEqualTo("111111111111,222222222222");
    }
}
