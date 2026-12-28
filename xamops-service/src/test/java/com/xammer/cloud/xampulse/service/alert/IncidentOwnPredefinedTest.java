package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.event.XpIncidentOpenedEvent;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
/** A crypto-mining hit joins only its own open incident on the same host; anything else opens a new one. */
class IncidentOwnPredefinedTest {
    private final Instant now = Instant.parse("2026-02-01T10:00:00Z");
    private final InMemoryIncidents mem = new InMemoryIncidents();
    private XpIncident crypto(Long account, String text) {
        return mem.service.openOrJoinOwnPredefined(account, "CRITICAL", "Possible crypto mining on i-1", "crypto_mining", "i-1|mining", "i-1",
                text, now);
    }
    @Test
    void anOpenHostIncidentOfAnotherAlertIsNotJoined() {
        XpIncident cpu = mem.service.openOrJoinPredefined(7L, "HIGH", "High CPU usage", "cpu_usage", "i-1", "i-1", "High CPU usage on i-1", now);
        reset(mem.publisher);
        XpIncident mining = crypto(7L, "Possible crypto mining on i-1: process xmrig");
        assertNotEquals(cpu.getId(), mining.getId());
        assertEquals("Possible crypto mining on i-1", mining.getTitle());
        assertEquals("CRITICAL", mining.getSeverity());
        assertEquals("OPEN", mining.getState());
        assertEquals("PREDEFINED", mining.getOrigin());
        assertEquals("OPENED", mem.eventsOf(mining.getId()).get(0).getKind());
        assertEquals(1, mem.eventsOf(cpu.getId()).size(), "the CPU incident gained nothing");
        assertEquals("HIGH", mem.byId(cpu.getId()).getSeverity());
        verify(mem.publisher, times(1)).publishEvent(any(XpIncidentOpenedEvent.class));
    }
    @Test
    void aSecondHitJoinsTheOpenCryptoIncident() {
        XpIncident first = crypto(7L, "first");
        XpIncident second = crypto(7L, "again");
        assertEquals(first.getId(), second.getId());
        assertEquals(1, mem.stored.size());
        assertEquals(java.util.List.of("OPENED", "FIRING"), mem.eventsOf(first.getId()).stream().map(e -> e.getKind()).toList());
        assertEquals("again", mem.eventsOf(first.getId()).get(1).getPayloadJson());
        verify(mem.publisher, times(1)).publishEvent(any(XpIncidentOpenedEvent.class));
    }
    @Test
    void aResolvedCryptoIncidentIsNotJoined() {
        XpIncident first = crypto(7L, "first");
        first.setState("RESOLVED");
        XpIncident second = crypto(7L, "back");
        assertNotEquals(first.getId(), second.getId());
        assertEquals("OPEN", second.getState());
        verify(mem.publisher, times(2)).publishEvent(any(XpIncidentOpenedEvent.class));
    }
    @Test
    void anotherAccountsOpenCryptoIncidentIsNeverJoined() {
        XpIncident eight = crypto(8L, "account 8");
        XpIncident seven = crypto(7L, "account 7");
        assertNotEquals(eight.getId(), seven.getId());
        assertEquals(7L, seven.getCloudAccountId());
        assertEquals(1, mem.eventsOf(eight.getId()).size());
    }
}
