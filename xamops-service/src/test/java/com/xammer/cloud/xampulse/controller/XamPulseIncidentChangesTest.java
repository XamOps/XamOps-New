package com.xammer.cloud.xampulse.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.exception.XamPulseExceptionHandler;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.change.ChangeRankingService;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /alerts/incidents/{id}/changes reads the incident through IncidentService (the user's accessible accounts) and
 * ranks only that incident's account. Account 7 is the user's; 9 belongs to the same client but the user may not see
 * it; 8 belongs to another client.
 */
class XamPulseIncidentChangesTest {

    private static final Instant OPENED = Instant.parse("2026-12-29T10:00:00Z");

    private final ChangeRankingService ranking = mock(ChangeRankingService.class);
    private final Map<Long, XpIncident> stored = Map.of(42L, incident(42L, 7L), 43L, incident(43L, 8L), 44L, incident(44L, 9L));
    private MockMvc mvc;

    private static XpIncident incident(Long id, Long accountId) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(accountId);
        i.setTitle("High CPU");
        i.setSeverity("HIGH");
        i.setState("OPEN");
        i.setOpenedAt(OPENED);
        i.setSummaryJson("{\"ruleIds\":[5],\"instanceIds\":[\"i-0abc1234def567890\"],\"text\":\"cpu\"}");
        return i;
    }

    private static CloudAccount account(Long id) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setAwsAccountId("12345678901" + id);
        return a;
    }

    @BeforeEach
    void setUp() {
        CloudAccountAccessService access = mock(CloudAccountAccessService.class);
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        CloudAccount mine = account(7L);
        CloudAccount sameClientHidden = account(9L);
        when(accounts.findByClientId(1L)).thenReturn(List.of(mine, sameClientHidden));
        when(access.canAccess(any(), eq(mine))).thenReturn(true);
        when(access.canAccess(any(), eq(sameClientHidden))).thenReturn(false);
        XpIncidentRepository repo = mock(XpIncidentRepository.class);
        when(repo.findByIdAndCloudAccountIdIn(anyLong(), any())).thenAnswer(inv -> {
            XpIncident i = stored.get(inv.<Long>getArgument(0));
            Collection<Long> allowed = inv.getArgument(1);
            return i != null && allowed.contains(i.getCloudAccountId()) ? Optional.of(i) : Optional.empty();
        });
        IncidentService incidents = new IncidentService(repo, mock(XpIncidentEventRepository.class),
                new XamPulseAccessGuard(access, accounts), new ObjectMapper().registerModule(new JavaTimeModule()));
        mvc = MockMvcBuilders.standaloneSetup(new XamPulseIncidentChangesController(incidents, ranking))
                .setControllerAdvice(new XamPulseExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
        ClientUserDetails user = new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static RankedChange ranked(String id, String title, double score, boolean after) {
        ChangeEvent c = new ChangeEvent(id, 7L, OPENED.minusSeconds(720), "DEPLOY_API", "DEPLOY", "SUCCEEDED", title,
                "checkout-api", "prod", "v1.42", "3f9c2ab", "acme/shop", "dev@example.com", "us-east-1",
                List.of("i-0abc1234def567890"), "https://github.com/acme/shop/actions/runs/123", "");
        return new RankedChange(c, score, 0.9, 1.0, 0.85, 0, "SERVICE", after, false, 12,
                "Deployed 12 min before the first alert, on the same service");
    }

    @Test
    void theUsersIncidentGetsItsAccountsRankedChangesWithTheActor() throws Exception {
        when(ranking.rankForAccount(eq(7L), any(), eq(OPENED), any(), eq(42L), eq(5))).thenReturn(new ChangeRankingService.IncidentChanges(
                OPENED, OPENED.minusSeconds(7200), OPENED.plusSeconds(300), 3, List.of(ranked("c1", "Deploy checkout-api v1.42", 0.8234, false))));
        mvc.perform(get("/api/xamops/xampulse/alerts/incidents/42/changes").param("accountId", "8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.incidentId").value(42))
                .andExpect(jsonPath("$.accountId").value(7))
                .andExpect(jsonPath("$.considered").value(3))
                .andExpect(jsonPath("$.firstAlertAt").exists())
                .andExpect(jsonPath("$.from").exists())
                .andExpect(jsonPath("$.to").exists())
                .andExpect(jsonPath("$.changes.length()").value(1))
                .andExpect(jsonPath("$.changes[0].changeId").value("c1"))
                .andExpect(jsonPath("$.changes[0].title").value("Deploy checkout-api v1.42"))
                .andExpect(jsonPath("$.changes[0].source").value("DEPLOY_API"))
                .andExpect(jsonPath("$.changes[0].actor").value("dev@example.com"))
                .andExpect(jsonPath("$.changes[0].url").value("https://github.com/acme/shop/actions/runs/123"))
                .andExpect(jsonPath("$.changes[0].minutesBefore").value(12))
                .andExpect(jsonPath("$.changes[0].afterIncidentStarted").value(false))
                .andExpect(jsonPath("$.changes[0].overlapping").value(false))
                .andExpect(jsonPath("$.changes[0].scope").value("SERVICE"))
                .andExpect(jsonPath("$.changes[0].score").value(0.82))
                .andExpect(jsonPath("$.changes[0].reason").value("Deployed 12 min before the first alert, on the same service"));
        // The account and hosts are the stored incident's; the accountId request parameter is ignored.
        verify(ranking).rankForAccount(eq(7L), eq(List.of("i-0abc1234def567890")), eq(OPENED), any(), eq(42L), eq(5));
    }

    @Test
    void awsChangesThatCouldNotBeReadAreANoteAndTheCardStillLoads() throws Exception {
        when(ranking.rankForAccount(eq(7L), any(), eq(OPENED), any(), eq(42L), eq(5))).thenReturn(new ChangeRankingService.IncidentChanges(
                OPENED, OPENED.minusSeconds(7200), OPENED.plusSeconds(300), 1, List.of(ranked("c1", "Deploy checkout-api v1.42", 0.8, false)),
                List.of("AWS changes could not be read: the XamOps role is not allowed to call cloudtrail:LookupEvents in this account")));
        mvc.perform(get("/api/xamops/xampulse/alerts/incidents/42/changes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changes.length()").value(1))
                .andExpect(jsonPath("$.notes.length()").value(1))
                .andExpect(jsonPath("$.notes[0]").value(
                        "AWS changes could not be read: the XamOps role is not allowed to call cloudtrail:LookupEvents in this account"));
    }
    @Test
    void anotherClientsIncidentIs404AndNothingIsRanked() throws Exception {
        mvc.perform(get("/api/xamops/xampulse/alerts/incidents/43/changes"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("XP_NOT_FOUND"));
        verifyNoInteractions(ranking);
    }

    @Test
    void anInaccessibleAccountOfTheSameClientIs404AndNothingIsRanked() throws Exception {
        mvc.perform(get("/api/xamops/xampulse/alerts/incidents/44/changes")).andExpect(status().isNotFound());
        mvc.perform(get("/api/xamops/xampulse/alerts/incidents/999/changes")).andExpect(status().isNotFound());
        verifyNoInteractions(ranking);
    }

    @Test
    void aStoreFailureIsTheUsualStoreUnavailableError() throws Exception {
        when(ranking.rankForAccount(any(), any(), any(), any(), any(), anyInt())).thenThrow(XamPulseException.storeUnavailable());
        mvc.perform(get("/api/xamops/xampulse/alerts/incidents/42/changes"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("XP_STORE_UNAVAILABLE"));
    }

    @Test
    void theEndpointIsForViewers() throws Exception {
        PreAuthorize pre = XamPulseIncidentChangesController.class.getMethod("changes", ClientUserDetails.class, Long.class)
                .getAnnotation(PreAuthorize.class);
        assertThat(pre).isNotNull();
        assertThat(pre.value()).isEqualTo(XamPulseRoles.VIEWER);
    }
}
