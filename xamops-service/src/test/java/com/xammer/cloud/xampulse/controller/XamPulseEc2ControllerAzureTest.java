package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpHostLimits;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.aws.CloudWatchViewService;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.insight.ThrottleRadarService;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Throttle Radar answers for an Azure VM from its agent's data alone; the AWS routes stay EC2-only. */
class XamPulseEc2ControllerAzureTest {

    private static final String VM = "az-0a1b2c3d-0000-4000-8000-00000000abcd";
    private static final Instant FROM = Instant.parse("2026-12-17T09:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-17T10:00:00Z");

    private final XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
    private final Ec2FactsService facts = mock(Ec2FactsService.class);
    private final CloudWatchViewService cloudWatch = mock(CloudWatchViewService.class);
    private final ThrottleRadarService radar = mock(ThrottleRadarService.class);
    private final XamPulseEc2Controller controller = new XamPulseEc2Controller(guard, mock(QueryScopeFactory.class), facts,
            cloudWatch, mock(AuditService.class), radar);
    private final ClientUserDetails user =
            new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");

    private static CloudAccount account(String provider, String aws, String sub) {
        CloudAccount a = new CloudAccount();
        a.setId(8L);
        a.setProvider(provider);
        a.setAwsAccountId(aws);
        a.setAzureSubscriptionId(sub);
        return a;
    }

    @Test
    void anAzureVmGetsTheRadarWithoutEc2Facts() {
        when(guard.requireWatchable(user, 8L)).thenReturn(account("Azure", null, "11111111-2222-3333-4444-555555555555"));
        XpHostLimits answer = new XpHostLimits(VM, FROM, TO, List.of(), List.of());
        when(radar.limits(user, 8L, VM, FROM, TO, Optional.empty())).thenReturn(answer);

        assertThat(controller.limits(user, VM, 8L, null, FROM, TO)).isSameAs(answer);
        verify(radar).limits(user, 8L, VM, FROM, TO, Optional.empty());
        verifyNoInteractions(facts, cloudWatch);
    }

    @Test
    void anAzureVmIdOnAnAwsAccountIsNotFound() {
        when(guard.requireWatchable(user, 8L)).thenReturn(account("AWS", "123456789012", null));
        assertThatThrownBy(() -> controller.limits(user, VM, 8L, null, FROM, TO))
                .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(404));
        verifyNoInteractions(radar, facts);
    }

    @Test
    void theAwsViewOfAnAzureVmIsNotFound() {
        assertThatThrownBy(() -> controller.aws(user, VM, 8L, null))
                .isInstanceOfSatisfying(XamPulseException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(404));
        verifyNoInteractions(facts);
    }
}
