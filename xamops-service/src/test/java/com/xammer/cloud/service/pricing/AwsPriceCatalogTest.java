package com.xammer.cloud.service.pricing;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class AwsPriceCatalogTest {

    private static final Instant T0 = Instant.parse("2026-12-29T06:00:00Z");
    private static final PriceQuery GP3_HYD = AwsPriceQueries.ebsStorage("ap-south-2", "gp3").orElseThrow();
    private static final PriceQuery NAT_MUM = AwsPriceQueries.natGateway("ap-south-1");

    private static FixturePriceListSource fixtures;
    private ScriptedPriceListSource source;
    private InMemoryPriceCatalogStore store;
    private ScriptedPriceListSource.MutableClock clock;
    private AwsPriceCatalog catalog;

    @BeforeAll
    static void load() {
        fixtures = new FixturePriceListSource();
    }

    @BeforeEach
    void setUp() {
        source = new ScriptedPriceListSource(fixtures);
        store = new InMemoryPriceCatalogStore();
        clock = new ScriptedPriceListSource.MutableClock(T0);
        catalog = catalog(2, Duration.ofSeconds(10));
    }

    private AwsPriceCatalog catalog(int concurrency, Duration gateWait) {
        return new AwsPriceCatalog(store, source,
                new AwsPriceCatalog.Settings(concurrency, gateWait, Duration.ofHours(1), Duration.ofMinutes(5)), clock);
    }

    private static double rate(Optional<CatalogPrice> p) {
        return p.orElseThrow().singleRate().orElseThrow();
    }

    @Test
    @DisplayName("a price is read from AWS once, stored, then served from memory")
    void readOnceThenMemory() {
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0912);
        assertThat(store.find(GP3_HYD.key())).isPresent();
        int finds = store.finds;
        for (int i = 0; i < 100; i++) {
            assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0912);
        }
        assertThat(source.calls.get()).isEqualTo(1);
        assertThat(store.finds).isEqualTo(finds);
        assertThat(catalog.stats().memoryHits()).isEqualTo(100);
    }

    @Test
    @DisplayName("a price another server stored is read from the table, not from AWS")
    void storedElsewhereIsReadFromTheTable() {
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0912); // memory loaded, without NAT
        store.put(NAT_MUM, PriceSelector.select(NAT_MUM, fixtures.getProducts(NAT_MUM)), T0);
        assertThat(rate(catalog.price(NAT_MUM))).isEqualTo(0.056);
        assertThat(source.calls.get()).isEqualTo(1); // only the gp3 read
        assertThat(catalog.stats().tableHits()).isEqualTo(1);
    }

    @Test
    @DisplayName("an AWS failure is unpriced, stores nothing, and is not retried within the backoff")
    void failureBacksOff() {
        source.fails = q -> true;
        assertThat(catalog.price(GP3_HYD)).isEmpty();
        assertThat(catalog.price(GP3_HYD)).isEmpty();
        assertThat(source.calls.get()).isEqualTo(1);
        assertThat(store.findAll()).isEmpty();

        clock.advance(Duration.ofMinutes(6));
        source.fails = q -> false;
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0912);
        assertThat(source.calls.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("a table failure is unpriced and does not reach AWS")
    void tableFailure() {
        store.failFind = new IllegalStateException("db down");
        assertThat(catalog.price(GP3_HYD)).isEmpty();
        assertThat(source.calls.get()).isZero();
    }

    @Test
    @DisplayName("AWS saying there is no single price is stored and not asked again")
    void notFoundIsStored() {
        PriceQuery express = AwsPriceQueries.rdsInstance("ap-south-1", "db.m5.large", "sqlserver-ex",
                "license-included", false, "gp3").orElseThrow();
        assertThat(catalog.price(express).orElseThrow().status()).isEqualTo(CatalogPrice.Status.NOT_FOUND);
        assertThat(catalog.price(express).orElseThrow().found()).isFalse();
        assertThat(source.calls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("many threads asking for one new price cause one AWS call, and all get the price")
    void singleFlight() throws Exception {
        source.hold = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Optional<CatalogPrice>>> answers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                answers.add(pool.submit(() -> catalog.price(GP3_HYD)));
            }
            Thread.sleep(300);
            source.hold.countDown();
            for (Future<Optional<CatalogPrice>> a : answers) {
                assertThat(rate(a.get(10, TimeUnit.SECONDS))).isEqualTo(0.0912);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(source.calls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("no more than the configured number of AWS calls run at once on a server")
    void concurrencyGate() throws Exception {
        source.hold = new CountDownLatch(1);
        List<PriceQuery> queries = AwsPriceQueries.fixedPrices("eu-west-1");
        ExecutorService pool = Executors.newFixedThreadPool(queries.size());
        try {
            List<Future<Optional<CatalogPrice>>> answers = new ArrayList<>();
            for (PriceQuery q : queries) {
                answers.add(pool.submit(() -> catalog.price(q)));
            }
            Thread.sleep(500);
            assertThat(source.inFlight.get()).isEqualTo(2);
            source.hold.countDown();
            for (Future<Optional<CatalogPrice>> a : answers) {
                assertThat(a.get(20, TimeUnit.SECONDS)).isPresent();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(source.maxInFlight.get()).isEqualTo(2);
        assertThat(source.calls.get()).isEqualTo(queries.size());
    }

    @Test
    @DisplayName("when AWS calls stay busy past the gate wait, the price is unpriced for now, not failed")
    void busyGateSheds() throws Exception {
        catalog = catalog(1, Duration.ofMillis(200));
        source.hold = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Optional<CatalogPrice>> first = pool.submit(() -> catalog.price(GP3_HYD));
            Thread.sleep(200);
            assertThat(catalog.price(NAT_MUM)).isEmpty();
            assertThat(catalog.stats().shed()).isEqualTo(1);
            source.hold.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isPresent();
        } finally {
            pool.shutdownNow();
        }
        source.hold = null;
        assertThat(rate(catalog.price(NAT_MUM))).isEqualTo(0.056); // not backed off: tried again at once
    }

    @Test
    @DisplayName("memory reloads hourly, so a price re-checked on another server reaches this one")
    void reloadSeesOtherServers() {
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0912);
        // another server stores a new price
        source.usdOverride.put(GP3_HYD.key(), "0.0999");
        clock.advance(Duration.ofMinutes(1));
        new AwsPriceCatalog(store, source, AwsPriceCatalog.Settings.defaults(), clock).recheck(GP3_HYD);
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0912); // still the hour-old memory
        clock.advance(Duration.ofMinutes(61));
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0999);
    }

    @Test
    @DisplayName("recheck stores AWS's new price, records the change, and updates memory at once")
    void recheckUpdates() {
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.0912);
        source.usdOverride.put(GP3_HYD.key(), "0.0950");
        clock.advance(Duration.ofDays(1));
        assertThat(catalog.recheck(GP3_HYD)).isPresent();
        assertThat(rate(catalog.price(GP3_HYD))).isEqualTo(0.095);
        assertThat(store.changes()).hasSize(1);
    }
}
