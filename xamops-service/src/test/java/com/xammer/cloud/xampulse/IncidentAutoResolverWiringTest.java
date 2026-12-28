package com.xammer.cloud.xampulse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;
/** The incident auto-resolver starts with the module, reads its properties, and is absent without it. */
class IncidentAutoResolverWiringTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(XamPulseWiringTest.ScanConfig.class)
                .withPropertyValues("cors.allowed-origins=http://localhost:3000");
    }
    @Test
    void whenEnabledTheResolverExists() {
        runner().withPropertyValues("xampulse.enabled=true", "xampulse.clickhouse.url=jdbc:clickhouse://localhost:8123/xampulse",
                "xampulse.clickhouse.reader-user=r", "xampulse.clickhouse.writer-user=w",
                "xampulse.incidents.auto-resolve.hold=20m", "xampulse.incidents.same-host-join-window=45m").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.containsBean("xpIncidentAutoResolver"));
            var resolver = ctx.getBean(com.xammer.cloud.xampulse.service.alert.IncidentAutoResolver.class);
            assertEquals(java.time.Duration.ofMinutes(20), org.springframework.test.util.ReflectionTestUtils.getField(resolver, "hold"));
            assertEquals(java.time.Duration.ofMinutes(45), org.springframework.test.util.ReflectionTestUtils.getField(
                    ctx.getBean("xpIncidentService"), "sameHostJoinWindow"));
            assertEquals(java.time.Duration.ofMinutes(45), org.springframework.test.util.ReflectionTestUtils.getField(
                    ctx.getBean("xpIncidentCorrelator"), "sameInstanceWindow"));
        });
    }
    @Test
    void whenDisabledItIsAbsent() {
        runner().withPropertyValues("xampulse.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertFalse(ctx.containsBean("xpIncidentAutoResolver"));
        });
    }
}
