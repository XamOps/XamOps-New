package com.xammer.cloud.xampulse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

/** The EC2 host-down context bean starts with the module, is wired into the predefined alerts, and is absent without it. */
class Ec2HostContextWiringTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(XamPulseWiringTest.ScanConfig.class)
                .withPropertyValues("cors.allowed-origins=http://localhost:3000");
    }

    @Test
    void whenEnabledTheBeanExists() {
        runner().withPropertyValues("xampulse.enabled=true", "xampulse.clickhouse.url=jdbc:clickhouse://localhost:8123/xampulse",
                "xampulse.clickhouse.reader-user=r", "xampulse.clickhouse.writer-user=w").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.containsBean("xpEc2HostContextService"));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.aws.Ec2HostContextService.class));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.PredefinedAlertEvaluator.class));
        });
    }

    @Test
    void whenDisabledItIsAbsent() {
        runner().withPropertyValues("xampulse.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertFalse(ctx.containsBean("xpEc2HostContextService"));
        });
    }
}
