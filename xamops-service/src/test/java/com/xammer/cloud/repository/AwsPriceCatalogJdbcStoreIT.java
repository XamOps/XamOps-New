package com.xammer.cloud.repository;

import com.xammer.cloud.autospotting.pg.PgHarness;
import com.xammer.cloud.service.pricing.AwsPriceQueries;
import com.xammer.cloud.service.pricing.CatalogPrice;
import com.xammer.cloud.service.pricing.PriceCatalogStore.StoredPrice;
import com.xammer.cloud.service.pricing.PriceQuery;
import com.xammer.cloud.service.pricing.PriceSelector;
import com.xammer.cloud.service.pricing.PriceTier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AwsPriceCatalogJdbcStore} and {@code V20261230_2__aws_price_catalog.sql} on PostgreSQL 15, both
 * ways the tables come to exist: the migration alone (UAT and prod, Flyway on) and Hibernate first, then
 * the migration (local, {@code ddl-auto=update}). Needs Docker; run with
 * {@code -Dgroups=containers -Dsurefire.excludedGroups=}.
 */
@Tag("containers")
class AwsPriceCatalogJdbcStoreIT {

    private static final String VERSION = "20261230.2";
    private static final Instant T0 = Instant.parse("2026-12-29T06:00:00.123456Z");
    private static final PriceQuery GP3 = AwsPriceQueries.ebsStorage("ap-south-2", "gp3").orElseThrow();
    private static final PriceQuery DDB = AwsPriceQueries.dynamoDbStorage("ap-south-1");

    private static PriceSelector.Selection found(String usd, Instant publishedAt) {
        return new PriceSelector.Selection(CatalogPrice.Status.FOUND,
                List.of(new PriceTier(BigDecimal.ZERO, null, new BigDecimal(usd))), "SKU1", "desc", 1, "1 match",
                publishedAt);
    }

    private static PriceSelector.Selection tiered() {
        return new PriceSelector.Selection(CatalogPrice.Status.FOUND, List.of(
                new PriceTier(BigDecimal.ZERO, new BigDecimal("25"), new BigDecimal("0.0000000000")),
                new PriceTier(new BigDecimal("25"), null, new BigDecimal("0.2850000000"))), "SKU2", "ddb", 1, "", null);
    }

    private static PriceSelector.Selection notFound() {
        return new PriceSelector.Selection(CatalogPrice.Status.NOT_FOUND, List.of(), null, null, 0, "none", null);
    }

    private static DataSource dataSource(PgHarness.Database db) {
        return new DriverManagerDataSource(db.jdbcUrl(), db.username(), db.password());
    }

    private static AwsPriceCatalogJdbcStore store(PgHarness.Database db) {
        DataSource ds = dataSource(db);
        return new AwsPriceCatalogJdbcStore(ds, new DataSourceTransactionManager(ds));
    }

    @Test
    @DisplayName("the migration alone creates the tables, the run row, and runs again harmlessly")
    void migrationAlone() {
        try (PgHarness.Database db = PgHarness.emptySchema()) {
            db.jdbc().execute(PgHarness.migration(VERSION).sql());
            db.jdbc().execute(PgHarness.migration(VERSION).sql());
            assertThat(db.jdbc().queryForObject("SELECT count(*) FROM aws_price_catalog_run", Long.class)).isEqualTo(1L);
            exercise(store(db), db.jdbc());
        }
    }

    @Test
    @DisplayName("tables Hibernate made first, then the migration: the store works the same")
    void hibernateFirst() {
        try (PgHarness.Database db = PgHarness.hibernateBase(jdbc -> { })) {
            assertThat(db.appliedVersions()).contains(VERSION);
            exercise(store(db), db.jdbc());
        }
    }

    @Test
    @DisplayName("tables Hibernate made with no migration (local, Flyway off): the store adds the run row itself")
    void hibernateOnly() {
        try (PgHarness.Database db = PgHarness.hibernateBase(jdbc -> { })) {
            db.jdbc().update("DELETE FROM aws_price_catalog_run");
            AwsPriceCatalogJdbcStore store = store(db);
            assertThat(store.claimRun("a", T0, T0.minus(Duration.ofHours(3)))).isTrue();
        }
    }

