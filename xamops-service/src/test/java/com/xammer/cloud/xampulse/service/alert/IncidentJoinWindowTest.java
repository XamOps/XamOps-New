package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.event.XpIncidentOpenedEvent;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/** Same-host joins are boxed to 60 minutes of activity, and a resolved incident is never reopened. */
class IncidentJoinWindowTest {
    private final InMemoryIncidents mem = new InMemoryIncidents();
    private final IncidentService service = mem.service;
    private final Instant now = Instant.now();

    private XpIncident cpu(Instant lastActivity) {
        XpIncident i = service.openOrJoinPredefined(7L, "HIGH", "High CPU usage", PredefinedAlertCatalog.CPU_USAGE, "i-1", "i-1",
                "CPU 92% on i-1", lastActivity);
        mem.lastActivity(i.getId(), lastActivity);
        return i;
    }

    @Test
    void aDiskFiringJoinsTheHostsCpuIncidentActive30MinutesAgo() {
        XpIncident first = cpu(now.minus(Duration.ofMinutes(30)));
        XpIncident second = service.openOrJoinPredefined(7L, "HIGH", "Disk storage pressure", PredefinedAlertCatalog.DISK_PRESSURE,
                "i-1|/", "i-1", "Disk 90% on i-1", now);
        assertEquals(first.getId(), second.getId());
        assertTrue(service.summaryOf(first).conditionKeys.contains(PredefinedAlertCatalog.DISK_PRESSURE));
    }

    @Test
    void aDiskFiringAfterTheWindowOpensItsOwnIncident() {
        XpIncident first = cpu(now.minus(Duration.ofMinutes(61)));
        XpIncident second = service.openOrJoinPredefined(7L, "HIGH", "Disk storage pressure", PredefinedAlertCatalog.DISK_PRESSURE,
                "i-1|/", "i-1", "Disk 90% on i-1", now);
        assertNotEquals(first.getId(), second.getId(), "the old CPU incident does not swallow the disk alert");
        assertEquals(java.util.Set.of(PredefinedAlertCatalog.CPU_USAGE), service.summaryOf(mem.byId(first.getId())).conditionKeys);
        assertEquals(1, mem.eventsOf(first.getId()).size());
        verify(mem.publisher).publishEvent(argThat((Object e) -> e instanceof XpIncidentOpenedEvent o && o.incidentId().equals(second.getId())));
    }

    @Test
    void theJoinWindowIsAProperty() {
        service.setSameHostJoinWindow(Duration.ofMinutes(20));
        XpIncident first = cpu(now.minus(Duration.ofMinutes(30)));
        XpIncident second = service.openOrJoinPredefined(7L, "HIGH", "Disk storage pressure", PredefinedAlertCatalog.DISK_PRESSURE,
                "i-1|/", "i-1", "Disk 90% on i-1", now);
        assertNotEquals(first.getId(), second.getId());
    }

    @Test
    void aResolvedPredefinedIncidentIsNeverReopened() {
        XpIncident first = cpu(now.minus(Duration.ofMinutes(5)));
        assertTrue(service.autoResolveRecovered(7L, first.getId(), "Auto-resolved: all alerts recovered and stayed clear for 15 min", now));
        int events = mem.eventsOf(first.getId()).size();
        clearInvocations(mem.publisher);
        XpIncident again = service.openOrJoinPredefined(7L, "HIGH", "High CPU usage", PredefinedAlertCatalog.CPU_USAGE, "i-1", "i-1",
                "CPU 93% on i-1", now);
        assertNotEquals(first.getId(), again.getId());
        assertEquals("RESOLVED", mem.byId(first.getId()).getState());
        assertEquals(events, mem.eventsOf(first.getId()).size(), "the resolved incident gets nothing new");
        verify(mem.publisher).publishEvent(argThat((Object e) -> e instanceof XpIncidentOpenedEvent o && o.incidentId().equals(again.getId())));
    }

    @Test
    void aResolvedRuleIncidentIsNeverReopened() {
        IncidentCorrelator correlator = new IncidentCorrelator();
        XpIncident first = service.openOrJoin(7L, "HIGH", "CPU", 10L, "i-1", "CPU firing on i-1", correlator, now);
        assertTrue(service.autoResolveRecovered(7L, first.getId(), "done", now));
        XpIncident again = service.openOrJoin(7L, "HIGH", "CPU", 10L, "i-1", "CPU firing on i-1", correlator, now);
        assertNotEquals(first.getId(), again.getId());
        assertEquals("RESOLVED", mem.byId(first.getId()).getState());
        assertEquals(2, mem.eventsOf(first.getId()).size(), "OPENED and RESOLVE only");
    }

    @Test
    void aRuleFiringOnTheSameHostAfterTheWindowOpensANewIncident() {
        IncidentCorrelator correlator = new IncidentCorrelator();
        XpIncident first = service.openOrJoin(7L, "HIGH", "CPU", 10L, "i-1", "CPU firing on i-1", correlator, now);
        mem.lastActivity(first.getId(), now.minus(Duration.ofMinutes(61)));
        XpIncident disk = service.openOrJoin(7L, "HIGH", "Disk", 20L, "i-1", "Disk firing on i-1", correlator, now);
        assertNotEquals(first.getId(), disk.getId());
        mem.lastActivity(disk.getId(), now.minus(Duration.ofMinutes(59)));
        XpIncident mem2 = service.openOrJoin(7L, "HIGH", "Memory", 30L, "i-1", "Memory firing on i-1", correlator, now);
        assertEquals(disk.getId(), mem2.getId(), "within 60 min the same host still joins");
    }

    @Test
    void systemResolveCoversOpenAckedAndSnoozedOnlyInItsOwnAccountAndPublishesNothing() {
        for (String state : java.util.List.of("OPEN", "ACKED", "SNOOZED")) {
            XpIncident i = cpu(now);
            i.setState(state);
            clearInvocations(mem.publisher);
            assertFalse(service.autoResolveRecovered(8L, i.getId(), "x", now), "another account's id");
            assertTrue(service.autoResolveRecovered(7L, i.getId(), "Auto-resolved", now));
            assertEquals("RESOLVED", i.getState());
            assertEquals(now, i.getResolvedAt());
            assertEquals(1, mem.eventsOf(i.getId()).stream().filter(e -> "RESOLVE".equals(e.getKind())).count());
            assertFalse(service.autoResolveRecovered(7L, i.getId(), "again", now), "already resolved");
            assertEquals(1, mem.eventsOf(i.getId()).stream().filter(e -> "RESOLVE".equals(e.getKind())).count());
            verifyNoInteractions(mem.publisher);
        }
    }
}
