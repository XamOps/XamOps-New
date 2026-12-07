package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ContextConfiguration(classes = XpAccountConfigLockingTest.JpaConfig.class)
@TestPropertySource(properties = {
        "spring.autoconfigure.exclude=",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:xp-account-lock;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class XpAccountConfigLockingTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"com.xammer.cloud.domain", "com.xammer.cloud.xampulse.domain"})
    static class JpaConfig {
    }

    @Autowired
    XpAccountConfigRepository repository;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void aSecondTransactionWaitsForTheSameAccountsWriteLock() throws Exception {
        TransactionTemplate seed = new TransactionTemplate(transactionManager);
        seed.executeWithoutResult(status -> repository.saveAndFlush(config(42L)));

        TransactionTemplate firstTransaction = new TransactionTemplate(transactionManager);
        TransactionTemplate secondTransaction = new TransactionTemplate(transactionManager);
        CountDownLatch firstHasLock = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondReachedQuery = new CountDownLatch(1);
        CountDownLatch secondHasLock = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        Future<?> first = null;
        Future<?> second = null;
        try {
            first = executor.submit(() -> firstTransaction.executeWithoutResult(status -> {
                repository.findByCloudAccountIdForUpdate(42L).orElseThrow();
                firstHasLock.countDown();
                await(releaseFirst);
            }));
            assertTrue(firstHasLock.await(5, TimeUnit.SECONDS), "the first transaction did not acquire its lock");

            second = executor.submit(() -> secondTransaction.executeWithoutResult(status -> {
                secondReachedQuery.countDown();
                repository.findByCloudAccountIdForUpdate(42L).orElseThrow();
                secondHasLock.countDown();
            }));
            assertTrue(secondReachedQuery.await(5, TimeUnit.SECONDS), "the second transaction did not reach the lock query");
            assertFalse(secondHasLock.await(300, TimeUnit.MILLISECONDS),
                    "the second transaction acquired the same account row before the first committed");

            releaseFirst.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            assertTrue(secondHasLock.await(1, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            if (first != null && !first.isDone()) {
                first.cancel(true);
            }
            if (second != null && !second.isDone()) {
                second.cancel(true);
            }
            executor.shutdownNow();
        }
    }

    private static XpAccountConfig config(Long cloudAccountId) {
        XpAccountConfig config = new XpAccountConfig();
        config.setCloudAccountId(cloudAccountId);
        config.setState("CONNECTED");
        config.setCreatedAt(Instant.now());
        config.setUpdatedAt(Instant.now());
        return config;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting for test coordination");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
