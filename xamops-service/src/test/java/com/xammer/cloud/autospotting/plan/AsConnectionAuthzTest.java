package com.xammer.cloud.autospotting.plan;
import com.xammer.cloud.config.multitenancy.ImpersonationContext;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.domain.UserCloudAccountAccess;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import com.xammer.cloud.repository.UserRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization.ConnectionAction;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization.Decision;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Who may fetch the AutoSpotting-only update guide (OQ-05, OPEN-3) and that the other actions are unchanged. */
class AsConnectionAuthzTest {
    private static final long ACCOUNT_ID = 42L;
    private static final long CLIENT_ID = 7L;
    private final UserRepository users = mock(UserRepository.class);
    private final UserCloudAccountAccessRepository access = mock(UserCloudAccountAccessRepository.class);
    private final AutoSpottingAuthorization authz = new AutoSpottingAuthorization(users, access, "DEFAULT");

    @AfterEach
    void clearImpersonation() {
        ImpersonationContext.clear();
    }

    private CloudAccount account() {
        CloudAccount a = new CloudAccount();
        a.setId(ACCOUNT_ID);
        Client client = new Client();
        client.setId(CLIENT_ID);
        a.setClient(client);
        return a;
    }

    private ClientUserDetails user(String role, long id) {
        return new ClientUserDetails("u" + id, "x", List.of(new SimpleGrantedAuthority(role)), CLIENT_ID, id, "t");
    }

    private ClientUserDetails owner() {
        User u = new User();
        u.setId(100L);
        when(users.findById(100L)).thenReturn(Optional.of(u));
        when(access.findCloudAccountIdsByUserId(100L)).thenReturn(List.of());
        return user("ROLE_XAMOPS", 100L);
    }

    private ClientUserDetails subUser(boolean write) {
        when(access.findCloudAccountIdsByUserId(200L)).thenReturn(List.of(ACCOUNT_ID));
        UserCloudAccountAccess row = new UserCloudAccountAccess();
        CloudAccount a = new CloudAccount();
        a.setId(ACCOUNT_ID);
        row.setCloudAccount(a);
        row.setAutospottingWrite(write);
        when(access.findByUserId(200L)).thenReturn(List.of(row));
        return user("ROLE_XAMOPS", 200L);
    }

    @Test
    void theOwnerMayReadTheUpdateGuide() {
        Decision d = authz.authorizeConnectionManagement(owner(), account(), ConnectionAction.UPDATE_GUIDE, null);
        assertThat(d.role()).isEqualTo(Role.CLIENT_OWNER);
    }

    @Test
    void aSubUserNeedsAutospottingWrite() {
        Decision d = authz.authorizeConnectionManagement(subUser(true), account(), ConnectionAction.UPDATE_GUIDE, null);
        assertThat(d.allowed()).isTrue();
        assertThatThrownBy(() -> authz.authorizeConnectionManagement(subUser(false), account(),
                ConnectionAction.UPDATE_GUIDE, null))
                .isInstanceOf(AutoSpottingApiException.class).hasMessageContaining("write access");
    }

    @Test
    void aPlatformAdminKeepsReadAccessToTheGuideButStillCannotEnableOrRotate() {
        ClientUserDetails admin = user("ROLE_XAMOPS_ADMIN", 1L);
        assertThat(authz.authorizeConnectionManagement(admin, account(), ConnectionAction.UPDATE_GUIDE, null)
                .role()).isEqualTo(Role.PLATFORM_ADMIN);
        for (ConnectionAction a : new ConnectionAction[] {ConnectionAction.ENABLE, ConnectionAction.ROTATE}) {
            assertThatThrownBy(() -> authz.authorizeConnectionManagement(admin, account(), a, null))
                    .isInstanceOf(AutoSpottingApiException.class);
        }
    }

    @Test
    void anImpersonatedSessionMayReadTheGuideButNothingElse() {
        ImpersonationContext.setImpersonatedUserId(100L);
        ClientUserDetails impersonated = user("ROLE_XAMOPS", 100L);
        assertThat(authz.authorizeConnectionManagement(impersonated, account(), ConnectionAction.UPDATE_GUIDE, null)
                .role()).isEqualTo(Role.IMPERSONATED);
        for (ConnectionAction a : new ConnectionAction[] {ConnectionAction.ENABLE, ConnectionAction.ROTATE,
                ConnectionAction.VERIFY, ConnectionAction.DISCONNECT}) {
            assertThatThrownBy(() -> authz.authorizeConnectionManagement(impersonated, account(), a, "r"))
                    .isInstanceOf(AutoSpottingApiException.class);
        }
    }

    @Test
    void aCallerWithNoRelationToTheAccountIsRefused() {
        ClientUserDetails nobody = user("ROLE_XAMOPS", 300L);
        when(access.findCloudAccountIdsByUserId(300L)).thenReturn(List.of());
        when(users.findById(300L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> authz.authorizeConnectionManagement(nobody, account(), ConnectionAction.UPDATE_GUIDE,
                null)).isInstanceOf(AutoSpottingApiException.class);
    }
}
