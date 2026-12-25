package com.xammer.cloud.controller.autospotting;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.controller.autospotting.AnalyticsInsightsController.Interval;
import com.xammer.cloud.controller.autospotting.AnalyticsInsightsController.Transition;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.EventRow;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
/** The Analytics tab aggregates: instance-hours by lifecycle, daily series, heatmap, fallback, access and range. */
class AnalyticsInsightsControllerTest {
    /** Wall-clock time in IST: days are cut at IST midnight (decision D8). */
    private static Instant ist(String localDateTime) {
        return java.time.LocalDateTime.parse(localDateTime).atZone(com.xammer.cloud.service.autospotting.core.AsDayZone.IST).toInstant();
    }
    private static final Instant FROM = ist("2026-12-20T00:00:00");
    private static final Instant TO = ist("2026-12-23T00:00:00");
    private static final Instant NOW = ist("2026-12-22T12:00:00");
    private static final UUID G = UUID.randomUUID();
    private static EventRow ev(String type, String it, String zone, String at, String source) {
        return new EventRow(1, Instant.parse(at), G, "ap-south-1/web", type, "x", "i-1", it, zone, "spot", source);
    }
    @Test
    void instanceHoursSplitByLifecycleDayAndShare() {
        List<Interval> iv = List.of(
                new Interval(G, "c5a.large", "spot", ist("2026-12-21T12:00:00"), null),
                new Interval(G, "m5.large", "on-demand", ist("2026-12-19T00:00:00"), ist("2026-12-21T00:00:00")));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), iv, List.of(), List.of(), true);
        assertThat(d.spotHours()).isEqualTo(24.0);        // 21 Dec 12:00 to 22 Dec 12:00
        assertThat(d.onDemandHours()).isEqualTo(24.0);    // clipped to the range start: 20 Dec 00:00 to 21 Dec 00:00
        assertThat(d.spotShare()).isEqualTo(50.0);
        assertThat(d.days()).extracting(x -> x.day()).containsExactly("2026-12-20", "2026-12-21", "2026-12-22");
        assertThat(d.days().get(0).onDemand()).isEqualTo(1.0);
        assertThat(d.days().get(1).spot()).isEqualTo(0.5);
        assertThat(d.days().get(2).spot()).isEqualTo(1.0); // today averaged over the 12 elapsed hours
        assertThat(d.mix()).extracting(m -> m.instanceType() + "/" + m.lifecycle()).containsExactlyInAnyOrder(
                "c5a.large/spot", "m5.large/on-demand");
    }
    @Test
    void noInstanceHoursIsNullShareNeverZero() {
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), List.of(), List.of(), List.of(), false);
        assertThat(d.spotShare()).isNull();
        assertThat(d.hasEvents()).isFalse();
    }
    @Test
    void theHeatmapCountsInterruptionsAndRebalanceByTypeAndZone() {
        List<EventRow> evs = List.of(
                ev("INTERRUPTION_WARNING", "c5a.large", "ap-south-1a", "2026-12-22T07:43:00Z", "EVENT"),
                ev("INTERRUPTION_WARNING", "c5a.large", "ap-south-1a", "2026-12-21T07:43:00Z", "EVENT"),
                ev("REBALANCE_RECOMMENDATION", "c5a.large", "ap-south-1b", "2026-12-21T01:00:00Z", "POLL"),
                ev("LAUNCH", "c5a.large", "ap-south-1a", "2026-12-21T01:00:00Z", "SWEEP"));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, evs, List.of(), List.of(), List.of(), true);
        assertThat(d.heatmap()).hasSize(2);
        assertThat(d.heatmap()).anySatisfy(c -> {
            assertThat(c.zone()).isEqualTo("ap-south-1a");
            assertThat(c.interruptions()).isEqualTo(2);
            assertThat(c.rebalance()).isZero();
        });
        assertThat(d.days().get(1).interruptions()).isEqualTo(1);
        assertThat(d.days().get(1).rebalance()).isEqualTo(1);
        assertThat(d.eventsDelivered()).isTrue();
        assertThat(d.events()).hasSize(4);
    }
    @Test
    void anInterruptionWithOnlyAnInstanceIdTakesItsTypeAndZoneFromTheLaunchFacts() {
        List<EventRow> raw = List.of(ev("INTERRUPTION_WARNING", null, null, "2026-12-22T07:43:00Z", "EVENT"));
        java.util.Map<String, String[]> facts = java.util.Map.of("i-1", new String[] {"c5a.large", "ap-south-1a"});
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW,
                AnalyticsInsightsController.enrich(raw, facts), List.of(), List.of(), List.of(), true);
        assertThat(d.heatmap()).singleElement().satisfies(c -> {
            assertThat(c.instanceType()).isEqualTo("c5a.large");
            assertThat(c.zone()).isEqualTo("ap-south-1a");
        });
    }

    @Test
    void eachHeatCellCarriesItsUnderlyingEventsBoundedAtTwenty() {
        List<EventRow> evs = new java.util.ArrayList<>();
        evs.add(ev("REBALANCE_RECOMMENDATION", "c5a.large", "ap-south-1a", "2026-12-22T08:00:00Z", "POLL"));
        for (int i = 0; i < 25; i++) {
            evs.add(ev("INTERRUPTION_WARNING", "c5a.large", "ap-south-1a", "2026-12-21T07:" + String.format("%02d", i) + ":00Z", "EVENT"));
        }
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, evs, List.of(), List.of(), List.of(), true);
        var cell = d.heatmap().get(0);
        assertThat(cell.interruptions()).isEqualTo(25);
        assertThat(cell.rebalance()).isEqualTo(1);
        assertThat(cell.events()).hasSize(20);
        assertThat(cell.events().get(0).eventType()).isEqualTo("REBALANCE_RECOMMENDATION");
        assertThat(cell.events().get(0).instanceId()).isEqualTo("i-1");
    }
    @Test
    void aGroupListsTheTypeOfAnInstanceLaunchedBeforeTheRange() {
        AnalyticsInsightsController c = new AnalyticsInsightsController(mock(CloudAccountAccessService.class),
                mock(SpotGroupRepository.class), mock(JdbcTemplate.class), new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), null);
        com.xammer.cloud.domain.autospotting.SpotGroup g = new com.xammer.cloud.domain.autospotting.SpotGroup();
        g.setId(G);
        g.setGroupKey("ap-south-1/web");
        List<Interval> iv = List.of(new Interval(G, "m6i.large", "spot", ist("2026-12-01T00:00:00"), null));
        AnalyticsInsightsDto base = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), iv, List.of(), List.of(g), true);
        AnalyticsInsightsDto d = c.withGroups(base, List.of(g), List.of(), iv, null);
        assertThat(d.groups().get(0).instanceTypes()).containsExactly("m6i.large");
    }
    @Test
    void fallbackCountsEntriesAndHoursClippedToTheRange() {
        List<Transition> t = List.of(
                new Transition(G, "FALLBACK", ist("2026-12-21T00:00:00"), ist("2026-12-21T06:00:00")),
                new Transition(G, "ACTIVE", ist("2026-12-21T06:00:00"), null));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), List.of(), t, List.of(), true);
        assertThat(d.fallback().count()).isEqualTo(1);
        assertThat(d.fallback().hours()).isEqualTo(6.0);
    }
    @Test
    void launchOutcomesFallbackEventsAndPerGroupSeries() {
        List<EventRow> evs = List.of(
                ev("LAUNCH", "c5a.large", "ap-south-1a", "2026-12-21T01:00:00Z", "SWEEP"),
                ev("LAUNCH", "c5a.large", "ap-south-1a", "2026-12-21T02:00:00Z", "SWEEP"),
                ev("LAUNCH", "c5a.large", "ap-south-1a", "2026-12-21T03:00:00Z", "SWEEP"),
                ev("LAUNCH_FAILED", null, null, "2026-12-21T04:00:00Z", "EVENT"));
        List<Transition> t = List.of(
                new Transition(G, "FALLBACK", ist("2026-12-21T00:00:00"), ist("2026-12-21T06:00:00")),
                new Transition(G, "ACTIVE", ist("2026-12-21T06:00:00"), null));
        List<Interval> iv = List.of(new Interval(G, "c5a.large", "spot", ist("2026-12-20T00:00:00"), null));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, evs, iv, t, List.of(), true);
        assertThat(d.spotLaunches()).isEqualTo(3);
        assertThat(d.launchFailures()).isEqualTo(1);
        assertThat(d.successRate()).isEqualTo(75.0);
        assertThat(d.events()).extracting(e -> e.eventType()).contains("FALLBACK_ENTER", "FALLBACK_EXIT");
        assertThat(d.events()).extracting(e -> e.outcome()).contains("Fell back to On-Demand", "Back on Spot");
        assertThat(d.groupSeries()).singleElement().satisfies(s -> {
            assertThat(s.groupId()).isEqualTo(G);
            assertThat(s.days()).extracting(x -> x.day()).containsExactly("2026-12-20", "2026-12-21", "2026-12-22");
            assertThat(s.days().get(0).spot()).isEqualTo(1.0);
        });
    }
    @Test
    void kpisComeFromTheAggregatesNotFromTheCappedEventList() {
        java.util.Map<String, long[]> counts = new java.util.TreeMap<>(java.util.Map.of("2026-12-21", new long[] {30_000, 0}));
        java.util.Map<String, long[]> heat = new java.util.TreeMap<>(java.util.Map.of("c5a.large|ap-south-1a", new long[] {30_000, 0}));
        AnalyticsInsightsController.EventAgg agg = new AnalyticsInsightsController.EventAgg(counts, heat,
                java.util.Map.of(), 25_000, 5_000, true, true);
        List<EventRow> newest = List.of(ev("LAUNCH", "c5a.large", "ap-south-1a", "2026-12-22T01:00:00Z", "SWEEP"));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, agg, newest,
                new AnalyticsInsightsController.IntervalAcc(FROM, NOW), List.of(), List.of(), true);
        assertThat(d.spotLaunches()).isEqualTo(25_000);
        assertThat(d.launchFailures()).isEqualTo(5_000);
        assertThat(d.successRate()).isEqualTo(83.3);
        assertThat(d.heatmap()).singleElement().satisfies(c -> assertThat(c.interruptions()).isEqualTo(30_000));
        assertThat(d.days().get(1).interruptions()).isEqualTo(30_000);
        assertThat(d.events()).hasSize(1);
        assertThat(d.truncated()).isTrue();
    }
    @Test
    void noLaunchOutcomesIsNullSuccessRate() {
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), List.of(), List.of(), List.of(), false);
        assertThat(d.successRate()).isNull();
        assertThat(d.spotLaunches()).isZero();
    }
    @Test
    void accessAndRangeRulesMatchTheAnalyticsEndpoint() {
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        AnalyticsInsightsController c = new AnalyticsInsightsController(access, mock(SpotGroupRepository.class),
                mock(JdbcTemplate.class), new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), null);
        ClientUserDetails user = new ClientUserDetails("o", "x", List.of(new SimpleGrantedAuthority("ROLE_USER")), 7L, 100L, "t");
        when(access.requireAccess(user, 99L)).thenThrow(new AccessDeniedException("no"));
        assertThatThrownBy(() -> c.insights(99L, null, null, user)).isInstanceOf(AccessDeniedException.class);
        when(access.requireAccess(user, 7L)).thenReturn(new com.xammer.cloud.domain.CloudAccount());
        assertThatThrownBy(() -> c.insights(7L, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 1), user))
                .isInstanceOf(AutoSpottingApiException.class);
    }

    @Test
    void oneUtcDayHasNinetySixFifteenMinuteBucketsWhoseAveragesAddUpToTheHours() {
        Instant from = ist("2026-12-20T00:00:00");
        Instant to = ist("2026-12-21T00:00:00");
        Instant now = ist("2026-12-22T00:00:00");
        List<Interval> iv = List.of(
                new Interval(G, "c5a.large", "spot", ist("2026-12-20T06:00:00"), ist("2026-12-20T07:30:00")),
                new Interval(G, "m5.large", "on-demand", ist("2026-12-20T00:00:00"), null));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(from, to, now, List.of(), iv, List.of(), List.of(), true);
        assertThat(d.bucketMinutes()).isEqualTo(15);
        assertThat(d.buckets()).hasSize(96);
        assertThat(d.buckets().get(0).at()).isEqualTo(from);
        assertThat(d.buckets().get(24).spot()).isEqualTo(1.0);       // 06:00
        assertThat(d.buckets().get(30).spot()).isZero();             // 07:30
        assertThat(d.buckets().stream().mapToDouble(b -> b.spot() * 0.25).sum()).isEqualTo(d.spotHours());
        assertThat(d.buckets().stream().mapToDouble(b -> b.onDemand() * 0.25).sum()).isEqualTo(d.onDemandHours());
        assertThat(d.groupSeries()).singleElement().satisfies(s -> assertThat(s.buckets()).hasSize(96));
    }
    @Test
    void bucketSizeFollowsTheRangeLength() {
        Instant from = ist("2026-11-20T00:00:00");
        assertThat(AnalyticsInsightsController.bucketMinutesFor(from, from.plus(2, java.time.temporal.ChronoUnit.DAYS))).isEqualTo(15);
        assertThat(AnalyticsInsightsController.bucketMinutesFor(from, from.plus(3, java.time.temporal.ChronoUnit.DAYS))).isEqualTo(60);
        assertThat(AnalyticsInsightsController.bucketMinutesFor(from, from.plus(7, java.time.temporal.ChronoUnit.DAYS))).isEqualTo(60);
        assertThat(AnalyticsInsightsController.bucketMinutesFor(from, from.plus(30, java.time.temporal.ChronoUnit.DAYS))).isEqualTo(360);
        assertThat(AnalyticsInsightsController.bucketMinutesFor(from, from.plus(60, java.time.temporal.ChronoUnit.DAYS))).isEqualTo(1440);
        Instant to = from.plus(30, java.time.temporal.ChronoUnit.DAYS);
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(from, to, to.plusSeconds(60), List.of(), List.of(), List.of(), List.of(), true);
        assertThat(d.bucketMinutes()).isEqualTo(360);
    }
    @Test
    void noLifecycleIsUnclassifiedAndNoTypeUsesTheNotRecordedLabelNeverUnknown() {
        List<Interval> iv = List.of(
                new Interval(G, null, "spot", ist("2026-12-21T00:00:00"), ist("2026-12-21T02:00:00")),
                new Interval(G, "m5.large", null, ist("2026-12-21T00:00:00"), ist("2026-12-21T03:00:00")));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), iv, List.of(), List.of(), true);
        assertThat(d.spotHours()).isEqualTo(2.0);
        assertThat(d.onDemandHours()).isZero();
        assertThat(d.unclassifiedHours()).isEqualTo(3.0);
        assertThat(d.mix()).extracting(m -> m.instanceType()).containsExactly("Type not recorded").doesNotContain("unknown");
    }
    @Test
    void theHeatmapLabelsEventsWithNoTypeOrZoneAsNotRecorded() {
        List<EventRow> evs = List.of(ev("INTERRUPTION_WARNING", null, null, "2026-12-22T07:43:00Z", "EVENT"));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, evs, List.of(), List.of(), List.of(), true);
        assertThat(d.heatmap()).singleElement().satisfies(c -> {
            assertThat(c.instanceType()).isEqualTo("Type not recorded");
            assertThat(c.zone()).isEqualTo("Zone not recorded");
        });
    }
    @Test
    void goneAndRevertedGroupsHaveNoCurrentCountButAnActiveGroupKeepsIt() {
        AnalyticsInsightsController c = new AnalyticsInsightsController(mock(CloudAccountAccessService.class),
                mock(SpotGroupRepository.class), mock(JdbcTemplate.class), new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), null);
        java.util.List<com.xammer.cloud.domain.autospotting.SpotGroup> gs = new java.util.ArrayList<>();
        for (com.xammer.cloud.domain.autospotting.GroupState st : new com.xammer.cloud.domain.autospotting.GroupState[] {
                com.xammer.cloud.domain.autospotting.GroupState.GONE, com.xammer.cloud.domain.autospotting.GroupState.REVERTED,
                com.xammer.cloud.domain.autospotting.GroupState.FAILED, com.xammer.cloud.domain.autospotting.GroupState.ACTIVE}) {
            com.xammer.cloud.domain.autospotting.SpotGroup g = new com.xammer.cloud.domain.autospotting.SpotGroup();
            g.setId(UUID.randomUUID());
            g.setGroupKey("ap-south-1/" + st.name());
            g.setState(st);
            g.setLastCapacity("{\"spot\":2,\"onDemand\":1}");
            g.setLastReconciledAt(ist("2026-12-22T11:55:00"));
            gs.add(g);
        }
        AnalyticsInsightsDto base = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), List.of(), List.of(), gs, true);
        AnalyticsInsightsDto d = c.withGroups(base, gs, java.util.Map.of(), java.util.Map.of(), null);
        for (var row : d.groups()) {
            if ("ACTIVE".equals(row.state())) {
                assertThat(row.spotNow()).isEqualTo(2L);
                assertThat(row.onDemandNow()).isEqualTo(1L);
                assertThat(row.capacityAsOf()).isEqualTo(ist("2026-12-22T11:55:00"));
            } else {
                assertThat(row.spotNow()).as(row.state()).isNull();
                assertThat(row.onDemandNow()).as(row.state()).isNull();
            }
        }
    }

    private static EventRow launch(boolean spot, String at, long id) {
        return new EventRow(id, Instant.parse(at), G, "ap-south-1/web", "LAUNCH", "", "i-" + id, "c5a.large",
                "ap-south-1a", spot ? "spot" : "on-demand", "POLL", null);
    }

    private static EventRow failed(String code, String at, long id) {
        return new EventRow(id, Instant.parse(at), G, "ap-south-1/web", "LAUNCH_FAILED", "", null, null, null, null,
                "POLL", code);
    }

    @Test
    void failuresAreSplitIntoAwsCapacitySetupAndUnknownAndTheSetupRateLeavesCapacityOut() {
        List<EventRow> evs = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            evs.add(launch(true, "2026-12-22T01:00:00Z", i));
        }
        for (int i = 0; i < 3; i++) {
            evs.add(failed("SPOT_NO_CAPACITY", "2026-12-22T02:00:00Z", 100 + i));
        }
        evs.add(failed("SECURITY_GROUP_NOT_FOUND", "2026-12-22T03:00:00Z", 200));
        evs.add(failed("INVALID_DEVICE_NAME", "2026-12-22T03:00:00Z", 201));
        evs.add(failed(null, "2026-12-22T04:00:00Z", 300));
        // a Cancelled activity is stored as LAUNCH_CANCELLED and never reaches the counts
        evs.add(new EventRow(400, ist("2026-12-22T05:00:00"), G, "ap-south-1/web", "LAUNCH_CANCELLED", "",
                null, null, null, null, "POLL", null));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, evs, List.of(), List.of(), List.of(), true);
        assertThat(d.spotLaunches()).isEqualTo(10);
        assertThat(d.launchFailures()).isEqualTo(6);
        assertThat(d.launchFailuresCapacity()).isEqualTo(3);
        assertThat(d.launchFailuresSetup()).isEqualTo(2);
        assertThat(d.launchFailuresUnknown()).isEqualTo(1);
        assertThat(d.successRate()).isEqualTo(62.5);        // 10 / 16, unchanged
        assertThat(d.setupSuccessRate()).isEqualTo(76.9);   // 10 / (10 + 2 + 1)
    }

    @Test
    void aFailedLaunchRowReadsWithItsPlainReasonOrSaysItWasNotRecorded() {
        assertThat(com.xammer.cloud.service.autospotting.spi.LaunchFailureReasons.textOf("SPOT_NO_CAPACITY"))
                .isEqualTo("AWS had no Spot capacity for this request");
        assertThat(com.xammer.cloud.service.autospotting.spi.LaunchFailureReasons.textOf(null))
                .isEqualTo("reason not recorded");
    }

    @Test
    void theGroupRowCarriesTheSameStateViewAndItsFallbackCountInTheRange() {
        AnalyticsInsightsController c = new AnalyticsInsightsController(mock(CloudAccountAccessService.class),
                mock(SpotGroupRepository.class), mock(JdbcTemplate.class), new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), null);
        com.xammer.cloud.domain.autospotting.SpotGroup g = new com.xammer.cloud.domain.autospotting.SpotGroup();
        g.setId(G);
        g.setGroupKey("ap-south-1/e2e-as-asg-sf");
        g.setState(com.xammer.cloud.domain.autospotting.GroupState.PAUSED);
        g.setPausedFromState(com.xammer.cloud.domain.autospotting.GroupState.FALLBACK);
        g.setConfigMode(com.xammer.cloud.domain.autospotting.ConfigMode.MANAGED);
        AnalyticsInsightsDto base = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), List.of(), List.of(), List.of(g), true);
        AnalyticsInsightsDto d = c.withGroups(base, List.of(g), java.util.Map.of(), java.util.Map.of(), null,
                java.util.Map.of(G, 3L));
        var row = d.groups().get(0);
        assertThat(row.inFallback()).isTrue(); // paused from fallback is still "in fallback"
        assertThat(row.fallbacksInRange()).isEqualTo(3L);
        assertThat(row.stateView()).isEqualTo(com.xammer.cloud.dto.autospotting.v2.GroupStateView.of(g));
    }
    @Test
    void anInstanceHourAt1831UtcIsOnTheNextIstDay() {
        // 21 Dec 18:30 UTC is 22 Dec 00:00 IST: an interval that starts at 18:31 UTC counts on 22 Dec, not on 21 Dec.
        List<Interval> iv = List.of(new Interval(G, "c5a.large", "spot", Instant.parse("2026-12-21T18:31:00Z"),
                Instant.parse("2026-12-21T19:31:00Z")));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), iv, List.of(), List.of(), true);
        assertThat(d.days()).extracting(x -> x.day()).containsExactly("2026-12-20", "2026-12-21", "2026-12-22");
        assertThat(d.days().get(1).spot()).isZero();
        assertThat(d.days().get(2).spot()).isGreaterThan(0.0);
    }
    @Test
    void anEventAt1831UtcIsCountedOnTheNextIstDay() {
        List<EventRow> evs = List.of(ev("INTERRUPTION_WARNING", "c5a.large", "ap-south-1a", "2026-12-21T18:31:00Z", "EVENT"),
                ev("INTERRUPTION_WARNING", "c5a.large", "ap-south-1a", "2026-12-21T18:29:00Z", "EVENT"));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, evs, List.of(), List.of(), List.of(), true);
        assertThat(d.days().get(1).interruptions()).isEqualTo(1);
        assertThat(d.days().get(2).interruptions()).isEqualTo(1);
    }
    @Test
    void fallbackHoursArePerIstDayAndTheDaysSumToTheCard() {
        // FALLBACK from 21 Dec 22:00 to 22 Dec 02:00 IST: 2 h on each IST day.
        List<Transition> t = List.of(
                new Transition(G, "FALLBACK", ist("2026-12-21T22:00:00"), ist("2026-12-22T02:00:00")),
                new Transition(G, "ACTIVE", ist("2026-12-22T02:00:00"), null));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), List.of(), t, List.of(), true);
        assertThat(d.days()).extracting(x -> x.day() + ":" + x.fallbackHours()).containsExactly(
                "2026-12-20:0.0", "2026-12-21:2.0", "2026-12-22:2.0");
        assertThat(d.days().stream().mapToDouble(x -> x.fallbackHours()).sum()).isEqualTo(d.fallback().hours());
        assertThat(d.fallback().hours()).isEqualTo(4.0);
        assertThat(d.fallback().count()).isEqualTo(1);
    }
    @Test
    void aPauseFromFallbackStillCountsAsFallbackTimeButAPauseFromSpotDoesNot() {
        List<Transition> t = List.of(
                new Transition(G, "FALLBACK", ist("2026-12-21T00:00:00"), ist("2026-12-21T06:00:00"), "ACTIVE"),
                new Transition(G, "PAUSED", ist("2026-12-21T06:00:00"), ist("2026-12-21T08:00:00"), "FALLBACK"),
                new Transition(G, "ACTIVE", ist("2026-12-21T08:00:00"), ist("2026-12-21T10:00:00"), "PAUSED"),
                new Transition(G, "PAUSED", ist("2026-12-21T10:00:00"), null, "ACTIVE"));
        AnalyticsInsightsDto d = AnalyticsInsightsController.compute(FROM, TO, NOW, List.of(), List.of(), t, List.of(), true);
        assertThat(d.days().get(1).fallbackHours()).isEqualTo(8.0);
        assertThat(d.days().get(2).fallbackHours()).isZero();
        assertThat(d.fallback().hours()).isEqualTo(8.0);
        assertThat(d.fallback().count()).isEqualTo(1);
    }
}
