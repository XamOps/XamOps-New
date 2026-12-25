package com.xammer.cloud.service.autospotting.cost;

import com.xammer.cloud.service.autospotting.core.AsDayZone;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto.Figure;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto.GroupCost;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto.Ledger;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto.Money;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto.Unpriced;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.service.autospotting.aws.AwsEstimatePriceService;
import com.xammer.cloud.service.autospotting.cost.InstanceIntervalReader.Interval;
import com.xammer.cloud.service.autospotting.ledger.LedgerGate;
import com.xammer.cloud.service.autospotting.ledger.read.SavingsLedgerReadService;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService.Platform;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService.PriceKey;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService.PricedRate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The customer's cost view (FEAT-003, PD-21): per group and for the account, what the recorded instance-hours
 * would cost on On-Demand, what they cost now (Spot hours at the latest Spot rate, On-Demand hours at the list
 * rate) and the difference, for today, the month so far and the projected month (all IST days, decision D8).
 *
 * <p>It is an ESTIMATE from {@code spot_group_event} intervals, so it works where the ledger writer is off, and
 * it never writes the ledger. Prices come from {@link EstimatePriceService} under one lookup budget. An unknown
 * price, platform, zone, type or lifecycle makes that group's figure {@code NOT_PRICED} with a reason: never 0
 * and never a partial sum of the group's instances.
 */
@Service
public class AutoSpottingCostService {

    private static final Logger log = LoggerFactory.getLogger(AutoSpottingCostService.class);

    /** The one currency of the estimate until AutoSpotting has a billing-currency source (ledger money is USD). */
    public static final String BILLING_CURRENCY = "USD";
    static final Duration PRICING_BUDGET = Duration.ofSeconds(8);
    static final Duration CACHE_TTL = Duration.ofSeconds(60);
    static final String GCP_REASON = "Cost view is available for AWS groups only";
    static final String LEDGER_OFF_REASON = "Ledger is off in this environment";
    private static final int PARALLELISM = 8;
    private static final ExecutorService POOL = newPool();
    private static final BigDecimal MS_PER_HOUR = BigDecimal.valueOf(3_600_000L);
    private static final int MONEY_SCALE = 4;

    /**
     * The least share of a group's recorded hours that must be priceable for the group to be priced from them
     * (D1 of the Part A plan, an amendment to PD-21). 0 prices a group from any priceable hour and shows the
     * coverage; 100 restores all-or-nothing.
     */
    static final BigDecimal MIN_COVERAGE_PERCENT = BigDecimal.ZERO;
    private final SpotGroupRepository groups;
    private final ManagedSinceReader managedSince;
    private final InstanceIntervalReader intervals;
    private final List<EstimatePriceService> priceServices;
    private final SavingsLedgerReadService ledger;
    private final LedgerGate gate;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Duration budget;
    private final Cache<Long, CostViewDto> cache = Caffeine.newBuilder().expireAfterWrite(CACHE_TTL)
            .maximumSize(500).build();

    @Autowired
    public AutoSpottingCostService(SpotGroupRepository groups, ManagedSinceReader managedSince,
                                   InstanceIntervalReader intervals,
                                   List<EstimatePriceService> priceServices, SavingsLedgerReadService ledger,
                                   LedgerGate gate, @Qualifier("objectMapper") ObjectMapper mapper) {
        this(groups, managedSince, intervals, priceServices, ledger, gate, mapper, Clock.systemUTC(), PRICING_BUDGET);
    }

    AutoSpottingCostService(SpotGroupRepository groups, ManagedSinceReader managedSince,
                            InstanceIntervalReader intervals,
                            List<EstimatePriceService> priceServices, SavingsLedgerReadService ledger,
                            LedgerGate gate, ObjectMapper mapper, Clock clock, Duration budget) {
        this.groups = groups;
        this.managedSince = managedSince;
        this.intervals = intervals;
        this.priceServices = priceServices;
        this.ledger = ledger;
        this.gate = gate;
        this.mapper = mapper;
        this.clock = clock;
        this.budget = budget;
    }

