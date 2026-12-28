package com.xammer.cloud.xamai.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.Ticket;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.TicketRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.TicketService;
import com.xammer.cloud.xamai.sre.XamaiInvestigationRepository;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageImpl;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeServiceTest {

    private static final Long CLIENT_A = 7L;
    private static final Long CLIENT_B = 8L;
    private static final Long ACC_A1 = 42L;   // client A, user A may access
    private static final Long ACC_A2 = 43L;   // client A, user A may NOT access
    private static final Long ACC_B = 50L;    // client B

    private KnowledgeEntryRepository entries;
    private CloudAccountRepository accounts;
    private CloudAccountAccessService access;
    private IncidentService incidentService;
    private XpIncidentRepository incidentRepo;
    private TicketRepository ticketRepo;
    private TicketService ticketService;
    private KnowledgeService service;

    private final Map<Long, KnowledgeEntry> rows = new HashMap<>();
    private CloudAccount a1;
    private CloudAccount a2;
    private CloudAccount b;
    private Client clientA;

    private final ClientUserDetails userA = user("alice", CLIENT_A, "ROLE_XAMOPS");
    private final ClientUserDetails plainA = user("pat", CLIENT_A, "ROLE_USER");
    private final ClientUserDetails billopsAdmin = user("bob", 99L, "ROLE_BILLOPS_ADMIN");
    private final ClientUserDetails superAdmin = user("root", 99L, "ROLE_SUPER_ADMIN");

    private static ClientUserDetails user(String name, Long clientId, String role) {
        return new ClientUserDetails(name, "pw", List.of(new SimpleGrantedAuthority(role)), clientId, 1L, null);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(bean);
        return op;
    }

    private static CloudAccount account(Long id, Client client) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setClient(client);
        return a;
    }

    @BeforeEach
    void setUp() {
        entries = mock(KnowledgeEntryRepository.class);
        accounts = mock(CloudAccountRepository.class);
        access = mock(CloudAccountAccessService.class);
        incidentService = mock(IncidentService.class);
        incidentRepo = mock(XpIncidentRepository.class);
        ticketRepo = mock(TicketRepository.class);
        ticketService = mock(TicketService.class);

        clientA = new Client();
        clientA.setId(CLIENT_A);
        Client clientB = new Client();
        clientB.setId(CLIENT_B);
        a1 = account(ACC_A1, clientA);
        a2 = account(ACC_A2, clientA);
        b = account(ACC_B, clientB);
        for (CloudAccount a : List.of(a1, a2, b)) when(accounts.findById(a.getId())).thenReturn(Optional.of(a));
        when(accounts.findByClientId(CLIENT_A)).thenReturn(List.of(a1, a2));
        when(accounts.findByClientId(CLIENT_B)).thenReturn(List.of(b));
        when(access.restrictedAccounts(any())).thenReturn(Optional.empty());
        when(access.canAccess(any(), any())).thenAnswer(inv -> {
            ClientUserDetails u = inv.getArgument(0);
            CloudAccount a = inv.getArgument(1);
            if (u.getAuthorities().stream().anyMatch(g -> g.getAuthority().equals("ROLE_SUPER_ADMIN")
                    || g.getAuthority().equals("ROLE_BILLOPS_ADMIN"))) return true;
            return a == a1; // client A users may open only account A1
        });

        IncidentKnowledgeSource incidentSource = new IncidentKnowledgeSource(incidentRepo, mock(XpIncidentEventRepository.class),
                mock(XamaiInvestigationRepository.class), accounts, entries, new ObjectMapper(), 30);
        TicketKnowledgeSource ticketSource = new TicketKnowledgeSource(ticketRepo, accounts, entries, ticketService);
        service = new KnowledgeService(entries, providerOf(incidentSource), providerOf(incidentService), ticketSource,
                accounts, access);

        when(entries.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(rows.get((Long) inv.getArgument(0))));
        when(entries.save(any(KnowledgeEntry.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private KnowledgeEntry entry(long id, String type, long sourceId, Long clientId, Long accountId, String status) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setId(id);
        e.setSourceType(type);
        e.setSourceId(sourceId);
        e.setClientId(clientId);
        e.setCloudAccountId(accountId);
        e.setStatus(status);
        e.setSourceTitle("CPU above 90%");
        e.setTitle("title " + id);
        e.setCause("cause " + id);
        e.setFix("fix " + id);
        e.setDraftedCause("cause " + id);
        e.setDraftedFix("fix " + id);
        e.setAlertKeys("pre:cpu_high");
        e.setHosts("i-web-1");
        e.setCategory("Technical");
        e.setService("EC2");
        e.setTitleNorm("website down today");
        e.setResolvedAt(Instant.parse("2026-12-01T00:00:00Z").plusSeconds(id));
        rows.put(id, e);
        return e;
    }

    private void expect404(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOf(KnowledgeException.class)
                .satisfies(e -> assertThat(((KnowledgeException) e).status()).isEqualTo(404));
    }

    private void expectStatus(int status, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOf(KnowledgeException.class)
                .satisfies(e -> assertThat(((KnowledgeException) e).status()).isEqualTo(status));
    }

    // ─── Tenant isolation ─────────────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void theQueueIsScopedToTheClientAndAccessibleAccountsEvenIfTheQueryReturnsMore() {
        KnowledgeEntry mine = entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "DRAFT");
        KnowledgeEntry hidden = entry(2, "INCIDENT", 101, CLIENT_A, ACC_A2, "DRAFT");
        KnowledgeEntry otherClient = entry(3, "INCIDENT", 102, CLIENT_B, ACC_B, "DRAFT");
        KnowledgeEntry ticketNoAccount = entry(4, "TICKET", 9, CLIENT_A, null, "DRAFT");
        when(entries.findQueue(anyBoolean(), any(), anyBoolean(), anyCollection(), anyCollection(), any(), anyBoolean(),
                anyBoolean(), anyBoolean(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(mine, hidden, otherClient, ticketNoAccount)));

        Map<String, Object> page = service.list(userA, "DRAFT", null, 0);

        List<KnowledgeService.EntryDto> items = (List<KnowledgeService.EntryDto>) page.get("items");
        // The ticket draft is hidden: alice may not review ticket entries, so she reads only approved ones.
        assertThat(items).extracting(KnowledgeService.EntryDto::id).containsExactly(1L);
        verify(entries).findQueue(eq(false), eq(CLIENT_A), eq(false), eq(Set.of(ACC_A1)), eq(List.of("DRAFT")),
                org.mockito.ArgumentMatchers.isNull(), eq(false), eq(true), eq(true), eq(1L), any());
        assertThat(page.get("size")).isEqualTo(25);
    }

    @Test
    void anotherClientsEntryAndAnInaccessibleAccountsEntryAre404Everywhere() {
        entry(2, "INCIDENT", 101, CLIENT_A, ACC_A2, "DRAFT");
        entry(3, "INCIDENT", 102, CLIENT_B, ACC_B, "DRAFT");
        for (long id : new long[] {2, 3}) {
            expect404(() -> service.get(userA, id));
            expect404(() -> service.edit(userA, id, new KnowledgeService.EditRequest(null, "x", null)));
            expect404(() -> service.approve(userA, id, null));
            expect404(() -> service.reject(userA, id, null));
        }
        verify(entries, never()).save(any());
    }

    @Test
    void staffSeeEveryCustomer() {
        entry(3, "INCIDENT", 102, CLIENT_B, ACC_B, "DRAFT");
        when(entries.findQueue(anyBoolean(), any(), anyBoolean(), anyCollection(), anyCollection(), any(), anyBoolean(),
                anyBoolean(), anyBoolean(), any(), any()))
                .thenReturn(new PageImpl<>(List.of()));
        assertThat(service.get(superAdmin, 3L).id()).isEqualTo(3L);
        assertThat(service.get(superAdmin, 3L).canReview()).isTrue();
        service.list(billopsAdmin, "APPROVED,REJECTED", "TICKET", 1);
        verify(entries).findQueue(eq(true), any(), eq(true), anyCollection(), eq(List.of("APPROVED", "REJECTED")),
                eq("TICKET"), eq(true), eq(false), eq(false), any(), any());
    }

    private XpIncident incident(long id, Long account, String title) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(account);
        i.setTitle(title);
        i.setState("RESOLVED");
        i.setSummaryJson("{\"instanceIds\":[\"i-web-1\"],\"conditionKeys\":[\"cpu_high\"]}");
        when(incidentRepo.findById(id)).thenReturn(Optional.of(i));
        return i;
    }

    @Test
    @SuppressWarnings("unchecked")
    void incidentSeenBeforeNeverShowsAnotherClientOrAnInaccessibleAccount() {
        incident(100, ACC_A1, "CPU above 90%");
        KnowledgeEntry own = entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "DRAFT");
        KnowledgeEntry sameAccount = entry(2, "INCIDENT", 200, CLIENT_A, ACC_A1, "APPROVED");
        KnowledgeEntry hiddenAccount = entry(3, "INCIDENT", 201, CLIENT_A, ACC_A2, "APPROVED");
        KnowledgeEntry otherClient = entry(4, "INCIDENT", 202, CLIENT_B, ACC_B, "APPROVED");
        when(entries.findBySourceTypeAndSourceId("INCIDENT", 100L)).thenReturn(Optional.of(own));
        // Even if the repository returned another client's row, it is filtered out.
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(CLIENT_A, "INCIDENT", "APPROVED"))
                .thenReturn(List.of(sameAccount, hiddenAccount, otherClient));

        Map<String, Object> body = service.forIncident(userA, 100L);

        assertThat(((KnowledgeService.EntryDto) body.get("entry")).id()).isEqualTo(1L);
        assertThat((List<KnowledgeMatcher.Match>) body.get("seenBefore")).extracting(KnowledgeMatcher.Match::entryId)
                .containsExactly(2L);
        verify(entries, never()).findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(eq(CLIENT_B), anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void staffMatchingUsesTheSourcesClientNotTheViewers() {
        incident(100, ACC_A1, "CPU above 90%");
        KnowledgeEntry sameAccount = entry(2, "INCIDENT", 200, CLIENT_A, ACC_A1, "APPROVED");
        KnowledgeEntry otherAccount = entry(3, "INCIDENT", 201, CLIENT_A, ACC_A2, "APPROVED");
        when(entries.findBySourceTypeAndSourceId("INCIDENT", 100L)).thenReturn(Optional.empty());
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(CLIENT_A, "INCIDENT", "APPROVED"))
                .thenReturn(List.of(sameAccount, otherAccount));

        Map<String, Object> body = service.forIncident(superAdmin, 100L);

        assertThat(body.get("entry")).isNull();
        assertThat((List<KnowledgeMatcher.Match>) body.get("seenBefore")).extracting(KnowledgeMatcher.Match::entryId)
                .containsExactlyInAnyOrder(2L, 3L);
        verify(entries, never()).findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(eq(99L), anyString(), anyString());
    }

    @Test
    void anUnreadableIncidentIs404() {
        when(incidentService.get(userA, 100L)).thenThrow(XamPulseException.notFound());
        expect404(() -> service.forIncident(userA, 100L));
    }

    @Test
    void incidentEndpointsAre404WhenXamPulseIsOff() {
        KnowledgeService off = new KnowledgeService(entries, providerOf(null), providerOf(null),
                new TicketKnowledgeSource(ticketRepo, accounts, entries, ticketService), accounts, access);
        expect404(() -> off.forIncident(userA, 100L));
    }

    @Test
    @SuppressWarnings("unchecked")
    void ticketSeenBeforeNeverShowsAnotherClientOrAnInaccessibleAccount() {
        Ticket t = new Ticket();
        t.setId(9L);
        t.setClient(clientA);
        t.setSubject("Website down after deploy");
        t.setCategory("Technical");
        t.setService("EC2");
        when(ticketRepo.findById(9L)).thenReturn(Optional.of(t));
        KnowledgeEntry noAccount = entry(1, "TICKET", 10, CLIENT_A, null, "APPROVED");
        KnowledgeEntry accessible = entry(2, "TICKET", 11, CLIENT_A, ACC_A1, "APPROVED");
        KnowledgeEntry hidden = entry(3, "TICKET", 12, CLIENT_A, ACC_A2, "APPROVED");
        KnowledgeEntry otherClient = entry(4, "TICKET", 13, CLIENT_B, ACC_B, "APPROVED");
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(CLIENT_A, "TICKET", "APPROVED"))
                .thenReturn(List.of(noAccount, accessible, hidden, otherClient));
        when(entries.findTicketIdsCreatedBy(eq(1L), anyCollection())).thenReturn(List.of(10L, 11L, 12L, 13L));
        Map<String, Object> body = service.forTicket(userA, 9L, false);

        assertThat((List<KnowledgeMatcher.Match>) body.get("seenBefore")).extracting(KnowledgeMatcher.Match::entryId)
                .containsExactlyInAnyOrder(1L, 2L);
        verify(ticketService).getTicketByIdForViewer(9L, false);
    }

    @Test
    void aTicketTheViewerCannotSeeIs404() {
        when(ticketService.getTicketByIdForViewer(9L, false)).thenThrow(new RuntimeException("Ticket not found"));
        expect404(() -> service.forTicket(userA, 9L, false));
    }

    // ─── Permissions ──────────────────────────────────────────────

    @Test
    void incidentApprovalNeedsAnXamOpsRoleAndAccountAccess() {
        entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "DRAFT");
        expectStatus(404, () -> service.approve(plainA, 1L, null)); // a draft is not even readable for pat
        KnowledgeService.EntryDto approved = service.approve(userA, 1L, null);
        assertThat(service.get(plainA, 1L).canReview()).isFalse();
        expectStatus(403, () -> service.reject(plainA, 1L, null));
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.reviewedBy()).isEqualTo("alice");
        assertThat(approved.where()).isEqualTo("i-web-1");
    }

    @Test
    void ticketApprovalNeedsBillopsAdmin() {
        entry(4, "TICKET", 9, CLIENT_A, null, "DRAFT");
        expectStatus(404, () -> service.approve(userA, 4L, null)); // alice cannot review it, so cannot read the draft
        KnowledgeService.EntryDto approved = service.approve(billopsAdmin, 4L, null);
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.where()).isEqualTo("EC2");
    }

    // ─── Transitions ──────────────────────────────────────────────

    @Test
    void approvingWithABlankFixIs400() {
        entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "FAILED").setFix(null);
        expectStatus(400, () -> service.approve(userA, 1L, new KnowledgeService.EditRequest(null, "cause", "  ")));
        assertThat(rows.get(1L).getStatus()).isEqualTo("FAILED");
    }

    @Test
    void anyMutationWhileDraftingIs409() {
        entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "PENDING");
        expectStatus(409, () -> service.edit(userA, 1L, new KnowledgeService.EditRequest(null, "c", "f")));
        expectStatus(409, () -> service.approve(userA, 1L, null));
        expectStatus(409, () -> service.reject(userA, 1L, null));
    }

    @Test
    void anEditIsRedactedCappedAndMarkedEdited() {
        entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "DRAFT");
        KnowledgeService.EntryDto dto = service.edit(userA, 1L,
                new KnowledgeService.EditRequest("New title", "leaked AKIAABCDEFGHIJKLMNOP", null));
        assertThat(dto.cause()).isEqualTo("leaked [redacted]");
        assertThat(dto.title()).isEqualTo("New title");
        assertThat(dto.fix()).isEqualTo("fix 1");
        assertThat(dto.edited()).isTrue();
        assertThat(dto.status()).isEqualTo("DRAFT");
        assertThat(dto.draftedCause()).isEqualTo("cause 1");
        expectStatus(400, () -> service.edit(userA, 1L, new KnowledgeService.EditRequest(null, "c".repeat(2001), null)));
        expectStatus(400, () -> service.edit(userA, 1L, new KnowledgeService.EditRequest("t".repeat(201), null, null)));
    }

    @Test
    void rejectKeepsTheNote() {
        entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "DRAFT");
        KnowledgeService.EntryDto dto = service.reject(userA, 1L, "Wrong host; password=abc");
        assertThat(dto.status()).isEqualTo("REJECTED");
        assertThat(dto.reviewNote()).isEqualTo("Wrong host; password=[redacted]");
        entry(2, "INCIDENT", 101, CLIENT_A, ACC_A1, "DRAFT");
        expectStatus(400, () -> service.reject(userA, 2L, "n".repeat(501)));
        expectStatus(409, () -> service.reject(userA, 1L, null));
    }

    @Test
    void editingAnApprovedEntryKeepsItApprovedAndRestampsTheReviewer() {
        KnowledgeEntry e = entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "APPROVED");
        e.setReviewedBy("someone-else");
        KnowledgeService.EntryDto dto = service.edit(userA, 1L, new KnowledgeService.EditRequest(null, null, "better fix"));
        assertThat(dto.status()).isEqualTo("APPROVED");
        assertThat(dto.reviewedBy()).isEqualTo("alice");
        assertThat(dto.reviewedAt()).isNotNull();
        assertThat(dto.fix()).isEqualTo("better fix");
    }

    @Test
    void aSkippedEntryCanBeWrittenByHandAndApproved() {
        KnowledgeEntry e = entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "SKIPPED");
        e.setCause(null);
        e.setFix(null);
        e.setDraftedCause(null);
        e.setDraftedFix(null);
        KnowledgeService.EntryDto dto = service.approve(userA, 1L,
                new KnowledgeService.EditRequest(null, "disk filled with logs", "rotated logs"));
        assertThat(dto.status()).isEqualTo("APPROVED");
        assertThat(dto.title()).isEqualTo("title 1");
        assertThat(dto.edited()).isTrue();
    }

    // ─── Review findings: cross-client admin roles, drafts, own tickets, approved edits ──

    private Ticket ticket(long id, Client client, Long creatorId) {
        Ticket t = new Ticket();
        t.setId(id);
        t.setClient(client);
        t.setSubject("Website down after deploy");
        t.setCategory("Technical");
        t.setService("EC2");
        if (creatorId != null) {
            com.xammer.cloud.domain.User creator = new com.xammer.cloud.domain.User();
            creator.setId(creatorId);
            t.setCreator(creator);
        }
        when(ticketRepo.findById(id)).thenReturn(Optional.of(t));
        return t;
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonStaffAdminRolesOfClientAGetNothingOfClientBFromAnyEndpoint() {
        Client clientB = b.getClient();
        ticket(19, clientB, 500L);
        incident(300, ACC_B, "CPU above 90%");
        KnowledgeEntry ticketOwnB = entry(10, "TICKET", 19, CLIENT_B, null, "APPROVED");
        KnowledgeEntry ticketMatchB = entry(11, "TICKET", 20, CLIENT_B, null, "APPROVED");
        KnowledgeEntry ticketDraftB = entry(12, "TICKET", 21, CLIENT_B, null, "DRAFT");
        KnowledgeEntry incidentOwnB = entry(13, "INCIDENT", 300, CLIENT_B, ACC_B, "APPROVED");
        KnowledgeEntry incidentMatchB = entry(14, "INCIDENT", 301, CLIENT_B, ACC_B, "APPROVED");
        when(entries.findBySourceTypeAndSourceId("TICKET", 19L)).thenReturn(Optional.of(ticketOwnB));
        when(entries.findBySourceTypeAndSourceId("INCIDENT", 300L)).thenReturn(Optional.of(incidentOwnB));
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(CLIENT_B, "TICKET", "APPROVED"))
                .thenReturn(List.of(ticketOwnB, ticketMatchB));
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(CLIENT_B, "INCIDENT", "APPROVED"))
                .thenReturn(List.of(incidentOwnB, incidentMatchB));
        // Even if the queue query returned client B's rows, they are filtered out.
        when(entries.findQueue(anyBoolean(), any(), anyBoolean(), anyCollection(), anyCollection(), any(), anyBoolean(),
                anyBoolean(), anyBoolean(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(ticketOwnB, ticketMatchB, ticketDraftB, incidentOwnB, incidentMatchB)));
        when(entries.findTicketIdsCreatedBy(any(), anyCollection())).thenReturn(List.of(19L, 20L, 21L));
        // The ticket and incident read checks (mocks) let these roles through, as TicketService does for any role
        // containing "ADMIN".
        for (String role : List.of("ROLE_XAMOPS_ADMIN", "ROLE_BILLOPS_ADMIN_SUB")) {
            ClientUserDetails admin = user("adm", CLIENT_A, role);
            Map<String, Object> t = service.forTicket(admin, 19L, false);
            assertThat(t.get("entry")).as(role).isNull();
            assertThat((List<KnowledgeMatcher.Match>) t.get("seenBefore")).as(role).isEmpty();
            Map<String, Object> i = service.forIncident(admin, 300L);
            assertThat(i.get("entry")).as(role).isNull();
            assertThat((List<KnowledgeMatcher.Match>) i.get("seenBefore")).as(role).isEmpty();
            for (String status : List.of("APPROVED", "DRAFT", "APPROVED,DRAFT,REJECTED,SKIPPED,FAILED")) {
                assertThat((List<KnowledgeService.EntryDto>) service.list(admin, status, null, 0).get("items"))
                        .as(role).isEmpty();
            }
            for (long id : new long[] {10, 11, 12, 13, 14}) {
                expect404(() -> service.get(admin, id));
                expect404(() -> service.edit(admin, id, new KnowledgeService.EditRequest(null, "x", "y")));
                expect404(() -> service.approve(admin, id, null));
                expect404(() -> service.reject(admin, id, null));
            }
            verify(entries, org.mockito.Mockito.atLeastOnce()).findQueue(eq(false), eq(CLIENT_A), eq(false), anyCollection(),
                    anyCollection(), any(), anyBoolean(), anyBoolean(), anyBoolean(), any(), any());
        }
        verify(entries, never()).save(any());
        // Staff keep seeing every customer.
        Map<String, Object> staffView = service.forTicket(billopsAdmin, 19L, true);
        assertThat(((KnowledgeService.EntryDto) staffView.get("entry")).id()).isEqualTo(10L);
        assertThat((List<KnowledgeMatcher.Match>) staffView.get("seenBefore")).extracting(KnowledgeMatcher.Match::entryId)
                .containsExactly(11L);
    }

    @Test
    void usersWhoCannotReviewReadOnlyApprovedEntries() {
        ticket(9, clientA, 1L);
        incident(100, ACC_A1, "CPU above 90%");
        KnowledgeEntry ticketEntry = entry(1, "TICKET", 9, CLIENT_A, null, "DRAFT");
        KnowledgeEntry incidentEntry = entry(2, "INCIDENT", 100, CLIENT_A, ACC_A1, "DRAFT");
        when(entries.findBySourceTypeAndSourceId("TICKET", 9L)).thenReturn(Optional.of(ticketEntry));
        when(entries.findBySourceTypeAndSourceId("INCIDENT", 100L)).thenReturn(Optional.of(incidentEntry));
        when(entries.findTicketIdsCreatedBy(eq(1L), anyCollection())).thenReturn(List.of(9L));
        for (String status : List.of("DRAFT", "FAILED", "SKIPPED", "REJECTED", "PENDING")) {
            ticketEntry.setStatus(status);
            ticketEntry.setError("Skipped: this account reached 20 knowledge drafts");
            incidentEntry.setStatus(status);
            // pat (a customer) created ticket 9 and may open it, but sees no unreviewed entry anywhere.
            assertThat(service.forTicket(plainA, 9L, false).get("entry")).as(status).isNull();
            assertThat(service.forIncident(plainA, 100L).get("entry")).as(status).isNull();
            expect404(() -> service.get(plainA, 1L));
            expect404(() -> service.get(plainA, 2L));
            // alice reviews incidents, not tickets.
            assertThat(service.forTicket(userA, 9L, false).get("entry")).as(status).isNull();
            assertThat(((KnowledgeService.EntryDto) service.forIncident(userA, 100L).get("entry")).status()).isEqualTo(status);
            // The ticket reviewer still sees the draft.
            assertThat(((KnowledgeService.EntryDto) service.forTicket(billopsAdmin, 9L, true).get("entry")).status())
                    .isEqualTo(status);
        }
        ticketEntry.setStatus("APPROVED");
        incidentEntry.setStatus("APPROVED");
        assertThat(((KnowledgeService.EntryDto) service.forTicket(plainA, 9L, false).get("entry")).id()).isEqualTo(1L);
        assertThat(((KnowledgeService.EntryDto) service.forIncident(plainA, 100L).get("entry")).id()).isEqualTo(2L);
        assertThat(service.get(plainA, 1L).canReview()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theQueueHidesDraftsFromNonReviewersAndTellsTheQueryWhoIsAsking() {
        KnowledgeEntry incidentDraft = entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "DRAFT");
        KnowledgeEntry incidentApproved = entry(2, "INCIDENT", 101, CLIENT_A, ACC_A1, "APPROVED");
        KnowledgeEntry ticketFailed = entry(3, "TICKET", 9, CLIENT_A, null, "FAILED");
        when(entries.findQueue(anyBoolean(), any(), anyBoolean(), anyCollection(), anyCollection(), any(), anyBoolean(),
                anyBoolean(), anyBoolean(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(incidentDraft, incidentApproved, ticketFailed)));
        List<KnowledgeService.EntryDto> items = (List<KnowledgeService.EntryDto>) service
                .list(plainA, "DRAFT,APPROVED,FAILED", null, 0).get("items");
        assertThat(items).extracting(KnowledgeService.EntryDto::id).containsExactly(2L);
        verify(entries).findQueue(eq(false), eq(CLIENT_A), eq(false), anyCollection(), anyCollection(), any(),
                eq(false), eq(false), eq(true), eq(1L), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonReviewersGetTicketEntriesOnlyOfTicketsTheyCreated() {
        ticket(9, clientA, 1L);
        KnowledgeEntry mine = entry(1, "TICKET", 10, CLIENT_A, null, "APPROVED");
        KnowledgeEntry colleagues = entry(2, "TICKET", 11, CLIENT_A, null, "APPROVED");
        when(entries.findTicketIdsCreatedBy(eq(1L), anyCollection())).thenAnswer(inv -> {
            java.util.Collection<Long> ids = inv.getArgument(1);
            return ids.stream().filter(id -> id == 10L).toList();
        });
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(CLIENT_A, "TICKET", "APPROVED"))
                .thenReturn(List.of(mine, colleagues));
        when(entries.findQueue(anyBoolean(), any(), anyBoolean(), anyCollection(), anyCollection(), any(), anyBoolean(),
                anyBoolean(), anyBoolean(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(mine, colleagues)));
        assertThat((List<KnowledgeService.EntryDto>) service.list(plainA, "APPROVED", "TICKET", 0).get("items"))
                .extracting(KnowledgeService.EntryDto::id).containsExactly(1L);
        assertThat((List<KnowledgeMatcher.Match>) service.forTicket(plainA, 9L, false).get("seenBefore"))
                .extracting(KnowledgeMatcher.Match::entryId).containsExactly(1L);
        assertThat(service.get(plainA, 1L).id()).isEqualTo(1L);
        expect404(() -> service.get(plainA, 2L));
        // The ticket reviewer sees both.
        assertThat((List<KnowledgeMatcher.Match>) service.forTicket(billopsAdmin, 9L, true).get("seenBefore"))
                .extracting(KnowledgeMatcher.Match::entryId).containsExactlyInAnyOrder(1L, 2L);
        assertThat(service.get(billopsAdmin, 2L).id()).isEqualTo(2L);
    }

    @Test
    void editingAnApprovedEntryCannotBlankItsCauseOrFix() {
        entry(1, "INCIDENT", 100, CLIENT_A, ACC_A1, "APPROVED");
        expectStatus(400, () -> service.edit(userA, 1L, new KnowledgeService.EditRequest(null, null, "")));
        expectStatus(400, () -> service.edit(userA, 1L, new KnowledgeService.EditRequest(null, "   ", null)));
        expectStatus(400, () -> service.edit(userA, 1L, new KnowledgeService.EditRequest("new title", "c", "  \n ")));
        KnowledgeEntry row = rows.get(1L);
        assertThat(row.getCause()).isEqualTo("cause 1");
        assertThat(row.getFix()).isEqualTo("fix 1");
        assertThat(row.getTitle()).isEqualTo("title 1");
        assertThat(row.getStatus()).isEqualTo("APPROVED");
        verify(entries, never()).save(any());
        // A draft may still be saved half-written.
        entry(2, "INCIDENT", 101, CLIENT_A, ACC_A1, "DRAFT");
        assertThat(service.edit(userA, 2L, new KnowledgeService.EditRequest(null, null, "")).fix()).isNull();
    }

    @Test
    void unknownStatusOrTypeIs400() {
        expectStatus(400, () -> service.list(userA, "DRAFT,BOGUS", null, 0));
        expectStatus(400, () -> service.list(userA, "DRAFT", "PODCAST", 0));
        assertThat(KnowledgeService.parseStatuses(null)).isEqualTo(List.of("DRAFT"));
        assertThat(KnowledgeService.parseType("all")).isNull();
    }
}
