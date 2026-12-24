package com.xammer.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotationBeanNameGenerator;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.ResourcePropertySource;

/**
 * Boot guard: two stereotype classes with the same simple name (for example two
 * {@code CostController} classes) get the same default bean name and make the real
 * application fail at startup with ConflictingBeanDefinitionException.
 *
 * This runs only Spring's component scan over {@code com.xammer.cloud} under the
 * {@code uat} profile. It needs no database, Redis, Kafka, Eureka or AWS access.
 */
class BeanNameUniquenessTest {

    private static final String BASE_PACKAGE = "com.xammer.cloud";

    @Test
    void noTwoComponentsShareABeanName() throws IOException {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        ClassPathBeanDefinitionScanner scanner = new ClassPathBeanDefinitionScanner(registry, true, uatEnvironment());
        AnnotationBeanNameGenerator nameGenerator = AnnotationBeanNameGenerator.INSTANCE;

        Map<String, List<String>> classesByName = new TreeMap<>();
        int candidates = 0;
        for (BeanDefinition definition : scanner.findCandidateComponents(BASE_PACKAGE)) {
            candidates++;
            classesByName
                    .computeIfAbsent(nameGenerator.generateBeanName(definition, registry), k -> new ArrayList<>())
                    .add(definition.getBeanClassName());
        }

        assertThat(candidates)
                .as("component scan of %s found too few beans, the scan is probably broken", BASE_PACKAGE)
                .isGreaterThan(100);

        StringBuilder clashes = new StringBuilder();
        classesByName.forEach((name, classes) -> {
            if (classes.size() > 1) {
                clashes.append("\n  bean name '").append(name).append("' is used by: ").append(classes);
            }
        });
        assertThat(clashes.toString())
                .as("duplicate Spring bean names (give one class an explicit name, e.g. @RestController(\"xyzController\"))")
                .isEmpty();

        // Same check as the real startup: throws ConflictingBeanDefinitionException on a clash.
        scanner.scan(BASE_PACKAGE);
    }

    private static StandardEnvironment uatEnvironment() throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("uat");
        environment.getPropertySources().addFirst(new ResourcePropertySource("classpath:application-uat.properties"));
        // Feature flags that UAT turns on through env vars: without them, their beans are skipped here and a
        // clash only shows at real startup (SreInvestigationService took UAT down that way).
        environment.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("enabled-features",
                java.util.Map.of("xampulse.enabled", "true")));
        environment.getPropertySources().addLast(new ResourcePropertySource("classpath:application.properties"));
        return environment;
    }
}
