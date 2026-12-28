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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The CONTEXT event: only on the account's own incident that has the host, once per host, nothing else touched. */
class IncidentContextEventTest {
    private final List<XpIncidentEvent> timeline = new ArrayList<>();
    private XpIncidentRepository incidents;
    private IncidentService service;
    private XpIncident incident;

    @BeforeEach
    void setUp() {
        incidents = mock(XpIncidentRepository.class);
        XpIncidentEventRepository events = mock(XpIncidentEventRepository.class);
        service = new IncidentService(incidents, events, mock(XamPulseAccessGuard.class), new ObjectMapper());
        incident = new XpIncident();
        incident.setId(42L);
        incident.setCloudAccountId(7L);
        incident.setState("OPEN");
        incident.setSeverity("CRITICAL");
        incident.setSummaryJson("{\"instanceIds\":[\"i-0123456789abcdef0\"]}");
        when(incidents.findByIdAndCloudAccountIdIn(anyLong(), anyCollection())).thenAnswer(i -> {
            Collection<Long> accounts = i.getArgument(1);
            return 42L == (Long) i.getArgument(0) && accounts.contains(7L) ? Optional.of(incident) : Optional.empty();
        });
        when(events.findByIncidentIdOrderByTsAsc(42L)).thenAnswer(i -> List.copyOf(timeline));
        when(events.save(any(XpIncidentEvent.class))).thenAnswer(i -> {
            timeline.add(i.getArgument(0));
            return i.getArgument(0);
        });
    }

    @Test
    void addsOneContextEventPerHostAndChangesNothingElse() {
        assertTrue(service.recordContext(7L, 42L, "i-0123456789abcdef0", "EC2 status for i-0123456789abcdef0: stopped."));
        assertFalse(service.recordContext(7L, 42L, "i-0123456789abcdef0", "EC2 status for i-0123456789abcdef0: stopped."));
        assertEquals(1, timeline.size());
        assertEquals("CONTEXT", timeline.get(0).getKind());
        assertEquals("EC2 status for i-0123456789abcdef0: stopped.", timeline.get(0).getPayloadJson());
        assertEquals("OPEN", incident.getState());
        assertEquals("CRITICAL", incident.getSeverity());
        verify(incidents, never()).save(any());
    }

    @Test
    void neverOnAnotherAccountsIncidentOrForAHostItDoesNotHave() {
        assertFalse(service.recordContext(8L, 42L, "i-0123456789abcdef0", "EC2 status for i-0123456789abcdef0: stopped."));
        assertFalse(service.recordContext(7L, 42L, "i-0fedcba9876543210", "EC2 status for i-0fedcba9876543210: stopped."));
        assertTrue(timeline.isEmpty());
    }
}
