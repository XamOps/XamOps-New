package com.xammer.billops.controller;

import com.xammer.billops.config.SecurityConfig;
import com.xammer.billops.config.multitenancy.ImpersonationJwtFilter;
import com.xammer.billops.dto.AccountBillingDefaultsDto;
import com.xammer.billops.security.CustomAuthenticationSuccessHandler;
import com.xammer.billops.security.CustomUserDetailsService;
import com.xammer.billops.security.TrialEnforcementFilter;
import com.xammer.billops.service.AccountBillingDefaultsException;
import com.xammer.billops.service.AccountBillingDefaultsService;
import com.xammer.billops.service.InvoiceManagementService;
import com.xammer.billops.service.upload.UploadedBillDraftService;
import com.xammer.cloud.security.ClientUserDetails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The "Manage accounts" endpoints: routed beside the invoice API without colliding with
 * {@code GET /api/admin/invoices/{id}}, restricted to full BillOps admins and super admins,
 * and returning the service's message with its status when a request is refused.
 *
 * <p>Runs the real {@link SecurityConfig} chains, like {@link AdminInvoiceControllerHoldingCostTest}.
 */
@SpringJUnitWebConfig(AccountBillingDefaultsControllerTest.TestConfig.class)
@TestPropertySource(properties = "app.impersonation.secret-key=" + AdminInvoiceControllerHoldingCostTest.SECRET)
class AccountBillingDefaultsControllerTest {

    private static final String ORIGIN = "https://live.xamops.com";

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, ImpersonationJwtFilter.class, TrialEnforcementFilter.class,
            AccountBillingDefaultsController.class, AdminInvoiceController.class})
    static class TestConfig {
    }

    @MockitoBean
    private CustomAuthenticationSuccessHandler authenticationSuccessHandler;
    @MockitoBean
    private CustomUserDetailsService userDetailsService;
    @MockitoBean
    private StringRedisTemplate redisTemplate;
    @MockitoBean
    private AccountBillingDefaultsService service;
    /** Collaborators of AdminInvoiceController, loaded so its "/{id}" route competes for the paths. */
    @MockitoBean
    private InvoiceManagementService invoiceManagementService;
    @MockitoBean
    private UploadedBillDraftService uploadedBillDraftService;

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private static RequestPostProcessor sessionUser(String role) {
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(role));
        ClientUserDetails user = new ClientUserDetails("user", null, authorities, null, 7L);
        return authentication(new UsernamePasswordAuthenticationToken(user, null, authorities));
    }

    private static AccountBillingDefaultsDto omni(String pct) {
        return new AccountBillingDefaultsDto(42L, "Omni TTL", "036440838380", "AWS", "Omni", false,
                pct == null ? null : new BigDecimal(pct), null, List.of());
    }

    @Test
    void listIsRoutedHereNotToTheInvoiceById() throws Exception {
        when(service.listAccounts()).thenReturn(List.of(omni("10.00")));

        mvc.perform(get("/api/admin/invoices/account-defaults").with(sessionUser("ROLE_BILLOPS_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].cloudAccountId").value(42))
                .andExpect(jsonPath("$[0].discountPercent").value(10.00));

        verifyNoInteractions(invoiceManagementService);
    }

    @Test
    void setDiscountReturnsTheAccount() throws Exception {
        when(service.setDiscount(eq(42L), any())).thenReturn(omni("12.50"));

        mvc.perform(put("/api/admin/invoices/account-defaults/42/discount")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"percentage\":12.5}")
                        .with(sessionUser("ROLE_SUPER_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.discountPercent").value(12.50));

        verify(service).setDiscount(42L, new BigDecimal("12.5"));
    }

    @Test
    void refusalReturnsItsStatusAndMessage() throws Exception {
        when(service.setDiscount(eq(42L), any())).thenThrow(new AccountBillingDefaultsException(
                HttpStatus.BAD_REQUEST, "Discount must be between 0 and 100 percent."));

        mvc.perform(put("/api/admin/invoices/account-defaults/42/discount")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"percentage\":101}")
                        .with(sessionUser("ROLE_BILLOPS_ADMIN")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Discount must be between 0 and 100 percent."));
    }

    @Test
    void saveAsAccountDefaultPassesTheChoicesAndReturnsCounts() throws Exception {
        when(service.saveRatesFromInvoice(eq(500L), any(), any()))
                .thenReturn(new AccountBillingDefaultsDto.SavedFromInvoice(omni(null), 2, 1, 3));

        mvc.perform(post("/api/admin/invoices/500/private-pricing/save-as-account-default")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pricingIds\":[1,3],\"keepRuleIds\":[50]}")
                        .with(sessionUser("ROLE_BILLOPS_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.saved").value(2))
                .andExpect(jsonPath("$.kept").value(1))
                .andExpect(jsonPath("$.removed").value(3));

        verify(service).saveRatesFromInvoice(500L, List.of(1L, 3L), List.of(50L));
    }

    @Test
    void previewIsReturnedWithoutSaving() throws Exception {
        when(service.previewSaveFromInvoice(500L)).thenReturn(new AccountBillingDefaultsDto.SavePreview(
                500L, 42L, "Omni TTL", 1,
                List.of(new AccountBillingDefaultsDto.DraftRate(3L, "S3 · tier", true, new BigDecimal("0.02"),
                        "GB-Mo", true, false, true, null, false)),
                List.of()));

        mvc.perform(get("/api/admin/invoices/500/private-pricing/save-as-account-default")
                        .with(sessionUser("ROLE_BILLOPS_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draftRates[0].pricingId").value(3))
                .andExpect(jsonPath("$.draftRates[0].lineScope").value(true))
                .andExpect(jsonPath("$.draftRates[0].saveable").value(true));

        verify(service, never()).saveRatesFromInvoice(any(), any(), any());
    }

    @Test
    void nonAdminIsForbidden() throws Exception {
        mvc.perform(put("/api/admin/invoices/account-defaults/42/discount")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"percentage\":10}")
                        .with(sessionUser("ROLE_BILLOPS")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/invoices/account-defaults").with(sessionUser("ROLE_BILLOPS_ADMIN_SUB")))
                .andExpect(status().isForbidden());

        verify(service, never()).setDiscount(any(), any());
        verify(service, never()).listAccounts();
    }
}
