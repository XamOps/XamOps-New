package com.xammer.billops.service;

import com.xammer.billops.domain.Client;
import com.xammer.billops.repository.AgreementRepository;
import com.xammer.billops.repository.AppUserRepository;
import com.xammer.billops.repository.ClientRepository;
import com.xammer.billops.repository.CloudAccountRepository;
import com.xammer.billops.repository.CreditRequestRepository;
import com.xammer.billops.repository.GlobalTabRuleExceptionRepository;
import com.xammer.billops.repository.SupportMessageRepository;
import com.xammer.billops.repository.SupportTicketStatusRepository;
import com.xammer.billops.repository.TicketRcaRepository;
import com.xammer.billops.repository.TicketReplyRepository;
import com.xammer.billops.repository.TicketRepository;
import com.xammer.billops.repository.UserCloudAccountAccessRepository;
import com.xammer.billops.repository.UserPlatformConnectionRepository;
import com.xammer.billops.repository.UserTabAccessRepository;
import com.xammer.cloud.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the client cleanup in {@link AppUserService#deleteUser},
 * {@link AppUserService#deleteClient} and {@link AppUserService#moveUserToClient}.
 *
 * <p>{@code user_activity_event} and {@code user_page_view} reference {@code client(id)} with no
 * ON DELETE rule, so a client whose users ever signed in could not be deleted. Each path must
 * unlink that history right before it deletes the client, and only when it really deletes it.
 * Deleting a user must also never take a client that still owns cloud accounts with it.
 */
class AppUserServiceClientCleanupTest {

    private static final Long USER_ID = 152L;
    private static final Long CLIENT_ID = 141L;
    private static final Long TARGET_CLIENT_ID = 200L;

    @Mock private AppUserRepository appUserRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private CloudAccountRepository cloudAccountRepository;
    @Mock private RedisCacheService redisCacheService;
    @Mock private TicketRepository ticketRepository;
    @Mock private TicketReplyRepository ticketReplyRepository;
    @Mock private TicketRcaRepository ticketRcaRepository;
    @Mock private AgreementRepository agreementRepository;
    @Mock private CreditRequestRepository creditRequestRepository;
    @Mock private UserTabAccessRepository userTabAccessRepository;
    @Mock private GlobalTabRuleExceptionRepository globalTabRuleExceptionRepository;
    @Mock private UserCloudAccountAccessRepository userCloudAccountAccessRepository;
    @Mock private UserPlatformConnectionRepository userPlatformConnectionRepository;
    @Mock private SupportMessageRepository supportMessageRepository;
    @Mock private SupportTicketStatusRepository supportTicketStatusRepository;

    private AppUserService service;
    private Client client;
    private AppUser user;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new AppUserService();
        ReflectionTestUtils.setField(service, "appUserRepository", appUserRepository);
        ReflectionTestUtils.setField(service, "clientRepository", clientRepository);
        ReflectionTestUtils.setField(service, "cloudAccountRepository", cloudAccountRepository);
        ReflectionTestUtils.setField(service, "redisCacheService", redisCacheService);
        ReflectionTestUtils.setField(service, "ticketRepository", ticketRepository);
        ReflectionTestUtils.setField(service, "ticketReplyRepository", ticketReplyRepository);
        ReflectionTestUtils.setField(service, "ticketRcaRepository", ticketRcaRepository);
        ReflectionTestUtils.setField(service, "agreementRepository", agreementRepository);
        ReflectionTestUtils.setField(service, "creditRequestRepository", creditRequestRepository);
        ReflectionTestUtils.setField(service, "userTabAccessRepository", userTabAccessRepository);
        ReflectionTestUtils.setField(service, "globalTabRuleExceptionRepository", globalTabRuleExceptionRepository);
        ReflectionTestUtils.setField(service, "userCloudAccountAccessRepository", userCloudAccountAccessRepository);
        ReflectionTestUtils.setField(service, "userPlatformConnectionRepository", userPlatformConnectionRepository);
        ReflectionTestUtils.setField(service, "supportMessageRepository", supportMessageRepository);
        ReflectionTestUtils.setField(service, "supportTicketStatusRepository", supportTicketStatusRepository);

        client = new Client("Acme");
        client.setId(CLIENT_ID);
        user = new AppUser("Mukund", "x", "mukund@acme.test", "ROLE_BILLOPS", client);
        user.setId(USER_ID);
        when(appUserRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        when(clientRepository.findById(CLIENT_ID)).thenReturn(Optional.of(client));
    }

    @Test
    void deleteUser_lastUserOfClientWithoutAccounts_unlinksHistoryThenDeletesClient() {
        when(appUserRepository.findByClientId(CLIENT_ID)).thenReturn(List.of());
        when(cloudAccountRepository.countByClientId(CLIENT_ID)).thenReturn(0L);

        service.deleteUser(USER_ID);

        InOrder order = inOrder(appUserRepository, clientRepository);
        order.verify(appUserRepository).deleteByIdDirect(USER_ID);
        order.verify(appUserRepository).detachActivityEventsFromClient(CLIENT_ID);
        order.verify(appUserRepository).detachPageViewsFromClient(CLIENT_ID);
        order.verify(clientRepository).deleteById(CLIENT_ID);
    }

    @Test
    void deleteUser_lastUserOfClientWithCloudAccounts_keepsClientAndItsHistory() {
        when(appUserRepository.findByClientId(CLIENT_ID)).thenReturn(List.of());
        when(cloudAccountRepository.countByClientId(CLIENT_ID)).thenReturn(2L);

        service.deleteUser(USER_ID);

        verify(appUserRepository).deleteByIdDirect(USER_ID);
        verify(clientRepository, never()).deleteById(anyLong());
        verify(appUserRepository, never()).detachActivityEventsFromClient(anyLong());
        verify(appUserRepository, never()).detachPageViewsFromClient(anyLong());
    }

    @Test
    void deleteUser_clientStillHasOtherUsers_leavesClientAndItsHistory() {
        AppUser colleague = new AppUser("Asha", "x", "asha@acme.test", "ROLE_BILLOPS", client);
        when(appUserRepository.findByClientId(CLIENT_ID)).thenReturn(List.of(colleague));

        service.deleteUser(USER_ID);

        verify(appUserRepository).deleteByIdDirect(USER_ID);
        verify(clientRepository, never()).deleteById(anyLong());
        verify(appUserRepository, never()).detachActivityEventsFromClient(anyLong());
        verify(appUserRepository, never()).detachPageViewsFromClient(anyLong());
    }

    @Test
    void deleteClient_emptyClient_unlinksHistoryThenDeletes() {
        when(appUserRepository.countByClientId(CLIENT_ID)).thenReturn(0L);
        when(cloudAccountRepository.countByClientId(CLIENT_ID)).thenReturn(0L);

        service.deleteClient(CLIENT_ID);

        InOrder order = inOrder(appUserRepository, clientRepository);
        order.verify(appUserRepository).detachActivityEventsFromClient(CLIENT_ID);
        order.verify(appUserRepository).detachPageViewsFromClient(CLIENT_ID);
        order.verify(clientRepository).delete(client);
        verify(redisCacheService).evictByPrefix("billops:admin:clients");
    }

    @Test
    void deleteClient_clientWithUsers_isRefusedWithoutTouchingHistory() {
        when(appUserRepository.countByClientId(CLIENT_ID)).thenReturn(1L);
        when(cloudAccountRepository.countByClientId(CLIENT_ID)).thenReturn(0L);

        assertThatThrownBy(() -> service.deleteClient(CLIENT_ID))
                .isInstanceOf(AppUserService.ClientNotEmptyException.class);

        verify(clientRepository, never()).delete(any(Client.class));
        verify(appUserRepository, never()).detachActivityEventsFromClient(anyLong());
        verify(appUserRepository, never()).detachPageViewsFromClient(anyLong());
    }

    @Test
    void moveUserToClient_lastUserLeavesEmptyClient_unlinksHistoryThenDeletesOldClient() {
        Client target = new Client("Globex");
        target.setId(TARGET_CLIENT_ID);
        when(clientRepository.findById(TARGET_CLIENT_ID)).thenReturn(Optional.of(target));
        when(appUserRepository.findByCreatedBy(USER_ID)).thenReturn(List.of());
        when(appUserRepository.save(any(AppUser.class))).thenAnswer(inv -> inv.getArgument(0));
        when(appUserRepository.countByClientId(CLIENT_ID)).thenReturn(0L);
        when(cloudAccountRepository.countByClientId(CLIENT_ID)).thenReturn(0L);

        service.moveUserToClient(USER_ID, TARGET_CLIENT_ID, null);

        InOrder order = inOrder(appUserRepository, clientRepository);
        order.verify(appUserRepository).save(user);
        order.verify(appUserRepository).detachActivityEventsFromClient(CLIENT_ID);
        order.verify(appUserRepository).detachPageViewsFromClient(CLIENT_ID);
        order.verify(clientRepository).deleteById(CLIENT_ID);
    }
}
