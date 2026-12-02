package com.xammer.cloud.service;

import com.xammer.cloud.domain.User;
import com.xammer.cloud.dto.TeamUserDTO;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import com.xammer.cloud.repository.UserRepository;
import com.xammer.cloud.repository.UserTabAccessRepository;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link TeamUserService#updateTeamUser}: changing a team member's email must
 * unlink the Google/Microsoft sign-in linked under the old address, and only then. Google and
 * Microsoft login match these ids before the email, so a stale link keeps the old account
 * signing in as this user.
 */
class TeamUserServiceUpdateEmailTest {

    private static final Long PRIMARY_ID = 42L;
    private static final Long TEAM_USER_ID = 7L;

    @Mock private UserRepository userRepository;
    @Mock private UserCloudAccountAccessRepository userCloudAccountAccessRepository;
    @Mock private UserTabAccessRepository userTabAccessRepository;
    @Mock private EntityManager entityManager;

    private TeamUserService service;
    private User teamUser;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new TeamUserService();
        ReflectionTestUtils.setField(service, "userRepository", userRepository);
        ReflectionTestUtils.setField(service, "userCloudAccountAccessRepository", userCloudAccountAccessRepository);
        ReflectionTestUtils.setField(service, "userTabAccessRepository", userTabAccessRepository);
        ReflectionTestUtils.setField(service, "entityManager", entityManager);
        ReflectionTestUtils.setField(service, "passwordEncoder", new BCryptPasswordEncoder());

        User primary = new User();
        primary.setId(PRIMARY_ID);
        primary.setCreatedBy(null);

        teamUser = new User();
        teamUser.setId(TEAM_USER_ID);
        teamUser.setCreatedBy(PRIMARY_ID);
        teamUser.setUsername("teammate");
        teamUser.setEmail("old.address@gmail.com");
        teamUser.setGoogleSub("117814604689607019914");
        teamUser.setMicrosoftSub("ms-sub-1");

        when(userRepository.findById(PRIMARY_ID)).thenReturn(Optional.of(primary));
        when(userRepository.findById(TEAM_USER_ID)).thenReturn(Optional.of(teamUser));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        ClientUserDetails principal = new ClientUserDetails(
                "admin", "x",
                List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")),
                1L, PRIMARY_ID, null);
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

        assertThat(teamUser.getEmail()).isEqualTo("new.address@acme.test");
        assertThat(teamUser.getGoogleSub()).isNull();
        assertThat(teamUser.getMicrosoftSub()).isNull();
    }

    @Test
    void updateTeamUser_sameEmailDifferentCaseAndSpaces_keepsSocialLogins() {
        service.updateTeamUser(TEAM_USER_ID, dtoWithEmail(" Old.Address@GMAIL.com "));

        assertThat(teamUser.getGoogleSub()).isEqualTo("117814604689607019914");
        assertThat(teamUser.getMicrosoftSub()).isEqualTo("ms-sub-1");
    }

    private TeamUserDTO dtoWithEmail(String email) {
        TeamUserDTO dto = new TeamUserDTO();
        dto.setUsername("teammate");
        dto.setEmail(email);
        return dto;
    }
}
