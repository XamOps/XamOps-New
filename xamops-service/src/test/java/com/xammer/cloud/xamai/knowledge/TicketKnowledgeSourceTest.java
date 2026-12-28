package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.Ticket;
import com.xammer.cloud.domain.TicketReply;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.TicketRepository;
import com.xammer.cloud.service.TicketService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TicketKnowledgeSourceTest {

    private TicketRepository tickets;
    private CloudAccountRepository accounts;
    private KnowledgeEntryRepository entries;
    private TicketService ticketService;
    private TicketKnowledgeSource source;
    private Client clientA;
    private Client clientB;

    @BeforeEach
    void setUp() {
        tickets = mock(TicketRepository.class);
        accounts = mock(CloudAccountRepository.class);
        entries = mock(KnowledgeEntryRepository.class);
        ticketService = mock(TicketService.class);
        source = new TicketKnowledgeSource(tickets, accounts, entries, ticketService);
        clientA = new Client();
        clientA.setId(7L);
        clientB = new Client();
        clientB.setId(8L);
    }

    private static CloudAccount account(long id, Client client, String awsId) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setClient(client);
        a.setAwsAccountId(awsId);
        return a;
    }

    private static TicketReply reply(String message, boolean internal, boolean deleted, String role, int minute) {
        TicketReply r = new TicketReply();
        r.setMessage(message);
        r.setInternal(internal);
        r.setDeleted(deleted);
        r.setCreatedAt(LocalDateTime.of(2026, 12, 20, 10, minute));
        if (role != null) {
            User u = new User();
            u.setRole(role);
            u.setUsername("alice@example.com");
            r.setAuthor(u);
        }
        return r;
    }

    private Ticket closedTicket(long id, Client client, String accountId) {
        Ticket t = new Ticket();
        t.setId(id);
        t.setClient(client);
        t.setSubject("Website down after deploy");
        t.setDescription("<p>Our site returns <b>502</b>. db password=hunter2</p>");
        t.setStatus("CLOSED");
        t.setCategory("Technical");
        t.setService("EC2");
        t.setSeverity("HIGH");
        t.setRegion("us-east-1");
        t.setAccountId(accountId);
        t.setCreatedAt(LocalDateTime.of(2026, 12, 20, 10, 0));
        t.setClosedAt(LocalDateTime.of(2026, 12, 20, 11, 30));
        when(tickets.findByIdWithRepliesAndAuthors(id)).thenReturn(Optional.of(t));
        when(tickets.findById(id)).thenReturn(Optional.of(t));
        return t;
    }

    @Test
    void internalAndDeletedRepliesNeverReachTheDocument() {
        Ticket t = closedTicket(1, clientA, null);
        t.setReplies(new ArrayList<>(List.of(
                reply("customer says nginx is down", false, false, "USER", 1),
                reply("INTERNAL: customer is on a trial, ignore SLA", true, false, "BILLOPS_ADMIN", 2),
                reply("this reply was deleted", false, true, "USER", 3),
                reply("<p>We restarted nginx and raised worker_connections</p>", false, false, "BILLOPS_ADMIN", 4))));

        KnowledgeSourceDocument doc = source.document(1L).orElseThrow();

        assertThat(doc.text()).contains("- customer: customer says nginx is down")
                .contains("- support: We restarted nginx and raised worker_connections")
                .doesNotContain("INTERNAL").doesNotContain("trial").doesNotContain("deleted")
                .doesNotContain("alice@example.com").doesNotContain("<p>")
                .contains("Our site returns 502").contains("password=[redacted]").doesNotContain("hunter2");
        assertThat(doc.sourceType()).isEqualTo("TICKET");
        assertThat(doc.clientId()).isEqualTo(7L);
        assertThat(doc.minutesToResolve()).isEqualTo(90);
        assertThat(doc.category()).isEqualTo("Technical");
        assertThat(doc.service()).isEqualTo("EC2");
        assertThat(doc.skipReason()).isNull();
    }

    @Test
    void theAccountResolvesOnlyInsideTheTicketsClient() {
        closedTicket(2, clientA, "111111111111");
        // Client B owns an account with the same AWS id; it must never be picked for client A's ticket.
        when(accounts.findByClientId(7L)).thenReturn(List.of(account(50, clientA, "222222222222")));
        when(accounts.findByClientId(8L)).thenReturn(List.of(account(60, clientB, "111111111111")));

        assertThat(source.document(2L).orElseThrow().cloudAccountId()).isNull();
        verify(accounts).findByClientId(7L);

        when(accounts.findByClientId(7L)).thenReturn(List.of(account(50, clientA, "111111111111")));
        assertThat(source.document(2L).orElseThrow().cloudAccountId()).isEqualTo(50L);
    }

    @Test
    void anOpenTicketGivesNoDocument() {
        closedTicket(3, clientA, null).setStatus("OPEN");
        assertThat(source.document(3L)).isEmpty();
    }

    @Test
    void requireViewableDelegatesToTicketService() {
        when(ticketService.getTicketByIdForViewer(4L, false)).thenThrow(new RuntimeException("Ticket not found"));
        assertThatThrownBy(() -> source.requireViewable(4L, false)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void matchesComeOnlyFromTheTicketsClientAndPassTheViewersFilter() {
        closedTicket(5, clientA, null);
        KnowledgeEntry noAccount = KnowledgeMatcherTest.ticketEntry(1, 11, "Technical", "EC2", "Website down today", null);
        KnowledgeEntry allowed = KnowledgeMatcherTest.ticketEntry(2, 12, "Technical", "EC2", "Website down today", null);
        allowed.setCloudAccountId(50L);
        KnowledgeEntry hidden = KnowledgeMatcherTest.ticketEntry(3, 13, "Technical", "EC2", "Website down today", null);
        hidden.setCloudAccountId(51L);
        KnowledgeEntry otherClient = KnowledgeMatcherTest.ticketEntry(4, 14, "Technical", "EC2", "Website down today", null);
        otherClient.setClientId(8L);
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(7L, "TICKET", "APPROVED"))
                .thenReturn(List.of(noAccount, allowed, hidden, otherClient));

        assertThat(source.matches(5L, batch -> batch)).extracting(KnowledgeMatcher.Match::entryId)
                .containsExactlyInAnyOrder(1L, 2L, 3L);
        assertThat(source.matches(5L, batch -> batch.stream().filter(e -> e.getCloudAccountId() == null
                        || e.getCloudAccountId() == 50L).toList()))
                .extracting(KnowledgeMatcher.Match::entryId).containsExactlyInAnyOrder(1L, 2L);
    }
}