    private void exercise(AwsPriceCatalogJdbcStore store, JdbcTemplate jdbc) {
        // first store
        StoredPrice first = store.save(GP3, found("0.0912", Instant.parse("2026-12-01T00:00:00Z")), T0);
        assertThat(first.price().singleRate()).hasValue(0.0912);
        assertThat(first.price().checkedAt()).isEqualTo(T0);
        assertThat(first.price().changedAt()).isEqualTo(T0);
        assertThat(first.publishedAt()).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
        assertThat(first.query()).isEqualTo(GP3);

        // same price a day later: checked moves, changed stays, no history
        Instant t1 = T0.plus(Duration.ofDays(1));
        StoredPrice same = store.save(GP3, found("0.09120", Instant.parse("2026-12-01T00:00:00Z")), t1);
        assertThat(same.price().checkedAt()).isEqualTo(t1);
        assertThat(same.price().changedAt()).isEqualTo(T0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM aws_price_change", Long.class)).isZero();

        // a new price: changed moves, history row
        Instant t2 = T0.plus(Duration.ofDays(2));
        StoredPrice changed = store.save(GP3, found("0.095", Instant.parse("2026-12-20T00:00:00Z")), t2);
        assertThat(changed.price().singleRate()).hasValue(0.095);
        assertThat(changed.price().changedAt()).isEqualTo(t2);
        assertThat(jdbc.queryForObject("SELECT new_tiers_json FROM aws_price_change WHERE price_key = ?",
                String.class, GP3.key())).contains("0.095");

        // an older answer arriving late does not overwrite a newer one
        StoredPrice late = store.save(GP3, found("0.5", null), T0);
        assertThat(late.price().singleRate()).hasValue(0.095);

        // a tiered price and a not-found price round-trip
        store.save(DDB, tiered(), T0);
        assertThat(store.find(DDB.key()).orElseThrow().price().firstPaidTierRate()).hasValue(0.285);
        PriceQuery missing = AwsPriceQueries.rdsInstance("us-east-1", "db.m5.large", "sqlserver-ex",
                "license-included", false, "gp3").orElseThrow();
        store.save(missing, notFound(), T0);
        assertThat(store.find(missing.key()).orElseThrow().price().status()).isEqualTo(CatalogPrice.Status.NOT_FOUND);
        assertThat(jdbc.queryForObject("SELECT tiers_json FROM aws_price_catalog WHERE price_key = ?",
                String.class, missing.key())).isNull();
        // found -> not found is a change too
        store.save(DDB, notFound(), t2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM aws_price_change WHERE price_key = ?", Long.class,
                DDB.key())).isEqualTo(1L);

        assertThat(store.findAll()).extracting(StoredPrice::key).contains(GP3.key(), DDB.key(), missing.key());

        // a row whose query no longer gives its key is ignored, not priced
        jdbc.update("UPDATE aws_price_catalog SET query_json = replace(query_json, 'gp3', 'gp2') WHERE price_key = ?",
                GP3.key());
        assertThat(store.find(GP3.key())).isEmpty();

        // the nightly claim
        Instant night = T0;
        assertThat(store.claimRun("server-a", night, night.minus(Duration.ofHours(3)))).isTrue();
        assertThat(store.claimRun("server-b", night.plusSeconds(60), night.minus(Duration.ofHours(3)))).isFalse();
        store.releaseRun("server-b", night, night, "not mine"); // ignored
        assertThat(store.runState().lastOutcome()).isNull();
        store.releaseRun("server-a", night, null, "change check: ok");
        assertThat(store.runState().lastChangeCheckAt()).isEqualTo(night);
        assertThat(store.runState().lastFullCheckAt()).isNull();
        assertThat(store.claimRun("server-b", night.plusSeconds(120), night.minus(Duration.ofHours(3)))).isTrue();
        // server-b dies; four hours later its claim is stale
        Instant later = night.plus(Duration.ofHours(4));
        assertThat(store.claimRun("server-c", later, later.minus(Duration.ofHours(3)))).isTrue();
        store.releaseRun("server-c", later, later, "full check: ok");
        assertThat(store.runState().lastFullCheckAt()).isEqualTo(later);
        assertThat(store.runState().lastChangeCheckAt()).isEqualTo(later);
    }

    @Test
    @DisplayName("servers storing the same new price at once leave one row and no error")
    void concurrentFirstSave() throws Exception {
        try (PgHarness.Database db = PgHarness.emptySchema()) {
            db.jdbc().execute(PgHarness.migration(VERSION).sql());
            AwsPriceCatalogJdbcStore store = store(db);
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Future<StoredPrice>> saves = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    saves.add(pool.submit(() -> store.save(GP3, found("0.0912", null), T0)));
                }
                for (Future<StoredPrice> f : saves) {
                    assertThat(f.get(30, TimeUnit.SECONDS).price().singleRate()).hasValue(0.0912);
                }
            } finally {
                pool.shutdownNow();
            }
            assertThat(db.jdbc().queryForObject("SELECT count(*) FROM aws_price_catalog", Long.class)).isEqualTo(1L);
            assertThat(db.jdbc().queryForObject("SELECT count(*) FROM aws_price_change", Long.class)).isZero();
        }
    }

    @Test
    @DisplayName("times round-trip exactly with the JVM in IST, as on the servers")
    void istRoundTrip() {
        TimeZone before = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
        try (PgHarness.Database db = PgHarness.emptySchema()) {
            db.jdbc().execute(PgHarness.migration(VERSION).sql());
            AwsPriceCatalogJdbcStore store = store(db);
            Instant published = Instant.parse("2026-12-18T19:34:48Z");
            store.save(GP3, found("0.0912", published), T0);
            StoredPrice back = store.find(GP3.key()).orElseThrow();
            assertThat(back.price().checkedAt()).isEqualTo(T0);
            assertThat(back.publishedAt()).isEqualTo(published);
            assertThat(db.jdbc().queryForObject("SELECT checked_at = timestamptz '2026-12-29 06:00:00.123456+00'"
                    + " FROM aws_price_catalog", Boolean.class)).isTrue();
        } finally {
            TimeZone.setDefault(before);
        }
    }
}
