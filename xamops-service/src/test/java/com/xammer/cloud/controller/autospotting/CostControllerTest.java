package com.xammer.cloud.controller.autospotting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto.Figure;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.cost.AutoSpottingCostService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** FEAT-003: the cost endpoint checks account access first, is never cached and keeps the documented JSON shape. */
class CostControllerTest {

    private final CloudAccountAccessService access = mock(CloudAccountAccessService.class);
    private final AutoSpottingCostService cost = mock(AutoSpottingCostService.class);
    private final CostController controller = new CostController(access, cost);
    private final ClientUserDetails user = new ClientUserDetails("owner", "x",
            List.of(new SimpleGrantedAuthority("ROLE_USER")), 7L, 100L, "t");
    private final CloudAccount account = new CloudAccount();

    CostControllerTest() {
        account.setId(7L);
    }

    @Test
    void returnsTheViewOfTheGuardResolvedAccount_noStore() throws Exception {
        when(access.requireAccess(user, 7L)).thenReturn(account);
        Instant asOf = Instant.parse("2026-12-23T12:00:00Z");
        Map<String, Figure> periods = new LinkedHashMap<>();
        periods.put("TODAY", new Figure("PRICED", "ESTIMATE", null, new CostViewDto.Money("1.6000", "USD"),
                new CostViewDto.Money("0.8800", "USD"), new CostViewDto.Money("0.7200", "USD"),
                new java.math.BigDecimal("45.0"), asOf));
        periods.put("MONTH_TO_DATE", new Figure("NOT_PRICED", "ESTIMATE", "Platform unknown", null, null, null, null,
                asOf));
        CostViewDto view = new CostViewDto("USD", "ESTIMATE", asOf, periods, List.of(), List.of(),
                new CostViewDto.Ledger(false, null, null, "Ledger is off in this environment"));
        when(cost.view(account)).thenReturn(view);

        ResponseEntity<CostViewDto> res = controller.cost(7L, user);

        assertThat(res.getHeaders().getCacheControl()).contains("no-store");
        String json = new ObjectMapper().registerModule(new JavaTimeModule()).writeValueAsString(res.getBody());
        assertThat(json).contains("\"currency\":\"USD\"", "\"basis\":\"ESTIMATE\"", "\"TODAY\":{\"status\":\"PRICED\"",
                "\"onDemandCost\":{\"amount\":\"1.6000\",\"currency\":\"USD\"}", "\"savedPercent\":45.0",
                "\"reason\":\"Platform unknown\"", "\"ledger\":{\"enabled\":false,\"mtd\":null");
    }

    @Test
    void anAccountTheUserCannotReadIsRefusedBeforeAnyCostWork() {
        when(access.requireAccess(user, 9L)).thenThrow(new AccessDeniedException("no"));
        assertThatThrownBy(() -> controller.cost(9L, user)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(cost);
    }
}
