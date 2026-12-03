package com.xammer.cloud.security;

import com.xammer.cloud.domain.CloudAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KytteAccessTest {

    private static final String XAMMER = "605134457560";
    private AutoSpottingAdminAccess adminAccess;
    private CloudAccountAccessService cloudAccountAccess;
    private KytteAccess access;

    @BeforeEach
    void setUp() {
        adminAccess = mock(AutoSpottingAdminAccess.class);
        cloudAccountAccess = mock(CloudAccountAccessService.class);
        when(adminAccess.permits(any())).thenReturn(true);
        access = new KytteAccess(adminAccess, cloudAccountAccess, XAMMER + ", 000000000042 ,not-an-id");
    }

    private static Authentication user(String role) {
        ClientUserDetails details = new ClientUserDetails("aditya@xammer.com", "pw",
                List.of(new SimpleGrantedAuthority(role)), 7L, 11L, "default");
        return new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities());
    }

    @Test
    void platformAdminsMayReadWhateverAccountIsSelected() {
        assertThat(access.permits(user("ROLE_SUPER_ADMIN"), null)).isTrue();
        assertThat(access.permits(user("ROLE_XAMOPS_ADMIN"), "111111111111")).isTrue();
        assertThat(access.permits(user("ROLE_BILLOPS_ADMIN"), "")).isTrue();
        verify(cloudAccountAccess, never()).requireAwsAccess(any(), anyString());
    }

    @Test
    void aXammerUserMayReadWhileTheXammerAccountIsSelectedAndTheyHoldIt() {
        when(cloudAccountAccess.requireAwsAccess(any(), eq(XAMMER))).thenReturn(new CloudAccount());
        assertThat(access.permits(user("ROLE_XAMOPS"), XAMMER)).isTrue();
        // Among several selected accounts, one Xammer account is enough.
        assertThat(access.permits(user("ROLE_XAMOPS"), "111111111111, " + XAMMER)).isTrue();
    }

    @Test
    void aCustomerWhoSendsTheXammerAccountIdIsRefusedBecauseTheyDoNotHoldIt() {
        when(cloudAccountAccess.requireAwsAccess(any(), anyString())).thenThrow(new AccessDeniedException("no"));
        assertThat(access.permits(user("ROLE_XAMOPS"), XAMMER)).isFalse();
    }

    @Test
    void anAccountOutsideTheAllowListIsRefusedWithoutAnAccessLookup() {
        assertThat(access.permits(user("ROLE_XAMOPS"), "111111111111")).isFalse();
        assertThat(access.permits(user("ROLE_XAMOPS"), null)).isFalse();
        assertThat(access.permits(user("ROLE_XAMOPS"), " ")).isFalse();
        verify(cloudAccountAccess, never()).requireAwsAccess(any(), anyString());
    }

    @Test
    void allowListIdsAreMatchedLeftPaddedToTwelveDigits() {
        when(cloudAccountAccess.requireAwsAccess(any(), eq("42"))).thenReturn(new CloudAccount());
        assertThat(access.permits(user("ROLE_XAMOPS"), "42")).isTrue();
    }

    @Test
    void loginAsAndDemoDenialsApplyToAdminsAndXammerUsersAlike() {
        when(adminAccess.permits(any())).thenReturn(false);
        when(cloudAccountAccess.requireAwsAccess(any(), anyString())).thenReturn(new CloudAccount());
        assertThat(access.permits(user("ROLE_SUPER_ADMIN"), null)).isFalse();
        assertThat(access.permits(user("ROLE_XAMOPS"), XAMMER)).isFalse();
        assertThat(access.permits(null, XAMMER)).isFalse();
    }

    @Test
    void withNoAllowListOnlyAdminsGetIn() {
        KytteAccess none = new KytteAccess(adminAccess, cloudAccountAccess, "");
        when(cloudAccountAccess.requireAwsAccess(any(), anyString())).thenReturn(new CloudAccount());
        assertThat(none.permits(user("ROLE_XAMOPS"), XAMMER)).isFalse();
        assertThat(none.permits(user("ROLE_XAMOPS_ADMIN"), XAMMER)).isTrue();
    }

    @Test
    void normalizeAcceptsOnlyAwsAccountIds() {
        assertThat(KytteAccess.normalize(" 42 ")).isEqualTo("000000000042");
        assertThat(KytteAccess.normalize("1234567890123")).isNull();
        assertThat(KytteAccess.normalize("proj-1")).isNull();
        assertThat(KytteAccess.normalize(null)).isNull();
    }
}
