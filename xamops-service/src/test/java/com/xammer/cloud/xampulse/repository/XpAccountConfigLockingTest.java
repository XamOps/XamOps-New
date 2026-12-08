package com.xammer.cloud.xampulse.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.service.setup.XpTargetState;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
    XpAccountRegionRepository regionRepository;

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

    @Test
    void concurrentAddsPersistTheFullUnionAfterTheAccountLockSerializesThem() throws Exception {
        long accountId = 43L;
        seed(accountId, ids(6), "OK");
        CountDownLatch firstSaved = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch secondFinished = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> transaction().executeWithoutResult(status -> {
                repository.findByCloudAccountIdForUpdate(accountId).orElseThrow();
                merge(accountId, ids(7).get(6));
                firstSaved.countDown();
                await(releaseFirst);
            }));
            assertTrue(firstSaved.await(5, TimeUnit.SECONDS));
            Future<?> second = executor.submit(() -> transaction().executeWithoutResult(status -> {
                secondStarted.countDown();
                repository.findByCloudAccountIdForUpdate(accountId).orElseThrow();
                merge(accountId, ids(8).get(7));
                secondFinished.countDown();
            }));
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            assertFalse(secondFinished.await(300, TimeUnit.MILLISECONDS));
            releaseFirst.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            assertEquals(ids(8), XpTargetState.targetIds(regionRepository.findByCloudAccountIdAndRegion(accountId, "ap-south-1").orElseThrow()));
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void anAddMakesAConcurrentManageDraftStaleInsteadOfLettingItReplaceTheUnion() throws Exception {
        long accountId = 44L;
        seed(accountId, ids(6), "OK");
        String manageRevision = XpTargetState.revision(regionRepository.findByCloudAccountIdAndRegion(accountId, "ap-south-1").orElseThrow());
        CountDownLatch addSaved = new CountDownLatch(1);
        CountDownLatch releaseAdd = new CountDownLatch(1);
        CountDownLatch manageStarted = new CountDownLatch(1);
        AtomicBoolean staleRejected = new AtomicBoolean();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> add = executor.submit(() -> transaction().executeWithoutResult(status -> {
                repository.findByCloudAccountIdForUpdate(accountId).orElseThrow();
                merge(accountId, ids(7).get(6));
                addSaved.countDown();
                await(releaseAdd);
            }));
            assertTrue(addSaved.await(5, TimeUnit.SECONDS));
            Future<?> manage = executor.submit(() -> transaction().executeWithoutResult(status -> {
                manageStarted.countDown();
                repository.findByCloudAccountIdForUpdate(accountId).orElseThrow();
                XpAccountRegion row = regionRepository.findByCloudAccountIdAndRegion(accountId, "ap-south-1").orElseThrow();
                if (!manageRevision.equals(XpTargetState.revision(row))) {
                    staleRejected.set(true);
                    return;
                }
                row.setTargetMode("TAG");
                row.setTargetInstanceIdsJson(null);
                regionRepository.saveAndFlush(row);
            }));
            assertTrue(manageStarted.await(5, TimeUnit.SECONDS));
            releaseAdd.countDown();
            add.get(5, TimeUnit.SECONDS);
            manage.get(5, TimeUnit.SECONDS);
            XpAccountRegion stored = regionRepository.findByCloudAccountIdAndRegion(accountId, "ap-south-1").orElseThrow();
            assertTrue(staleRejected.get());
            assertEquals("INSTANCES", stored.getTargetMode());
            assertEquals(ids(7), XpTargetState.targetIds(stored));
        } finally {
            releaseAdd.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void aConcurrentWatcherStateWritePreservesTheCompletedAddUnion() throws Exception {
        long accountId = 45L;
        seed(accountId, ids(6), "OK");
        CountDownLatch addSaved = new CountDownLatch(1);
        CountDownLatch releaseAdd = new CountDownLatch(1);
        CountDownLatch watcherStarted = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> add = executor.submit(() -> transaction().executeWithoutResult(status -> {
                repository.findByCloudAccountIdForUpdate(accountId).orElseThrow();
                merge(accountId, ids(7).get(6));
                addSaved.countDown();
                await(releaseAdd);
            }));
            assertTrue(addSaved.await(5, TimeUnit.SECONDS));
            Future<?> watcher = executor.submit(() -> transaction().executeWithoutResult(status -> {
                watcherStarted.countDown();
                repository.findByCloudAccountIdForUpdate(accountId).orElseThrow();
                XpAccountRegion row = regionRepository.findByCloudAccountIdAndRegion(accountId, "ap-south-1").orElseThrow();
                row.setState("DEPLOYING");
                row.setLastCheckedAt(Instant.now());
                regionRepository.saveAndFlush(row);
            }));
            assertTrue(watcherStarted.await(5, TimeUnit.SECONDS));
            releaseAdd.countDown();
            add.get(5, TimeUnit.SECONDS);
            watcher.get(5, TimeUnit.SECONDS);
            XpAccountRegion stored = regionRepository.findByCloudAccountIdAndRegion(accountId, "ap-south-1").orElseThrow();
            assertEquals(ids(7), XpTargetState.targetIds(stored));
            assertEquals("DEPLOYING", stored.getState());
            assertNotNull(stored.getLastCheckedAt());
        } finally {
            releaseAdd.countDown();
            executor.shutdownNow();
        }
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    private void seed(long accountId, List<String> targetIds, String state) {
        transaction().executeWithoutResult(status -> {
            repository.saveAndFlush(config(accountId));
            XpAccountRegion row = new XpAccountRegion();
            row.setCloudAccountId(accountId);
            row.setRegion("ap-south-1");
            row.setKind("GLOBAL");
            row.setStackName("stack-" + accountId);
            row.setState(state);
            row.setTargetMode("INSTANCES");
            row.setTargetInstanceIdsJson(write(targetIds));
            regionRepository.saveAndFlush(row);
        });
    }

    private void merge(long accountId, String addition) {
        XpAccountRegion row = regionRepository.findByCloudAccountIdAndRegion(accountId, "ap-south-1").orElseThrow();
        List<String> merged = XpTargetState.unionTargetIds(row, List.of(addition));
        row.setTargetInstanceIdsJson(write(merged));
        regionRepository.saveAndFlush(row);
    }

    private static List<String> ids(int count) {
        List<String> out = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            out.add(String.format("i-%017x", index + 1));
        }
        return out;
    }

    private static String write(List<String> ids) {
        try {
            return new ObjectMapper().writeValueAsString(ids);
        } catch (Exception e) {
            throw new IllegalStateException(e);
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
