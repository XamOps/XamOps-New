package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange;
import com.github.benmanes.caffeine.cache.Ticker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RecentChangeLineServiceTest {

    private static final Instant AT = Instant.parse("2026-12-29T10:00:00Z");
    private static final String HOST = "i-0abc1234def567890";

    private final ChangeRankingService ranking = mock(ChangeRankingService.class);
    private final RecentChangeLineService service = new RecentChangeLineService(ranking, 0.6);

    private static RankedChange change(String title, double score, boolean after, long minutesBefore) {
        ChangeEvent c = new ChangeEvent("c-" + title.hashCode(), 7L, AT.minusSeconds(minutesBefore * 60), "DEPLOY_API", "DEPLOY",
                "SUCCEEDED", title, "checkout-api", "prod", "v1.42", "3f9c2ab", "acme/shop", "dev@example.com", "us-east-1",
                List.of(), "https://github.com/acme/shop/actions/runs/123", "");
        return new RankedChange(c, score, 0, 0, 0, 0, "SERVICE", after, false, minutesBefore, "Deployed");
    }

    private void ranks(RankedChange... changes) {
        when(ranking.rankForAccount(any(), any(), any(), any(), any(), anyInt(), eq(true)))
                .thenReturn(new ChangeRankingService.IncidentChanges(AT, AT.minusSeconds(7200), AT.plusSeconds(300), changes.length, List.of(changes)));
    }

    @Test
    void theTopChangeBeforeTheAlertGivesTheExactLine() {
        ranks(change("Deploy checkout-api v1.42", 0.82, false, 12));
        assertThat(service.lineFor(7L, HOST, AT)).contains("Recent change: Deploy checkout-api v1.42 (12 min before)");
    }

    @Test
    void theScoreMustReachTheThreshold() {
        ranks(change("Deploy a", 0.59, false, 12));
        assertThat(service.lineFor(7L, HOST, AT)).isEmpty();
        ranks(change("Deploy b", 0.6, false, 12));
        assertThat(service.lineFor(7L, HOST, AT.plusSeconds(120))).contains("Recent change: Deploy b (12 min before)");
    }

    @Test
    void aChangeAfterTheIncidentStartedIsNeverTheLine() {
        ranks(change("Deploy late", 0.95, true, -3));
        assertThat(service.lineFor(7L, HOST, AT)).isEmpty();
        ranks(change("Deploy late", 0.95, true, -3), change("Deploy early", 0.7, false, 30));
        assertThat(service.lineFor(7L, HOST, AT.plusSeconds(120))).contains("Recent change: Deploy early (30 min before)");
    }

    @Test
    void timesAreJustBeforeMinutesOrHours() {
        assertThat(RecentChangeLineService.line(change("X", 1, false, 0))).isEqualTo("Recent change: X (just before)");
        assertThat(RecentChangeLineService.line(change("X", 1, false, 59))).isEqualTo("Recent change: X (59 min before)");
        assertThat(RecentChangeLineService.line(change("X", 1, false, 95))).isEqualTo("Recent change: X (1 h 35 min before)");
        String longTitle = "a".repeat(200);
        assertThat(RecentChangeLineService.line(change(longTitle, 1, false, 5)))
                .isEqualTo("Recent change: " + "a".repeat(120) + "... (5 min before)");
    }

    @Test
    void onlyTheGivenAccountIsRankedAndOnlyAHostIdCountsAsAHost() {
        ranks();
        service.lineFor(7L, HOST, AT);
        verify(ranking).rankForAccount(eq(7L), eq(List.of(HOST)), eq(AT), any(), isNull(), anyInt(), eq(true));
        service.lineFor(7L, "checkout-api", AT);
        verify(ranking).rankForAccount(eq(7L), eq(List.of()), eq(AT), any(), isNull(), anyInt(), eq(true));
        verify(ranking, never()).rankForAccount(eq(8L), any(), any(), any(), any(), anyInt(), eq(true));
    }

    @Test
    void answersAreCachedPerAccountHostAndMinute() {
        ranks(change("Deploy checkout-api v1.42", 0.82, false, 12));
        service.lineFor(7L, HOST, AT);
        service.lineFor(7L, HOST, AT.plusSeconds(30));
        verify(ranking, times(1)).rankForAccount(any(), any(), any(), any(), any(), anyInt(), eq(true));
        service.lineFor(8L, HOST, AT);
        verify(ranking, times(1)).rankForAccount(eq(8L), any(), any(), any(), any(), anyInt(), eq(true));
    }

    @Test
    void aFailedRankingGivesNoLine() {
        when(ranking.rankForAccount(any(), any(), any(), any(), any(), anyInt(), eq(true))).thenThrow(XamPulseException.storeUnavailable());
        assertThat(service.lineFor(7L, HOST, AT)).isEqualTo(Optional.empty());
        assertThat(service.lineFor(null, HOST, AT)).isEmpty();
    }

    @Test
    void aFailureBacksOffTheAccountBrieflyThenTriesAgain() {
        AtomicLong nanos = new AtomicLong();
        Ticker ticker = nanos::get;
        RecentChangeLineService s = new RecentChangeLineService(ranking, 0.6, ticker);
        when(ranking.rankForAccount(eq(7L), any(), any(), any(), any(), anyInt(), eq(true))).thenThrow(XamPulseException.storeUnavailable());
        assertThat(s.lineFor(7L, HOST, AT)).isEmpty();
        assertThat(s.lineFor(7L, "i-0other00000000000", AT.plusSeconds(120))).as("another host of the same account").isEmpty();
        verify(ranking, times(1)).rankForAccount(eq(7L), any(), any(), any(), any(), anyInt(), eq(true));
        ranks(change("Deploy checkout-api v1.42", 0.82, false, 12));
        assertThat(s.lineFor(8L, HOST, AT)).as("other accounts are not held back").isPresent();
        nanos.addAndGet(RecentChangeLineService.FAILURE_BACKOFF.toNanos() + 1);
        assertThat(s.lineFor(7L, HOST, AT.plusSeconds(240))).contains("Recent change: Deploy checkout-api v1.42 (12 min before)");
        verify(ranking, times(2)).rankForAccount(eq(7L), any(), any(), any(), any(), anyInt(), eq(true));
    }
}
