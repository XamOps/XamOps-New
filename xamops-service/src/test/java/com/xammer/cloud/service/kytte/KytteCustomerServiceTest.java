package com.xammer.cloud.service.kytte;

import com.xammer.cloud.domain.KytteCustomer;
import com.xammer.cloud.domain.KytteCustomerKey;
import com.xammer.cloud.repository.KytteCustomerKeyRepository;
import com.xammer.cloud.repository.KytteCustomerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KytteCustomerServiceTest {

    private KytteCustomerRepository customers;
    private KytteCustomerKeyRepository keys;
    private KytteAgentKeyClient kytte;
    private KytteCustomerService service;
    private KytteCustomer acme;

    @BeforeEach
    void setUp() {
        customers = mock(KytteCustomerRepository.class);
        keys = mock(KytteCustomerKeyRepository.class);
        kytte = mock(KytteAgentKeyClient.class);
        service = new KytteCustomerService(customers, keys, kytte, new PendingKytteGroupGateway(), "https://connect.kytte.ai");
        acme = new KytteCustomer();
        acme.setId(1L);
        acme.setName("Acme Retail");
        acme.setPlan(KytteCustomer.Plan.GROWTH);
        acme.setStatus(KytteCustomer.Status.ACTIVE);
        acme.setAgentLimit(2);
        when(customers.findById(1L)).thenReturn(Optional.of(acme));
        when(kytte.configured()).thenReturn(true);
        when(kytte.list()).thenReturn(List.of());
        when(keys.findByCustomerIdOrderByCreatedAtDesc(anyLong())).thenReturn(List.of());
        when(keys.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void issuesAKeyNamedForTheCustomerAndKeepsOnlyItsIdAndPrefix() {
        when(kytte.create("acme-retail-support")).thenReturn(
                new KytteAgentKeyClient.CreatedKey("k-1", "acme-retail-support", "kyt_a_ab", null, "kyt_a_secret"));
        Map<String, Object> out = service.createKey(1L, "support", "", 9L);
        assertThat(out.get("secret")).isEqualTo("kyt_a_secret");
        @SuppressWarnings("unchecked")
        Map<String, String> setup = (Map<String, String>) out.get("setup");
        assertThat(setup.get("env")).contains("KYTTE_TOKEN=kyt_a_secret").contains("KYTTE_URL=https://connect.kytte.ai");
        assertThat(out.get("groupAssigned")).isEqualTo(false);
        verify(keys).save(org.mockito.ArgumentMatchers.argThat((KytteCustomerKey k) ->
                k.getKytteKeyId().equals("k-1") && k.getPrefix().equals("kyt_a_ab") && k.getAgentName().equals("support")));
    }

    @Test
    void refusesAKeyPastTheLimitOrForASuspendedCustomer() {
        when(keys.countByCustomerIdAndRevokedAtIsNull(1L)).thenReturn(2L);
        assertThatThrownBy(() -> service.createKey(1L, "support", null, 9L)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("limit of 2");
        when(keys.countByCustomerIdAndRevokedAtIsNull(1L)).thenReturn(0L);
        acme.setStatus(KytteCustomer.Status.SUSPENDED);
        assertThatThrownBy(() -> service.createKey(1L, "support", null, 9L)).hasMessageContaining("suspended");
        verify(kytte, never()).create(any());
    }

    @Test
    void refusesKeyNamesThatAreNotPlain() {
        for (String bad : new String[]{"", " ", "../x", "a b", "x".repeat(49)}) {
            assertThatThrownBy(() -> service.createKey(1L, bad, null, 9L)).as(bad).isInstanceOf(ResponseStatusException.class);
        }
        verify(kytte, never()).create(any());
    }

    @Test
    void revokesAKeyInKytteBeforeMarkingItRevoked() {
        KytteCustomerKey k = new KytteCustomerKey();
        k.setId(5L);
        k.setCustomerId(1L);
        k.setKytteKeyId("k-1");
        when(keys.findByIdAndCustomerId(5L, 1L)).thenReturn(Optional.of(k));
        service.revokeKey(1L, 5L, 9L);
        verify(kytte).revoke("k-1");
        assertThat(k.getRevokedAt()).isNotNull();
        assertThat(k.getRevokedByUserId()).isEqualTo(9L);
    }

    @Test
    void keepsTheKeyActiveWhenKytteRefusesTheRevoke() {
        KytteCustomerKey k = new KytteCustomerKey();
        k.setId(5L);
        k.setCustomerId(1L);
        k.setKytteKeyId("k-1");
        when(keys.findByIdAndCustomerId(5L, 1L)).thenReturn(Optional.of(k));
        doThrow(new KytteCallException("kytte_upstream_500")).when(kytte).revoke("k-1");
        assertThatThrownBy(() -> service.revokeKey(1L, 5L, 9L)).isInstanceOf(ResponseStatusException.class);
        assertThat(k.getRevokedAt()).isNull();
    }

    @Test
    void revokesTheNewKeyInKytteWhenItCannotBeSaved() {
        when(kytte.create(any())).thenReturn(new KytteAgentKeyClient.CreatedKey("k-9", "n", "p", null, "s"));
        when(keys.save(any())).thenThrow(new RuntimeException("db down"));
        assertThatThrownBy(() -> service.createKey(1L, "support", null, 9L)).isInstanceOf(ResponseStatusException.class);
        verify(kytte).revoke("k-9");
    }

    @Test
    void groupCreationNamesTheMissingKytteEndpoint() {
        assertThatThrownBy(() -> service.createGroup(1L, 9L)).isInstanceOf(KytteEndpointMissingException.class)
                .extracting(e -> ((KytteEndpointMissingException) e).endpoint()).isEqualTo("POST /v2/groups");
    }

    @Test
    void refusesToRemoveACustomerThatHoldsActiveKeys() {
        when(keys.countByCustomerIdAndRevokedAtIsNull(1L)).thenReturn(1L);
        assertThatThrownBy(() -> service.delete(1L, 9L)).hasMessageContaining("Revoke");
        verify(customers, never()).delete(any());
    }

    @Test
    void slugsCustomerNamesForKytteKeyNames() {
        assertThat(KytteCustomerService.slug("Acme Retail (EU) & Co.")).isEqualTo("acme-retail-eu-co");
        assertThat(KytteCustomerService.slug("!!!")).isEqualTo("customer");
    }
}
