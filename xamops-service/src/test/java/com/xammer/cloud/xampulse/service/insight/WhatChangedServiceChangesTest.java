package com.xammer.cloud.xampulse.service.insight;

import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.dto.XpEvent;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.Placement;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** WhatChangedService.rankChanges: each factor, the reason text, the window and the cap. rank(...) is unchanged. */
class WhatChangedServiceChangesTest {

    private static final Instant T = Instant.parse("2026-03-01T12:00:00Z");
    private static final Duration LOOKBACK = Duration.ofMinutes(120);
    private static final Function<ChangeEvent, Placement> OTHER = c -> Placement.OTHER;
    private final WhatChangedService svc = new WhatChangedService();

    private static ChangeEvent change(String id, Instant ts, String category, String status) {
        return new ChangeEvent(id, 7L, ts, "DEPLOY_API", category, status, "t", "checkout", "prod", "v1", "", "", "",
                "", List.of(), "", "");
    }

    private RankedChange one(ChangeEvent c, Placement p, double history) {
        List<RankedChange> r = svc.rankChanges(T, LOOKBACK, List.of(c), x -> p, x -> history, 5);
        assertThat(r).hasSize(1);
        return r.getFirst();
    }

    @Test
    void proximityIsOneAtTheFirstAlertHalfAtHalfTheLookbackAndZeroAfter() {
        assertThat(WhatChangedService.proximity(T, T, LOOKBACK)).isEqualTo(1.0);
        assertThat(WhatChangedService.proximity(T.minus(Duration.ofMinutes(60)), T, LOOKBACK)).isCloseTo(0.5, within(1e-9));
        assertThat(WhatChangedService.proximity(T.plusSeconds(60), T, LOOKBACK)).isEqualTo(0.0);
        RankedChange after = one(change("a", T.plus(Duration.ofMinutes(3)), "DEPLOY", "SUCCEEDED"), Placement.OTHER, 0);
        assertThat(after.proximity()).isEqualTo(0.0);
        assertThat(after.afterIncidentStarted()).isTrue();
        assertThat(after.minutesBefore()).isEqualTo(-3);
        assertThat(after.reason()).isEqualTo("Deployed 3 min after the incident started");
        RankedChange half = one(change("h", T.minus(Duration.ofMinutes(60)), "DEPLOY", "SUCCEEDED"), Placement.OTHER, 0);
        assertThat(half.proximity()).isCloseTo(0.5, within(1e-9));
        assertThat(half.score()).isCloseTo(0.35 * 0.5 + 0.25, within(1e-9));
        assertThat(half.afterIncidentStarted()).isFalse();
    }

    @Test
    void magnitudeFollowsTheCategoryAndStatus() {
        assertThat(WhatChangedService.magnitude("DEPLOY", "SUCCEEDED")).isEqualTo(1.0);
        assertThat(WhatChangedService.magnitude("CONFIG", "ROLLED_BACK")).isEqualTo(1.0);
        assertThat(WhatChangedService.magnitude("NETWORK", "SUCCEEDED")).isEqualTo(0.9);
        assertThat(WhatChangedService.magnitude("IAM", "SUCCEEDED")).isEqualTo(0.9);
        assertThat(WhatChangedService.magnitude("DATABASE", "STARTED")).isEqualTo(0.9);
        assertThat(WhatChangedService.magnitude("CONFIG", "SUCCEEDED")).isEqualTo(0.8);
        assertThat(WhatChangedService.magnitude("FEATURE_FLAG", "SUCCEEDED")).isEqualTo(0.8);
        assertThat(WhatChangedService.magnitude("INFRA", "SUCCEEDED")).isEqualTo(0.8);
        assertThat(WhatChangedService.magnitude("SCALING", "SUCCEEDED")).isEqualTo(0.6);
        assertThat(WhatChangedService.magnitude("CONFIG", "FAILED")).isCloseTo(0.9, within(1e-9));
        assertThat(WhatChangedService.magnitude("DEPLOY", "FAILED")).isCloseTo(1.1, within(1e-9));
        // Weighted 0.25 in the score: an after-the-alert change has proximity 0, so magnitude alone is visible.
        RankedChange scaling = one(change("s", T.plusSeconds(60), "SCALING", "SUCCEEDED"), Placement.OTHER, 0);
        assertThat(scaling.magnitude()).isEqualTo(0.6);
        assertThat(scaling.score()).isCloseTo(0.25 * 0.6, within(1e-9));
    }

