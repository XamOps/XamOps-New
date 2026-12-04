package com.xammer.cloud.config.multitenancy;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The master pool's idle floor is held open on every app server against the one shared
 * Postgres, so prod must be able to lower it; other profiles keep the old max / 2.
 */
class MasterPoolMinimumIdleTest {

    private HikariDataSource masterPool(int max, int minIdleSetting) {
        MultiTenantDataSourceConfig config = new MultiTenantDataSourceConfig();
        ReflectionTestUtils.setField(config, "masterMaximumPoolSize", max);
        ReflectionTestUtils.setField(config, "masterMinimumIdle", minIdleSetting);
        ReflectionTestUtils.setField(config, "connectionTimeout", 15000L);
        ReflectionTestUtils.setField(config, "idleTimeout", 60000L);
        ReflectionTestUtils.setField(config, "maxLifetime", 600000L);
        ReflectionTestUtils.setField(config, "keepaliveTime", 30000L);
        ReflectionTestUtils.setField(config, "validationTimeout", 3000L);
        ReflectionTestUtils.setField(config, "connectionTestQuery", "SELECT 1");
        HikariDataSource ds = new HikariDataSource(); // configured only, never started
        ReflectionTestUtils.invokeMethod(config, "applyMasterHikariSettings", ds, "test");
        return ds;
    }

    @Test
    void prodSetting_keepsOneIdleAndTheSameMax() {
        HikariDataSource ds = masterPool(15, 1);
        assertEquals(15, ds.getMaximumPoolSize());
        assertEquals(1, ds.getMinimumIdle());
        assertEquals(60000L, ds.getIdleTimeout());
    }

    @Test
    void unset_keepsTheOldHalfOfMax() {
        assertEquals(7, masterPool(15, -1).getMinimumIdle());
    }

    @Test
    void settingAboveMax_isCappedAtMax() {
        assertEquals(15, masterPool(15, 40).getMinimumIdle());
    }
}
