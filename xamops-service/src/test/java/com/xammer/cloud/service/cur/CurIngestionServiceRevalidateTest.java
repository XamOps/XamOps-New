package com.xammer.cloud.service.cur;

import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.CurSource;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.CurSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who reads a customer-owned source that no account references yet: the operator's Revalidate
 * goes through the owner account, while the sweeps leave it alone so a refused role is not
 * re-queried (and re-alarmed) every night and on every restart.
 */
class CurIngestionServiceRevalidateTest {

    private static final String OWNER = "428574582202";

    private final CurSourceRepository curSourceRepository = mock(CurSourceRepository.class);
    private final CloudAccountRepository cloudAccountRepository = mock(CloudAccountRepository.class);
    private final CurSourceValidationService validationService = mock(CurSourceValidationService.class);

    private CurIngestionService service;
    private CloudAccount owner;

    @BeforeEach
    void setUp() {
        service = new CurIngestionService(curSourceRepository, cloudAccountRepository, validationService,
                Runnable::run);
        owner = new CloudAccount("DTPL", "ext-1", "read-only", mock(Client.class));
        owner.setAwsAccountId(OWNER);
        when(validationService.validate(any(CurSource.class), any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private static CurSource unattachedCustomerSource() {
        CurSource source = new CurSource();
        source.setId(7L);
        source.setOwnerAccountId(OWNER);
        source.setXamopsOwned(false);
        source.setStatus("FAILED");
        return source;
    }

    @Test
    void operatorRevalidate_usesTheOwnerAccount_whenNoAccountReferencesTheSource() {
        CurSource source = unattachedCustomerSource();
        when(cloudAccountRepository.findByCurSourceId(7L)).thenReturn(List.of());
        when(cloudAccountRepository.findByAwsAccountId(OWNER)).thenReturn(List.of(owner));

        service.revalidateOnRequest(source);

        verify(validationService).validate(source, owner);
    }

    @Test
    void sweepRevalidate_stillSkipsTheSameSource() {
        CurSource source = unattachedCustomerSource();
        when(cloudAccountRepository.findByCurSourceId(7L)).thenReturn(List.of());

        CurSource result = service.revalidate(source);

        assertThat(result).isSameAs(source);
        verify(validationService, never()).validate(any(CurSource.class), any());
    }

    @Test
    void operatorRevalidate_prefersAnAttachedAccount() {
        CurSource source = unattachedCustomerSource();
        CloudAccount attached = new CloudAccount("Member", "ext-2", "read-only", mock(Client.class));
        attached.setAwsAccountId("111122223333");
        when(cloudAccountRepository.findByCurSourceId(7L)).thenReturn(List.of(attached));

        service.revalidateOnRequest(source);

        verify(validationService).validate(source, attached);
        verify(cloudAccountRepository, never()).findByAwsAccountId(any());
    }

    @Test
    void operatorRevalidate_ownerNotConnected_fallsBackToTheOldBehaviour() {
        CurSource source = unattachedCustomerSource();
        when(cloudAccountRepository.findByCurSourceId(7L)).thenReturn(List.of());
        when(cloudAccountRepository.findByAwsAccountId(OWNER)).thenReturn(List.of());

        CurSource result = service.revalidateOnRequest(source);

        assertThat(result).isSameAs(source);
        verify(validationService, never()).validate(any(CurSource.class), any());
    }

    @Test
    void operatorRevalidate_xamopsOwnedSource_needsNoAccount() {
        CurSource source = unattachedCustomerSource();
        source.setXamopsOwned(true);

        service.revalidateOnRequest(source);

        verify(validationService).validate(eq(source), eq(null));
        verify(cloudAccountRepository, never()).findByAwsAccountId(any());
    }
}
