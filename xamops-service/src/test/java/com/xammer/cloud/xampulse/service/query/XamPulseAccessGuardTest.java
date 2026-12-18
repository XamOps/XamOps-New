package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Which accounts XamPulse lists and watches, with Azure off and on. */
class XamPulseAccessGuardTest {

    private final CloudAccountAccessService access = mock(CloudAccountAccessService.class);
    private final CloudAccountRepository accounts = mock(CloudAccountRepository.class);
    private final XamPulseAccessGuard guard = new XamPulseAccessGuard(access, accounts);
    private final ClientUserDetails user =
            new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");

    private final CloudAccount aws = account(1L, "AWS", "123456789012", null);
    private final CloudAccount legacyAws = account(2L, null, "210987654321", null);
    private final CloudAccount azure = account(3L, "Azure", null, "11111111-2222-3333-4444-555555555555");
    private final CloudAccount gcp = account(4L, "GCP", null, null);

    @BeforeEach
    void setUp() {
        when(accounts.findByClientId(1L)).thenReturn(List.of(aws, legacyAws, azure, gcp));
        when(access.canAccess(eq(user), any())).thenReturn(true);
        for (CloudAccount a : List.of(aws, legacyAws, azure, gcp)) {
            when(access.requireAccess(user, a.getId())).thenReturn(a);
        }
    }

    @Test
    void whileAzureIsOffOnlyAwsAccountsAreListed() {
        assertThat(guard.accessibleAccounts(user)).containsExactly(aws, legacyAws);
    }

    @Test
    void whileAzureIsOnAzureAccountsAreListedButNeverGcp() {
        guard.setAzureEnabled(true);
        assertThat(guard.accessibleAccounts(user)).containsExactly(aws, legacyAws, azure);
    }

    @Test
    void anAccountTheCallerCannotSeeIsNeverListed() {
        guard.setAzureEnabled(true);
        when(access.canAccess(user, azure)).thenReturn(false);
        assertThat(guard.accessibleAccounts(user)).containsExactly(aws, legacyAws);
    }

    @Test
    void anAzureAccountIsWatchableOnlyWhileAzureIsOn() {
        assertThat(guard.requireWatchable(user, 1L)).isSameAs(aws);
        assertThat(guard.requireWatchable(user, 2L)).isSameAs(legacyAws);
        assertNotFound(3L);
        assertNotFound(4L);

        guard.setAzureEnabled(true);
        assertThat(guard.requireWatchable(user, 3L)).isSameAs(azure);
        assertNotFound(4L);
    }

    @Test
    void anAzureAccountWithoutASubscriptionIsNotWatchable() {
        guard.setAzureEnabled(true);
        CloudAccount broken = account(5L, "Azure", null, " ");
        when(access.requireAccess(user, 5L)).thenReturn(broken);
        assertNotFound(5L);
    }

    private void assertNotFound(long id) {
        assertThatThrownBy(() -> guard.requireWatchable(user, id))
                .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(404));
    }

    private static CloudAccount account(Long id, String provider, String awsAccountId, String subscriptionId) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setProvider(provider);
        a.setAwsAccountId(awsAccountId);
        a.setAzureSubscriptionId(subscriptionId);
        return a;
    }
}
