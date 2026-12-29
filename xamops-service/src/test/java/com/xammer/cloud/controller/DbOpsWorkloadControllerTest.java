package com.xammer.cloud.controller;

import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.DbFindingStatus;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.exception.GlobalExceptionHandler;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.DbFindingStatusRepository;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import com.xammer.cloud.repository.UserRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.DbOpsWorkloadService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** SEC-1 for the workload endpoints, and the shared finding marks. */
class DbOpsWorkloadControllerTest {

    private static final String AWS_ID = "111111111111";

    private DbFindingStatusRepository statusRepo;
    private DbOpsWorkloadService workload;
    private MockMvc mvc;

    private final ClientUserDetails owner = new ClientUserDetails("owner@example.com", "pw",
            List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 10L, 500L, "tenant-a");
    private final ClientUserDetails outsider = new ClientUserDetails("outsider@example.com", "pw",
            List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 99L, 600L, "tenant-b");

    @BeforeEach
    void setUp() {
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        UserRepository users = mock(UserRepository.class);
        UserCloudAccountAccessRepository grants = mock(UserCloudAccountAccessRepository.class);
        statusRepo = mock(DbFindingStatusRepository.class);
        workload = mock(DbOpsWorkloadService.class);

        Client client10 = new Client();
        client10.setId(10L);
        CloudAccount aws = new CloudAccount();
        aws.setId(1L);
        aws.setProvider("AWS");
        aws.setAwsAccountId(AWS_ID);
        aws.setClient(client10);
        when(accounts.findByProviderAccountId(AWS_ID)).thenReturn(Optional.of(aws));
        when(users.findById(500L)).thenReturn(Optional.of(new User()));
        when(users.findById(600L)).thenReturn(Optional.of(new User()));
        when(grants.findCloudAccountIdsByUserId(anyLong())).thenReturn(List.of());

        DbOpsWorkloadController controller = new DbOpsWorkloadController(workload, statusRepo,
                new CloudAccountAccessService(users, grants, accounts));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new MappingJackson2HttpMessageConverter())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void as(ClientUserDetails p) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    @Test
    void anotherTenantGets403OnEveryEndpoint() throws Exception {
        as(outsider);
        mvc.perform(get("/api/dbops/aws/" + AWS_ID + "/agent-active-sessions")).andExpect(status().isForbidden());
        mvc.perform(get("/api/dbops/aws/" + AWS_ID + "/agent-query-stats-window")).andExpect(status().isForbidden());
        mvc.perform(get("/api/dbops/aws/" + AWS_ID + "/agent-query-samples")).andExpect(status().isForbidden());
        mvc.perform(get("/api/dbops/aws/" + AWS_ID + "/finding-status")).andExpect(status().isForbidden());
        mvc.perform(put("/api/dbops/aws/" + AWS_ID + "/finding-status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fixId\":\"x\",\"status\":\"done\"}")).andExpect(status().isForbidden());
        verifyNoInteractions(workload);
        verify(statusRepo, never()).save(any());
    }

    @Test
    void aFailedReadIsA500NotAnEmptyList() throws Exception {
        as(owner);
        when(workload.getActiveSessions(any(), anyInt())).thenThrow(new RuntimeException("bad json"));
        mvc.perform(get("/api/dbops/aws/" + AWS_ID + "/agent-active-sessions?hours=24")).andExpect(status().isInternalServerError());
    }

    @Test
    void markingDoneRecordsWhoAndWhen() throws Exception {
        as(owner);
        when(statusRepo.findByCloudAccountIdAndFixId(1L, "db-1|vacuum|t")).thenReturn(Optional.empty());
        when(statusRepo.save(any())).thenAnswer(i -> i.getArgument(0));

        mvc.perform(put("/api/dbops/aws/" + AWS_ID + "/finding-status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fixId\":\"db-1|vacuum|t\",\"status\":\"done\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("done"))
                .andExpect(jsonPath("$.by").value("owner@example.com"));

        ArgumentCaptor<DbFindingStatus> saved = ArgumentCaptor.forClass(DbFindingStatus.class);
        verify(statusRepo).save(saved.capture());
        assertThat(saved.getValue().getCloudAccountId()).isEqualTo(1L);
        assertThat(saved.getValue().getMarkedByUserId()).isEqualTo(500L);
        assertThat(saved.getValue().getSnoozedUntil()).isNull();
    }

    @Test
    void snoozeSetsAnEndDateAndOpenRemovesTheMark() throws Exception {
        as(owner);
        when(statusRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        mvc.perform(put("/api/dbops/aws/" + AWS_ID + "/finding-status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fixId\":\"f\",\"status\":\"snoozed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.until").exists());

        DbFindingStatus row = new DbFindingStatus();
        when(statusRepo.findByCloudAccountIdAndFixId(1L, "f")).thenReturn(Optional.of(row));
        mvc.perform(put("/api/dbops/aws/" + AWS_ID + "/finding-status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fixId\":\"f\",\"status\":\"open\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("open"));
        verify(statusRepo).delete(row);
    }

    @Test
    void badInputIsRejected() throws Exception {
        as(owner);
        mvc.perform(put("/api/dbops/aws/" + AWS_ID + "/finding-status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fixId\":\"f\",\"status\":\"deleted\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/dbops/aws/" + AWS_ID + "/finding-status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fixId\":\"" + "x".repeat(401) + "\",\"status\":\"done\"}")).andExpect(status().isBadRequest());
        verify(statusRepo, never()).save(any());
    }
}
