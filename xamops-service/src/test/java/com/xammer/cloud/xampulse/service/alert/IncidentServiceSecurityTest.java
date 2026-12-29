package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.event.XpIncidentOpenedEvent;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IncidentServiceSecurityTest {

    private InMemoryIncidents mem;
    private IncidentService service;
    private final Instant now = Instant.now();

    @BeforeEach
    void setUp() {
        mem = new InMemoryIncidents();
        service = mem.service;
    }

    private IncidentService.SecurityJoin finding(Long account, String severity, Long rowId, String host, String resource,
                                                 String principal) {
        return service.openOrJoinSecurity(account, severity, "Finding " + rowId, rowId, host, resource, principal,
                "GuardDuty " + severity + ": Finding " + rowId, now);
    }

    @Test
    void opensWithSecurityOriginClippedTitleAndPublishesOpened() {
        String longTitle = "x".repeat(400);
        IncidentService.SecurityJoin join = service.openOrJoinSecurity(7L, "HIGH", longTitle, 501L, "i-1",
                "arn:aws:ec2:us-east-1:1:instance/i-1", "deploy-bot", "GuardDuty HIGH: x", now);
        XpIncident i = join.incident();
        assertEquals(IncidentService.SecurityJoin.OPENED, join.outcome());
        assertEquals("SECURITY", i.getOrigin());
        assertEquals("OPEN", i.getState());
        assertEquals("HIGH", i.getSeverity());
        assertEquals(300, i.getTitle().length());
        assertTrue(i.getTitle().startsWith("Security: x"));
        IncidentService.Summary s = service.summaryOf(i);
        assertEquals(Set.of(501L), s.findingIds);
        assertEquals(Set.of("deploy-bot"), s.principals);
        assertEquals(Set.of("i-1"), s.instanceIds);
        assertEquals(Set.of("arn:aws:ec2:us-east-1:1:instance/i-1"), s.resourceKeys);
        assertEquals(List.of("OPENED"), mem.eventsOf(i.getId()).stream().map(e -> e.getKind()).toList());
        verify(mem.publisher).publishEvent(new XpIncidentOpenedEvent(7L, i.getId()));
        assertEquals("SECURITY", service.unresolvedFor(7L).get(0).origin());
    }

    @Test
    void aSecondFindingOnTheSameHostJoins() {
        XpIncident first = finding(7L, "HIGH", 501L, "i-1", "i-1", null).incident();
        IncidentService.SecurityJoin second = finding(7L, "CRITICAL", 502L, "i-1", "arn:aws:s3:::other", "eve");
        assertEquals(IncidentService.SecurityJoin.JOINED, second.outcome());
        assertEquals(first.getId(), second.incident().getId());
        assertEquals("CRITICAL", second.incident().getSeverity());
        IncidentService.Summary s = service.summaryOf(second.incident());
        assertEquals(Set.of(501L, 502L), s.findingIds);
        assertEquals(Set.of("eve"), s.principals);
        assertEquals(List.of("OPENED", "FIRING"), mem.eventsOf(first.getId()).stream().map(e -> e.getKind()).toList());
        verify(mem.publisher, times(1)).publishEvent(any(XpIncidentOpenedEvent.class));
    }

    @Test
    void samePrincipalJoins() {
        XpIncident first = finding(7L, "HIGH", 501L, null, "arn:aws:iam::1:user/a", "deploy-bot").incident();
        IncidentService.SecurityJoin second = finding(7L, "HIGH", 502L, "i-9", "arn:aws:s3:::b", "deploy-bot");
        assertEquals(IncidentService.SecurityJoin.JOINED, second.outcome());
        assertEquals(first.getId(), second.incident().getId());
    }

    @Test
    void sameResourceArnJoins() {
        XpIncident first = finding(7L, "HIGH", 501L, null, "arn:aws:s3:::b", null).incident();
        IncidentService.SecurityJoin second = finding(7L, "MEDIUM", 502L, null, "arn:aws:s3:::b", "x");
        assertEquals(IncidentService.SecurityJoin.JOINED, second.outcome());
        assertEquals(first.getId(), second.incident().getId());
        assertEquals("HIGH", second.incident().getSeverity(), "severity never drops");
    }

    @Test
    void anUnrelatedFindingOpensItsOwnIncident() {
        XpIncident first = finding(7L, "HIGH", 501L, "i-1", "i-1", "a").incident();
        IncidentService.SecurityJoin second = finding(7L, "HIGH", 502L, "i-2", "i-2", "b");
        assertEquals(IncidentService.SecurityJoin.OPENED, second.outcome());
        assertNotEquals(first.getId(), second.incident().getId());
    }

    @Test
    void anIncidentIdleOver60MinutesIsNotJoined() {
        XpIncident first = finding(7L, "HIGH", 501L, "i-1", "i-1", null).incident();
        mem.lastActivity(first.getId(), now.minus(Duration.ofMinutes(61)));
        IncidentService.SecurityJoin second = finding(7L, "HIGH", 502L, "i-1", "i-1", null);
        assertEquals(IncidentService.SecurityJoin.OPENED, second.outcome());
        assertNotEquals(first.getId(), second.incident().getId());
    }

    @Test
    void aFindingAlreadyLinkedReturnsAlreadyLinkedEvenOutsideTheWindow() {
        XpIncident first = finding(7L, "HIGH", 501L, "i-1", "i-1", null).incident();
        mem.lastActivity(first.getId(), now.minus(Duration.ofDays(2)));
        IncidentService.SecurityJoin again = finding(7L, "CRITICAL", 501L, "i-1", "i-1", null);
        assertEquals(IncidentService.SecurityJoin.ALREADY_LINKED, again.outcome());
        assertEquals(first.getId(), again.incident().getId());
        assertEquals(1, mem.eventsOf(first.getId()).size(), "a replay adds nothing");
        assertEquals("HIGH", first.getSeverity());
        assertEquals(1, mem.stored.size());
    }

    @Test
    void aFindingOfAnotherAccountNeverJoins() {
        XpIncident mine = finding(7L, "HIGH", 501L, "i-1", "i-1", "a").incident();
        IncidentService.SecurityJoin theirs = finding(8L, "HIGH", 501L, "i-1", "i-1", "a");
        assertEquals(IncidentService.SecurityJoin.OPENED, theirs.outcome());
        assertNotEquals(mine.getId(), theirs.incident().getId());
        assertEquals(8L, theirs.incident().getCloudAccountId());
        assertEquals(Set.of(501L), service.summaryOf(mine).findingIds);
    }

    @Test
    void securityIncidentsNeverJoinRuleOrPredefinedOnes() {
        XpIncident predefined = service.openOrJoinPredefined(7L, "HIGH", "CPU", "cpu_usage", "i-1", "i-1", "t", now);
        IncidentService.SecurityJoin sec = finding(7L, "HIGH", 501L, "i-1", "i-1", null);
        assertEquals(IncidentService.SecurityJoin.OPENED, sec.outcome());
        assertNotEquals(predefined.getId(), sec.incident().getId());
        XpIncident again = service.openOrJoinPredefined(7L, "HIGH", "CPU", "cpu_usage", "i-1", "i-1", "t", now);
        assertEquals(predefined.getId(), again.getId());
    }

    @Test
    void goneHostsDoNotResolveASecurityIncident() {
        XpIncident sec = finding(7L, "HIGH", 501L, "i-1", "i-1", null).incident();
        XpIncident predefined = service.openOrJoinPredefined(7L, "HIGH", "CPU", "cpu_usage", "i-1", "i-1", "t", now);
        assertEquals(1, service.autoResolveGoneHosts(7L, Set.of("i-1"), now));
        assertEquals("OPEN", sec.getState());
        assertEquals("RESOLVED", predefined.getState());
    }

    @Test
    void ruleAndPredefinedSummaryJsonIsUnchanged() {
        XpIncident predefined = service.openOrJoinPredefined(7L, "HIGH", "CPU", "cpu_usage", "i-1:cpu", "i-1", "t", now);
        assertEquals("{\"ruleIds\":[],\"instanceIds\":[\"i-1\"],\"conditionKeys\":[\"cpu_usage\"],\"resourceKeys\":[\"i-1:cpu\"],\"text\":\"t\"}",
                predefined.getSummaryJson());
        IncidentCorrelator correlator = mock(IncidentCorrelator.class);
        when(correlator.join(anyList(), any(), any(), any(), any())).thenReturn(java.util.Optional.empty());
        XpIncident rule = service.openOrJoin(7L, "HIGH", "Rule", 3L, "i-2", "fired", correlator, now);
        assertEquals("{\"ruleIds\":[3],\"instanceIds\":[\"i-2\"],\"text\":\"fired\"}", rule.getSummaryJson());
    }

    @Test
    void aResolvedFindingNotesOnlyTheIncidentsHoldingIt() {
        XpIncident sec = finding(7L, "HIGH", 501L, "i-1", "i-1", null).incident();
        finding(7L, "HIGH", 777L, "i-5", "i-5", null);
        assertEquals(1, service.recordSecurityFindingResolved(7L, 501L, "GuardDuty finding resolved at the source: x"));
        assertEquals(0, service.recordSecurityFindingResolved(8L, 501L, "x"));
        assertEquals(List.of("OPENED", "RECOVERED"), mem.eventsOf(sec.getId()).stream().map(e -> e.getKind()).toList());
    }

    @Test
    void claimSecurityEmailOncePerOpenPhase() {
        XpIncident sec = finding(7L, "HIGH", 501L, "i-1", "i-1", null).incident();
        assertTrue(service.claimSecurityEmail(7L, sec.getId(), now));
        assertFalse(service.claimSecurityEmail(7L, sec.getId(), now));
        assertFalse(service.claimSecurityEmail(8L, sec.getId(), now));
    }

    // ---- list with an origin filter ----

    private XpIncidentRepository repo;
    private XamPulseAccessGuard guard;
    private IncidentService listing;
    private final ClientUserDetails user = new ClientUserDetails("alice", "x", List.of(), 1L, 2L, "tenant");

    private void listing() {
        repo = mock(XpIncidentRepository.class);
        guard = mock(XamPulseAccessGuard.class);
        when(guard.requireAll(any(), anyList())).thenAnswer(inv -> inv.getArgument(1));
        listing = new IncidentService(repo, mock(XpIncidentEventRepository.class), guard, new ObjectMapper());
        XpIncident i = new XpIncident();
        i.setId(5L);
        i.setCloudAccountId(7L);
        i.setOrigin("SECURITY");
        i.setState("OPEN");
        when(repo.findByCloudAccountIdInAndOrigin(anyCollection(), anyString(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(List.of(i), inv.getArgument(2), 1));
        when(repo.findByCloudAccountIdInAndOriginAndStateIn(anyCollection(), anyString(), anyCollection(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(List.of(i), inv.getArgument(3), 1));
        when(repo.findByCloudAccountIdIn(anyCollection(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(List.of(), inv.getArgument(1), 0));
    }

    @Test
    void listFiltersByOrigin() {
        listing();
        var page = listing.list(user, List.of(7L), null, "security", 0, 10);
        assertEquals(List.of(5L), page.items().stream().map(com.xammer.cloud.xampulse.dto.XpIncident::id).toList());
        assertEquals("SECURITY", page.items().get(0).origin());
        verify(repo).findByCloudAccountIdInAndOrigin(eq(List.of(7L)), eq("SECURITY"), any(Pageable.class));
        listing.list(user, List.of(7L), "OPEN,ACKED", "SECURITY", 0, 10);
        verify(repo).findByCloudAccountIdInAndOriginAndStateIn(eq(List.of(7L)), eq("SECURITY"), eq(List.of("OPEN", "ACKED")), any(Pageable.class));
        verify(guard, times(2)).requireAll(user, List.of(7L));
    }

    @Test
    void aNullOriginKeepsTheOldListAndAnUnknownOneIsRejected() {
        listing();
        listing.list(user, List.of(7L), null, null, 0, 10);
        verify(repo).findByCloudAccountIdIn(eq(List.of(7L)), any(Pageable.class));
        assertThrows(XamPulseException.class, () -> listing.list(user, List.of(7L), null, "MANUAL", 0, 10));
        assertThrows(XamPulseException.class, () -> listing.list(user, List.of(7L), "BOGUS", "SECURITY", 0, 10));
        verify(repo, never()).findByCloudAccountIdInAndOrigin(anyCollection(), eq("MANUAL"), any(Pageable.class));
    }
}
