package com.xammer.cloud.autospotting.profile;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AC-SPN-11 / XC-11 (plan-phase-05.md task 5.2): no profile except prod and uat (the latter approved on
 * 2026-12-18, applied 2026-12-21) sets {@code autospotting.enabled=true}, and no profile names
 * the legacy SQS queue URL (prod leaves it blank, so the legacy listener is idle there too). Reads the
 * real {@code application*.properties} on the classpath, so a future edit that re-adds the flag or
 * the queue to a non-prod profile fails this test.
 */
class ProfileDefaultsTest {


    private static final List<String> NON_PROD_PROFILES = List.of("local", "uat", "preprod");

    private Properties load(String resource) throws Exception {
        ClassPathResource r = new ClassPathResource(resource);
        return r.exists() ? PropertiesLoaderUtils.loadProperties(r) : new Properties();
    }

    @Test
    void onlyProdAndUatEnableTheGlobalFlag() throws Exception {
        // Base must not set it (it lives in prod and, since 2026-12-21, uat).
        assertThat(load("application.properties").getProperty("autospotting.enabled"))
                .as("base profile must not set autospotting.enabled").isNull();
        for (String profile : List.of("local", "preprod")) {
            String value = load("application-" + profile + ".properties").getProperty("autospotting.enabled");
            assertThat(value)
                    .as("profile %s must not set autospotting.enabled=true (only prod and uat may)", profile)
                    .isIn(null, "false");
        }
        // The test profile, if present, must not set it either.
        assertThat(load("application-test.properties").getProperty("autospotting.enabled"))
                .as("profile test must not set autospotting.enabled=true").isIn(null, "false");
        // Prod and UAT set it true (UAT approved by the user on 2026-12-18, applied 2026-12-21).
        assertThat(load("application-prod.properties").getProperty("autospotting.enabled"))
                .as("prod enables the global flag").isEqualTo("true");
        assertThat(load("application-uat.properties").getProperty("autospotting.enabled"))
                .as("uat enables the global flag").isEqualTo("true");
    }

    @Test
    void noProfileNamesALegacyQueueAndProdLeavesItBlank() throws Exception {
        assertThat(load("application.properties").getProperty("autospotting.sqs.queue-url"))
                .as("base profile must not name a legacy queue").isNull();
        for (String profile : NON_PROD_PROFILES) {
            String value = load("application-" + profile + ".properties").getProperty("autospotting.sqs.queue-url");
            assertThat(value)
                    .as("profile %s must not name a legacy queue", profile)
                    .isNull();
        }
        assertThat(load("application-prod.properties").getProperty("autospotting.sqs.queue-url"))
                .as("prod sets the legacy queue URL explicitly blank: the legacy listener stays idle")
                .isNotNull().isBlank();
        // The legacy listener deletes what it processes, so no profile may point it at an events queue.
        for (String profile : List.of("", "-local", "-uat", "-preprod", "-prod")) {
            String value = load("application" + profile + ".properties").getProperty("autospotting.sqs.queue-url");
            assertThat(value == null ? "" : value)
                    .as("profile '%s' legacy queue must not be an xamops-autospotting-events queue", profile)
                    .doesNotContain("xamops-autospotting-events");
        }
    }

    private static final String UAT_EVENTS_QUEUE =
            "https://sqs.ap-south-1.amazonaws.com/605134457560/xamops-autospotting-events-uat.fifo";
    private static final String PROD_EVENTS_QUEUE =
            "https://sqs.ap-south-1.amazonaws.com/605134457560/xamops-autospotting-events.fifo";

    /** plan-phase-22.md 22.2: the events queue URL is set only in uat and prod; the UAT URL carries the -uat suffix. */
    @Test
    void theEventsQueueUrlIsSetOnlyInUatAndProd() throws Exception {
        String key = "autospotting.aws.events.queue-url";
        assertThat(load("application.properties").getProperty(key)).as("base has no queue url").isNull();
        assertThat(load("application-local.properties").getProperty(key)).as("local has no queue url").isNull();
        assertThat(load("application-preprod.properties").getProperty(key)).as("preprod has no queue url").isNull();
        assertThat(load("application-uat.properties").getProperty(key)).isEqualTo(UAT_EVENTS_QUEUE).endsWith("-uat.fifo");
        assertThat(load("application-prod.properties").getProperty(key)).isEqualTo(PROD_EVENTS_QUEUE);
    }

    /** Record-only lift: events on in uat and prod only, still record-only, and no mutation flag lifted anywhere. */
    @Test
    void theEventsFlagIsLiftedRecordOnlyAndNoMutationFlagIsLifted() throws Exception {
        assertThat(load("application.properties").getProperty("autospotting.aws.events.enabled")).isNull();
        for (String profile : List.of("local", "preprod")) {
            assertThat(load("application-" + profile + ".properties").getProperty("autospotting.aws.events.enabled"))
                    .isIn(null, "false");
        }
        for (String profile : List.of("uat", "prod")) {
            // UAT record-only is lifted to false (user approval 2026-12-18); prod stays record-only.
            String recordOnly = "uat".equals(profile) ? "false" : "true";
            Properties p = load("application-" + profile + ".properties");
            assertThat(p.getProperty("autospotting.aws.events.enabled")).isEqualTo("true");
            assertThat(p.getProperty("autospotting.aws.events.record-only")).as(profile).isEqualTo(recordOnly);
        }
        // The base value (true) is not checked here: src/test/resources/application.properties shadows the main one
        // on the test classpath. AwsEventProperties defaults record-only to true in code.
        for (String profile : List.of("", "-local", "-uat", "-preprod", "-prod")) {
            Properties p = load("application" + profile + ".properties");
            if ("-uat".equals(profile)) {
                // UAT-only lift, approved by the user on 2026-12-18: all accounts, no allowlist, real mutations.
                assertThat(p.getProperty("autospotting.aws.v2-mutations-enabled")).as(profile).isEqualTo("true");
                assertThat(p.getProperty("autospotting.aws.conversions-enabled")).as(profile).isEqualTo("true");
                assertThat(p.getProperty("autospotting.aws.conversions-allowlist-only")).as(profile).isEqualTo("false");
                assertThat(p.getProperty("autospotting.mutations.dry-run")).as(profile).isEqualTo("false");
                continue;
            }
            assertThat(p.getProperty("autospotting.aws.v2-mutations-enabled")).as(profile).isIn(null, "false");
            assertThat(p.getProperty("autospotting.aws.conversions-enabled")).as(profile).isIn(null, "false");
            assertThat(p.getProperty("autospotting.aws.conversions-allowlist-only")).as(profile).isIn(null, "true");
            assertThat(p.getProperty("autospotting.mutations.dry-run")).as(profile).isIn(null, "false");
        }
    }
}
