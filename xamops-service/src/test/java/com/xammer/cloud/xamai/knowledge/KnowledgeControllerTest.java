package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.TicketRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.TicketService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeControllerTest {

    private KnowledgeService service;
    private KnowledgeController controller;
    private final ClientUserDetails user = new ClientUserDetails("alice", "pw",
            List.of(new SimpleGrantedAuthority("ROLE_BILLOPS_ADMIN")), 7L, 1L, null);

    @BeforeEach
    void setUp() {
        service = mock(KnowledgeService.class);
        controller = new KnowledgeController(service);
    }

    private static KnowledgeService.EntryDto dto(String status) {
        return new KnowledgeService.EntryDto(1L, "INCIDENT", 100L, 42L, null, "CPU above 90%", "Nginx", "cause", "fix",
                status, null, "XamAI", Instant.now(), false, "cause", "fix", null, null, null, Instant.now(),
                Instant.now(), 30, "web-1", true);
    }

    @SuppressWarnings("unchecked")
    private static String error(ResponseEntity<?> res) {
        return ((Map<String, String>) res.getBody()).get("error");
    }

    @Test
    @SuppressWarnings("unchecked")
    void okResponsesCarryTheServiceBody() {
        when(service.get(user, 1L)).thenReturn(dto("DRAFT"));
        ResponseEntity<?> res = controller.get(user, 1L);
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getBody()).isInstanceOf(KnowledgeService.EntryDto.class);

        when(service.list(user, "DRAFT", "INCIDENT", 0)).thenReturn(Map.of("items", List.of(), "page", 0, "size", 25, "total", 0L));
        assertThat(((Map<String, Object>) controller.list(user, "DRAFT", "INCIDENT", 0).getBody())).containsKeys("items", "page", "size", "total");

        when(service.forIncident(user, 100L)).thenReturn(Map.of("seenBefore", List.of()));
        assertThat(controller.incident(user, 100L).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void errorsMapToTheirStatusWithAnErrorBody() {
        when(service.get(user, 1L)).thenThrow(KnowledgeException.notFound());
        when(service.edit(eq(user), eq(2L), any())).thenThrow(KnowledgeException.conflict(KnowledgeService.STILL_DRAFTING));
        when(service.approve(eq(user), eq(3L), any())).thenThrow(KnowledgeException.badRequest("Write a cause and a fix before approving."));
        when(service.reject(user, 4L, null)).thenThrow(KnowledgeException.forbidden());

        assertThat(controller.get(user, 1L).getStatusCode().value()).isEqualTo(404);
        assertThat(error(controller.get(user, 1L))).isEqualTo("Not found");
        ResponseEntity<?> conflict = controller.edit(user, 2L, new KnowledgeService.EditRequest(null, "c", null));
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(error(conflict)).isEqualTo("XamAI is still drafting this entry.");
        assertThat(controller.approve(user, 3L, null).getStatusCode().value()).isEqualTo(400);
        assertThat(controller.reject(user, 4L, null).getStatusCode().value()).isEqualTo(403);
        assertThat(controller.edit(user, 5L, null).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void notSignedInIs401() {
        assertThat(controller.get(null, 1L).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void rejectPassesTheNote() {
        when(service.reject(user, 4L, "dup")).thenReturn(dto("REJECTED"));
        assertThat(controller.reject(user, 4L, new KnowledgeController.RejectRequest("dup")).getStatusCode().value()).isEqualTo(200);
        verify(service).reject(user, 4L, "dup");
    }

    @Test
    void theTicketViewPassesTheBillopsAdminFlag() {
        when(service.forTicket(eq(user), eq(9L), anyBoolean())).thenReturn(Map.of("seenBefore", List.of()));
        controller.ticket(user, 9L);
        verify(service).forTicket(user, 9L, true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTicketTheViewerCannotSeeIs404WithTheRealService() {
        TicketService tickets = mock(TicketService.class);
        when(tickets.getTicketByIdForViewer(anyLong(), anyBoolean())).thenThrow(new RuntimeException("Ticket not found"));
        KnowledgeEntryRepository entries = mock(KnowledgeEntryRepository.class);
        ObjectProvider<IncidentKnowledgeSource> none = mock(ObjectProvider.class);
        ObjectProvider<com.xammer.cloud.xampulse.service.alert.IncidentService> noIncidents = mock(ObjectProvider.class);
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        when(access.restrictedAccounts(any())).thenReturn(Optional.empty());
        KnowledgeService real = new KnowledgeService(entries, none, noIncidents,
                new TicketKnowledgeSource(mock(TicketRepository.class), mock(CloudAccountRepository.class), entries, tickets),
                mock(CloudAccountRepository.class), access);
        KnowledgeController c = new KnowledgeController(real);

        ResponseEntity<?> res = c.ticket(user, 9L);
        assertThat(res.getStatusCode().value()).isEqualTo(404);
        assertThat(error(res)).isEqualTo("Not found");
        assertThat(c.incident(user, 100L).getStatusCode().value()).isEqualTo(404); // XamPulse off
    }
}
