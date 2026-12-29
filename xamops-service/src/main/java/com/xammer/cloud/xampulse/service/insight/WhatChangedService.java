package com.xammer.cloud.xampulse.service.insight;

import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.dto.XpEvent;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Ranks recent events as likely causes of a problem. Weights: proximity 0.4, magnitude 0.3, co-location 0.2,
 * history 0.1. Returns candidates, not conclusions; the caller labels them "possible cause".
 *
 * <p>{@link #rankChanges} ranks stored deploys and configuration changes (xp_changes) around an incident's first
 * alert with its own weights: proximity 0.35, magnitude 0.25, co-location 0.30, history 0.10. Its reasons describe
 * timing and place only; they never claim a change caused the incident.
 */
@Service("xpWhatChangedService")
public class WhatChangedService {

    public record Ranked(XpEvent event, double score) {}

    /**
     * @param problemAt     when the problem began
     * @param instanceId    affected resource (events whose resource equals it are co-located)
     * @param windowMinutes how far back to look
     * @param relatedBefore how many times this kind of event was previously followed by a problem (0 if unknown)
     */
    public List<Ranked> rank(Instant problemAt, String instanceId, List<XpEvent> events, int windowMinutes, int relatedBefore) {
        Duration window = Duration.ofMinutes(Math.max(1, windowMinutes));
        return events.stream()
                .filter(e -> !e.ts().isAfter(problemAt) && !e.ts().isBefore(problemAt.minus(window)))
                .map(e -> new Ranked(e, score(e, problemAt, instanceId, window, relatedBefore)))
                .sorted(Comparator.comparingDouble(Ranked::score).reversed())
                .limit(5)
                .toList();
    }

    private static double score(XpEvent e, Instant problemAt, String instanceId, Duration window, int relatedBefore) {
        double age = Duration.between(e.ts(), problemAt).toSeconds();
        double proximity = 1.0 - Math.min(1.0, age / Math.max(1, window.toSeconds()));
        double magnitude = switch (e.kind() == null ? "" : e.kind()) {
            case "DEPLOY", "CONFIG" -> 1.0;
            case "EC2_STATE" -> 0.9;
            case "ANOMALY", "ALERT" -> 0.6;
            default -> 0.3;
        };
        double colocation = instanceId != null && instanceId.equals(e.resource()) ? 1.0 : 0.0;
        double history = Math.min(1.0, relatedBefore / 3.0);
        return 0.4 * proximity + 0.3 * magnitude + 0.2 * colocation + 0.1 * history;
    }

    // ------------------------------------------------------------ stored changes around an incident

    /** How long after the first alert a change is still listed (as "after the incident started"). */
    public static final Duration AFTER_FIRST_ALERT = Duration.ofMinutes(5);

    /** Two changes this close together cannot be told apart by timing. */
    public static final Duration OVERLAP = Duration.ofMinutes(10);

    /**
     * One change with each factor of its score (each 0..1) and a plain-language reason.
     *
     * @param scope         where the change sits relative to the incident: HOST, SERVICE, TIER, ACCOUNT, REGION,
     *                      ACCOUNT_REGION or OTHER
     * @param minutesBefore whole minutes from the change to the first alert; negative for a change after it
     */
    public record RankedChange(ChangeEvent change, double score, double proximity, double magnitude, double colocation,
                               double history, String scope, boolean afterIncidentStarted, boolean overlapping,
                               long minutesBefore, String reason) {}

    /** Where a change sits relative to the incident's hosts, and its co-location factor. */
    public record Placement(String scope, double colocation) {
        public static final Placement OTHER = new Placement("OTHER", 0.0);
    }

    /**
     * Ranks stored changes from {@code firstAlertAt - lookback} to {@code firstAlertAt + 5 min}:
     * {@code score = clamp01(0.35 proximity + 0.25 magnitude + 0.30 co-location + 0.10 history)}. Changes outside
     * the window are dropped. Highest score first, ties newest first, at most {@code limit}.
     *
     * @param placement the change's place relative to the incident (null means OTHER)
     * @param history   0..1, how often this kind of change was followed by an incident before (0 when unknown)
     */
    public List<RankedChange> rankChanges(Instant firstAlertAt, Duration lookback, List<ChangeEvent> changes,
                                          Function<ChangeEvent, Placement> placement, ToDoubleFunction<ChangeEvent> history,
                                          int limit) {
        if (firstAlertAt == null || changes == null || changes.isEmpty() || limit <= 0) {
            return List.of();
        }
        Duration lb = lookback == null || lookback.compareTo(Duration.ofMinutes(1)) < 0 ? Duration.ofMinutes(1) : lookback;
        Instant from = firstAlertAt.minus(lb);
        Instant to = firstAlertAt.plus(AFTER_FIRST_ALERT);
        List<ChangeEvent> inWindow = changes.stream()
                .filter(c -> c != null && c.ts() != null && !c.ts().isBefore(from) && !c.ts().isAfter(to))
                .toList();
        List<RankedChange> out = new ArrayList<>();
        for (int i = 0; i < inWindow.size(); i++) {
            ChangeEvent c = inWindow.get(i);
            boolean overlapping = false;
            for (int j = 0; j < inWindow.size() && !overlapping; j++) {
                overlapping = j != i && Duration.between(c.ts(), inWindow.get(j).ts()).abs().compareTo(OVERLAP) <= 0;
            }
            Placement p = placement == null ? null : placement.apply(c);
            if (p == null || p.scope() == null) {
                p = Placement.OTHER;
            }
            double prox = proximity(c.ts(), firstAlertAt, lb);
            double mag = magnitude(c.category(), c.status());
            double col = clamp01(p.colocation());
            double hist = history == null ? 0.0 : clamp01(history.applyAsDouble(c));
            double score = clamp01(0.35 * prox + 0.25 * mag + 0.30 * col + 0.10 * hist);
            boolean after = c.ts().isAfter(firstAlertAt);
            long minutesBefore = Duration.between(c.ts(), firstAlertAt).toMinutes();
            out.add(new RankedChange(c, score, prox, mag, col, hist, p.scope(), after, overlapping, minutesBefore,
                    reason(c.category(), c.status(), p.scope(), after, Math.abs(minutesBefore), overlapping)));
        }
        out.sort(Comparator.comparingDouble(RankedChange::score).reversed()
                .thenComparing((RankedChange r) -> r.change().ts(), Comparator.reverseOrder()));
        return out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
    }

    /** {@code 1 - age/lookback} for a change at or before the first alert, 0 for one after it. */
    static double proximity(Instant ts, Instant firstAlertAt, Duration lookback) {
        if (ts.isAfter(firstAlertAt)) {
            return 0.0;
        }
        double age = Duration.between(ts, firstAlertAt).toMillis();
        return clamp01(1.0 - age / Math.max(1, lookback.toMillis()));
    }

    /**
     * DEPLOY or ROLLED_BACK 1.0; NETWORK, IAM, DATABASE 0.9; CONFIG, FEATURE_FLAG, INFRA 0.8; SCALING 0.6; FAILED adds
     * 0.1 (not capped here: the total score is).
     */
    static double magnitude(String category, String status) {
        double base;
        if ("ROLLED_BACK".equals(status)) {
            base = 1.0;
        } else {
            base = switch (category == null ? "" : category) {
                case "DEPLOY" -> 1.0;
                case "NETWORK", "IAM", "DATABASE" -> 0.9;
                case "CONFIG", "FEATURE_FLAG", "INFRA" -> 0.8;
                default -> 0.6;
            };
        }
        return "FAILED".equals(status) ? base + 0.1 : base;
    }

    /**
     * "Deployed 12 min before the first alert, on the same service", plus " (failed)" for a failed change and
     * "; cannot be told apart from another change within 10 min" when another change is that close. Timing and
     * place only: never a claim that the change caused anything.
     *
     * @param minutes whole minutes between the change and the first alert (either direction)
     */
    public static String reason(String category, String status, String scope, boolean afterIncidentStarted, long minutes,
                                boolean overlapping) {
        StringBuilder r = new StringBuilder(verb(category, status)).append(' ').append(duration(Math.max(0, minutes)));
        r.append(afterIncidentStarted ? " after the incident started" : " before the first alert");
        r.append(switch (scope == null ? "" : scope) {
            case "HOST" -> ", on the same host";
            case "SERVICE" -> ", on the same service";
            case "TIER" -> ", in the same Auto Scaling group";
            case "REGION" -> ", in the same region";
            case "ACCOUNT", "ACCOUNT_REGION" -> ", in this account";
            default -> "";
        });
        if ("FAILED".equals(status)) {
            r.append(" (failed)");
        }
        if (overlapping) {
            r.append("; cannot be told apart from another change within 10 min");
        }
        return r.toString();
    }

    private static String verb(String category, String status) {
        if ("ROLLED_BACK".equals(status)) {
            return "Rolled back";
        }
        return switch (category == null ? "" : category) {
            case "DEPLOY" -> "Deployed";
            case "CONFIG" -> "Configuration changed";
            case "NETWORK" -> "Network changed";
            case "IAM" -> "Permissions changed";
            case "DATABASE" -> "Database changed";
            case "SCALING" -> "Scaling changed";
            case "FEATURE_FLAG" -> "Feature flag changed";
            case "INFRA" -> "Infrastructure changed";
            default -> "Changed";
        };
    }

    private static String duration(long minutes) {
        return minutes < 60 ? minutes + " min" : (minutes / 60) + " h " + (minutes % 60) + " min";
    }

    private static double clamp01(double v) {
        return Double.isNaN(v) ? 0.0 : Math.max(0.0, Math.min(1.0, v));
    }
}
