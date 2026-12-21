package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.dto.XpAccountRef;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The account picker's rows: an AWS account carries its account id, an Azure one its subscription. */
class XamPulseAccountsControllerTest {

    private static final String SUB = "11111111-2222-3333-4444-555555555555";

    private final XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
    private final XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
    private final XamPulseAccountsController controller = new XamPulseAccountsController(guard, configs);
    private final ClientUserDetails user =
            new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");

    @Test
    void anAzureAccountIsListedByItsSubscriptionWithoutAnAwsAccountId() {
        CloudAccount aws = account(1L, "AWS", "123456789012", null, "Prod");
        CloudAccount azure = account(2L, "Azure", null, SUB, "Azure prod");
        CloudAccount unnamed = account(3L, "AZURE", null, SUB.replace('1', 'a'), null);
        when(guard.accessibleAccounts(user)).thenReturn(List.of(aws, azure, unnamed));
        XpAccountConfig planned = new XpAccountConfig();
        planned.setCloudAccountId(2L);
        planned.setState("PLANNED");
        when(configs.findByCloudAccountIdIn(anyList())).thenReturn(List.of(planned));

        List<XpAccountRef> rows = controller.accounts(user);

        assertThat(rows).containsExactly(
                new XpAccountRef(1L, "123456789012", "Prod", XpAccountState.NOT_SET_UP, false, XpAccountRef.AWS, null),
                new XpAccountRef(2L, null, "Azure prod", XpAccountState.PLANNED, false, XpAccountRef.AZURE, SUB),
                new XpAccountRef(3L, null, SUB.replace('1', 'a'), XpAccountState.NOT_SET_UP, false, XpAccountRef.AZURE,
                        SUB.replace('1', 'a')));
    }

    private static CloudAccount account(Long id, String provider, String awsAccountId, String sub, String name) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setProvider(provider);
        a.setAwsAccountId(awsAccountId);
        a.setAzureSubscriptionId(sub);
        a.setAccountName(name);
        return a;
    }
}
