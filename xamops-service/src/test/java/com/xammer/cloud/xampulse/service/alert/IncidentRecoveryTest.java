package com.xammer.cloud.xampulse.service.alert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpIncidentEvent;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/** RECOVERED on a predefined incident when its resource is healthy again; only the account's own unresolved one. */
class IncidentRecoveryTest {
    private final List<XpIncident> stored = new ArrayList<>();
    private final List<XpIncidentEvent> timeline = new ArrayList<>();
    private IncidentService service;
    @BeforeEach
    void setUp() {
        XpIncidentRepository incidents = mock(XpIncidentRepository.class);
        XpIncidentEventRepository events = mock(XpIncidentEventRepository.class);
        when(incidents.findByIdAndCloudAccountIdIn(anyLong(), anyCollection())).thenAnswer(invocation -> {
            Long id = invocation.getArgument(0);
            Collection<Long> accounts = invocation.getArgument(1);
            return stored.stream().filter(i -> i.getId().equals(id) && accounts.contains(i.getCloudAccountId())).findFirst();
        });
        when(events.save(any(XpIncidentEvent.class))).thenAnswer(invocation -> {
            XpIncidentEvent event = invocation.getArgument(0);
            timeline.add(event);
            return event;
        });
        service = new IncidentService(incidents, events, mock(XamPulseAccessGuard.class), new ObjectMapper().findAndRegisterModules());
        stored.add(incident(1L, 7L, "PREDEFINED", "OPEN"));
        stored.add(incident(2L, 8L, "PREDEFINED", "OPEN"));
        stored.add(incident(3L, 7L, "PREDEFINED", "RESOLVED"));
        stored.add(incident(4L, 7L, "RULE", "OPEN"));
        stored.add(incident(5L, 7L, "PREDEFINED", "ACKED"));
    }
    private static XpIncident incident(Long id, Long account, String origin, String state) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(account);
        i.setOrigin(origin);
        i.setState(state);
        return i;
    }
    @Test
    void anOpenPredefinedIncidentOfTheAccountGetsTheEvent() {
        assertTrue(service.recordPredefinedRecovery(7L, 1L, "Port 8080 is listening again."));
        assertEquals(1, timeline.size());
        assertEquals(1L, timeline.get(0).getIncidentId());
        assertEquals("RECOVERED", timeline.get(0).getKind());
        assertEquals("Port 8080 is listening again.", timeline.get(0).getPayloadJson());
        assertEquals("OPEN", stored.get(0).getState(), "the incident stays open for a person");
        assertTrue(service.recordPredefinedRecovery(7L, 5L, "back"), "acknowledged is still unresolved");
    }
    @Test
    void anotherAccountsResolvedOrRuleIncidentGetsNothing() {
        assertFalse(service.recordPredefinedRecovery(7L, 2L, "x"), "account 8's incident id");
        assertFalse(service.recordPredefinedRecovery(7L, 3L, "x"), "resolved");
        assertFalse(service.recordPredefinedRecovery(7L, 4L, "x"), "rule incident");
        assertFalse(service.recordPredefinedRecovery(7L, 99L, "x"), "unknown");
        assertFalse(service.recordPredefinedRecovery(7L, null, "x"));
        assertTrue(timeline.isEmpty());
    }
}
