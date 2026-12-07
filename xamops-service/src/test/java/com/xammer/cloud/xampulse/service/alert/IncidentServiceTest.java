package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpIncidentEvent;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IncidentServiceTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final List<XpIncident> stored = new ArrayList<>();
    private final List<XpIncidentEvent> timeline = new ArrayList<>();
    private final AtomicLong ids = new AtomicLong(10);
    private XpIncidentRepository incidents;
    private IncidentService service;
    private ClientUserDetails user;

    @BeforeEach
    void setUp() {
        incidents = mock(XpIncidentRepository.class);
        XpIncidentEventRepository events = mock(XpIncidentEventRepository.class);
        XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        when(guard.accessibleAwsAccounts(any())).thenReturn(List.of(account));
        user = new ClientUserDetails("alice", "x", List.of(), 1L, 2L, "tenant");

        when(incidents.save(any(XpIncident.class))).thenAnswer(invocation -> {
            XpIncident incident = invocation.getArgument(0);
            if (incident.getId() == null) {
                incident.setId(ids.incrementAndGet());
            }
            if (!stored.contains(incident)) {
                stored.add(incident);
            }
            return incident;
        });
        when(incidents.findByCloudAccountIdAndOriginAndStateIn(anyLong(), anyString(), anyCollection()))
                .thenAnswer(invocation -> byOrigin(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
        when(incidents.findByIdAndCloudAccountIdIn(anyLong(), anyCollection())).thenAnswer(invocation -> {
            Long id = invocation.getArgument(0);
            Collection<Long> accounts = invocation.getArgument(1);
            return stored.stream().filter(i -> i.getId().equals(id) && accounts.contains(i.getCloudAccountId())).findFirst();
        });
        when(incidents.claimPredefinedEmail(anyLong(), anyLong(), any())).thenAnswer(invocation -> {
            Long accountId = invocation.getArgument(0);
            Long id = invocation.getArgument(1);
            Instant sentAt = invocation.getArgument(2);
            Optional<XpIncident> found = stored.stream().filter(i -> i.getId().equals(id)
                    && i.getCloudAccountId().equals(accountId) && "PREDEFINED".equals(i.getOrigin())
                    && "OPEN".equals(i.getState()) && i.getPredefinedEmailSentAt() == null).findFirst();
            found.ifPresent(i -> i.setPredefinedEmailSentAt(sentAt));
            return found.isPresent() ? 1 : 0;
        });
        when(events.save(any(XpIncidentEvent.class))).thenAnswer(invocation -> {
            XpIncidentEvent event = invocation.getArgument(0);
            event.setId((long) timeline.size() + 1);
            timeline.add(event);
            return event;
        });
        when(events.findByIncidentIdOrderByTsAsc(anyLong())).thenAnswer(invocation -> timeline.stream()
                .filter(e -> e.getIncidentId().equals(invocation.getArgument(0))).toList());
        service = new IncidentService(incidents, events, guard, mapper);
    }

    @Test
    void predefinedConditionsJoinOnlyTheSamePredefinedInstanceAndExposeNoRuleIds() throws Exception {
        Instant now = Instant.parse("2026-02-01T10:00:00Z");
        XpIncident predefined = service.openOrJoinPredefined(7L, "HIGH", "High CPU usage", "cpu_usage",
                "i-1", "i-1", "CPU is high", now);
        XpIncident custom = service.openOrJoin(7L, "HIGH", "Application errors", 99L, "i-1",
                "custom error rule", new IncidentCorrelator(), now.plusSeconds(1));
        XpIncident joined = service.openOrJoinPredefined(7L, "CRITICAL", "Host unreachable", "host_unreachable",
                "i-1", "i-1", "host stopped reporting", now.plusSeconds(2));

        assertEquals(predefined.getId(), joined.getId());
        assertNotEquals(custom.getId(), joined.getId(), "predefined infrastructure never absorbs a custom/application incident");
        assertEquals("PREDEFINED", joined.getOrigin());
        assertEquals("RULE", custom.getOrigin());
        assertEquals("CRITICAL", joined.getSeverity());
        JsonNode summary = mapper.readTree(joined.getSummaryJson());
        assertEquals(0, summary.path("ruleIds").size(), "the unchanged incident DTO identifies predefined incidents by empty ruleIds");
        assertTrue(summary.path("conditionKeys").toString().contains("cpu_usage"));
        assertTrue(summary.path("conditionKeys").toString().contains("host_unreachable"));
        assertEquals(2, stored.size());
    }

    @Test
    void predefinedEmailClaimIsAtomicAndOnlyAllowsAnOpenPredefinedIncident() {
        Instant now = Instant.parse("2026-02-01T10:00:00Z");
        XpIncident incident = service.openOrJoinPredefined(7L, "HIGH", "High CPU", "cpu_usage",
                "i-1", "i-1", "CPU high", now);

        assertTrue(service.claimPredefinedEmail(7L, incident.getId(), now));
        assertFalse(service.claimPredefinedEmail(7L, incident.getId(), now.plusSeconds(60)), "one claim per OPEN phase");
        incident.setState("ACKED");
        incident.setPredefinedEmailSentAt(null);
        assertFalse(service.claimPredefinedEmail(7L, incident.getId(), now.plusSeconds(120)), "acknowledgement suppresses a later claim");
    }

    @Test
    void unacknowledgeOnlyReopensAckedIncidentAndDoesNotDispatch() {
        Instant now = Instant.parse("2026-02-01T10:00:00Z");
        XpIncident incident = service.openOrJoinPredefined(7L, "HIGH", "High CPU", "cpu_usage",
                "i-1", "i-1", "CPU high", now);
        incident.setState("ACKED");
        incident.setAckBy("alice");
        incident.setPredefinedEmailSentAt(now);
        int before = timeline.size();

        var dto = service.act(user, incident.getId(), "unack", null);

        assertEquals("OPEN", dto.state());
        assertNull(dto.ackBy());
        assertNull(incident.getPredefinedEmailSentAt(), "the next qualifying trigger may claim a new OPEN phase");
        assertEquals(before + 1, timeline.size());
        assertEquals("UNACK", timeline.get(timeline.size() - 1).getKind());
        assertThrows(XamPulseException.class, () -> service.act(user, incident.getId(), "unack", null),
                "unack itself is only a state transition and cannot be replayed");
    }

    private List<XpIncident> byOrigin(Long accountId, String origin, Collection<String> states) {
        return stored.stream().filter(i -> i.getCloudAccountId().equals(accountId) && origin.equals(i.getOrigin())
                && states.contains(i.getState())).toList();
    }
}
