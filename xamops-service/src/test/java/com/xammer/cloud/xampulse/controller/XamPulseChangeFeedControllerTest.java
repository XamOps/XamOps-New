package com.xammer.cloud.xampulse.controller;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpChangeFeedItem;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.exception.XamPulseExceptionHandler;
import com.xammer.cloud.xampulse.service.change.ChangeFeedService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
class XamPulseChangeFeedControllerTest {
    private static final Instant FROM = Instant.parse("2026-12-29T08:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-29T10:00:00Z");
    private final ChangeFeedService feed = mock(ChangeFeedService.class);
    private ClientUserDetails user;
    private MockMvc mvc;
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new XamPulseChangeFeedController(feed))
                .setControllerAdvice(new XamPulseExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
        user = new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }
    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }
    @Test
    void theFeedIsReturnedForTheRequestedAccountsAndRange() throws Exception {
        when(feed.feed(any(), eq(List.of(7L, 11L)), eq(FROM), eq(TO))).thenReturn(List.of(
                new XpChangeFeedItem(TO.minusSeconds(60), 7L, "EXTERNAL", "DEPLOY", "Deploy checkout-api v1.42",
                        "i-0abc1234def567890", "checkout-api", "v1.42", "SUCCEEDED", "DEPLOY_API", "ci",
                        "https://github.com/acme/shop/actions/runs/1", "run-1"),
                new XpChangeFeedItem(TO.minusSeconds(120), 11L, "HOST", "RESTART", "Container restarted",
                        "i-0abc1234def567891", null, null, null, "AGENT", null, null, null)));
        mvc.perform(get("/api/xamops/xampulse/changes/feed")
                        .param("accountIds", "7", "11").param("from", FROM.toString()).param("to", TO.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].origin").value("EXTERNAL"))
                .andExpect(jsonPath("$[0].kind").value("DEPLOY"))
                .andExpect(jsonPath("$[0].accountId").value(7))
                .andExpect(jsonPath("$[0].url").value("https://github.com/acme/shop/actions/runs/1"))
                .andExpect(jsonPath("$[1].origin").value("HOST"))
                .andExpect(jsonPath("$[1].accountId").value(11))
                .andExpect(jsonPath("$[1].changeId").doesNotExist());
        verify(feed).feed(user, List.of(7L, 11L), FROM, TO);
    }
    @Test
    void commaSeparatedAccountsAreAccepted() throws Exception {
        when(feed.feed(any(), any(), any(), any())).thenReturn(List.of());
        mvc.perform(get("/api/xamops/xampulse/changes/feed")
                        .param("accountIds", "7,11").param("from", FROM.toString()).param("to", TO.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        verify(feed).feed(user, List.of(7L, 11L), FROM, TO);
    }
    @Test
    void anInaccessibleAccountIsA404() throws Exception {
        when(feed.feed(any(), any(), any(), any())).thenThrow(XamPulseException.notFound());
        mvc.perform(get("/api/xamops/xampulse/changes/feed")
                        .param("accountIds", "9").param("from", FROM.toString()).param("to", TO.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("XP_NOT_FOUND"));
    }
    @Test
    void viewersMayReadTheFeed() throws Exception {
        PreAuthorize pre = XamPulseChangeFeedController.class
                .getMethod("feed", ClientUserDetails.class, List.class, Instant.class, Instant.class)
                .getAnnotation(PreAuthorize.class);
        assertThat(pre).isNotNull();
        assertThat(pre.value()).isEqualTo(XamPulseRoles.VIEWER);
    }
}
