package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpIncidentEvent;
import com.xammer.cloud.xampulse.dto.XpIncidentAction;
import com.xammer.cloud.xampulse.event.XpIncidentStateChangedEvent;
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
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IncidentServiceTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final List<XpIncident> stored = new ArrayList<>();
    private final List<XpIncidentEvent> timeline = new ArrayList<>();
    private final AtomicLong ids = new AtomicLong(10);
    private XpIncidentRepository incidents;
    private XamPulseAccessGuard guard;
    private IncidentService service;
    private ClientUserDetails user;

    @BeforeEach
    void setUp() {
        incidents = mock(XpIncidentRepository.class);
        XpIncidentEventRepository events = mock(XpIncidentEventRepository.class);
        guard = mock(XamPulseAccessGuard.class);
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        when(guard.accessibleAccounts(any())).thenReturn(List.of(account));
        when(guard.requireAll(any(), anyList())).thenAnswer(invocation -> invocation.getArgument(1));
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
    void listSlicesRequestedAccountsAtTenAndUsesStableNewestFirstOrdering() {
        List<XpIncident> ordered = new ArrayList<>();
        for (long id = 43; id >= 1; id--) {
            ordered.add(listedIncident(id, 7L, "OPEN", Instant.parse("2026-12-07T10:00:00Z")));
        }
        when(incidents.findByCloudAccountIdIn(eq(List.of(7L)), any(Pageable.class))).thenAnswer(invocation -> {
            Pageable pageable = invocation.getArgument(1);
            int start = (int) pageable.getOffset();
            int end = Math.min(ordered.size(), start + pageable.getPageSize());
            return new PageImpl<>(ordered.subList(start, end), pageable, ordered.size());
        });

        var first = service.list(user, List.of(7L), null, null, null, -4, 1_000);
        var last = service.list(user, List.of(7L), null, null, null, 4, 10);

        verify(guard, times(2)).requireAll(user, List.of(7L));
        ArgumentCaptor<Pageable> pages = ArgumentCaptor.forClass(Pageable.class);
        verify(incidents, times(2)).findByCloudAccountIdIn(eq(List.of(7L)), pages.capture());
        Pageable firstRequest = pages.getAllValues().get(0);
        assertEquals(0, firstRequest.getPageNumber());
        assertEquals(10, firstRequest.getPageSize());
        assertEquals(List.of("openedAt", "id"), firstRequest.getSort().stream().map(order -> order.getProperty()).toList());
        assertTrue(firstRequest.getSort().stream().allMatch(order -> order.isDescending()));
        assertEquals(0, first.page());
        assertEquals(10, first.size());
        assertEquals(43, first.total());
        assertEquals(List.of(43L, 42L, 41L, 40L, 39L, 38L, 37L, 36L, 35L, 34L),
                first.items().stream().map(com.xammer.cloud.xampulse.dto.XpIncident::id).toList());
        assertEquals(4, last.page());
        assertEquals(10, last.size());
        assertEquals(43, last.total());
        assertEquals(List.of(3L, 2L, 1L),
                last.items().stream().map(com.xammer.cloud.xampulse.dto.XpIncident::id).toList());
    }

    @Test
    void listCombinesNormalisedStateAccountScopeAndTimeRange() {
        Instant from = Instant.parse("2026-12-07T09:00:00Z");
        Instant to = Instant.parse("2026-12-07T10:00:00Z");
        XpIncident incident = listedIncident(12L, 7L, "OPEN", from.plusSeconds(60));
        when(incidents.findByCloudAccountIdInAndStateInAndOpenedAtGreaterThanEqualAndOpenedAtLessThan(
                eq(List.of(7L)), eq(List.of("OPEN")), eq(from), eq(to), any(Pageable.class)))
                .thenAnswer(invocation -> new PageImpl<>(List.of(incident), invocation.getArgument(4), 41));

        var result = service.list(user, List.of(7L), "open", from, to, 2, 10);

        assertEquals(2, result.page());
        assertEquals(10, result.size());
        assertEquals(41, result.total());
        verify(incidents).findByCloudAccountIdInAndStateInAndOpenedAtGreaterThanEqualAndOpenedAtLessThan(
                eq(List.of(7L)), eq(List.of("OPEN")), eq(from), eq(to), any(Pageable.class));
    }

    @Test
    void listAcceptsACommaSeparatedStateList() {
        XpIncident incident = listedIncident(12L, 7L, "ACKED", Instant.parse("2026-12-07T09:01:00Z"));
        when(incidents.findByCloudAccountIdInAndStateIn(
                eq(List.of(7L)), eq(List.of("OPEN", "ACKED", "SNOOZED")), any(Pageable.class)))
                .thenAnswer(invocation -> new PageImpl<>(List.of(incident), invocation.getArgument(2), 1));

        var result = service.list(user, List.of(7L), "open, acked,snoozed,open", null, null, 0, 10);

        assertEquals(1, result.total());
        verify(incidents).findByCloudAccountIdInAndStateIn(
                eq(List.of(7L)), eq(List.of("OPEN", "ACKED", "SNOOZED")), any(Pageable.class));
    }

    @Test
    void listRejectsAnUnknownStateInTheList() {
        assertThrows(XamPulseException.class, () -> service.list(user, List.of(7L), "open,bogus", null, null, 0, 10));
        verifyNoInteractions(incidents);
    }

    @Test
    void listRejectsIncompleteOrReversedTimeBounds() {
        Instant from = Instant.parse("2026-12-07T09:00:00Z");
        Instant to = Instant.parse("2026-12-07T10:00:00Z");

        assertThrows(XamPulseException.class, () -> service.list(user, List.of(7L), null, from, null, 0, 10));
        assertThrows(XamPulseException.class, () -> service.list(user, List.of(7L), null, to, from, 0, 10));
        verifyNoInteractions(incidents);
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

    @Test
    void ackAndResolvePublishAStateChangeForTheIncidentsAccount() {
        List<Object> published = new ArrayList<>();
        service.setEventPublisher(published::add);
        Instant now = Instant.parse("2026-02-01T10:00:00Z");
        XpIncident incident = service.openOrJoin(7L, "HIGH", "High CPU", 5L, "i-1", "cpu high", new IncidentCorrelator(), now);
        published.clear();

        service.act(user, incident.getId(), "ack", null);
        service.act(user, incident.getId(), "resolve", null);

        assertEquals(List.of(
                new XpIncidentStateChangedEvent(7L, incident.getId(), "ACKED", "alice"),
                new XpIncidentStateChangedEvent(7L, incident.getId(), "INCIDENT_RESOLVED", "alice")), published);
    }

    @Test
    void unackSnoozeCommentAndAutoResolvePublishNoStateChange() {
        List<Object> published = new ArrayList<>();
        service.setEventPublisher(published::add);
        Instant now = Instant.now();
        XpIncident incident = service.openOrJoin(7L, "HIGH", "High CPU", 5L, "i-1", "cpu high", new IncidentCorrelator(), now);
        incident.setState("ACKED");
        incident.setAckBy("alice");
        service.act(user, incident.getId(), "unack", null);
        service.act(user, incident.getId(), "snooze", new XpIncidentAction(null, now.plusSeconds(3600)));
        service.act(user, incident.getId(), "comment", new XpIncidentAction("looking", null));
        when(incidents.findByIdAndCloudAccountId(incident.getId(), 7L)).thenReturn(Optional.of(incident));
        assertTrue(service.autoResolveRecovered(7L, incident.getId(), "recovered", now));

        assertTrue(published.stream().noneMatch(e -> e instanceof XpIncidentStateChangedEvent), published.toString());
    }

    private XpIncident listedIncident(Long id, Long accountId, String state, Instant openedAt) {
        XpIncident incident = new XpIncident();
        incident.setId(id);
        incident.setCloudAccountId(accountId);
        incident.setOrigin("RULE");
        incident.setTitle("Incident " + id);
        incident.setSeverity("HIGH");
        incident.setState(state);
        incident.setOpenedAt(openedAt);
        incident.setSummaryJson("{}");
        return incident;
    }

    private List<XpIncident> byOrigin(Long accountId, String origin, Collection<String> states) {
        return stored.stream().filter(i -> i.getCloudAccountId().equals(accountId) && origin.equals(i.getOrigin())
                && states.contains(i.getState())).toList();
    }
}