    @Test
    void eachCoLocationLevelIsWeightedPointThree() {
        ChangeEvent after = change("c", T.plusSeconds(60), "SCALING", "SUCCEEDED");
        for (Placement p : List.of(new Placement("HOST", 1.0), new Placement("SERVICE", 0.85), new Placement("TIER", 0.7),
                new Placement("REGION", 0.3), new Placement("ACCOUNT_REGION", 0.3), new Placement("ACCOUNT", 0.2), Placement.OTHER)) {
            RankedChange r = one(after, p, 0);
            assertThat(r.scope()).isEqualTo(p.scope());
            assertThat(r.colocation()).isEqualTo(p.colocation());
            assertThat(r.score()).as(p.scope()).isCloseTo(0.25 * 0.6 + 0.30 * p.colocation(), within(1e-9));
        }
        RankedChange nullPlacement = svc.rankChanges(T, LOOKBACK, List.of(after), x -> null, x -> 0, 5).getFirst();
        assertThat(nullPlacement.scope()).isEqualTo("OTHER");
    }

    @Test
    void historyIsWeightedPointOneAndTheTotalIsClamped() {
        ChangeEvent after = change("c", T.plusSeconds(60), "SCALING", "SUCCEEDED");
        assertThat(one(after, Placement.OTHER, 1.0).score()).isCloseTo(0.25 * 0.6 + 0.10, within(1e-9));
        assertThat(one(after, Placement.OTHER, 1.0).history()).isEqualTo(1.0);
        assertThat(one(after, Placement.OTHER, 1.0 / 3).score()).isCloseTo(0.25 * 0.6 + 0.10 / 3, within(1e-9));
        assertThat(one(after, Placement.OTHER, 5.0).history()).isEqualTo(1.0);
        RankedChange max = one(change("f", T, "DEPLOY", "FAILED"), new Placement("HOST", 1.0), 1.0);
        assertThat(0.35 + 0.25 * 1.1 + 0.30 + 0.10).isGreaterThan(1.0);
        assertThat(max.score()).isEqualTo(1.0);
    }

    @Test
    void changesOutsideTheWindowAreDroppedAndOnlyTheTopFiveReturned() {
        List<ChangeEvent> in = new ArrayList<>();
        in.add(change("old", T.minus(Duration.ofMinutes(121)), "DEPLOY", "SUCCEEDED"));
        in.add(change("late", T.plus(Duration.ofMinutes(5)).plusSeconds(1), "DEPLOY", "SUCCEEDED"));
        for (int i = 0; i < 8; i++) {
            in.add(change("c" + i, T.minus(Duration.ofMinutes(15L * i)), "CONFIG", "SUCCEEDED"));
        }
        in.add(change("edge", T.plus(Duration.ofMinutes(5)), "CONFIG", "SUCCEEDED"));
        List<RankedChange> r = svc.rankChanges(T, LOOKBACK, in, OTHER, x -> 0, 5);
        assertThat(r).hasSize(5);
        assertThat(r).extracting(x -> x.change().changeId()).containsExactly("c0", "c1", "c2", "c3", "c4");
        List<RankedChange> all = svc.rankChanges(T, LOOKBACK, in, OTHER, x -> 0, 50);
        assertThat(all).extracting(x -> x.change().changeId()).doesNotContain("old", "late").contains("edge").hasSize(9);
    }

    @Test
    void tiesAreBrokenNewestFirst() {
        ChangeEvent a = change("a", T.plusSeconds(60), "CONFIG", "SUCCEEDED");
        ChangeEvent b = change("b", T.plusSeconds(240), "CONFIG", "SUCCEEDED");
        List<RankedChange> r = svc.rankChanges(T, LOOKBACK, List.of(a, b), OTHER, x -> 0, 5);
        assertThat(r).extracting(x -> x.change().changeId()).containsExactly("b", "a");
    }

    @Test
    void aDeployTwelveMinutesBeforeOnTheSameServiceReadsPlainly() {
        RankedChange r = one(change("d", T.minus(Duration.ofMinutes(12)), "DEPLOY", "SUCCEEDED"), new Placement("SERVICE", 0.85), 0);
        assertThat(r.reason()).isEqualTo("Deployed 12 min before the first alert, on the same service");
        assertThat(r.minutesBefore()).isEqualTo(12);
        assertThat(r.score()).isCloseTo(0.35 * 0.9 + 0.25 + 0.30 * 0.85, within(1e-9));
        assertThat(r.overlapping()).isFalse();
    }

