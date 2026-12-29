package com.xammer.cloud.service.kytte;

import com.xammer.cloud.domain.KytteCustomer;
import com.xammer.cloud.domain.KytteCustomerKey;
import com.xammer.cloud.repository.KytteCustomerKeyRepository;
import com.xammer.cloud.repository.KytteCustomerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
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
    /** Xammer's own key, as kytte.protected-key-ids names it. */
    private static final String PROTECTED = "own-key-1";

    @BeforeEach
    void setUp() {
        customers = mock(KytteCustomerRepository.class);
        keys = mock(KytteCustomerKeyRepository.class);
        kytte = mock(KytteAgentKeyClient.class);
        service = new KytteCustomerService(customers, keys, kytte, new PendingKytteGroupGateway(), "https://connect.kytte.ai", PROTECTED);
        acme = new KytteCustomer();
        acme.setId(1L);
        acme.setName("Acme Retail");
        acme.setPlan(KytteCustomer.Plan.GROWTH);
        acme.setStatus(KytteCustomer.Status.ACTIVE);
        acme.setAgentLimit(2);
        when(customers.findById(1L)).thenReturn(Optional.of(acme));
        when(customers.findByIdForUpdate(1L)).thenReturn(Optional.of(acme));
        when(kytte.configured()).thenReturn(true);
        when(kytte.list()).thenReturn(List.of());
        when(keys.findByCustomerIdOrderByCreatedAtDesc(anyLong())).thenReturn(List.of());
        when(keys.save(any())).thenAnswer(i -> i.getArgument(0));
        when(keys.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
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
        verify(keys).saveAndFlush(org.mockito.ArgumentMatchers.argThat((KytteCustomerKey k) ->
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
        when(keys.saveAndFlush(any())).thenThrow(new RuntimeException("db down"));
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

    private static KytteAgentKeyClient.KeyInfo info(String id, String name) {
        return new KytteAgentKeyClient.KeyInfo(id, name, "kyt_", null, null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void neverOffersXammersOwnKeyToACustomer() {
        when(customers.findAllByOrderByNameAsc()).thenReturn(List.of(acme));
        when(kytte.list()).thenReturn(List.of(info(PROTECTED, "XamAi-Sre-Chat"), info("k-2", "acme-made-in-kytte")));
        List<Map<String, Object>> unlinked = (List<Map<String, Object>>) service.overview().get("unlinkedKeys");
        assertThat(unlinked).extracting(m -> m.get("kytteKeyId")).containsExactly("k-2");
    }

    @Test
    void refusesToLinkXammersOwnKey() {
        when(kytte.list()).thenReturn(List.of(info(PROTECTED, "XamAi-Sre-Chat")));
        assertThatThrownBy(() -> service.linkKey(1L, PROTECTED, "", 9L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Xammer's own");
        verify(keys, never()).saveAndFlush(any());
    }

    @Test
    void refusesToRevokeXammersOwnKeyEvenIfItWasLinkedBefore() {
        KytteCustomerKey k = new KytteCustomerKey();
        k.setId(5L);
        k.setCustomerId(1L);
        k.setKytteKeyId(PROTECTED);
        when(keys.findByIdAndCustomerId(5L, 1L)).thenReturn(Optional.of(k));
        assertThatThrownBy(() -> service.revokeKey(1L, 5L, 9L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Xammer's own");
        verify(kytte, never()).revoke(any());
        assertThat(k.getRevokedAt()).isNull();
    }

    @Test
    void linkingAKeyCountsTowardsTheLimit() {
        when(keys.countByCustomerIdAndRevokedAtIsNull(1L)).thenReturn(2L);
        when(kytte.list()).thenReturn(List.of(info("k-2", "acme-made-in-kytte")));
        assertThatThrownBy(() -> service.linkKey(1L, "k-2", "", 9L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("limit");
    }

    @Test
    void aKeyLinkedByAnotherRequestAMomentAgoIsAConflictNotAnError() {
        when(kytte.list()).thenReturn(List.of(info("k-2", "acme-made-in-kytte")));
        when(keys.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_kytte_customer_key_kytte_id"));
        assertThatThrownBy(() -> service.linkKey(1L, "k-2", "", 9L))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void everyWriteLocksTheCustomerRowFirst() {
        when(kytte.create(any())).thenReturn(new KytteAgentKeyClient.CreatedKey("k-1", "n", "p", null, "s"));
        service.createKey(1L, "support", null, 9L);
        verify(customers).findByIdForUpdate(1L);
        verify(customers, never()).findById(1L);
    }

    @Test
    void aDuplicateCustomerNameRaceIsAConflict() {
        when(customers.existsByNameIgnoreCase(any())).thenReturn(false);
        when(customers.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_kytte_customer_name"));
        assertThatThrownBy(() -> service.create(new KytteCustomerService.CustomerInput("Acme Retail", null, null, null, null, null), 9L))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }
}
