package com.xammer.cloud.service.autospotting.cost;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto.Figure;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.service.autospotting.cost.InstanceIntervalReader.Interval;
import com.xammer.cloud.service.autospotting.ledger.LedgerGate;
import com.xammer.cloud.service.autospotting.ledger.money.Money;
import com.xammer.cloud.service.autospotting.ledger.read.SavingsLedgerReadService;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService.PricedRate;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FEAT-003: the cost estimate from recorded intervals. Clock 2026-12-23 12:00 IST, so today starts 12-23 00:00 IST, the
 * month 12-01 and ends 2027-01-01 (all IST). Rates: On-Demand 0.10/h, Spot 0.04/h for c5a.large in ap-south-1a.
 */
class AutoSpottingCostServiceTest {

    /** Wall-clock time in IST: the estimate cuts days and months at IST midnight (decision D8). */
    private static Instant ist(String localDateTime) {
        return java.time.LocalDateTime.parse(localDateTime).atZone(com.xammer.cloud.service.autospotting.core.AsDayZone.IST).toInstant();
    }
    private static final Instant NOW = ist("2026-12-23T12:00:00");
    private static final String LINUX = "{\"instanceFacts\":[{\"id\":\"i-1\",\"platform\":\"Linux/UNIX\"}]}";

    private final SpotGroupRepository groups = mock(SpotGroupRepository.class);
    private final InstanceIntervalReader reader = mock(InstanceIntervalReader.class);
    private final ManagedSinceReader managedSince = mock(ManagedSinceReader.class);
    private final EstimatePriceService prices = mock(EstimatePriceService.class);
    private final SavingsLedgerReadService ledger = mock(SavingsLedgerReadService.class);
    private final LedgerGate gate = mock(LedgerGate.class);
    private final CloudAccount account = new CloudAccount();

    AutoSpottingCostServiceTest() {
        account.setId(7L);
        account.setProvider("AWS");
        // every group is managed since a month before the clock unless a test says otherwise
        when(managedSince.forGroups(any())).thenAnswer(inv -> {
            java.util.Map<UUID, Instant> m = new java.util.HashMap<>();
            Object ids = inv.getArgument(0);
            if (ids == null) {
                return m;
            }
            for (Object id : (java.util.Collection<?>) ids) {
                m.put((UUID) id, NOW.minus(Duration.ofDays(30)));
            }
            return m;
        });
        when(prices.provider()).thenReturn(Provider.AWS);
        when(prices.onDemand(any(), any())).thenAnswer(inv -> rate("0.10"));
        when(prices.spot(any(), any())).thenAnswer(inv -> rate("0.04"));
    }

    private static PricedRate rate(String v) {
        return PricedRate.priced(new BigDecimal(v), Currency.getInstance("USD"), "test", "1", NOW);
    }

    private AutoSpottingCostService service() {
        return new AutoSpottingCostService(groups, managedSince, reader, List.of(prices), ledger, gate, new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(2));
    }

    private SpotGroup group(String key, Provider provider, String health) {
        SpotGroup g = new SpotGroup();
        g.setId(UUID.randomUUID());
        g.setProvider(provider);
        g.setCloudAccountId(7L);
        g.setGroupKey(key);
        g.setHealthState(health);
        return g;
    }

    private static Interval run(SpotGroup g, String id, String type, String zone, String lifecycle, String start,
                                String end) {
        return new Interval(g.getId(), id, type, zone, lifecycle, ist(start.replace("Z", "")),
                end == null ? null : ist(end.replace("Z", "")));
    }

    private static void assertMoney(CostViewDto.Money m, String expected) {
        assertThat(m).isNotNull();
        assertThat(new BigDecimal(m.amount())).isEqualByComparingTo(expected);
        assertThat(m.currency()).isEqualTo("USD");
    }

    private CostViewDto view(List<SpotGroup> gs, List<Interval> intervals) {
        when(groups.findByCloudAccountId(7L)).thenReturn(gs);
        when(reader.read(eq(7L), any(), any())).thenReturn(intervals);
        return service().view(account);
    }

