package com.xammer.cloud.service.pricing;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AwsPriceCatalogRefreshJobTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    /** 02:30 IST on 29 December. */
    private static final Instant NIGHT = Instant.parse("2026-12-28T21:00:00Z");
    private static final Instant PUBLISHED = Instant.parse("2026-12-01T00:00:00Z");
    private static final List<String> REGIONS = List.of("ap-south-1", "eu-west-1");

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
        clock = new ScriptedPriceListSource.MutableClock(NIGHT);
        catalog = new AwsPriceCatalog(store, source, AwsPriceCatalog.Settings.defaults(), clock);
    }

    private AwsPriceCatalogRefreshJob job(boolean nightlyChangeCheck) {
        return new AwsPriceCatalogRefreshJob(store, catalog, null, true, nightlyChangeCheck, IST, clock, "server-a");
    }

    /** Every fixed price of both regions stored a week ago, from the 1 December publication. */
    private int storeEverything() {
        for (String region : REGIONS) {
            for (String service : services()) {
                source.publish(service, region, PUBLISHED);
            }
            for (PriceQuery q : AwsPriceQueries.fixedPrices(region)) {
                store.put(q, PriceSelector.select(q, source.getProducts(q)), NIGHT.minus(Duration.ofDays(7)));
            }
        }
        source.calls.set(0);
        source.keys.clear();
        return store.findAll().size();
    }

    private static Set<String> services() {
        Set<String> s = new HashSet<>();
        for (PriceQuery q : AwsPriceQueries.fixedPrices("us-east-1")) {
            s.add(q.serviceCode());
        }
        return s;
    }

    private void fullCheckDoneThisMonth() {
        store.setRunState(new PriceCatalogStore.RunState(NIGHT.minus(Duration.ofDays(1)),
                NIGHT.minus(Duration.ofDays(3)), "ok"));
    }

    @Test
    @DisplayName("a server finding the run held by another skips it without asking AWS")
    void heldElsewhere() {
        storeEverything();
        store.holdRun("server-b", NIGHT.minus(Duration.ofHours(1)));
        AwsPriceCatalogRefreshJob.Report report = job(true).run();
        assertThat(report.ran()).isFalse();
        assertThat(source.calls.get()).isZero();
    }

    @Test
    @DisplayName("a run held for longer than the lease is taken over (its server died)")
    void staleClaimTakenOver() {
        storeEverything();
        fullCheckDoneThisMonth();
        store.holdRun("server-b", NIGHT.minus(Duration.ofHours(4)));
        assertThat(job(true).run().ran()).isTrue();
    }

    @Test
    @DisplayName("the first run of a month re-reads every stored price and marks the month done")
    void fullCheck() {
        int stored = storeEverything();
        AwsPriceCatalogRefreshJob.Report report = job(true).run();
        assertThat(report.fullCheck()).isTrue();
        assertThat(report.rechecked()).isEqualTo(stored);
        assertThat(report.failed()).isZero();
        assertThat(report.changed()).isZero();
        assertThat(store.runState().lastFullCheckAt()).isEqualTo(NIGHT);
        assertThat(store.findAll()).allMatch(p -> p.price().checkedAt().equals(NIGHT));
    }

    @Test
    @DisplayName("the month is the month in IST: 02:30 IST on 1 December is a new month though UTC says November")
    void monthInIst() {
        storeEverything();
        clock.set(Instant.parse("2026-11-30T21:00:00Z")); // 1 Dec 02:30 IST
        store.setRunState(new PriceCatalogStore.RunState(null, Instant.parse("2026-11-29T21:00:00Z"), "ok"));
        assertThat(job(true).run().fullCheck()).isTrue();
    }

    @Test
    @DisplayName("a full check with a failure leaves the month undone, so the next night tries it all again")
    void failedFullCheckRetried() {
        int stored = storeEverything();
        PriceQuery nat = AwsPriceQueries.natGateway("eu-west-1");
        source.fails = q -> q.key().equals(nat.key());
        AwsPriceCatalogRefreshJob.Report first = job(true).run();
        assertThat(first.fullCheck()).isTrue();
        assertThat(first.failed()).isEqualTo(1);
        assertThat(store.runState().lastFullCheckAt()).isNull();
        assertThat(store.find(nat.key()).orElseThrow().price().checkedAt()).isBefore(NIGHT); // left as it was

        clock.advance(Duration.ofDays(1));
        source.fails = q -> false;
        AwsPriceCatalogRefreshJob.Report second = job(true).run();
        assertThat(second.fullCheck()).isTrue();
        assertThat(second.rechecked()).isEqualTo(stored);
        assertThat(store.runState().lastFullCheckAt()).isEqualTo(clock.instant());
    }

    @Test
    @DisplayName("on other nights: one call per service and region, plus re-reads only where AWS republished")
    void changeCheck() {
        storeEverything();
        fullCheckDoneThisMonth();
        List<PriceCatalogStore.StoredPrice> all = store.findAll();
        long groups = all.stream().map(p -> p.query().serviceCode() + "|" + p.query().regionCode()).distinct().count();
        long ec2Mumbai = all.stream().filter(p -> p.query().serviceCode().equals("AmazonEC2")
                && p.query().regionCode().equals("ap-south-1")).count();
        source.publish("AmazonEC2", "ap-south-1", Instant.parse("2026-12-20T00:00:00Z"));
        PriceQuery gp3 = AwsPriceQueries.ebsStorage("ap-south-1", "gp3").orElseThrow();
        source.usdOverride.put(gp3.key(), "0.0900");

        AwsPriceCatalogRefreshJob.Report report = job(true).run();

        assertThat(report.fullCheck()).isFalse();
        assertThat(report.seeded()).isZero();
        assertThat(source.calls.get()).isEqualTo((int) (groups + ec2Mumbai - 1));
        assertThat(report.changed()).isEqualTo(1);
        assertThat(store.changes()).extracting(InMemoryPriceCatalogStore.Change::key).containsExactly(gp3.key());
        assertThat(store.find(gp3.key()).orElseThrow().price().singleRate()).hasValue(0.09);
        assertThat(store.runState().lastChangeCheckAt()).isEqualTo(NIGHT);
        assertThat(store.runState().lastFullCheckAt()).isEqualTo(NIGHT.minus(Duration.ofDays(3)));
    }

    private PriceQuery rds(String instanceClass, String engine, String licence) {
        return AwsPriceQueries.rdsInstance("ap-south-1", instanceClass, engine, licence, false, "gp3").orElseThrow();
    }

    @Test
    @DisplayName("the probe is a found price: one AWS does not sell here has no products and so no date")
    void probePrefersFoundPrices() {
        fullCheckDoneThisMonth();
        source.publish("AmazonRDS", "ap-south-1", PUBLISHED);
        PriceQuery express = rds("db.m5.large", "sqlserver-ex", "license-included"); // not sold on m5.large
        PriceQuery postgres = rds("db.m5.large", "postgres", "postgresql-license");
        store.put(express, PriceSelector.select(express, source.getProducts(express)), NIGHT.minus(Duration.ofDays(9)));
        store.put(postgres, PriceSelector.select(postgres, source.getProducts(postgres)), NIGHT.minus(Duration.ofDays(7)));
        assertThat(store.find(express.key()).orElseThrow().publishedAt()).isNull();
        for (PriceQuery q : AwsPriceQueries.fixedPrices("ap-south-1")) { // nothing to seed
            store.put(q, PriceSelector.select(q, source.getProducts(q)), NIGHT.minus(Duration.ofDays(7)));
        }
        source.keys.clear();
        source.publish("AmazonRDS", "ap-south-1", Instant.parse("2026-12-20T00:00:00Z"));

        job(true).run();

        List<String> rdsCalls = source.keys.stream().filter(k -> k.startsWith("AmazonRDS|")).toList();
        // the found price probes and gives 20 December; the express price was read before that, so it is re-read
        assertThat(rdsCalls).containsExactly(postgres.key(), express.key());
    }

    @Test
    @DisplayName("when probes give no date, a few are tried, then the group waits for the monthly check")
    void probesWithoutDate() {
        fullCheckDoneThisMonth();
        List<PriceQuery> unsold = List.of(rds("db.zz1.large", "postgres", "postgresql-license"),
                rds("db.zz2.large", "postgres", "postgresql-license"), rds("db.zz3.large", "postgres", "postgresql-license"),
                rds("db.zz4.large", "postgres", "postgresql-license"));
        for (PriceQuery q : unsold) {
            store.put(q, PriceSelector.select(q, source.getProducts(q)), NIGHT.minus(Duration.ofDays(7)));
        }
        for (PriceQuery q : AwsPriceQueries.fixedPrices("ap-south-1")) {
            store.put(q, PriceSelector.select(q, source.getProducts(q)), NIGHT.minus(Duration.ofDays(7)));
        }
        source.keys.clear();
        AwsPriceCatalogRefreshJob.Report report = job(true).run();
        assertThat(source.keys.stream().filter(k -> k.startsWith("AmazonRDS|")).count())
                .isEqualTo(AwsPriceCatalogRefreshJob.MAX_PROBES);
        assertThat(report.failed()).isZero();
    }

    @Test
    @DisplayName("with the nightly change check off, nights between monthly checks ask AWS nothing")
    void nightlyCheckOff() {
        storeEverything();
        fullCheckDoneThisMonth();
        source.publish("AmazonEC2", "ap-south-1", Instant.parse("2026-12-20T00:00:00Z"));
        AwsPriceCatalogRefreshJob.Report report = job(false).run();
        assertThat(report.ran()).isTrue();
        assertThat(source.calls.get()).isZero();
        assertThat(report.outcome()).startsWith("seed only");
    }

    @Test
    @DisplayName("each region in the catalog gets its fixed prices stored before a scan needs them")
    void seedsRegionsInUse() {
        fullCheckDoneThisMonth();
        PriceQuery one = AwsPriceQueries.ec2Instance("ap-south-2", "m7i.xlarge", "Linux", "NA", null);
        store.put(one, PriceSelector.select(one, source.getProducts(one)), NIGHT.minus(Duration.ofDays(1)));
        source.calls.set(0);

        AwsPriceCatalogRefreshJob.Report report = job(false).run();

        List<PriceQuery> fixed = AwsPriceQueries.fixedPrices("ap-south-2");
        assertThat(report.seeded()).isEqualTo(fixed.size());
        for (PriceQuery q : fixed) {
            assertThat(store.find(q.key())).as(q.key()).isPresent();
        }
        assertThat(store.find(AwsPriceQueries.ebsStorage("ap-south-2", "gp3").orElseThrow().key())
                .orElseThrow().price().singleRate()).hasValue(0.0912);
        assertThat(source.calls.get()).isEqualTo(fixed.size());
    }

    @Test
    @DisplayName("a stored global price is not a region: no fixed prices are seeded for \"global\"")
    void globalIsNotARegion() {
        fullCheckDoneThisMonth();
        PriceQuery ga = AwsPriceQueries.globalAcceleratorFixedFee();
        store.put(ga, PriceSelector.select(ga, source.getProducts(ga)), NIGHT.minus(Duration.ofDays(1)));
        source.calls.set(0);

        AwsPriceCatalogRefreshJob.Report report = job(false).run();

        assertThat(report.seeded()).isZero();
        assertThat(source.calls.get()).isZero();
    }

    @Test
    @DisplayName("the schedule does nothing when scheduling or the job is off")
    void scheduleGates() {
        storeEverything();
        SchedulingEnvironmentConfig off = Mockito.mock(SchedulingEnvironmentConfig.class);
        Mockito.when(off.isSchedulingEnabled()).thenReturn(false);
        new AwsPriceCatalogRefreshJob(store, catalog, off, true, true, IST, clock, "a").scheduledRun();
        SchedulingEnvironmentConfig on = Mockito.mock(SchedulingEnvironmentConfig.class);
        Mockito.when(on.isSchedulingEnabled()).thenReturn(true);
        new AwsPriceCatalogRefreshJob(store, catalog, on, false, true, IST, clock, "a").scheduledRun();
        assertThat(source.calls.get()).isZero();

        new AwsPriceCatalogRefreshJob(store, catalog, on, true, true, IST, clock, "a").scheduledRun();
        assertThat(source.calls.get()).isPositive();
    }
}
