package com.xammer.cloud.xampulse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;
/** The app-down alert beans start with the module and are absent without it. */
class AppDownAlertsWiringTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(XamPulseWiringTest.ScanConfig.class)
                .withPropertyValues("cors.allowed-origins=http://localhost:3000");
    }
    @Test
    void whenEnabledTheDetectorAndContextBeansExist() {
        runner().withPropertyValues("xampulse.enabled=true", "xampulse.clickhouse.url=jdbc:clickhouse://localhost:8123/xampulse",
                "xampulse.clickhouse.reader-user=r", "xampulse.clickhouse.writer-user=w").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.containsBean("xpHostAppSignals"));
            assertTrue(ctx.containsBean("xpAppAlertContext"));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.HostAppSignals.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.AppAlertContext.class));
            assertTrue(ctx.containsBean("xpApmBaselineSignals"));
            assertTrue(ctx.containsBean("xpLogBurstSignals"));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.ApmBaselineSignals.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.LogBurstSignals.class));
        });
    }
    @Test
    void whenDisabledTheyAreAbsent() {
        runner().withPropertyValues("xampulse.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertFalse(ctx.containsBean("xpHostAppSignals"));
            assertFalse(ctx.containsBean("xpAppAlertContext"));
            assertFalse(ctx.containsBean("xpApmBaselineSignals"));
            assertFalse(ctx.containsBean("xpLogBurstSignals"));
        });
    }
}
