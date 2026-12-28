package com.xammer.cloud.xampulse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;
/** The crypto-mining detector starts with the module and is absent without it. */
class CryptoMiningWiringTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(XamPulseWiringTest.ScanConfig.class)
                .withPropertyValues("cors.allowed-origins=http://localhost:3000");
    }
    @Test
    void whenEnabledTheDetectorExists() {
        runner().withPropertyValues("xampulse.enabled=true", "xampulse.clickhouse.url=jdbc:clickhouse://localhost:8123/xampulse",
                "xampulse.clickhouse.reader-user=r", "xampulse.clickhouse.writer-user=w").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.containsBean("xpCryptoMiningSignals"));
            assertNotNull(ctx.getBean(com.xammer.cloud.xampulse.service.alert.CryptoMiningSignals.class));
            assertTrue(ctx.containsBean("xpPredefinedAlertEvaluator"));
        });
    }
    @Test
    void whenDisabledItIsAbsent() {
        runner().withPropertyValues("xampulse.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertFalse(ctx.containsBean("xpCryptoMiningSignals"));
        });
    }
}
