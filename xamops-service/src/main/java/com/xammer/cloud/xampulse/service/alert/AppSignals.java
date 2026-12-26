package com.xammer.cloud.xampulse.service.alert;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
/** What the application-alert detectors (HostAppSignals and the like) hand to PredefinedAlertEvaluator. */
final class AppSignals {
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);
    private AppSignals() {}
    /**
     * One resource breaching one application alert. sourceAt: when it started (the state machine drops a repeat of the
     * same time); immediate: open the incident at once (the detector already waited) or after 3 sightings in 15 minutes.
     */
    record Hit(String key, String resourceKey, String instanceId, String text, Instant sourceAt, boolean immediate) {}
    /**
     * One detector's reading. healthy: {@link #healthKey} of each resource judged fine now, with the text recorded on
     * its incident; judged: the alert keys that were read (a key that failed to read is never treated as healthy).
     */
    record Reading(List<Hit> hits, Map<String, String> healthy, Set<String> judged) {
        Reading {
            hits = List.copyOf(hits);
            healthy = Map.copyOf(healthy);
            judged = Set.copyOf(judged);
        }
    }
    static String healthKey(String key, String resourceKey) {
        return key + "\u0000" + resourceKey;
    }
    /** "10:42 UTC". */
    static String hhmm(Instant t) {
        return HHMM.format(t) + " UTC";
    }
    /** A breach not hit again for this long, or judged healthy, starts over: the state machine's 15 minutes. */
    static final Duration SEEN_FOR = Duration.ofMinutes(15);
    /** When one resource was first and last hit in a row, for {@link #firstSeen}. */
    static final class Seen {
        final Instant first;
        Instant last;
        Seen(Instant first) {
            this.first = first;
            this.last = first;
        }
    }
    /**
     * The reading with " First seen at HH:mm UTC." added to each hit: the first minute that alert was hit for that
     * resource, kept in {@code seen} (one map per account) until the resource is judged healthy or not hit for 15 minutes.
     */
    static Reading firstSeen(Map<String, Seen> seen, Reading reading, Instant now) {
        seen.keySet().removeAll(reading.healthy().keySet());
        seen.values().removeIf(v -> v.last.isBefore(now.minus(SEEN_FOR)));
        List<Hit> hits = new ArrayList<>();
        for (Hit h : reading.hits()) {
            Seen v = seen.computeIfAbsent(healthKey(h.key(), h.resourceKey()), k -> new Seen(now));
            v.last = now;
            hits.add(new Hit(h.key(), h.resourceKey(), h.instanceId(), h.text() + " First seen at " + hhmm(v.first) + ".", h.sourceAt(), h.immediate()));
        }
        return new Reading(hits, reading.healthy(), reading.judged());
    }
}
