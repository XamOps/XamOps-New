package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpHostSecurity;
import com.xammer.cloud.xampulse.dto.XpHostSecurityAllowList;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.HostSecuritySignals;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import com.xammer.cloud.xampulse.service.security.HostSecurityAllowListService;
import com.xammer.cloud.xampulse.service.security.HostSecurityCoverage;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class XamPulseHostSecurityControllerTest {

    private static final Instant AT = Instant.parse("2026-03-01T10:00:00Z");

    private final XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
    private final HostSecurityAllowListService allowList = mock(HostSecurityAllowListService.class);
    private final HostSecurityCoverage coverage = mock(HostSecurityCoverage.class);
    private final AuditService audit = mock(AuditService.class);
    private final ClientUserDetails user = mock(ClientUserDetails.class);
    private final XamPulseHostSecurityController controller = new XamPulseHostSecurityController(guard, allowList, coverage, audit);

    private static final XpHostSecurityAllowList LIST = new XpHostSecurityAllowList(
            List.of(new XpHostSecurityAllowList.Entry("203.0.113.0/24", "office")), List.of(new XpHostSecurityAllowList.Entry("deploy", null)));
    private static final XpHostSecurity.Coverage COVERAGE = new XpHostSecurity.Coverage("NOT_COVERED", "JUDGED", null, 1, 0, 1, 0,
            "0 of 1 host is judged by the host rules. 1 host is not covered.", AT,
            List.of(new XpHostSecurity.Host("i-t0", "ap-south-1", "NOT_COVERED_T0", "Not covered")));

    private static MockHttpServletRequest http() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr("198.51.100.7");
        return r;
    }

    @BeforeEach
    void setUp() {
        when(guard.require(user, 7L)).thenReturn(new CloudAccount());
        // Account 8 belongs to the same client, but this user cannot see it.
        when(guard.require(user, 8L)).thenThrow(XamPulseException.notFound());
        when(user.getUsername()).thenReturn("admin@example.com");
        when(allowList.list(7L)).thenReturn(LIST);
        when(coverage.coverageFor(7L)).thenReturn(COVERAGE);
        controller.setRulesEnabled(true);
    }

    @Test
    void getReturnsRulesAllowListAndCoverageForAnAccessibleAccount() {
        XpHostSecurity out = controller.get(user, 7L);
        assertThat(out.enabled()).isTrue();
        assertThat(out.notificationsEnabled()).isFalse();
        assertThat(out.rules()).extracting(XpHostSecurity.Rule::key).isEqualTo(HostSecuritySignals.RULE_KEYS);
        assertThat(out.rules()).extracting(XpHostSecurity.Rule::severity)
                .containsExactly("HIGH", "HIGH", "CRITICAL", "HIGH", "MEDIUM", "HIGH", "HIGH", "MEDIUM");
        assertThat(out.allowList()).isEqualTo(LIST);
        assertThat(out.coverage()).isEqualTo(COVERAGE);
        verify(guard).require(user, 7L);
    }

    @Test
    void notificationsFlagIsReported() {
        controller.setNotificationsEnabled(true);
        assertThat(controller.get(user, 7L).notificationsEnabled()).isTrue();
    }

    @Test
    void putReplacesTheListAndAuditsIt() {
        when(allowList.replace(7L, LIST, "admin@example.com")).thenReturn(LIST);
        assertThat(controller.putAllowList(user, 7L, LIST, http())).isEqualTo(LIST);
        verify(audit).record(user, 7L, "host-security.allowlist.replace", "account:7", "198.51.100.7");
    }

    @Test
    void anInaccessibleAccountOfTheSameClientIs404OnGetAndPutAndIsUntouched() {
        XamPulseException get = assertThrows(XamPulseException.class, () -> controller.get(user, 8L));
        assertThat(get.getHttpStatus()).isEqualTo(404);
        XamPulseException put = assertThrows(XamPulseException.class, () -> controller.putAllowList(user, 8L, LIST, http()));
        assertThat(put.getHttpStatus()).isEqualTo(404);
        verify(allowList, never()).list(8L);
        verify(allowList, never()).replace(eq(8L), any(), any());
        verify(coverage, never()).coverageFor(8L);
        verify(audit, never()).record(any(), any(), anyString(), anyString(), any());
    }

    @Test
    void badEntriesAre400WithEveryErrorAndNotAudited() {
        XamPulseException invalid = new XamPulseException("XP_INVALID_REQUEST", 400, "Network '0.0.0.0/0' must be ...",
                Map.of("errors", List.of("Network '0.0.0.0/0' must be ...", "User 'a b' must be ...")));
        when(allowList.replace(eq(7L), any(), any())).thenThrow(invalid);
        XamPulseException e = assertThrows(XamPulseException.class, () -> controller.putAllowList(user, 7L, LIST, http()));
        assertThat(e.getHttpStatus()).isEqualTo(400);
        assertThat(e).isSameAs(invalid);
        verify(audit, never()).record(any(), any(), anyString(), anyString(), any());
    }

    @Test
    void flagOffGetIsEnabledFalseOnlyAndReadsNothingAndPutIs404() throws Exception {
        controller.setRulesEnabled(false);
        XpHostSecurity out = controller.get(user, 7L);
        assertThat(out).isEqualTo(XpHostSecurity.disabled());
        String json = new ObjectMapper().registerModule(new JavaTimeModule()).writeValueAsString(out);
        assertThat(json).isEqualTo("{\"enabled\":false}");
        XamPulseException e = assertThrows(XamPulseException.class, () -> controller.putAllowList(user, 7L, LIST, http()));
        assertThat(e.getHttpStatus()).isEqualTo(404);
        verifyNoInteractions(allowList, coverage, audit);
        // Access is still checked first: another account is the same 404 as before.
        assertThrows(XamPulseException.class, () -> controller.get(user, 8L));
    }

    @Test
    void getIsViewerAndPutIsAdmin() throws Exception {
        assertThat(XamPulseHostSecurityController.class.getMethod("get", ClientUserDetails.class, Long.class)
                .getAnnotation(PreAuthorize.class).value()).isEqualTo(XamPulseRoles.VIEWER);
        assertThat(XamPulseHostSecurityController.class.getMethod("putAllowList", ClientUserDetails.class, Long.class,
                XpHostSecurityAllowList.class, jakarta.servlet.http.HttpServletRequest.class)
                .getAnnotation(PreAuthorize.class).value()).isEqualTo(XamPulseRoles.ADMIN);
    }
}
