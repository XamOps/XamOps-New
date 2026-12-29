package com.xammer.cloud.service.pricing;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.service.pricing.PriceCatalogStore.RunState;
import com.xammer.cloud.service.pricing.PriceCatalogStore.StoredPrice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Keeps the stored AWS prices current. Runs nightly on one server (the one that claims the run row):
 * <ol>
 *   <li><b>In a new month</b>, every stored price is read from AWS again. The month counts as done only
 *       when every read succeeded; otherwise the next night tries the whole check again.</li>
 *   <li><b>Every other night</b> (unless {@code nightly-change-check} is off), one stored price of each
 *       service and region is read again, which tells when AWS last published that service's price list
 *       there. Any stored price read from an older publication is read again. A night with no AWS price
 *       change costs one small call per service and region.</li>
 *   <li>Then, for each region already in the catalog, any fixed price (EBS, NAT, load balancers, ...)
 *       not stored yet is read, so the first scan after a new region appears has its prices waiting.</li>
 * </ol>
 * Reads go through {@link AwsPriceCatalog}, one at a time, so the job never adds more than one AWS call
 * at once to what scans are doing.
 */
@Component
public class AwsPriceCatalogRefreshJob {

    private static final Logger log = LoggerFactory.getLogger(AwsPriceCatalogRefreshJob.class);

    /** A run older than this is taken to have died with its server. */
    static final Duration LEASE = Duration.ofHours(3);

    /** What one run did. */
    public record Report(boolean ran, boolean fullCheck, int rechecked, int changed, int failed, int seeded,
                         String outcome) {
        static Report skipped(String why) {
            return new Report(false, false, 0, 0, 0, 0, why);
        }
    }

    private final PriceCatalogStore store;
    private final AwsPriceCatalog catalog;
    private final SchedulingEnvironmentConfig scheduling;
    private final boolean enabled;
    private final boolean nightlyChangeCheck;
    private final ZoneId zone;
    private final Clock clock;
    private final String owner;

    @Autowired
    public AwsPriceCatalogRefreshJob(PriceCatalogStore store, AwsPriceCatalog catalog,
                                     SchedulingEnvironmentConfig scheduling,
                                     @Value("${xamops.price-catalog.refresh.enabled:true}") boolean enabled,
                                     @Value("${xamops.price-catalog.refresh.nightly-change-check:true}")
                                     boolean nightlyChangeCheck,
                                     @Value("${xamops.price-catalog.refresh.zone:Asia/Kolkata}") String zone) {
        this(store, catalog, scheduling, enabled, nightlyChangeCheck, ZoneId.of(zone), Clock.systemUTC(),
                hostName() + "-" + UUID.randomUUID().toString().substring(0, 8));
    }

    AwsPriceCatalogRefreshJob(PriceCatalogStore store, AwsPriceCatalog catalog, SchedulingEnvironmentConfig scheduling,
                              boolean enabled, boolean nightlyChangeCheck, ZoneId zone, Clock clock, String owner) {
        this.store = store;
        this.catalog = catalog;
        this.scheduling = scheduling;
        this.enabled = enabled;
        this.nightlyChangeCheck = nightlyChangeCheck;
        this.zone = zone;
        this.clock = clock;
        this.owner = owner;
    }

    @Scheduled(cron = "${xamops.price-catalog.refresh.cron:0 30 2 * * *}",
            zone = "${xamops.price-catalog.refresh.zone:Asia/Kolkata}")
    public void scheduledRun() {
        if (!enabled || scheduling == null || !scheduling.isSchedulingEnabled()) {
            return;
        }
        try {
            run();
        } catch (RuntimeException e) {
            log.error("AWS price catalog refresh failed", e);
        }
    }

