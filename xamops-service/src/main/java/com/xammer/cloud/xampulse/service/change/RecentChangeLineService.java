package com.xammer.cloud.xampulse.service.change;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.xammer.cloud.xampulse.service.alert.RecentChangeLookup;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The chat alert's "Recent change" line: the account's highest ranked change at or before the first alert, only when
 * its score reaches {@code xampulse.changes.chat-min-score}. The line carries the change title and how long before
 * the alert it happened; never the actor, url or detail. Answers are cached for 60 s per account, host and minute. A
 * failed ranking gives no line, and for {@link #FAILURE_BACKOFF} the account's other alerts skip the lookup and get no
 * line either, so a slow store does not hold back every alert by its query timeout.
 */
@Service("xpRecentChangeLineService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class RecentChangeLineService implements RecentChangeLookup {

    private static final Logger log = LoggerFactory.getLogger(RecentChangeLineService.class);

    static final int MAX_TITLE = 120;
    private static final int CANDIDATES = 5;
    static final Duration FAILURE_BACKOFF = Duration.ofSeconds(30);

    private final ChangeRankingService ranking;
    private final double minScore;
    private final Cache<String, Optional<String>> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60)).maximumSize(10_000).build();
    /** Accounts whose last lookup failed, for {@link #FAILURE_BACKOFF}. */
    private final Cache<Long, Boolean> failed;

    @Autowired
    public RecentChangeLineService(ChangeRankingService ranking, @Value("${xampulse.changes.chat-min-score:0.6}") double minScore) {
        this(ranking, minScore, Ticker.systemTicker());
    }

    RecentChangeLineService(ChangeRankingService ranking, double minScore, Ticker ticker) {
        this.ranking = ranking;
        this.minScore = minScore;
        this.failed = Caffeine.newBuilder().expireAfterWrite(FAILURE_BACKOFF).maximumSize(10_000).ticker(ticker).build();
    }

    @Override
    public Optional<String> lineFor(Long accountId, String instanceId, Instant firstAlertAt) {
        if (accountId == null || firstAlertAt == null) {
            return Optional.empty();
        }
        String key = accountId + "|" + instanceId + "|" + firstAlertAt.getEpochSecond() / 60;
        Optional<String> cached = cache.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        if (failed.getIfPresent(accountId) != null) {
            return Optional.empty();
        }
        try {
            List<String> hosts = instanceId != null && Notification.isInstanceId(instanceId) ? List.of(instanceId) : List.of();
            List<RankedChange> ranked = ranking.rankForAccount(accountId, hosts, firstAlertAt, Instant.now(), null, CANDIDATES, true).changes();
            Optional<String> line = ranked.stream()
                    .filter(r -> !r.afterIncidentStarted() && r.score() >= minScore)
                    .findFirst()
                    .map(RecentChangeLineService::line);
            cache.put(key, line);
            return line;
        } catch (Exception e) {
            // A failed lookup only means no line. The account backs off briefly; after that the next alert tries again.
            failed.put(accountId, Boolean.TRUE);
            log.warn("XamPulse recent change lookup failed reason={}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    static String line(RankedChange r) {
        return "Recent change: " + clip(r.change().title()) + " (" + when(r.minutesBefore()) + ")";
    }

    private static String when(long minutes) {
        if (minutes < 1) {
            return "just before";
        }
        return (minutes < 60 ? minutes + " min" : (minutes / 60) + " h " + (minutes % 60) + " min") + " before";
    }

    private static String clip(String s) {
        String t = s == null ? "" : s.strip();
        return t.length() <= MAX_TITLE ? t : t.substring(0, MAX_TITLE) + "...";
    }
}
