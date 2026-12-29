package com.xammer.cloud.xampulse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.EmailService;
import com.xammer.cloud.xampulse.controller.XamPulseStatusController;
import com.xammer.cloud.xampulse.repository.*;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ControllerAdvice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class XamPulseWiringTest {

    // ---------------- bean naming (plan 7.1 / review M4) ----------------

    @Test
    void everyXamPulseStereotypeBeanHasAnExplicitXpPrefixedNameAndNoSimpleNameIsSharedWithOtherPackages() throws Exception {
        ClassPathScanningCandidateComponentProvider p = new ClassPathScanningCandidateComponentProvider(false);
        p.setEnvironment(enabledEnvironment()); // conditional beans are only candidates when the feature is on
        p.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        Map<String, List<String>> bySimpleName = new HashMap<>();
        List<String> unnamed = new ArrayList<>();
        for (BeanDefinition bd : p.findCandidateComponents("com.xammer.cloud")) {
            Class<?> c = Class.forName(bd.getBeanClassName());
            bySimpleName.computeIfAbsent(c.getSimpleName(), k -> new ArrayList<>()).add(c.getName());
            if (c.getName().startsWith("com.xammer.cloud.xampulse.") && !c.getName().contains("Test")
                    && !AnnotatedElementUtils.isAnnotated(c, ControllerAdvice.class)) {
                String name = explicitName(c);
                if (name == null || !name.startsWith("xp")) {
                    unnamed.add(c.getName() + " -> " + name);
                }
            }
        }
        assertTrue(unnamed.isEmpty(), "XamPulse beans need an explicit xp-prefixed name: " + unnamed);
        List<String> clashes = new ArrayList<>();
        bySimpleName.forEach((simple, classes) -> {
            boolean ours = classes.stream().anyMatch(n -> n.startsWith("com.xammer.cloud.xampulse."));
            if (ours && classes.size() > 1) {
                clashes.add(simple + " " + classes);
            }
        });
        assertTrue(clashes.isEmpty(), "simple-name clashes with XamPulse classes: " + clashes);
        assertTrue(Class.forName("com.xammer.cloud.xampulse.service.insight.XamPulseAnomalyDetector") != null);
        assertTrue(bySimpleName.containsKey("AnomalyDetector"), "the SRE AnomalyDetector still exists, which is why ours is prefixed");
    }

    private static String explicitName(Class<?> c) {
        for (var a : c.getAnnotations()) {
            try {
                Object v = a.annotationType().getMethod("value").invoke(a);
                if (v instanceof String s && !s.isBlank() && isStereotype(a.annotationType())) {
                    return s;
                }
            } catch (ReflectiveOperationException ignored) {
                // annotation has no String value()
            }
        }
        return null;
    }

    private static boolean isStereotype(Class<?> annotation) {
        return annotation == Component.class || AnnotatedElementUtils.isAnnotated(annotation, Component.class);
    }

    private static org.springframework.core.env.StandardEnvironment enabledEnvironment() {
        var env = new org.springframework.core.env.StandardEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("t",
                Map.of("xampulse.enabled", "true", "xampulse.azure.enabled", "true")));
        return env;
    }

    // ---------------- context wiring ----------------

    @Configuration
    // A test's own Spring Boot application (XpAccountConfigLockingTest's @SpringBootConfiguration +
    // @EnableAutoConfiguration for its JPA slice) sits under this package too: scanned, it would switch on every
    // auto-configuration, JPA and Flyway included, and run the whole app's migrations here. Only module beans count.
    @ComponentScan(value = "com.xammer.cloud.xampulse", excludeFilters = @ComponentScan.Filter(
            type = org.springframework.context.annotation.FilterType.ANNOTATION, classes = org.springframework.boot.SpringBootConfiguration.class))
    static class ScanConfig {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        /** The app also defines this one (CacheConfig): a constructor that cannot choose between the two fails here, as at start-up. */
        @Bean ObjectMapper redisObjectMapper() { return new ObjectMapper(); }
        @Bean CloudAccountAccessService access() { return mock(CloudAccountAccessService.class); }
        @Bean CloudAccountRepository accounts() { return mock(CloudAccountRepository.class); }
        @Bean com.xammer.cloud.repository.AwsCloudResourceRepository inventory() { return mock(com.xammer.cloud.repository.AwsCloudResourceRepository.class); }
        @Bean com.xammer.cloud.repository.AwsInventorySyncStateRepository inventorySync() { return mock(com.xammer.cloud.repository.AwsInventorySyncStateRepository.class); }
        @Bean EmailService email() { return mock(EmailService.class); }
        @Bean org.springframework.mail.javamail.JavaMailSender mailSender() { return mock(org.springframework.mail.javamail.JavaMailSender.class); }
        @Bean StringRedisTemplate redis() { return mock(StringRedisTemplate.class); }
        @Bean SchedulingEnvironmentConfig scheduling() { return mock(SchedulingEnvironmentConfig.class); }
        @Bean XpAccountConfigRepository r1() { return mock(XpAccountConfigRepository.class); }
        @Bean XpAccountRegionRepository r2() { return mock(XpAccountRegionRepository.class); }
        @Bean XpAgentRepository r3() { return mock(XpAgentRepository.class); }
        @Bean XpAgentCredentialRepository r4() { return mock(XpAgentCredentialRepository.class); }
        @Bean XpLogSourceRepository r5() { return mock(XpLogSourceRepository.class); }
        @Bean XpAlertRuleRepository r6() { return mock(XpAlertRuleRepository.class); }
        @Bean XpAlertStateRepository r7() { return mock(XpAlertStateRepository.class); }
        @Bean XpIncidentRepository r8() { return mock(XpIncidentRepository.class); }
        @Bean XpIncidentEventRepository r9() { return mock(XpIncidentEventRepository.class); }
        @Bean XpSilenceRepository r10() { return mock(XpSilenceRepository.class); }
        @Bean XpChannelRepository r11() { return mock(XpChannelRepository.class); }
        @Bean XpSavedViewRepository r12() { return mock(XpSavedViewRepository.class); }
        @Bean XpUsageDailyRepository r13() { return mock(XpUsageDailyRepository.class); }
        @Bean XpAuditRepository r14() { return mock(XpAuditRepository.class); }
        @Bean XpMigrationLogRepository r15() { return mock(XpMigrationLogRepository.class); }
        @Bean com.xammer.cloud.xampulse.repository.XpReleaseHaltRepository r16() { return mock(com.xammer.cloud.xampulse.repository.XpReleaseHaltRepository.class); }
        @Bean XpPredefinedAlertStateRepository r17() { return mock(XpPredefinedAlertStateRepository.class); }
        @Bean com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository r18() { return mock(com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository.class); }
        @Bean XpChangeIngestTokenRepository r19() { return mock(XpChangeIngestTokenRepository.class); }
        @Bean com.xammer.cloud.xampulse.repository.XpHostSecurityAllowRepository r20() { return mock(com.xammer.cloud.xampulse.repository.XpHostSecurityAllowRepository.class); }
        @Bean com.xammer.cloud.xampulse.repository.XpHostSecurityRunRepository r21() { return mock(com.xammer.cloud.xampulse.repository.XpHostSecurityRunRepository.class); }
        // The application's JPA transaction manager (the stack watcher runs its target updates in a transaction).
        @Bean org.springframework.transaction.PlatformTransactionManager transactionManager() { return mock(org.springframework.transaction.PlatformTransactionManager.class); }
        // slice B (onboarding / agent enrolment) collaborators from the rest of the application
        @Bean com.xammer.cloud.service.AwsClientProvider awsClientProvider() { return mock(com.xammer.cloud.service.AwsClientProvider.class); }
        @Bean com.xammer.cloud.service.inventory.InventoryProjectionService inventoryProjection() { return mock(com.xammer.cloud.service.inventory.InventoryProjectionService.class); }
        @Bean com.xammer.cloud.repository.UserRepository users() { return mock(com.xammer.cloud.repository.UserRepository.class); }
        // Alert email recipients: who has been granted each account.
        @Bean com.xammer.cloud.repository.UserCloudAccountAccessRepository grants() { return mock(com.xammer.cloud.repository.UserCloudAccountAccessRepository.class); }
        @Bean software.amazon.awssdk.services.sts.StsClient stsClient() { return mock(software.amazon.awssdk.services.sts.StsClient.class); }
        // Security incidents: the live findings table, and the IAM scorer the SRE identity tool reuses.
        @Bean com.xammer.cloud.repository.CloudSecurityFindingRepository securityFindings() { return mock(com.xammer.cloud.repository.CloudSecurityFindingRepository.class); }
        // The host security rules write their findings through the (always-on) Security Center ingest.
        @Bean com.xammer.cloud.service.security.SecurityFindingIngestService securityFindingIngest() { return mock(com.xammer.cloud.service.security.SecurityFindingIngestService.class); }
        @Bean com.xammer.cloud.service.security.IamPrivilegeAnalyzer iamPrivilegeAnalyzer() { return mock(com.xammer.cloud.service.security.IamPrivilegeAnalyzer.class); }
    }

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(ScanConfig.class)
                .withPropertyValues("cors.allowed-origins=http://localhost:3000");
    }

    @Test
    void whenDisabledNothingThatNeedsClickHouseIsCreatedButStatusStillAnswers() {
        runner().withPropertyValues("xampulse.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertEquals(0, ctx.getBeansOfType(ClickHouseExecutor.class).size());
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.config.ClickHouseConnections.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.controller.XamPulseLogsController.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.alert.AlertEvaluator.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.alert.PredefinedAlertEvaluator.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.websocket.XamPulseTailWebSocketHandler.class).length);
            var status = ctx.getBean(XamPulseStatusController.class).status();
            assertFalse(status.enabled());
            assertFalse(status.demoAvailable());
        });
    }

    @Test
    void whenEnabledTheWholeModuleWiresWithoutMissingOrCircularBeans() {
        runner().withPropertyValues("xampulse.enabled=true", "xampulse.clickhouse.url=jdbc:clickhouse://localhost:8123/xampulse",
                "xampulse.clickhouse.reader-user=r", "xampulse.clickhouse.writer-user=w").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertNotNull(ctx.getBean(ClickHouseExecutor.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.controller.XamPulseLogsController.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.AlertEvaluator.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.PredefinedAlertEvaluator.class));
            assertNotNull(ctx.getBean(XpPredefinedAlertStateRepository.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.websocket.XamPulseTailWebSocketHandler.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.config.XamPulseWebSocketConfig.class));
            assertTrue(ctx.getBean(XamPulseStatusController.class).status().enabled());
            assertFalse(ctx.getBean(XamPulseStatusController.class).status().demoAvailable(), "server-side demo is not built");
        });
    }

    private static final String[] ENABLED = {"xampulse.enabled=true", "xampulse.clickhouse.url=jdbc:clickhouse://localhost:8123/xampulse",
            "xampulse.clickhouse.reader-user=r", "xampulse.clickhouse.writer-user=w"};

    private static String[] with(String... extra) {
        List<String> all = new ArrayList<>(List.of(ENABLED));
        all.addAll(List.of(extra));
        return all.toArray(new String[0]);
    }

    @Test
    void pass2BeansAreWiredWhenEnabledAndTheArchiveRunBeansAreAbsentByDefault() {
        runner().withPropertyValues(ENABLED).run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.controller.XamPulseAgentFleetController.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.agent.AgentFleetService.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.agent.IngestQuotaService.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.platform.XpIdempotencyService.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.stream.TailAccessRevalidator.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.config.ClickHouseSettingsBootCheck.class));
            // the estimate endpoint is always there; the run side is flag gated and OFF by default
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.controller.XamPulseArchiveSearchController.class));
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.controller.XamPulseArchiveSearchRunController.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.archive.ArchiveSearchRunner.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.archive.ArchiveSearchJobStore.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.archive.ArchiveSearchExecutor.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.archive.ArchiveFailureAlerter.class).length);
        });
    }

    @Test
    void azureEnrolmentBeansExistOnlyWhenTheAzureFlagIsOn() {
        runner().withPropertyValues(ENABLED).run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.azure.AzureAttestationVerifier.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.azure.AzureIssuerCertificates.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.class).length);
            assertFalse(ctx.getBean(com.xammer.cloud.xampulse.service.agent.AgentEnrollmentService.class).azureEnabled());
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.service.setup.AzureSetupService.class).length);
            assertEquals(0, ctx.getBeanNamesForType(com.xammer.cloud.xampulse.controller.XamPulseAzureSetupController.class).length);
            assertFalse(ctx.getBean(XamPulseStatusController.class).status().azure());
        });
        runner().withPropertyValues(with("xampulse.azure.enabled=true")).run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.azure.AzureAttestationVerifier.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.azure.AzureIssuerCertificates.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.class));
            assertTrue(ctx.getBean(com.xammer.cloud.xampulse.service.agent.AgentEnrollmentService.class).azureEnabled());
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.setup.AzureSetupService.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.controller.XamPulseAzureSetupController.class));
            assertTrue(ctx.getBean(XamPulseStatusController.class).status().azure());
        });
    }

    @Test
    void archiveRunBeansExistOnlyWhenTheArchiveFlagIsOn() {
        runner().withPropertyValues(with("xampulse.archive.enabled=true")).run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.controller.XamPulseArchiveSearchRunController.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.archive.ArchiveSearchRunner.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.archive.ArchiveSearchJobStore.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.archive.ArchiveSearchExecutor.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.archive.ArchiveFailureAlerter.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.archive.ArchiveWriterJob.class));
        });
    }

    @Test
    void enabledWithoutAClickHouseUrlFailsFastWithAClearMessage() {
        runner().withPropertyValues("xampulse.enabled=true").run(ctx -> {
            assertNotNull(ctx.getStartupFailure());
            assertTrue(String.valueOf(ctx.getStartupFailure().getMessage() + rootMessage(ctx.getStartupFailure()))
                    .contains("xampulse.clickhouse.url"));
        });
    }

    private static String rootMessage(Throwable t) {
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return String.valueOf(t.getMessage());
    }
}
