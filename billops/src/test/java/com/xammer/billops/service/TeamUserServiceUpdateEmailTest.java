package com.xammer.billops.service;

import com.xammer.billops.domain.Client;
import com.xammer.billops.dto.TeamUserDTO;
import com.xammer.billops.repository.AppUserRepository;
import com.xammer.billops.repository.UserCloudAccountAccessRepository;
import com.xammer.billops.repository.UserTabAccessRepository;
import com.xammer.cloud.domain.AppUser;
import com.xammer.cloud.security.ClientUserDetails;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link TeamUserService#updateTeamUser}: changing a team member's email must
 * unlink the Google/Microsoft sign-in linked under the old address, and only then.
 */
class TeamUserServiceUpdateEmailTest {

    private static final Long PRIMARY_ID = 42L;
    private static final Long TEAM_USER_ID = 7L;

    @Mock private AppUserRepository appUserRepository;
    @Mock private UserCloudAccountAccessRepository userCloudAccountAccessRepository;
    @Mock private UserTabAccessRepository userTabAccessRepository;
    @Mock private EntityManager entityManager;

    private TeamUserService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new TeamUserService();
        ReflectionTestUtils.setField(service, "appUserRepository", appUserRepository);
        ReflectionTestUtils.setField(service, "userCloudAccountAccessRepository", userCloudAccountAccessRepository);
        ReflectionTestUtils.setField(service, "userTabAccessRepository", userTabAccessRepository);
        ReflectionTestUtils.setField(service, "entityManager", entityManager);
        ReflectionTestUtils.setField(service, "passwordEncoder", new BCryptPasswordEncoder());

        Client client = new Client("Acme");
        AppUser primary = new AppUser("admin", "x", "admin@acme.test", "ROLE_BILLOPS", client);
        primary.setId(PRIMARY_ID);
        primary.setCreatedBy(null);
        AppUser teamUser = new AppUser("teammate", "x", "old.address@gmail.com", "ROLE_BILLOPS", client);
        teamUser.setId(TEAM_USER_ID);
        teamUser.setCreatedBy(PRIMARY_ID);
        when(appUserRepository.findById(PRIMARY_ID)).thenReturn(Optional.of(primary));
        when(appUserRepository.findById(TEAM_USER_ID)).thenReturn(Optional.of(teamUser));
        when(appUserRepository.save(any(AppUser.class))).thenAnswer(inv -> inv.getArgument(0));

        ClientUserDetails principal = new ClientUserDetails(
                "admin", "x",
                List.of(new SimpleGrantedAuthority("ROLE_BILLOPS")),
                1L, PRIMARY_ID);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "x", principal.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void updateTeamUser_emailChanged_unlinksSocialLogins() {
        service.updateTeamUser(TEAM_USER_ID, dtoWithEmail("new.address@acme.test"));

        verify(appUserRepository).clearSocialLoginLinks(TEAM_USER_ID);
    }

    @Test
    void updateTeamUser_sameEmailDifferentCase_keepsSocialLogins() {
        service.updateTeamUser(TEAM_USER_ID, dtoWithEmail("Old.Address@gmail.com"));

        verify(appUserRepository, never()).clearSocialLoginLinks(anyLong());
    }

    private TeamUserDTO dtoWithEmail(String email) {
        TeamUserDTO dto = new TeamUserDTO();
        dto.setUsername("teammate");
        dto.setEmail(email);
        return dto;
    }
}
