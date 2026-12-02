package com.xammer.billops.service;

import com.xammer.billops.domain.Client;
import com.xammer.billops.dto.UserDTO;
import com.xammer.billops.repository.AppUserRepository;
import com.xammer.billops.repository.UserTabAccessRepository;
import com.xammer.cloud.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AppUserService#updateUser}: changing a user's email must unlink the
 * Google/Microsoft sign-in linked under the old address, and only then. xamops-service matches
 * social logins by those ids before the email, so a stale link keeps the old account signing in
 * as this user.
 */
class AppUserServiceUpdateEmailTest {

    private static final Long USER_ID = 152L;

    @Mock private AppUserRepository appUserRepository;
    @Mock private UserTabAccessRepository userTabAccessRepository;

    private AppUserService service;
    private AppUser existing;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new AppUserService();
        ReflectionTestUtils.setField(service, "appUserRepository", appUserRepository);
        ReflectionTestUtils.setField(service, "userTabAccessRepository", userTabAccessRepository);
        ReflectionTestUtils.setField(service, "passwordEncoder", new BCryptPasswordEncoder());

        existing = new AppUser("Mukund", "x", "old.address@gmail.com", "ROLE_BILLOPS", new Client("Acme"));
        existing.setId(USER_ID);
        when(appUserRepository.findById(USER_ID)).thenReturn(Optional.of(existing));
        when(appUserRepository.save(any(AppUser.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void updateUser_emailChanged_unlinksSocialLogins() {
        service.updateUser(dtoWithEmail("new.address@acme.test"));

        assertThat(existing.getEmail()).isEqualTo("new.address@acme.test");
        verify(appUserRepository).clearSocialLoginLinks(USER_ID);
    }

    @Test
    void updateUser_sameEmail_keepsSocialLogins() {
        service.updateUser(dtoWithEmail("old.address@gmail.com"));

        verify(appUserRepository, never()).clearSocialLoginLinks(anyLong());
    }

    @Test
    void updateUser_sameEmailDifferentCaseAndSpaces_keepsSocialLogins() {
        service.updateUser(dtoWithEmail("  Old.Address@GMAIL.com "));

        verify(appUserRepository, never()).clearSocialLoginLinks(anyLong());
    }

    @Test
    void emailChanged_treatsNullAndBlankAlikeAndIgnoresCase() {
        assertThat(AppUserService.emailChanged("a@x.test", "b@x.test")).isTrue();
        assertThat(AppUserService.emailChanged(null, "a@x.test")).isTrue();
        assertThat(AppUserService.emailChanged("A@X.test", " a@x.test ")).isFalse();
        assertThat(AppUserService.emailChanged(null, "")).isFalse();
    }

    private UserDTO dtoWithEmail(String email) {
        UserDTO dto = new UserDTO();
        dto.setId(USER_ID);
        dto.setUsername("Mukund");
        dto.setEmail(email);
        dto.setRole("ROLE_BILLOPS");
        dto.setClientName("Acme");
        return dto;
    }
}