    /** One run, if this server claims it. */
    public Report run() {
        Instant started = clock.instant();
        if (!store.claimRun(owner, started, started.minus(LEASE))) {
            log.info("AWS price catalog refresh is running on another server; skipping");
            return Report.skipped("claimed elsewhere");
        }
        Instant changeCheckDone = null;
        Instant fullCheckDone = null;
        String outcome = "failed";
        try {
            RunState state = store.runState();
            boolean full = state.lastFullCheckAt() == null
                    || !YearMonth.from(state.lastFullCheckAt().atZone(zone)).equals(YearMonth.from(started.atZone(zone)));
            List<StoredPrice> all = store.findAll();
            Counts counts = new Counts();
            if (full) {
                for (StoredPrice p : all) {
                    recheck(p, counts);
                }
                if (counts.failed == 0) {
                    fullCheckDone = started;
                    changeCheckDone = started;
                }
            } else if (nightlyChangeCheck) {
                changeCheck(all, counts);
                if (counts.failed == 0) {
                    changeCheckDone = started;
                }
            }
            int seeded = seed(all, counts);
            outcome = String.format("%s: %d re-read, %d changed, %d failed, %d seeded of %d stored; %s",
                    full ? "full check" : nightlyChangeCheck ? "change check" : "seed only",
                    counts.rechecked, counts.changed, counts.failed, seeded, all.size(), catalog.stats());
            log.info("AWS price catalog refresh: {}", outcome);
            return new Report(true, full, counts.rechecked, counts.changed, counts.failed, seeded, outcome);
        } catch (RuntimeException e) {
            outcome = "failed: " + e;
            throw e;
        } finally {
            store.releaseRun(owner, changeCheckDone, fullCheckDone, truncate(outcome));
        }
    }

    /** Probes tried per service and region before the group waits for the monthly check. */
    static final int MAX_PROBES = 3;

    /**
     * For each service and region: re-read one price, which gives the latest publication there (the
     * live Price List carries one publication date per service, the same in every region), then every
     * price read from an older one. The probe is a found price read longest ago: a price AWS does not
     * sell in the region returns no products and so no date, and then the next one is tried.
     */
    private void changeCheck(List<StoredPrice> all, Counts counts) {
        Map<String, List<StoredPrice>> groups = new TreeMap<>();
        for (StoredPrice p : all) {
            groups.computeIfAbsent(p.query().serviceCode() + "|" + p.query().regionCode(), k -> new ArrayList<>()).add(p);
        }
        for (Map.Entry<String, List<StoredPrice>> group : groups.entrySet()) {
            List<StoredPrice> prices = new ArrayList<>(group.getValue());
            prices.sort(Comparator.comparing((StoredPrice p) -> !p.price().found())
                    .thenComparing(p -> p.price().checkedAt(), Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparing(StoredPrice::key));
            Instant latest = null;
            int probes = 0;
            while (latest == null && probes < Math.min(MAX_PROBES, prices.size())) {
                Optional<StoredPrice> probe = recheck(prices.get(probes), counts);
                probes++;
                if (probe.isEmpty()) {
                    break; // AWS unreachable for this group tonight
                }
                latest = probe.get().publishedAt();
            }
            if (latest == null) {
                log.warn("No publication date for {} after {} probe(s); its prices wait for the monthly check",
                        group.getKey(), probes);
                continue;
            }
            for (StoredPrice p : prices.subList(probes, prices.size())) {
                // A price stored with no publication (AWS returned no products) counts from when it was read.
                Instant seen = p.publishedAt() != null ? p.publishedAt() : p.price().checkedAt();
                if (seen == null || seen.isBefore(latest)) {
                    recheck(p, counts);
                }
            }
        }
    }

    /** Reads the fixed prices of every region in the catalog that are not stored yet. */
    private int seed(List<StoredPrice> all, Counts counts) {
        Set<String> stored = new HashSet<>();
        Set<String> regions = new TreeSet<>();
        for (StoredPrice p : all) {
            stored.add(p.key());
            regions.add(p.query().regionCode());
        }
        regions.remove(PriceQuery.GLOBAL); // no regional fixed prices exist for "global"
        int seeded = 0;
        for (String region : regions) {
            for (PriceQuery q : AwsPriceQueries.fixedPrices(region)) {
                if (stored.contains(q.key())) {
                    continue;
                }
                if (catalog.recheck(q).isPresent()) {
                    seeded++;
                } else {
                    counts.failed++;
                }
            }
        }
        return seeded;
    }

    private Optional<StoredPrice> recheck(StoredPrice before, Counts counts) {
        Optional<StoredPrice> after = catalog.recheck(before.query());
        counts.rechecked++;
        if (after.isEmpty()) {
            counts.failed++;
        } else if (!after.get().price().changedAt().equals(before.price().changedAt())) {
            counts.changed++;
        }
        return after;
    }

    private static String truncate(String s) {
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }

    private static String hostName() {
        String env = System.getenv("HOSTNAME");
        if (env != null && !env.isBlank()) {
            return env;
        }
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown-host";
        }
    }

    private static final class Counts {
        int rechecked;
        int changed;
        int failed;
    }
}