    private static ExecutorService newPool() {
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        return Executors.newFixedThreadPool(PARALLELISM, r -> {
            Thread t = new Thread(r, "as-cost-price-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** The cost view of the guard-resolved account; cached for 60 s per account. */
    public CostViewDto view(CloudAccount account) {
        return cache.get(account.getId(), id -> compute(account));
    }

    // ---- computation ----------------------------------------------------------------------------------------

    private record Window(Instant from, Instant to, boolean projected) {
    }

    /** A price answer: a rate, or the reason it is missing. */
    private record Quote(BigDecimal rate, String reason) {
    }

    private CostViewDto compute(CloudAccount account) {
        Instant now = clock.instant();
        YearMonth month = YearMonth.from(now.atZone(AsDayZone.IST));
        Instant monthStart = month.atDay(1).atStartOfDay(AsDayZone.IST).toInstant();
        Instant monthEnd = month.plusMonths(1).atDay(1).atStartOfDay(AsDayZone.IST).toInstant();
        Instant dayStart = now.atZone(AsDayZone.IST).toLocalDate().atStartOfDay(AsDayZone.IST).toInstant();
        // The billing ledger stays on UTC months: it is not a display figure (decision D8), and its months are billing months.
        YearMonth utcMonth = YearMonth.from(now.atZone(java.time.ZoneOffset.UTC));
        Instant utcMonthStart = utcMonth.atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        Instant utcMonthEnd = utcMonth.plusMonths(1).atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        Map<String, Window> windows = new LinkedHashMap<>();
        windows.put(CostViewDto.TODAY, new Window(dayStart, now, false));
        windows.put(CostViewDto.MONTH_TO_DATE, new Window(monthStart, now, false));
        windows.put(CostViewDto.PROJECTED_MONTH, new Window(monthStart, monthEnd, true));

        Universe universe = universe(account, monthStart, monthEnd);
        List<SpotGroup> all = universe.groups();
        Map<UUID, List<Interval>> byGroup = universe.byGroup();

        // Price every distinct key once, in parallel, under one budget.
        Map<UUID, Platform> platforms = new HashMap<>();
        Set<PriceKey> keys = priceKeys(all, byGroup, platforms);
        Map<PriceKey, Quote> quotes = price(account, keys);

        List<GroupCost> out = new ArrayList<>();
        List<Unpriced> unpriced = new ArrayList<>();
        Map<String, List<Figure>> figuresByPeriod = new LinkedHashMap<>();
        for (String period : windows.keySet()) {
            figuresByPeriod.put(period, new ArrayList<>());
        }
        for (SpotGroup g : all) {
            Map<String, Figure> periods = new LinkedHashMap<>();
            for (Map.Entry<String, Window> w : windows.entrySet()) {
                Figure f = figure(g, byGroup.getOrDefault(g.getId(), List.of()), platforms.get(g.getId()), quotes,
                        w.getValue(), now);
                periods.put(w.getKey(), f);
                figuresByPeriod.get(w.getKey()).add(f);
            }
            out.add(new GroupCost(g.getId(), g.getGroupKey(), periods, g.getState() == GroupState.GONE));
            Figure mtd = periods.get(CostViewDto.MONTH_TO_DATE);
            if (!CostViewDto.PRICED.equals(mtd.status())) {
                unpriced.add(new Unpriced(g.getId(), g.getGroupKey(), mtd.reason()));
            }
        }
        Map<String, Figure> accountFigures = new LinkedHashMap<>();
        for (String period : windows.keySet()) {
            accountFigures.put(period, sum(all.size(), figuresByPeriod.get(period), now));
        }
        return new CostViewDto(BILLING_CURRENCY, CostViewDto.ESTIMATE, now, accountFigures, out, unpriced,
                ledgerBlock(account, utcMonthStart, utcMonthEnd));
    }

    private record Universe(List<SpotGroup> groups, Map<UUID, List<Interval>> byGroup) {
    }
    /**
     * The one set of groups every figure of the account is built from: groups with a confirmed ENABLE or ADOPT plan
     * that are not back in UNMANAGED (enable dropped or undone: it saves nothing and is not AutoSpotting's), with
     * their intervals. A group that left AWS or was reverted (GONE, REVERTED, FAILED) is kept only while it has
     * hours in the window, so what it saved while it ran still counts and a removed group with nothing to show does
     * not inflate the "not priced" count. A row that was never managed is never a group here.
     */
    private Universe universe(CloudAccount account, Instant from, Instant to) {
        List<SpotGroup> candidates = groups.findByCloudAccountId(account.getId()).stream()
                .filter(g -> g.getState() != GroupState.UNMANAGED).toList();
        Map<UUID, Instant> managed = candidates.isEmpty() ? Map.of()
                : managedSince.forGroups(candidates.stream().map(SpotGroup::getId).toList());
        List<SpotGroup> ever = candidates.stream().filter(g -> managed.containsKey(g.getId())).toList();
        Map<UUID, List<Interval>> byGroup = new HashMap<>();
        if (!ever.isEmpty()) {
            for (Interval i : intervals.read(account.getId(), from, to)) {
                byGroup.computeIfAbsent(i.groupId(), k -> new ArrayList<>()).add(i);
            }
        }
        List<SpotGroup> kept = ever.stream().filter(g -> (g.getState() == null || !LEFT.contains(g.getState()))
                || !byGroup.getOrDefault(g.getId(), List.of()).isEmpty()).toList();
        return new Universe(kept, byGroup);
    }
    private static final Set<GroupState> LEFT = Set.of(GroupState.GONE, GroupState.REVERTED, GroupState.FAILED);
    private Set<PriceKey> priceKeys(List<SpotGroup> all, Map<UUID, List<Interval>> byGroup,
                                    Map<UUID, Platform> platforms) {
        Set<PriceKey> keys = new LinkedHashSet<>();
        for (SpotGroup g : all) {
            if (g.getProvider() != Provider.AWS) {
                continue;
            }
            Platform p = platformOf(g);
            platforms.put(g.getId(), p);
            String region = regionOf(g);
            if (p == Platform.UNKNOWN || region == null) {
                continue;
            }
            for (Interval i : byGroup.getOrDefault(g.getId(), List.of())) {
                if (i.type() == null) {
                    continue;
                }
                keys.add(new PriceKey(region, null, i.type(), p, "Shared"));
                if (isSpot(i) && i.zone() != null) {
                    keys.add(new PriceKey(region, i.zone(), i.type(), p, "Shared"));
                }
            }
        }
        return keys;
    }
    /**
     * The estimate for {@code [from, to)} (IST days, clipped to now): the range total and one entry per day.
     * A group that cannot be priced for the range is left out of every figure and named in the note; with no
     * priced group the range is NOT_PRICED with the first reason. Never throws: a failure is a NOT_PRICED range.
     */
    public CostViewDto.Range range(CloudAccount account, Instant from, Instant to) {
        try {
            return computeRange(account, from, to);
        } catch (RuntimeException e) {
            log.warn("cost view: range estimate for account {} unavailable: {}", account.getId(), e.toString());
            return new CostViewDto.Range(CostViewDto.NOT_PRICED, CostViewDto.ESTIMATE, "Cost estimate unavailable",
                    null, null, null, null, List.of());
        }
    }
    private CostViewDto.Range computeRange(CloudAccount account, Instant from, Instant to) {
        Instant now = clock.instant();
        Instant end = to.isAfter(now) ? now : to;
        Universe universe = universe(account, from, end);
        List<SpotGroup> all = universe.groups();
        if (all.isEmpty()) {
            return new CostViewDto.Range(CostViewDto.NOT_PRICED, CostViewDto.ESTIMATE, "No managed groups", null, null,
                    null, null, List.of());
        }
        Map<UUID, List<Interval>> byGroup = universe.byGroup();
        Map<UUID, Platform> platforms = new HashMap<>();
        Map<PriceKey, Quote> quotes = price(account, priceKeys(all, byGroup, platforms));
        Window whole = new Window(from, end, false);
        List<SpotGroup> priced = new ArrayList<>();
        List<Figure> wholeFigures = new ArrayList<>();
        for (SpotGroup g : all) {
            Figure f = figure(g, byGroup.getOrDefault(g.getId(), List.of()), platforms.get(g.getId()), quotes, whole, now);
            wholeFigures.add(f);
            if (CostViewDto.PRICED.equals(f.status())) {
                priced.add(g);
            }
        }
        Figure account0 = sum(all.size(), wholeFigures, now);
        if (!CostViewDto.PRICED.equals(account0.status())) {
            return new CostViewDto.Range(CostViewDto.NOT_PRICED, CostViewDto.ESTIMATE, account0.reason(), null, null,
                    null, null, List.of());
        }
        List<CostViewDto.CostDay> days = new ArrayList<>();
        for (Instant d = from; d.isBefore(end); d = d.plus(Duration.ofDays(1))) {
            Instant dEnd = d.plus(Duration.ofDays(1));
            Window w = new Window(d, dEnd.isAfter(end) ? end : dEnd, false);
            BigDecimal dOd = BigDecimal.ZERO;
            BigDecimal dPay = BigDecimal.ZERO;
            for (SpotGroup g : priced) {
                Figure f = figure(g, byGroup.getOrDefault(g.getId(), List.of()), platforms.get(g.getId()), quotes, w, now);
                if (CostViewDto.PRICED.equals(f.status())) {
                    dOd = dOd.add(new BigDecimal(f.onDemandCost().amount()));
                    dPay = dPay.add(new BigDecimal(f.youPay().amount()));
                }
            }
            days.add(new CostViewDto.CostDay(d.atZone(AsDayZone.IST).toLocalDate().toString(), money(dOd.setScale(MONEY_SCALE, RoundingMode.HALF_UP)),
                    money(dPay.setScale(MONEY_SCALE, RoundingMode.HALF_UP)),
                    money(dOd.subtract(dPay).setScale(MONEY_SCALE, RoundingMode.HALF_UP))));
        }
        Figure total = account0;
        return new CostViewDto.Range(CostViewDto.PRICED, CostViewDto.ESTIMATE, total.reason(), total.onDemandCost(),
                total.youPay(), total.saved(), total.savedPercent(), days, total.coveragePercent(),
                total.pricedHours(), total.totalHours());
    }
    private static boolean isSpot(Interval i) {
        return "spot".equalsIgnoreCase(i.lifecycle());
    }

    private static String regionOf(SpotGroup g) {
        String key = g.getGroupKey();
        int slash = key == null ? -1 : key.indexOf('/');
        return slash <= 0 ? null : key.substring(0, slash);
    }

    /** The group's platform from the newest sweep's instance facts; UNKNOWN when there are none. */
    private Platform platformOf(SpotGroup g) {
        String health = g.getHealthState();
        if (health == null || health.isBlank()) {
            return storedPlatform(g);
        }
        try {
            JsonNode facts = mapper.readTree(health).path("instanceFacts");
            if (facts.isArray()) {
                for (JsonNode f : facts) {
                    String details = f.path("platform").asText("");
                    if (!details.isBlank()) {
                        return AwsEstimatePriceService.platformOf(details);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("cost view: unreadable health JSON of group {} ({})", g.getId(), e.toString());
        }
        return storedPlatform(g);
    }

    /** The platform the sweep last recorded for the group; used when no live instance carries one. */
    private static Platform storedPlatform(SpotGroup g) {
        String details = g.getPlatformDetails();
        return details == null || details.isBlank() ? Platform.UNKNOWN : AwsEstimatePriceService.platformOf(details);
    }

    private Map<PriceKey, Quote> price(CloudAccount account, Set<PriceKey> keys) {
        Map<PriceKey, Quote> out = new HashMap<>();
        if (keys.isEmpty()) {
            return out;
        }
        EstimatePriceService svc = priceServices.stream().filter(s -> s.provider() == Provider.AWS).findFirst()
                .orElse(null);
        if (svc == null) {
            keys.forEach(k -> out.put(k, new Quote(null, "Pricing unavailable")));
            return out;
        }
        Map<PriceKey, CompletableFuture<PricedRate>> futures = new LinkedHashMap<>();
        for (PriceKey k : keys) {
            futures.put(k, CompletableFuture.supplyAsync(
                    () -> k.zoneOrNull() == null ? svc.onDemand(account, k) : svc.spot(account, k), POOL));
        }
        long deadline = System.nanoTime() + budget.toNanos();
        for (Map.Entry<PriceKey, CompletableFuture<PricedRate>> e : futures.entrySet()) {
            PriceKey k = e.getKey();
            try {
                PricedRate r = e.getValue().get(Math.max(deadline - System.nanoTime(), 0), TimeUnit.NANOSECONDS);
                out.put(k, quote(k, r));
            } catch (java.util.concurrent.TimeoutException t) {
                e.getValue().cancel(true);
                out.put(k, new Quote(null, "Pricing timed out"));
            } catch (InterruptedException t) {
                e.getValue().cancel(true);
                Thread.currentThread().interrupt();
                out.put(k, new Quote(null, "Pricing timed out"));
            } catch (Exception t) {
                out.put(k, new Quote(null, "Pricing unavailable"));
            }
        }
        return out;
    }

    private static Quote quote(PriceKey k, PricedRate r) {
        if (r != null && r.priced()) {
            return new Quote(r.ratePerHour(), null);
        }
        if (r != null && r.status() == EstimatePriceService.PriceStatus.NOT_PRICED) {
            return new Quote(null, k.zoneOrNull() == null
                    ? "No On-Demand price for " + k.typeOrMachineType()
                    : "No Spot price for " + k.typeOrMachineType() + " in " + k.zoneOrNull());
        }
        return new Quote(null, "Pricing unavailable");
    }

    private static BigDecimal hours(Interval i, Window w, Instant now) {
        Instant end = i.end() != null ? i.end() : (w.projected() ? w.to() : now);
        Instant from = i.start().isAfter(w.from()) ? i.start() : w.from();
        Instant to = end.isBefore(w.to()) ? end : w.to();
        if (!to.isAfter(from)) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(Duration.between(from, to).toMillis()).divide(MS_PER_HOUR, 8, RoundingMode.HALF_UP);
    }

    private Figure figure(SpotGroup g, List<Interval> list, Platform platform, Map<PriceKey, Quote> quotes,
                          Window w, Instant now) {
        if (g.getProvider() != Provider.AWS) {
            return notPriced(GCP_REASON, now);
        }
        BigDecimal total = BigDecimal.ZERO;
        for (Interval i : list) {
            total = total.add(hours(i, w, now));
        }
        BigDecimal onDemand = BigDecimal.ZERO;
        BigDecimal pay = BigDecimal.ZERO;
        BigDecimal pricedHours = BigDecimal.ZERO;
        String region = regionOf(g);
        int noType = 0;
        int noLifecycle = 0;
        for (Interval i : list) {
            BigDecimal h = hours(i, w, now);
            if (h.signum() == 0) {
                continue;
            }
            if (region == null || platform == null || platform == Platform.UNKNOWN) {
                return notPriced("Platform unknown", total, now);
            }
            if (i.type() == null) {
                noType++;
                continue;
            }
            if (i.lifecycle() == null || i.lifecycle().isBlank()) {
                noLifecycle++;
                continue;
            }
            Quote od = quotes.get(new PriceKey(region, null, i.type(), platform, "Shared"));
            if (od == null || od.rate() == null) {
                return notPriced(od == null ? "Pricing unavailable" : od.reason(), total, now);
            }
            BigDecimal odCost = h.multiply(od.rate());
            BigDecimal payCost;
            if (isSpot(i)) {
                if (i.zone() == null) {
                    return notPriced("Zone unknown for " + i.instanceId(), total, now);
                }
                Quote sp = quotes.get(new PriceKey(region, i.zone(), i.type(), platform, "Shared"));
                if (sp == null || sp.rate() == null) {
                    return notPriced(sp == null ? "Pricing unavailable" : sp.reason(), total, now);
                }
                payCost = h.multiply(sp.rate());
            } else {
                payCost = odCost;
            }
            onDemand = onDemand.add(odCost);
            pay = pay.add(payCost);
            pricedHours = pricedHours.add(h);
        }
        int unknown = noType + noLifecycle;
        if (unknown > 0) {
            // The instances whose type or lifecycle was never recorded cannot be priced and are not guessed. The group
            // is priced from the hours that can be, and the coverage says how many that is (D1, amends PD-21).
            String why = noType > 0
                    ? noType + " instance" + (noType == 1 ? "" : "s") + " with no recorded type"
                    : noLifecycle + " instance" + (noLifecycle == 1 ? "" : "s") + " with no recorded Spot or On-Demand";
            BigDecimal coverage = percent(pricedHours, total);
            if (pricedHours.signum() == 0 || coverage.compareTo(MIN_COVERAGE_PERCENT) < 0) {
                return notPriced(why, total, now);
            }
            return priced(onDemand, pay, why + ", left out of the estimate", now, pricedHours, total);
        }
        return priced(onDemand, pay, total.signum() == 0 ? NO_HOURS : null, now, pricedHours, total);
    }
    static final String NO_HOURS = "No instance-hours recorded yet";
    private static BigDecimal percent(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? null
                : part.multiply(BigDecimal.valueOf(100)).divide(whole, 1, RoundingMode.HALF_UP);
    }
    /**
     * The account figure from every group's figure of one period. PRICED from the priced groups' hours, with the
     * coverage of all recorded hours; NOT_PRICED when no hours could be priced although hours exist (a priced zero
     * must never sit next to a group that holds all the hours); PRICED with {@link #NO_HOURS} when no group has any.
     */
    private Figure sum(int groupCount, List<Figure> figures, Instant now) {
        if (groupCount == 0) {
            return notPriced("No managed groups", now);
        }
        List<Figure> priced = figures.stream().filter(f -> CostViewDto.PRICED.equals(f.status())).toList();
        int unpricedCount = figures.size() - priced.size();
        String firstReason = figures.stream().filter(f -> !CostViewDto.PRICED.equals(f.status()))
                .map(Figure::reason).filter(java.util.Objects::nonNull).findFirst().orElse(null);
        BigDecimal totalHours = BigDecimal.ZERO;
        for (Figure f : figures) {
            totalHours = totalHours.add(f.totalHours() == null ? BigDecimal.ZERO : f.totalHours());
        }
        BigDecimal pricedHours = BigDecimal.ZERO;
        BigDecimal od = BigDecimal.ZERO;
        BigDecimal pay = BigDecimal.ZERO;
        for (Figure f : priced) {
            od = od.add(new BigDecimal(f.onDemandCost().amount()));
            pay = pay.add(new BigDecimal(f.youPay().amount()));
            pricedHours = pricedHours.add(f.pricedHours() == null ? BigDecimal.ZERO : f.pricedHours());
        }
        if (priced.isEmpty() || (pricedHours.signum() == 0 && totalHours.signum() > 0)) {
            return notPriced(firstReason == null ? "No instance-hours could be priced" : firstReason, totalHours, now);
        }
        String note = unpricedCount == 0 ? null : unpricedCount + " group" + (unpricedCount == 1 ? "" : "s")
                + " not priced and left out";
        if (totalHours.signum() == 0 && note == null) {
            note = NO_HOURS;
        }
        return priced(od, pay, note, now, pricedHours, totalHours);
    }

    private static Figure priced(BigDecimal onDemand, BigDecimal pay, String note, Instant now) {
        return priced(onDemand, pay, note, now, null, null);
    }
    private static Figure priced(BigDecimal onDemand, BigDecimal pay, String note, Instant now,
                                 BigDecimal pricedHours, BigDecimal totalHours) {
        BigDecimal od = onDemand.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal paid = pay.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal saved = od.subtract(paid);
        BigDecimal pct = od.signum() == 0 ? null
                : saved.multiply(BigDecimal.valueOf(100)).divide(od, 1, RoundingMode.HALF_UP);
        return new Figure(CostViewDto.PRICED, CostViewDto.ESTIMATE, note, money(od), money(paid), money(saved), pct,
                now, totalHours == null ? null : percent(pricedHours, totalHours), hoursOf(pricedHours),
                hoursOf(totalHours));
    }

    private static BigDecimal hoursOf(BigDecimal h) {
        return h == null ? null : h.setScale(2, RoundingMode.HALF_UP);
    }
    private static Figure notPriced(String reason, Instant now) {
        return notPriced(reason, null, now);
    }
    private static Figure notPriced(String reason, BigDecimal totalHours, Instant now) {
        return new Figure(CostViewDto.NOT_PRICED, CostViewDto.ESTIMATE, reason, null, null, null, null, now,
                totalHours == null || totalHours.signum() == 0 ? null : BigDecimal.ZERO.setScale(1),
                totalHours == null ? null : BigDecimal.ZERO.setScale(2), hoursOf(totalHours));
    }

    private static Money money(BigDecimal v) {
        return new Money(v.toPlainString(), BILLING_CURRENCY);
    }

    private Ledger ledgerBlock(CloudAccount account, Instant monthStart, Instant monthEnd) {
        boolean gcp = "GCP".equalsIgnoreCase(account.getProvider());
        boolean on;
        try {
            on = gcp ? gate.gcpWriterOn() : gate.awsWriterOn();
        } catch (Exception e) {
            on = false;
        }
        if (!on) {
            return new Ledger(false, null, null, LEDGER_OFF_REASON);
        }
        try {
            var s = ledger.getSavingsSummary(account, monthStart, monthEnd);
            var minor = s.accruingNotFinal().toMinorUnit();
            return new Ledger(true, new Money(minor.amount().toPlainString(), s.accruingNotFinal().currency()
                    .getCurrencyCode()), "Accruing (not final)", null);
        } catch (Exception e) {
            log.warn("cost view: ledger figure for account {} unavailable: {}", account.getId(), e.toString());
            return new Ledger(true, null, null, "Ledger figure unavailable");
        }
    }
}
