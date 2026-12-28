package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.Ticket;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.TicketRepository;
import com.xammer.cloud.service.TicketService;
import com.xammer.cloud.xamai.sre.XamaiInvestigationRepository;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.platform.XpJobLeader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeDraftSweeperTest {

    private static final Long ACCOUNT = 42L;

    private IncidentKnowledgeSource incidents;
    private XpJobLeader leader;
    private XpAccountConfigRepository configs;
    private TicketKnowledgeSource tickets;
    private KnowledgeDrafter drafter;
    private KnowledgeEntryRepository entries;
    private SchedulingEnvironmentConfig scheduling;

    @BeforeEach
    void setUp() {
        incidents = mock(IncidentKnowledgeSource.class);
        leader = mock(XpJobLeader.class);
        configs = mock(XpAccountConfigRepository.class);
        tickets = mock(TicketKnowledgeSource.class);
        drafter = mock(KnowledgeDrafter.class);
        entries = mock(KnowledgeEntryRepository.class);
        scheduling = mock(SchedulingEnvironmentConfig.class);
        when(scheduling.isSchedulingEnabled()).thenReturn(true);
        when(leader.isLeader()).thenReturn(true);
        XpAccountConfig c = new XpAccountConfig();
        c.setCloudAccountId(ACCOUNT);
        when(configs.findAll()).thenReturn(List.of(c));
        when(entries.findByStatusAndCreatedAtBefore(eq("PENDING"), any(), any())).thenReturn(List.of());
        when(entries.findExistingSourceIds(anyString(), any())).thenReturn(List.of());
        when(incidents.candidates(eq(ACCOUNT), any(), anyInt())).thenReturn(List.of());
        when(tickets.candidates(any(), anyInt())).thenReturn(List.of());
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(bean);
        return op;
    }

    private KnowledgeDraftSweeper sweeper(IncidentKnowledgeSource incidentSource, XpJobLeader jobLeader) {
        return new KnowledgeDraftSweeper(providerOf(incidentSource), providerOf(jobLeader), providerOf(configs), tickets,
                drafter, entries, scheduling, true, 24);
    }

    private static KnowledgeSourceDocument doc(String type, long id) {
        return new KnowledgeSourceDocument(type, id, 7L, ACCOUNT, "t", null, null, null, null, null, null,
                Instant.now(), Instant.now(), 1, "text", null);
    }

    private static KnowledgeEntry pending(long id) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setId(id);
        e.setStatus("PENDING");
        return e;
    }

    @Test
    void resolvedIncidentsAndClosedTicketsWithoutEntriesAreClaimed() {
        when(incidents.candidates(eq(ACCOUNT), any(), anyInt())).thenReturn(List.of(1L, 2L));
        when(entries.findExistingSourceIds("INCIDENT", List.of(1L, 2L))).thenReturn(List.of(2L));
        KnowledgeSourceDocument inc = doc("INCIDENT", 1);
        when(incidents.document(1L, null)).thenReturn(Optional.of(inc));
        when(tickets.candidates(any(), anyInt())).thenReturn(List.of(9L));
        KnowledgeSourceDocument tic = doc("TICKET", 9);
        when(tickets.document(9L)).thenReturn(Optional.of(tic));
        when(drafter.claim(any())).thenReturn(Optional.of(pending(1)));

        sweeper(incidents, leader).sweep();

        verify(drafter).claim(inc);
        verify(drafter).claim(tic);
        verify(incidents, never()).document(eq(2L), any()); // already has an entry
    }

    @Test
    void stalePendingEntriesAreQueuedAgain() {
        when(entries.findByStatusAndCreatedAtBefore(eq("PENDING"), any(), any())).thenReturn(List.of(pending(5)));
        sweeper(incidents, leader).sweep();
        verify(drafter).submit(5L);
    }

    @Test
    void schedulingOffDoesNothing() {
        when(scheduling.isSchedulingEnabled()).thenReturn(false);
        sweeper(incidents, leader).sweep();
        verifyNoInteractions(incidents, tickets, drafter, entries);
    }

    @Test
    void notTheLeaderDoesNothing() {
        when(leader.isLeader()).thenReturn(false);
        sweeper(incidents, leader).sweep();
        verifyNoInteractions(incidents, tickets, drafter, entries);
    }

    @Test
    void disabledDoesNothing() {
        new KnowledgeDraftSweeper(providerOf(incidents), providerOf(leader), providerOf(configs), tickets, drafter,
                entries, scheduling, false, 24).sweep();
        verifyNoInteractions(incidents, tickets, drafter, entries);
    }

    @Test
    void withXamPulseOffTicketsAreStillSwept() {
        when(tickets.candidates(any(), anyInt())).thenReturn(List.of(9L));
        KnowledgeSourceDocument tic = doc("TICKET", 9);
        when(tickets.document(9L)).thenReturn(Optional.of(tic));

        sweeper(null, null).sweep();

        verify(drafter).claim(tic);
        verifyNoInteractions(configs);
    }

    @Test
    void aDraftingFailureWritesNothingToSourceTablesAndTheNextCandidateIsStillProcessed() {
        // Real sources over mocked source tables, so any write to them would be seen.
        XpIncidentRepository incidentRepo = mock(XpIncidentRepository.class);
        XpIncidentEventRepository eventRepo = mock(XpIncidentEventRepository.class);
        XamaiInvestigationRepository invRepo = mock(XamaiInvestigationRepository.class);
        TicketRepository ticketRepo = mock(TicketRepository.class);
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        Client client = new Client();
        client.setId(7L);
        CloudAccount account = new CloudAccount();
        account.setId(ACCOUNT);
        account.setClient(client);
        when(accounts.findById(ACCOUNT)).thenReturn(Optional.of(account));
        when(invRepo.findByIncidentId(anyLong())).thenReturn(Optional.empty());
        when(eventRepo.findByIncidentIdOrderByTsAsc(anyLong())).thenReturn(List.of());
        List<XpIncident> resolved = new java.util.ArrayList<>();
        for (long id : new long[] {1, 2}) {
            XpIncident i = new XpIncident();
            i.setId(id);
            i.setCloudAccountId(ACCOUNT);
            i.setState("RESOLVED");
            i.setTitle("CPU high");
            i.setOpenedAt(Instant.parse("2026-12-24T10:00:00Z"));
            i.setResolvedAt(Instant.parse("2026-12-24T11:00:00Z"));
            when(incidentRepo.findById(id)).thenReturn(Optional.of(i));
            resolved.add(i);
        }
        when(incidentRepo.findByCloudAccountIdAndStateAndResolvedAtGreaterThanEqual(eq(ACCOUNT), eq("RESOLVED"), any(), any()))
                .thenReturn(resolved);
        Ticket ticket = new Ticket();
        ticket.setId(9L);
        ticket.setClient(client);
        ticket.setSubject("Site down");
        ticket.setStatus("CLOSED");
        when(ticketRepo.findClosedTicketIdsSince(any(), any())).thenReturn(List.of(9L));
        when(ticketRepo.findByIdWithRepliesAndAuthors(9L)).thenReturn(Optional.of(ticket));
        IncidentKnowledgeSource realIncidents = new IncidentKnowledgeSource(incidentRepo, eventRepo, invRepo, accounts,
                entries, new com.fasterxml.jackson.databind.ObjectMapper(), 30);
        TicketKnowledgeSource realTickets = new TicketKnowledgeSource(ticketRepo, accounts, entries, mock(TicketService.class));
        when(drafter.claim(org.mockito.ArgumentMatchers.argThat(d -> d != null && d.sourceId() == 1L)))
                .thenThrow(new RuntimeException("model down"));
        when(drafter.claim(org.mockito.ArgumentMatchers.argThat(d -> d != null && d.sourceId() == 2L)))
                .thenReturn(Optional.of(pending(2)));
        when(drafter.claim(org.mockito.ArgumentMatchers.argThat(d -> d != null && d.sourceId() == 9L)))
                .thenThrow(new RuntimeException("model down"));

        new KnowledgeDraftSweeper(providerOf(realIncidents), providerOf(leader), providerOf(configs), realTickets,
                drafter, entries, scheduling, true, 24).sweep();

        verify(drafter).claim(org.mockito.ArgumentMatchers.argThat(d -> d != null && d.sourceId() == 2L));
        verify(drafter).claim(org.mockito.ArgumentMatchers.argThat(d -> d != null && d.sourceId() == 9L));
        verify(incidentRepo, never()).save(any());
        verify(incidentRepo, never()).saveAll(any());
        verify(incidentRepo, never()).delete(any());
        verify(eventRepo, never()).save(any());
        verify(eventRepo, never()).saveAll(any());
        verify(ticketRepo, never()).save(any());
        verify(ticketRepo, never()).saveAll(any());
        verify(ticketRepo, never()).delete(any());
    }

    @Test
    void atMostTenNewDraftsPerRun() {
        List<Long> many = java.util.stream.LongStream.rangeClosed(1, 15).boxed().toList();
        when(incidents.candidates(eq(ACCOUNT), any(), anyInt())).thenReturn(many);
        when(incidents.document(anyLong(), any())).thenAnswer(a -> Optional.of(doc("INCIDENT", (Long) a.getArgument(0))));
        when(drafter.claim(any())).thenReturn(Optional.of(pending(1)));

        sweeper(incidents, leader).sweep();

        verify(drafter, org.mockito.Mockito.times(10)).claim(any());
        verify(tickets, never()).document(anyLong());
    }
}
