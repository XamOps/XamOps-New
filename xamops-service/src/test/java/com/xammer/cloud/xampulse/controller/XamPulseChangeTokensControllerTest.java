package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpChangeToken;
import com.xammer.cloud.xampulse.dto.XpChangeTokenInput;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.change.ChangeIngestTokenService;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XamPulseChangeTokensControllerTest {

    private static final Instant AT = Instant.parse("2026-03-01T10:00:00Z");

    private final ChangeIngestTokenService tokens = mock(ChangeIngestTokenService.class);
    private final AuditService audit = mock(AuditService.class);
    private final ClientUserDetails user = mock(ClientUserDetails.class);
    private final XamPulseChangeTokensController controller = new XamPulseChangeTokensController(tokens, audit);

    private static MockHttpServletRequest http() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr("198.51.100.7");
        return r;
    }

    @Test
    void createReturnsTheTokenOnceAndAuditsIt() {
        XpChangeToken created = new XpChangeToken(5L, 7L, "ci", "abcd1234", AT, "admin@example.com", null, "xpc_secret");
        when(tokens.create(user, 7L, "ci")).thenReturn(created);
        ResponseEntity<XpChangeToken> res = controller.create(user, new XpChangeTokenInput(7L, "ci"), http());
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().token()).isEqualTo("xpc_secret");
        assertThat(res.getHeaders().getCacheControl()).contains("no-store");
        verify(audit).record(user, 7L, "changes.token.create", "change-token:5", "198.51.100.7");
    }

    @Test
    void listIsWhatTheServiceReturnsWithoutRawTokens() {
        when(tokens.list(user, 7L)).thenReturn(List.of(new XpChangeToken(5L, 7L, "ci", "abcd1234", AT, "admin@example.com", null, null)));
        List<XpChangeToken> out = controller.list(user, 7L);
        assertThat(out).hasSize(1);
        assertThat(out.get(0).token()).isNull();
    }

    @Test
    void revokeIs204AndAuditedForTheTokensAccount() {
        when(tokens.revoke(user, 5L)).thenReturn(7L);
        assertThat(controller.revoke(user, 5L, http()).getStatusCode().value()).isEqualTo(204);
        verify(audit).record(user, 7L, "changes.token.revoke", "change-token:5", "198.51.100.7");
    }

    @Test
    void aTokenOutsideTheUsersAccountsIs404AndNotAudited() {
        when(tokens.revoke(user, 9L)).thenThrow(XamPulseException.notFound());
        XamPulseException e = assertThrows(XamPulseException.class, () -> controller.revoke(user, 9L, http()));
        assertThat(e.getHttpStatus()).isEqualTo(404);
        when(tokens.create(eq(user), eq(8L), anyString())).thenThrow(XamPulseException.notFound());
        assertThrows(XamPulseException.class, () -> controller.create(user, new XpChangeTokenInput(8L, "ci"), http()));
        verify(audit, never()).record(any(), any(), anyString(), anyString(), any());
    }

    @Test
    void everyEndpointIsAdminOnly() throws Exception {
        for (String m : List.of("list", "create", "revoke")) {
            var method = java.util.Arrays.stream(XamPulseChangeTokensController.class.getDeclaredMethods())
                    .filter(x -> x.getName().equals(m)).findFirst().orElseThrow();
            assertThat(method.getAnnotation(PreAuthorize.class).value()).isEqualTo(XamPulseRoles.ADMIN);
        }
    }
}
