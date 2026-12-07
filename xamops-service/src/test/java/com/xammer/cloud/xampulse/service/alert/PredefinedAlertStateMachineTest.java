package com.xammer.cloud.xampulse.service.alert;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PredefinedAlertStateMachineTest {

    private final PredefinedAlertStateMachine machine = new PredefinedAlertStateMachine();
    private final Instant now = Instant.parse("2026-02-01T10:30:00Z");

    @Test
    void thirdDistinctOccurrenceInsideRollingFifteenMinutesQualifies() {
        var current = new PredefinedAlertStateMachine.Current(List.of(), null);
        var first = machine.step(current, now.minusSeconds(14 * 60), 1, false, now.minusSeconds(14 * 60));
        assertFalse(first.qualifies());
        var second = machine.step(new PredefinedAlertStateMachine.Current(first.occurrences(), first.lastSignalAt()),
                now.minusSeconds(7 * 60), 1, false, now.minusSeconds(7 * 60));
        assertFalse(second.qualifies());
        var third = machine.step(new PredefinedAlertStateMachine.Current(second.occurrences(), second.lastSignalAt()),
                now, 1, false, now);
        assertTrue(third.qualifies());
        assertEquals(3, third.occurrences().size());
    }

    @Test
    void inclusiveBoundaryAtExactlyFifteenMinutesQualifies() {
        var result = machine.step(new PredefinedAlertStateMachine.Current(
                        List.of(now.minusSeconds(15 * 60), now.minusSeconds(5 * 60)), now.minusSeconds(5 * 60)),
                now, 1, false, now);
        assertTrue(result.qualifies());
        assertEquals(now.minusSeconds(15 * 60), result.occurrences().get(0));
    }

    @Test
    void agedOutOccurrenceDoesNotQualifyAndDuplicateSourceIsRejected() {
        var result = machine.step(new PredefinedAlertStateMachine.Current(
                        List.of(now.minusSeconds(16 * 60), now.minusSeconds(5 * 60)), now.minusSeconds(5 * 60)),
                now, 1, false, now);
        assertFalse(result.qualifies());
        assertEquals(2, result.occurrences().size(), "the occurrence outside the rolling window was discarded");

        var duplicate = machine.step(new PredefinedAlertStateMachine.Current(result.occurrences(), result.lastSignalAt()),
                now.plusSeconds(20), 1, false, now.plusSeconds(20));
        assertFalse(duplicate.accepted(), "scheduler-level readings in the same minute count once");
        assertFalse(duplicate.qualifies());
    }

    @Test
    void immediateCriticalBypassesCountAndRestartIncrementKeepsItsActualCount() {
        var immediate = machine.step(new PredefinedAlertStateMachine.Current(List.of(), null), now, 1, true, now);
        assertTrue(immediate.qualifies());
        var restarts = machine.step(new PredefinedAlertStateMachine.Current(List.of(), null), now, 3, false, now);
        assertTrue(restarts.qualifies(), "a persisted +3 restart counter is three restart occurrences");
        assertEquals(3, restarts.occurrences().size());
    }
}