    @Test
    void reasonFormatsHoursFailuresAndOverlaps() {
        RankedChange hour = one(change("h", T.minus(Duration.ofMinutes(65)), "CONFIG", "SUCCEEDED"), new Placement("REGION", 0.3), 0);
        assertThat(hour.reason()).isEqualTo("Configuration changed 1 h 5 min before the first alert, in the same region");
        RankedChange failed = one(change("f", T.minus(Duration.ofMinutes(4)), "DEPLOY", "FAILED"), new Placement("HOST", 1.0), 0);
        assertThat(failed.reason()).isEqualTo("Deployed 4 min before the first alert, on the same host (failed)");
        ChangeEvent x = change("x", T.minus(Duration.ofMinutes(30)), "NETWORK", "SUCCEEDED");
        ChangeEvent y = change("y", T.minus(Duration.ofMinutes(20)), "IAM", "SUCCEEDED");
        ChangeEvent z = change("z", T.minus(Duration.ofMinutes(90)), "SCALING", "SUCCEEDED");
        List<RankedChange> r = svc.rankChanges(T, LOOKBACK, List.of(x, y, z), c -> switch (c.changeId()) {
            case "x" -> new Placement("TIER", 0.7);
            case "y" -> new Placement("ACCOUNT", 0.2);
            default -> new Placement("ACCOUNT_REGION", 0.3);
        }, c -> 0, 5);
        assertThat(r).extracting(RankedChange::reason).containsExactlyInAnyOrder(
                "Network changed 30 min before the first alert, in the same Auto Scaling group; cannot be told apart from another change within 10 min",
                "Permissions changed 20 min before the first alert, in this account; cannot be told apart from another change within 10 min",
                "Scaling changed 1 h 30 min before the first alert, in this account");
        assertThat(WhatChangedService.reason("CONFIG", "ROLLED_BACK", "OTHER", false, 7, false)).isEqualTo("Rolled back 7 min before the first alert");
    }

    @Test
    void noReasonEverSaysCaused() {
        for (String category : List.of("DEPLOY", "CONFIG", "SCALING", "NETWORK", "IAM", "DATABASE", "FEATURE_FLAG", "INFRA", "OTHER")) {
            for (String status : List.of("SUCCEEDED", "FAILED", "STARTED", "ROLLED_BACK")) {
                for (String scope : List.of("HOST", "SERVICE", "TIER", "ACCOUNT", "REGION", "ACCOUNT_REGION", "OTHER")) {
                    for (boolean after : List.of(true, false)) {
                        for (boolean overlap : List.of(true, false)) {
                            String r = WhatChangedService.reason(category, status, scope, after, 75, overlap);
                            assertThat(r.toLowerCase(Locale.ROOT)).doesNotContain("caus");
                        }
                    }
                }
            }
        }
    }

    @Test
    void existingRankIsUnchanged() {
        List<XpEvent> events = List.of(
                new XpEvent(T.minus(Duration.ofMinutes(30)), "DEPLOY", 7L, "i-1", "deploy", ""),
                new XpEvent(T.minus(Duration.ofMinutes(15)), "ANOMALY", 7L, "i-2", "anomaly", ""),
                new XpEvent(T.minus(Duration.ofMinutes(90)), "CONFIG", 7L, "i-1", "too old", ""),
                new XpEvent(T.plusSeconds(1), "DEPLOY", 7L, "i-1", "after", ""),
                new XpEvent(T, "EC2_STATE", 7L, "i-3", "state", ""));
        List<WhatChangedService.Ranked> r = svc.rank(T, "i-1", events, 60, 3);
        assertThat(r).extracting(x -> x.event().title()).containsExactly("deploy", "state", "anomaly");
        assertThat(r.get(0).score()).isCloseTo(0.4 * 0.5 + 0.3 + 0.2 + 0.1, within(1e-9));
        assertThat(r.get(1).score()).isCloseTo(0.4 + 0.3 * 0.9 + 0.1, within(1e-9));
        assertThat(r.get(2).score()).isCloseTo(0.4 * 0.75 + 0.3 * 0.6 + 0.1, within(1e-9));
    }
}
