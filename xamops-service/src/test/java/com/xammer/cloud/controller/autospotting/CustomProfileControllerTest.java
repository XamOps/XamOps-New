package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.domain.autospotting.SpotPlan;
import com.xammer.cloud.repository.autospotting.SpotPlanRepository;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.core.IdempotencyService;
import com.xammer.cloud.service.autospotting.core.plan.ConfirmService;
import com.xammer.cloud.service.autospotting.core.plan.PlanService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The custom profile's request shape: parameters travel only with profileId=custom, and the hash covers them. */
class CustomProfileControllerTest {
    private final PlanService planService = mock(PlanService.class);
    private final IdempotencyService idempotency = mock(IdempotencyService.class);
    private final CloudAccountAccessService access = mock(CloudAccountAccessService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        account.setProvider("AWS");
        when(access.requireAccess(any(), eq(7L))).thenReturn(account);
        when(idempotency.requireKey("k1")).thenReturn("k1");
        when(idempotency.hash(any())).thenAnswer(i -> "h:" + i.getArgument(0));
        SpotPlan plan = new SpotPlan();
        plan.setId(UUID.randomUUID());
        plan.setGroupId(UUID.randomUUID());
        plan.setCloudAccountId(7L);
        plan.setKind(OperationKind.ENABLE);
        plan.setStatus(SpotPlan.PlanStatus.OPEN);
        plan.setFromState(GroupState.UNMANAGED);
        plan.setVersion(1);
        plan.setSchemaVersion(1);
        plan.setLiveFingerprint("fp");
        plan.setBody("{\"target\":{}}");
        plan.setWarningIds("[]");
        plan.setCreatedBy("owner");
        plan.setCreatedAt(Instant.now());
        plan.setExpiresAt(Instant.now().plusSeconds(600));
        when(planService.createPlan(any(), any(), any())).thenReturn(plan);
        PlanController controller = new PlanController(access, planService, mock(ConfirmService.class), idempotency,
                mock(SpotPlanRepository.class));
        com.xammer.cloud.security.ClientUserDetails principal = new com.xammer.cloud.security.ClientUserDetails(
                "user@example.com", "pw", java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                "ROLE_USER")), 10L, 500L, "tenant-a");
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal, null,
                        principal.getAuthorities()));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver())
                .build();
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    private static final String REF = "\"groupRef\":\"us-east-1/asg\"";
    private org.springframework.test.web.servlet.ResultActions post(String json) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/autospotting/v2/accounts/7/plans")
                .header("Idempotency-Key", "k1").contentType(MediaType.APPLICATION_JSON).content(json));
    }
    private void assertRefused(String json, String code) {
        assertThatThrownBy(() -> post(json)).hasRootCauseInstanceOf(
                com.xammer.cloud.service.autospotting.core.AutoSpottingApiException.class)
                .rootCause().extracting("code").isEqualTo(code);
        org.mockito.Mockito.verifyNoInteractions(planService);
    }
    @Test
    void customSettingsReachThePlanServiceAndTheHashCoversThem() throws Exception {
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"custom\",\"custom\":{\"onDemandBase\":2,"
                + "\"onDemandPercentageAboveBase\":25,\"instanceTypes\":[\"m5.large\",\"m5a.large\"]}}")
                .andExpect(status().isCreated());
        ArgumentCaptor<PlanService.CreateCommand> cmd = ArgumentCaptor.forClass(PlanService.CreateCommand.class);
        verify(planService).createPlan(any(), any(), cmd.capture());
        assertThat(cmd.getValue().customJson())
                .isEqualTo("{\"base\":2,\"instanceTypes\":[\"m5.large\",\"m5a.large\"],\"percentAboveBase\":25}");
        assertThat(cmd.getValue().requestSha256()).contains("custom");
    }
    @Test
    void aNamedProfileRequestHasNoCustomJsonAndKeepsItsOldHash() throws Exception {
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"balanced\"}").andExpect(status().isCreated());
        ArgumentCaptor<PlanService.CreateCommand> cmd = ArgumentCaptor.forClass(PlanService.CreateCommand.class);
        verify(planService).createPlan(any(), any(), cmd.capture());
        assertThat(cmd.getValue().customJson()).isNull();
        assertThat(cmd.getValue().requestSha256()).doesNotContain("custom");
    }
    @Test
    void theCustomProfileNeedsItsSettingsAndTheSettingsNeedTheCustomProfile() {
        assertRefused("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"custom\"}", "CUSTOM_PROFILE_INVALID");
        assertRefused("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"balanced\",\"custom\":{\"onDemandBase\":1,"
                + "\"onDemandPercentageAboveBase\":0}}", "CUSTOM_PROFILE_INVALID");
    }
    @Test
    void customAppliesToEnableAndProfileChangeOnly() {
        assertRefused("{\"kind\":\"CONFIG_APPLY\"," + REF + ",\"profileId\":\"custom\",\"custom\":{\"onDemandBase\":1,"
                + "\"onDemandPercentageAboveBase\":0}}", "CUSTOM_PROFILE_INVALID");
    }
    @Test
    void aZeroBaseWithAnOnDemandShareIsRefusedBecauseTheFloorIsOneUnlessItIsFullSpot() {
        assertRefused("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"custom\",\"custom\":{\"onDemandBase\":0,"
                + "\"onDemandPercentageAboveBase\":30}}", "CUSTOM_FLOOR");
    }
    @Test
    void outOfRangeValuesAndMalformedTypesAreRejectedByValidation() throws Exception {
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"custom\",\"custom\":{\"onDemandBase\":1,"
                + "\"onDemandPercentageAboveBase\":101}}").andExpect(status().isBadRequest());
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"custom\",\"custom\":{\"onDemandBase\":1,"
                + "\"onDemandPercentageAboveBase\":10,\"instanceTypes\":[\"not a type\"]}}").andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(planService);
    }

    @Test
    void chosenTypesOnAStandardProfileReachThePlanServiceAndChangeTheHash() throws Exception {
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"balanced\",\"options\":{\"instanceTypes\":[\"m5.large\",\"m6i.large\"]}}")
                .andExpect(status().isCreated());
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"balanced\",\"options\":{\"instanceTypes\":[\"m5.large\",\"m5a.large\"]}}")
                .andExpect(status().isCreated());
        ArgumentCaptor<PlanService.CreateCommand> cmd = ArgumentCaptor.forClass(PlanService.CreateCommand.class);
        verify(planService, org.mockito.Mockito.times(2)).createPlan(any(), any(), cmd.capture());
        assertThat(cmd.getAllValues().get(0).customJson()).isEqualTo("{\"instanceTypes\":[\"m5.large\",\"m6i.large\"]}");
        assertThat(cmd.getAllValues().get(0).requestSha256()).isNotEqualTo(cmd.getAllValues().get(1).requestSha256());
    }
    @Test
    void anEmptyTypeListIsPassedOnSoThePlanCanForgetTheRememberedChoice() throws Exception {
        post("{\"kind\":\"PROFILE_CHANGE\"," + REF + ",\"profileId\":\"balanced\",\"options\":{\"instanceTypes\":[]}}")
                .andExpect(status().isCreated());
        ArgumentCaptor<PlanService.CreateCommand> cmd = ArgumentCaptor.forClass(PlanService.CreateCommand.class);
        verify(planService).createPlan(any(), any(), cmd.capture());
        assertThat(cmd.getValue().customJson()).isEqualTo("{\"instanceTypes\":[]}");
    }
    @Test
    void forTheCustomProfileItsOwnTypesWinAndTheOptionIsTheFallback() throws Exception {
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"custom\",\"custom\":{\"onDemandBase\":1,"
                + "\"onDemandPercentageAboveBase\":0,\"instanceTypes\":[\"m5.large\",\"m5a.large\"]},"
                + "\"options\":{\"instanceTypes\":[\"m5.large\",\"m6i.large\"]}}").andExpect(status().isCreated());
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"custom\",\"custom\":{\"onDemandBase\":1,"
                + "\"onDemandPercentageAboveBase\":0},\"options\":{\"instanceTypes\":[\"m5.large\",\"m6i.large\"]}}")
                .andExpect(status().isCreated());
        ArgumentCaptor<PlanService.CreateCommand> cmd = ArgumentCaptor.forClass(PlanService.CreateCommand.class);
        verify(planService, org.mockito.Mockito.times(2)).createPlan(any(), any(), cmd.capture());
        assertThat(cmd.getAllValues().get(0).customJson()).contains("m5a.large").doesNotContain("m6i.large");
        assertThat(cmd.getAllValues().get(1).customJson()).contains("m6i.large");
    }
    @Test
    void typesOnAnyKindButEnableAndProfileChangeAreRefused() {
        assertRefused("{\"kind\":\"REVERT\"," + REF + ",\"options\":{\"instanceTypes\":[\"m5.large\",\"m5a.large\"]}}",
                "INSTANCE_TYPES_INVALID");
        assertRefused("{\"kind\":\"CONFIG_APPLY\"," + REF + ",\"profileId\":\"balanced\",\"options\":{\"instanceTypes\":[\"m5.large\",\"m5a.large\"]}}",
                "INSTANCE_TYPES_INVALID");
    }
    @Test
    void malformedInstanceTypesInOptionsAreRejectedByValidation() throws Exception {
        post("{\"kind\":\"ENABLE\"," + REF + ",\"profileId\":\"balanced\",\"options\":{\"instanceTypes\":[\"not a type\"]}}")
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(planService);
    }
}
