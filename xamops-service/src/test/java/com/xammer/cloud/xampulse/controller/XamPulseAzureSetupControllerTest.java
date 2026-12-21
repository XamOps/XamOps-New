package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpAzurePlanRequest;
import com.xammer.cloud.xampulse.dto.XpAzureSetup;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import com.xammer.cloud.xampulse.service.setup.AzureSetupService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Azure setup answers only for the caller's Azure connections; every other account is the same 404. */
class XamPulseAzureSetupControllerTest {

    private final XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
    private final AzureSetupService setup = mock(AzureSetupService.class);
    private final XamPulseAzureSetupController controller = new XamPulseAzureSetupController(guard, setup);
    private final ClientUserDetails user =
            new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");

    @Test
    void anAzureAccountGetsItsSetup() {
        CloudAccount azure = account(3L, "Azure", null, "11111111-2222-3333-4444-555555555555");
        when(guard.require(user, 3L)).thenReturn(azure);
        XpAzureSetup answer = new XpAzureSetup(null, azure.getAzureSubscriptionId(), null, false, null, null, List.of(), null);
        when(setup.setup(azure)).thenReturn(answer);
        when(setup.plan(eq(azure), any(), eq(user), any())).thenReturn(answer);

        assertThat(controller.setup(user, 3L)).isSameAs(answer);
        assertThat(controller.plan(user, 3L, new XpAzurePlanRequest(List.of()), new MockHttpServletRequest())).isSameAs(answer);
    }

    @Test
    void anAwsOrGcpAccountOrAnAzureOneWithoutASubscriptionIsNotFound() {
        when(guard.require(user, 1L)).thenReturn(account(1L, "AWS", "123456789012", null));
        when(guard.require(user, 2L)).thenReturn(account(2L, "GCP", null, null));
        when(guard.require(user, 4L)).thenReturn(account(4L, "Azure", null, ""));
        for (long id : new long[] {1L, 2L, 4L}) {
            assertThatThrownBy(() -> controller.setup(user, id))
                    .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(404));
            assertThatThrownBy(() -> controller.plan(user, id, new XpAzurePlanRequest(List.of()), new MockHttpServletRequest()))
                    .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(404));
        }
        verifyNoInteractions(setup);
    }

    private static CloudAccount account(Long id, String provider, String awsAccountId, String sub) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setProvider(provider);
        a.setAwsAccountId(awsAccountId);
        a.setAzureSubscriptionId(sub);
        return a;
    }
}