    @Test
    void mixedSpotAndOnDemandIntervalsAreClippedToTodayMonthToDateAndProjectedMonth() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        CostViewDto v = view(List.of(g), List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-22T00:00:00Z", null),
                run(g, "i-2", "c5a.large", "ap-south-1a", "on-demand", "2026-12-23T06:00:00Z",
                        "2026-12-23T10:00:00Z")));
        Figure today = v.groups().get(0).periods().get(CostViewDto.TODAY);
        assertThat(today.status()).isEqualTo("PRICED");
        assertThat(today.basis()).isEqualTo("ESTIMATE");
        assertMoney(today.onDemandCost(), "1.60");   // 12 h spot-instance + 4 h on-demand instance, at 0.10
        assertMoney(today.youPay(), "0.88");         // 12 h x 0.04 + 4 h x 0.10
        assertMoney(today.saved(), "0.72");
        assertThat(today.savedPercent()).isEqualByComparingTo("45.0");

        Figure mtd = v.groups().get(0).periods().get(CostViewDto.MONTH_TO_DATE);
        assertMoney(mtd.onDemandCost(), "4.00");     // 36 h + 4 h
        assertMoney(mtd.youPay(), "1.84");
        assertMoney(mtd.saved(), "2.16");
        assertThat(mtd.savedPercent()).isEqualByComparingTo("54.0");

        Figure projected = v.groups().get(0).periods().get(CostViewDto.PROJECTED_MONTH);
        assertMoney(projected.onDemandCost(), "24.40"); // open spot instance runs to 2027-01-01: 240 h
        assertMoney(projected.youPay(), "10.00");
        assertMoney(projected.saved(), "14.40");
        assertThat(projected.savedPercent()).isEqualByComparingTo("59.0");

        assertThat(v.currency()).isEqualTo("USD");
        assertThat(v.basis()).isEqualTo("ESTIMATE");
        assertMoney(v.account().get(CostViewDto.MONTH_TO_DATE).saved(), "2.16");
        assertThat(v.unpricedGroups()).isEmpty();
    }

    @Test
    void theRangeGivesATotalAndADailyActualVersusOnDemandSeries() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        when(groups.findByCloudAccountId(7L)).thenReturn(List.of(g));
        when(reader.read(eq(7L), any(), any())).thenReturn(List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-21T00:00:00Z", null)));
        CostViewDto.Range r = service().range(account, ist("2026-12-21T00:00:00"),
                ist("2026-12-24T00:00:00"));
        assertThat(r.status()).isEqualTo("PRICED");
        assertThat(r.days()).extracting(d -> d.day()).containsExactly("2026-12-21", "2026-12-22", "2026-12-23");
        assertMoney(r.days().get(0).onDemandCost(), "2.4");   // 24 h x 0.10
        assertMoney(r.days().get(0).youPay(), "0.96");        // 24 h x 0.04
        assertMoney(r.days().get(0).saved(), "1.44");
        assertMoney(r.days().get(2).onDemandCost(), "1.2");   // today: 12 elapsed hours
        assertMoney(r.onDemandCost(), "6");                   // 60 h
        assertMoney(r.saved(), "3.6");
        assertThat(r.savedPercent()).isEqualByComparingTo("60.0");
    }
    @Test
    void anUnpricedRangeIsNotPricedWithAReason() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, null);
        when(groups.findByCloudAccountId(7L)).thenReturn(List.of(g));
        when(reader.read(eq(7L), any(), any())).thenReturn(List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-21T00:00:00Z", null)));
        CostViewDto.Range r = service().range(account, ist("2026-12-21T00:00:00"),
                ist("2026-12-24T00:00:00"));
        assertThat(r.status()).isEqualTo("NOT_PRICED");
        assertThat(r.reason()).isEqualTo("Platform unknown");
        assertThat(r.saved()).isNull();
    }
    @Test
    void anIntervalThatEndedBeforeTodayCountsOnlyInTheMonth() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        CostViewDto v = view(List.of(g), List.of(run(g, "i-1", "c5a.large", "ap-south-1a", "spot",
                "2026-12-10T00:00:00Z", "2026-12-10T10:00:00Z")));
        Figure today = v.groups().get(0).periods().get(CostViewDto.TODAY);
        assertThat(today.status()).isEqualTo("PRICED");
        assertMoney(today.onDemandCost(), "0");
        assertThat(today.savedPercent()).isNull();
        assertMoney(v.groups().get(0).periods().get(CostViewDto.MONTH_TO_DATE).onDemandCost(), "1.00");
        assertMoney(v.groups().get(0).periods().get(CostViewDto.PROJECTED_MONTH).onDemandCost(), "1.00");
    }

    @Test
    void anUnpricedSpotRateIsNotPricedWithAReason_neverZeroNorAPartialSum() {
        when(prices.spot(any(), any())).thenAnswer(inv -> PricedRate.notPriced("test"));
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        CostViewDto v = view(List.of(g), List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", null),
                run(g, "i-2", "c5a.large", "ap-south-1a", "on-demand", "2026-12-23T00:00:00Z", null)));
        Figure mtd = v.groups().get(0).periods().get(CostViewDto.MONTH_TO_DATE);
        assertThat(mtd.status()).isEqualTo("NOT_PRICED");
        assertThat(mtd.reason()).isEqualTo("No Spot price for c5a.large in ap-south-1a");
        assertThat(mtd.onDemandCost()).isNull();
        assertThat(mtd.youPay()).isNull();
        assertThat(mtd.saved()).isNull();
        assertThat(v.unpricedGroups()).hasSize(1);
        assertThat(v.unpricedGroups().get(0).reason()).contains("No Spot price");
        Figure acct = v.account().get(CostViewDto.MONTH_TO_DATE);
        assertThat(acct.status()).isEqualTo("NOT_PRICED");
        assertThat(acct.onDemandCost()).isNull();
    }

    @Test
    void anUnknownPlatformIsNotPriced() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, "{\"instanceFacts\":[{\"id\":\"i-1\",\"platform\":\"Plan9\"}]}");
        CostViewDto v = view(List.of(g), List.of(run(g, "i-1", "c5a.large", "ap-south-1a", "spot",
                "2026-12-23T00:00:00Z", null)));
        Figure f = v.groups().get(0).periods().get(CostViewDto.TODAY);
        assertThat(f.status()).isEqualTo("NOT_PRICED");
        assertThat(f.reason()).isEqualTo("Platform unknown");
    }

    @Test
    void aSlowPricingLookupIsNotPricedAsTimedOut() throws Exception {
        when(prices.spot(any(), any())).thenAnswer(inv -> {
            Thread.sleep(3000);
            return rate("0.04");
        });
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        when(groups.findByCloudAccountId(7L)).thenReturn(List.of(g));
        when(reader.read(eq(7L), any(), any())).thenReturn(List.of(run(g, "i-1", "c5a.large", "ap-south-1a", "spot",
                "2026-12-23T00:00:00Z", null)));
        var svc = new AutoSpottingCostService(groups, managedSince, reader, List.of(prices), ledger, gate, new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMillis(300));
        Figure f = svc.view(account).groups().get(0).periods().get(CostViewDto.TODAY);
        assertThat(f.status()).isEqualTo("NOT_PRICED");
        assertThat(f.reason()).isEqualTo("Pricing timed out");
    }

    @Test
    void aGcpGroupIsNotPriced() {
        SpotGroup g = group("us-central1/mig", Provider.GCP, null);
        CostViewDto v = view(List.of(g), List.of());
        Figure f = v.groups().get(0).periods().get(CostViewDto.MONTH_TO_DATE);
        assertThat(f.status()).isEqualTo("NOT_PRICED");
        assertThat(f.reason()).isEqualTo("Cost view is available for AWS groups only");
    }

    @Test
    void theAccountSumsThePricedGroupsAndListsTheUnpricedOnesNotAsZero() {
        SpotGroup ok = group("ap-south-1/web", Provider.AWS, LINUX);
        SpotGroup gcp = group("us-central1/mig", Provider.GCP, null);
        CostViewDto v = view(List.of(ok, gcp), List.of(run(ok, "i-1", "c5a.large", "ap-south-1a", "spot",
                "2026-12-23T00:00:00Z", "2026-12-23T10:00:00Z")));
        Figure acct = v.account().get(CostViewDto.MONTH_TO_DATE);
        assertThat(acct.status()).isEqualTo("PRICED");
        assertMoney(acct.onDemandCost(), "1.00");
        assertMoney(acct.saved(), "0.60");
        assertThat(acct.reason()).isEqualTo("1 group not priced and left out");
        assertThat(v.unpricedGroups()).extracting(CostViewDto.Unpriced::groupId).containsExactly(gcp.getId());
    }

    @Test
    void aGroupBackInUnmanagedSavesNothingAndIsLeftOutOfTheAccountSum() {
        SpotGroup ok = group("ap-south-1/web", Provider.AWS, LINUX);
        SpotGroup left = group("ap-south-1/search", Provider.AWS, LINUX);
        left.setState(com.xammer.cloud.domain.autospotting.GroupState.UNMANAGED);
        CostViewDto v = view(List.of(ok, left), List.of(
                run(ok, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", "2026-12-23T10:00:00Z"),
                run(left, "i-2", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", null)));
        assertThat(v.groups()).extracting(CostViewDto.GroupCost::groupId).containsExactly(ok.getId());
        assertMoney(v.account().get(CostViewDto.MONTH_TO_DATE).saved(), "0.60");
        assertThat(v.account().get(CostViewDto.MONTH_TO_DATE).reason()).isNull();
        assertThat(v.unpricedGroups()).isEmpty();
    }
    @Test
    void anAccountWithNoGroupsIsNotPriced() {
        CostViewDto v = view(List.of(), List.of());
        assertThat(v.account().get(CostViewDto.TODAY).status()).isEqualTo("NOT_PRICED");
        assertThat(v.account().get(CostViewDto.TODAY).reason()).isEqualTo("No managed groups");
    }

    @Test
    void theLedgerBlockIsNullWithAReasonWhenTheWriterIsOff() {
        when(gate.awsWriterOn()).thenReturn(false);
        CostViewDto v = view(List.of(), List.of());
        assertThat(v.ledger().enabled()).isFalse();
        assertThat(v.ledger().mtd()).isNull();
        assertThat(v.ledger().reason()).isEqualTo("Ledger is off in this environment");
    }

    @Test
    void theLedgerBlockCarriesTheAccruingFigureWhenTheWriterIsOn() {
        when(gate.awsWriterOn()).thenReturn(true);
        var z = Money.of("0", "USD");
        when(ledger.getSavingsSummary(eq(account), eq(Instant.parse("2026-12-01T00:00:00Z")),
                eq(Instant.parse("2027-01-01T00:00:00Z")))).thenReturn(new SavingsLedgerReadService.SavingsSummary(
                7L, "AWS", Instant.EPOCH, Instant.EPOCH, z, z, z, z, z, Money.of("9.725", "USD"),
                SavingsLedgerReadService.ReconciliationStatus.PENDING, false, List.of()));
        CostViewDto v = view(List.of(), List.of());
        assertThat(v.ledger().enabled()).isTrue();
        assertThat(v.ledger().label()).isEqualTo("Accruing (not final)");
        assertMoney(v.ledger().mtd(), "9.73");
    }

    @Test
    void theResultIsCachedPerAccountForAShortTime() {
        var svc = service();
        when(groups.findByCloudAccountId(7L)).thenReturn(List.of());
        svc.view(account);
        svc.view(account);
        org.mockito.Mockito.verify(groups, org.mockito.Mockito.times(1)).findByCloudAccountId(7L);
    }

    @Test
    void instancesWithNoRecordedTypeAreLeftOutAndTheGroupIsPricedFromTheRestWithItsCoverage() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        CostViewDto v = view(List.of(g), List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", null),
                run(g, "i-2", null, null, "on-demand", "2026-12-23T00:00:00Z", null),
                run(g, "i-3", null, null, "on-demand", "2026-12-23T00:00:00Z", null),
                run(g, "i-4", "c5a.large", "ap-south-1a", "on-demand", "2026-12-23T00:00:00Z", null)));
        Figure today = v.groups().get(0).periods().get(CostViewDto.TODAY);
        assertThat(today.status()).isEqualTo("PRICED");
        assertThat(today.reason()).startsWith("2 instances with no recorded type");
        assertThat(today.coveragePercent()).isEqualByComparingTo("50.0");   // 24 of 48 hours
        assertThat(today.pricedHours()).isEqualByComparingTo("24");
        assertThat(today.totalHours()).isEqualByComparingTo("48");
        assertMoney(today.youPay(), "1.68");   // 12 h x 0.04 + 12 h x 0.10
    }
    @Test
    void aGroupWithOnlyUntypedHoursIsNotPricedWithTheReason() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        CostViewDto v = view(List.of(g), List.of(run(g, "i-2", null, null, "on-demand", "2026-12-23T00:00:00Z", null)));
        Figure today = v.groups().get(0).periods().get(CostViewDto.TODAY);
        assertThat(today.status()).isEqualTo("NOT_PRICED");
        assertThat(today.reason()).isEqualTo("1 instance with no recorded type");
        assertThat(today.totalHours()).isEqualByComparingTo("12");
    }
    /** F9 limits the forecast (current savings USD 0 while in fallback); hours that already ran on Spot stay realised. */
    @Test
    void aGroupNowInFallbackKeepsTheSpotHoursThatAlreadyRanInTheRealisedTotal() {
        SpotGroup fb = group("ap-south-1/sf", Provider.AWS, LINUX);
        fb.setConfigMode(com.xammer.cloud.domain.autospotting.ConfigMode.FALLBACK);
        CostViewDto v = view(List.of(fb), List.of(
                run(fb, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", "2026-12-23T10:00:00Z")));
        assertThat(v.groups()).extracting(CostViewDto.GroupCost::groupId).containsExactly(fb.getId());
        assertMoney(v.account().get(CostViewDto.MONTH_TO_DATE).saved(), "0.60");
    }
    @Test
    void aNeverManagedGroupAndAnUnmanagedGroupAreNotGroupsAtAll() {
        SpotGroup ok = group("ap-south-1/web", Provider.AWS, LINUX);
        SpotGroup never = group("ap-south-1/never", Provider.AWS, LINUX);
        SpotGroup unmanaged = group("ap-south-1/un", Provider.AWS, LINUX);
        unmanaged.setState(com.xammer.cloud.domain.autospotting.GroupState.UNMANAGED);
        when(managedSince.forGroups(any())).thenReturn(java.util.Map.of(ok.getId(), NOW.minus(Duration.ofDays(30)),
                unmanaged.getId(), NOW.minus(Duration.ofDays(30))));
        CostViewDto v = view(List.of(ok, never, unmanaged), List.of(
                run(ok, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", "2026-12-23T10:00:00Z")));
        assertThat(v.groups()).extracting(CostViewDto.GroupCost::groupId).containsExactly(ok.getId());
        assertThat(v.unpricedGroups()).isEmpty();
        assertThat(v.account().get(CostViewDto.MONTH_TO_DATE).reason()).isNull();
    }
    @Test
    void aGoneGroupThatRanSpotHoursInTheMonthIsCountedAndFlaggedRemoved() {
        SpotGroup ok = group("ap-south-1/web", Provider.AWS, LINUX);
        SpotGroup gone = group("ap-south-1/sl", Provider.AWS, LINUX);
        gone.setState(com.xammer.cloud.domain.autospotting.GroupState.GONE);
        SpotGroup goneEmpty = group("ap-south-1/a", Provider.AWS, LINUX);
        goneEmpty.setState(com.xammer.cloud.domain.autospotting.GroupState.GONE);
        CostViewDto v = view(List.of(ok, gone, goneEmpty), List.of(
                run(ok, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", "2026-12-23T10:00:00Z"),
                run(gone, "i-2", "c5a.large", "ap-south-1a", "spot", "2026-12-10T00:00:00Z", "2026-12-10T10:00:00Z")));
        assertThat(v.groups()).extracting(CostViewDto.GroupCost::groupId).containsExactly(ok.getId(), gone.getId());
        assertThat(v.groups().get(0).removed()).isFalse();
        assertThat(v.groups().get(1).removed()).isTrue();
        assertMoney(v.account().get(CostViewDto.MONTH_TO_DATE).saved(), "1.20");  // both ran 10 h: 0.60 each
    }
    @Test
    void theAccountIsNotPricedAndNeverAPricedZeroWhenTheGroupHoldingTheHoursCannotBePriced() {
        SpotGroup empty = group("ap-south-1/web", Provider.AWS, LINUX);
        SpotGroup holder = group("ap-south-1/sf", Provider.AWS, LINUX);
        CostViewDto v = view(List.of(empty, holder), List.of(
                run(holder, "i-1", null, null, null, "2026-12-23T00:00:00Z", null)));
        Figure acct = v.account().get(CostViewDto.MONTH_TO_DATE);
        assertThat(acct.status()).isEqualTo("NOT_PRICED");
        assertThat(acct.reason()).contains("no recorded type");
        assertThat(acct.saved()).isNull();
    }
    @Test
    void anAccountWhereNothingHasRunYetSaysSoInsteadOfPricingAZeroSilently() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        CostViewDto v = view(List.of(g), List.of());
        Figure acct = v.account().get(CostViewDto.MONTH_TO_DATE);
        assertThat(acct.status()).isEqualTo("PRICED");
        assertThat(acct.savedPercent()).isNull();
        assertThat(acct.reason()).isEqualTo("No instance-hours recorded yet");
        assertThat(acct.totalHours()).isEqualByComparingTo("0");
    }
    @Test
    void theRangeAndTheViewGiveTheSameMonthToDateTotal() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, LINUX);
        SpotGroup holder = group("ap-south-1/sf", Provider.AWS, LINUX);
        List<Interval> ivs = List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-10T00:00:00Z", null),
                run(holder, "i-2", "c5a.large", "ap-south-1a", "spot", "2026-12-05T00:00:00Z", "2026-12-06T00:00:00Z"),
                run(holder, "i-3", null, null, null, "2026-12-05T00:00:00Z", "2026-12-06T00:00:00Z"));
        CostViewDto v = view(List.of(g, holder), ivs);
        CostViewDto.Range r = service().range(account, ist("2026-12-01T00:00:00"), NOW);
        Figure mtd = v.account().get(CostViewDto.MONTH_TO_DATE);
        assertThat(r.status()).isEqualTo(mtd.status());
        assertThat(r.saved().amount()).isEqualTo(mtd.saved().amount());
        assertThat(r.coveragePercent()).isEqualByComparingTo(mtd.coveragePercent());
    }
    @Test
    void aDeletedGroupWithAStoredPlatformIsPriced() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, null); // no live instance facts any more
        g.setPlatformDetails("Linux/UNIX");
        CostViewDto v = view(List.of(g), List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", "2026-12-23T10:00:00Z")));
        Figure today = v.groups().get(0).periods().get(CostViewDto.TODAY);
        assertThat(today.status()).isEqualTo("PRICED");
        assertMoney(today.youPay(), "0.40");
    }

    @Test
    void aGroupWithNoLiveFactsAndNoStoredPlatformStaysNotPriced() {
        SpotGroup g = group("ap-south-1/web", Provider.AWS, null);
        CostViewDto v = view(List.of(g), List.of(
                run(g, "i-1", "c5a.large", "ap-south-1a", "spot", "2026-12-23T00:00:00Z", "2026-12-23T10:00:00Z")));
        assertThat(v.groups().get(0).periods().get(CostViewDto.TODAY).reason()).isEqualTo("Platform unknown");
    }
}
