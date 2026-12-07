package com.xammer.cloud.xampulse.service.alert;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;

/** Pure rolling-window qualification for predefined infrastructure signals. */
@Service("xpPredefinedAlertStateMachine")
public class PredefinedAlertStateMachine {

    static final Duration WINDOW = Duration.ofMinutes(15);
    static final int REQUIRED = 3;

    public record Current(List<Instant> occurrences, Instant lastSignalAt) {
        public Current {
            occurrences = occurrences == null ? List.of() : List.copyOf(occurrences);
        }
    }

    public record Result(List<Instant> occurrences, Instant lastSignalAt, boolean accepted, boolean qualifies) {}

    /**
     * Records a source event once. Scheduler-level signals are minute-normalized; a counter increase can contribute
     * more than one occurrence while its source timestamp still prevents replay on the next scan.
     */
    public Result step(Current current, Instant sourceAt, int occurrenceCount, boolean immediate, Instant now) {
        Instant source = sourceAt.truncatedTo(ChronoUnit.MINUTES);
        if (current.lastSignalAt() != null && !source.isAfter(current.lastSignalAt())) {
            return new Result(current.occurrences(), current.lastSignalAt(), false, false);
        }
        Instant cutoff = now.truncatedTo(ChronoUnit.MINUTES).minus(WINDOW);
        List<Instant> kept = new ArrayList<>();
        for (Instant occurrence : current.occurrences()) {
            if (occurrence != null && !occurrence.isBefore(cutoff)) {
                kept.add(occurrence);
            }
        }
        for (int i = 0; i < Math.max(1, occurrenceCount); i++) {
            kept.add(source);
        }
        kept.sort(Comparator.naturalOrder());
        if (kept.size() > REQUIRED) {
            kept = new ArrayList<>(kept.subList(kept.size() - REQUIRED, kept.size()));
        }
        boolean repeated = kept.size() == REQUIRED && !kept.get(0).isBefore(cutoff);
        return new Result(List.copyOf(kept), source, true, immediate || repeated);
    }
}
