package com.xammer.cloud.xamai.sre;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.dto.XpPage;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SreControllerTest {

    private IncidentService incidentService;
    private SreInvestigationService investigations;
    private CloudAccountRepository accounts;
    private CloudAccountAccessService access;
    private SreController controller;
    private ClientUserDetails user;
    private CloudAccount mine;
    private CloudAccount hidden;

    @BeforeEach
    void setUp() {
        incidentService = mock(IncidentService.class);
        investigations = mock(SreInvestigationService.class);
        accounts = mock(CloudAccountRepository.class);
        access = mock(CloudAccountAccessService.class);
        controller = new SreController(incidentService, investigations, accounts, access, new ObjectMapper());
        user = mock(ClientUserDetails.class);
        when(user.getClientId()).thenReturn(7L);
        mine = new CloudAccount();
        mine.setId(42L);
        mine.setAzureSubscriptionId("904f8213-cabb-4591-b6e4-2cb80ac93158");
        hidden = new CloudAccount();
        hidden.setId(43L);
        hidden.setAwsAccountId("111111111111");
        when(accounts.findByClientId(7L)).thenReturn(List.of(mine, hidden));
        when(access.canAccess(user, mine)).thenReturn(true);
        when(access.canAccess(user, hidden)).thenReturn(false);
    }

    private static XpIncident incident(long id, String state) {
        return new XpIncident(id, 42L, "CPU usage above 90%", "CRITICAL", state, Instant.now(), null, null,
                List.of(), List.of("i-web-1"), null, List.of());
    }

    @Test
    void rowsCarryTheHostNamesSoTheListLeadsWithTheName() {
        com.xammer.cloud.xampulse.service.alert.HostNames names = mock(com.xammer.cloud.xampulse.service.alert.HostNames.class);
        when(names.nameOf(42L, "i-web-1")).thenReturn("web-prod-1");
        controller.setHostNames(names);
        when(incidentService.list(eq(user), eq(List.of(42L)), any(), anyInt(), anyInt()))
                .thenReturn(new XpPage<>(List.of(incident(1, "OPEN")), 0, 25, 1));
        ResponseEntity<?> res = controller.incidents(user, "904f8213-cabb-4591-b6e4-2cb80ac93158", null, 0);
        Map<?, ?> row = (Map<?, ?>) ((List<?>) ((Map<?, ?>) res.getBody()).get("items")).get(0);
        assertEquals(Map.of("i-web-1", "web-prod-1"), row.get("hostNames"));
    }

    @Test
    void listsIncidentsOfTheSelectedAccountAndBackfillsUnresolvedOnes() {
        when(incidentService.list(eq(user), eq(List.of(42L)), any(), anyInt(), anyInt()))
                .thenReturn(new XpPage<>(List.of(incident(1, "OPEN"), incident(2, "RESOLVED")), 0, 25, 2));

        ResponseEntity<?> res = controller.incidents(user, "904f8213-cabb-4591-b6e4-2cb80ac93158", null, 0);

        assertEquals(200, res.getStatusCode().value());
        verify(investigations).backfill(List.of(1L), SreController.BACKFILL_PER_REQUEST);
        assertEquals(2, ((List<?>) ((Map<?, ?>) res.getBody()).get("items")).size());
    }

    @Test
    void anAccountOfTheSameClientTheUserMayNotOpenIsNotFound() {
        ResponseEntity<?> res = controller.incidents(user, "111111111111", null, 0);

        assertEquals(404, res.getStatusCode().value());
        verifyNoInteractions(incidentService, investigations);
    }

    @Test
    void anotherClientsAccountIsNotFound() {
        ResponseEntity<?> res = controller.incidents(user, "222222222222", null, 0);
        assertEquals(404, res.getStatusCode().value());
        verifyNoInteractions(incidentService, investigations);
    }

    @Test
    void anIncidentXamPulseRefusesIsNotFoundAndNeverInvestigated() {
        when(incidentService.get(user, 9L)).thenThrow(XamPulseException.notFound());

        assertEquals(404, controller.incident(user, 9L).getStatusCode().value());
        assertEquals(404, controller.investigate(user, 9L).getStatusCode().value());
        verify(investigations, never()).rerun(anyLong());
        verify(investigations, never()).find(anyLong());
    }

    @Test
    void aReadableIncidentReturnsItsInvestigation() {
        when(incidentService.get(user, 1L)).thenReturn(incident(1, "OPEN"));
        XamaiInvestigation inv = new XamaiInvestigation();
        inv.setIncidentId(1L);
        inv.setStatus("DONE");
        inv.setProbableCause("A cron job saturated CPU.");
        inv.setConfidence("MEDIUM");
        inv.setReport("Probable cause: A cron job saturated CPU.");
        inv.setSourcesJson("[{\"title\":\"High CPU on a host\",\"section\":\"How to check\",\"source\":\"x\"}]");
        when(investigations.find(1L)).thenReturn(Optional.of(inv));

        ResponseEntity<?> res = controller.incident(user, 1L);

        assertEquals(200, res.getStatusCode().value());
        Map<?, ?> investigation = (Map<?, ?>) ((Map<?, ?>) res.getBody()).get("investigation");
        assertEquals("A cron job saturated CPU.", investigation.get("probableCause"));
        assertEquals(1, ((List<?>) investigation.get("sources")).size());
    }

    @Test
    void notSignedInIsUnauthorised() {
        assertEquals(401, controller.incidents(null, "x", null, 0).getStatusCode().value());
        assertEquals(401, controller.incident(null, 1L).getStatusCode().value());
        assertEquals(401, controller.investigate(null, 1L).getStatusCode().value());
    }

    // ─── Security incidents ──────────────────────────────────────

    private static XpIncident withOrigin(long id, String origin) {
        return new XpIncident(id, 42L, "Security: SSH brute force", "HIGH", "OPEN", Instant.now(), null, null,
                List.of(), List.of("i-web-1"), null, List.of(), origin);
    }

    @Test
    void theOriginFilterPassesThrough() {
        when(incidentService.list(eq(user), eq(List.of(42L)), any(), eq("SECURITY"), anyInt(), anyInt()))
                .thenReturn(new XpPage<>(List.of(withOrigin(1, "SECURITY")), 0, 25, 1));

        ResponseEntity<?> res = controller.incidents(user, "904f8213-cabb-4591-b6e4-2cb80ac93158", "OPEN", 0, "SECURITY");

        assertEquals(200, res.getStatusCode().value());
        verify(incidentService).list(user, List.of(42L), "OPEN", "SECURITY", 0, SreController.PAGE_SIZE);
        verify(incidentService, never()).list(any(), any(), any(), anyInt(), anyInt());
        // No origin: the unchanged call.
        when(incidentService.list(eq(user), eq(List.of(42L)), any(), anyInt(), anyInt()))
                .thenReturn(new XpPage<>(List.of(), 0, 25, 0));
        controller.incidents(user, "904f8213-cabb-4591-b6e4-2cb80ac93158", null, 0, " ");
        verify(incidentService).list(user, List.of(42L), null, 0, SreController.PAGE_SIZE);
    }

    @Test
    void anUnknownOriginIsABadRequest() {
        when(incidentService.list(eq(user), eq(List.of(42L)), any(), eq("NOPE"), anyInt(), anyInt()))
                .thenThrow(XamPulseException.invalid("Unknown incident type."));

        ResponseEntity<?> res = controller.incidents(user, "904f8213-cabb-4591-b6e4-2cb80ac93158", null, 0, "NOPE");

        assertEquals(400, res.getStatusCode().value());
        assertEquals("Unknown incident type.", ((Map<?, ?>) res.getBody()).get("error"));
    }

    @Test
    void originFilterOnAnInaccessibleAccountOfTheSameClientIsNotFound() {
        ResponseEntity<?> res = controller.incidents(user, "111111111111", null, 0, "SECURITY");

        assertEquals(404, res.getStatusCode().value());
        verifyNoInteractions(incidentService, investigations);
    }

    @Test
    void theSecurityBlockIsOnlyForSecurityIncidents() {
        com.xammer.cloud.xampulse.service.alert.SecurityIncidentFindings findings =
                mock(com.xammer.cloud.xampulse.service.alert.SecurityIncidentFindings.class);
        com.xammer.cloud.xampulse.repository.XpIncidentRepository rows =
                mock(com.xammer.cloud.xampulse.repository.XpIncidentRepository.class);
        controller.setSecurityFindings(findings);
        controller.setIncidentRows(rows);
        com.xammer.cloud.xampulse.domain.XpIncident row = new com.xammer.cloud.xampulse.domain.XpIncident();
        row.setId(1L);
        row.setCloudAccountId(42L);
        row.setOrigin("SECURITY");
        when(rows.findById(1L)).thenReturn(Optional.of(row));
        when(findings.linked(eq(row), anyInt())).thenReturn(List.of(Map.of("source", "GuardDuty", "title", "SSH brute force")));
        when(incidentService.get(user, 1L)).thenReturn(withOrigin(1, "SECURITY"));
        when(incidentService.get(user, 2L)).thenReturn(withOrigin(2, "RULE"));

        Map<?, ?> security = (Map<?, ?>) ((Map<?, ?>) controller.incident(user, 1L).getBody()).get("security");
        assertEquals(1, ((List<?>) security.get("findings")).size());
        assertEquals(null, ((Map<?, ?>) controller.incident(user, 2L).getBody()).get("security"));

        // A row whose account differs from the incident the user may read is never shown.
        row.setCloudAccountId(43L);
        assertEquals(null, ((Map<?, ?>) controller.incident(user, 1L).getBody()).get("security"));
        verify(findings, org.mockito.Mockito.times(1)).linked(any(), anyInt());
        verify(rows, never()).findById(2L);
    }

    @Test
    void withoutTheFindingsBeanThereIsNoSecurityBlock() {
        when(incidentService.get(user, 1L)).thenReturn(withOrigin(1, "SECURITY"));
        assertEquals(null, ((Map<?, ?>) controller.incident(user, 1L).getBody()).get("security"));
    }
}
