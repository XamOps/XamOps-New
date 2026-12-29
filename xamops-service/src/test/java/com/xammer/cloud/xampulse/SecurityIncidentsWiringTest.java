package com.xammer.cloud.xampulse;

import com.xammer.cloud.xampulse.service.alert.SecurityIncidentBridge;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

/** The security incident bridge and findings read model start with the module, read their flag, and are absent without it. */
class SecurityIncidentsWiringTest {

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(XamPulseWiringTest.ScanConfig.class)
                .withPropertyValues("cors.allowed-origins=http://localhost:3000");
    }

    private ApplicationContextRunner enabled() {
        return runner().withPropertyValues("xampulse.enabled=true", "xampulse.clickhouse.url=jdbc:clickhouse://localhost:8123/xampulse",
                "xampulse.clickhouse.reader-user=r", "xampulse.clickhouse.writer-user=w");
    }

    @Test
    void withXamPulseOnTheBeansExistAndTheBridgeIsOffByDefault() {
        enabled().run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.containsBean("xpSecurityIncidentBridge"));
            assertTrue(ctx.containsBean("xpSecurityIncidentFindings"));
            assertFalse(ctx.getBean(SecurityIncidentBridge.class).enabled());
        });
    }

    @Test
    void theFlagSwitchesTheBridgeOn() {
        enabled().withPropertyValues("xampulse.security.incidents.enabled=true").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.getBean(SecurityIncidentBridge.class).enabled());
        });
    }

    @Test
    void withXamPulseOffBothAreAbsent() {
        runner().withPropertyValues("xampulse.enabled=false", "xampulse.security.incidents.enabled=true").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertFalse(ctx.containsBean("xpSecurityIncidentBridge"));
            assertFalse(ctx.containsBean("xpSecurityIncidentFindings"));
        });
    }
}
