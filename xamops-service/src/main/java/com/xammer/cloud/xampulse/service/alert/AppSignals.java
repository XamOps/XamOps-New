package com.xammer.cloud.xampulse.service.alert;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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
}
