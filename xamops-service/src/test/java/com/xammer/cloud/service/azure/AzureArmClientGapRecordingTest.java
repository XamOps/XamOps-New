package com.xammer.cloud.service.azure;

import com.azure.core.credential.TokenCredential;
import com.xammer.cloud.permissions.PermissionGap;
import com.xammer.cloud.permissions.PermissionGapRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Which token failures are recorded as an unreachable subscription.
 *
 * <p>An id that is not a connected Azure subscription (in practice another provider's account id
 * sent to an Azure endpoint) must not be recorded: the gap would be filed under that other
 * account's id and mark it unreachable.
 */
class AzureArmClientGapRecordingTest {

    private final AzureClientProvider clientProvider = mock(AzureClientProvider.class);
    private final PermissionGapRegistry registry = mock(PermissionGapRegistry.class);
    private final AzureArmClient client = new AzureArmClient(clientProvider, registry);

    @Test
    void unknownSubscriptionIdIsNotRecordedAsUnreachable() {
        when(clientProvider.getCredential("605134457560"))
                .thenThrow(new AzureClientProvider.SubscriptionNotFoundException("605134457560"));

        assertThatThrownBy(() -> client.getToken("605134457560"))
                .isInstanceOf(AzureArmClient.AzureArmException.class);

        verify(registry, never()).record(any());
    }

    @Test
    void failedSignInIsStillRecordedAsUnreachable() {
        TokenCredential credential = mock(TokenCredential.class);
        when(credential.getToken(any())).thenThrow(new RuntimeException("AADSTS7000215: Invalid client secret"));
        when(clientProvider.getCredential("sub-123")).thenReturn(credential);

        assertThatThrownBy(() -> client.getToken("sub-123"))
                .isInstanceOf(AzureArmClient.AzureArmException.class);

        ArgumentCaptor<PermissionGap> gap = ArgumentCaptor.forClass(PermissionGap.class);
        verify(registry).record(gap.capture());
        assertThat(gap.getValue().getAccountId()).isEqualTo("sub-123");
        assertThat(gap.getValue().getKind()).isEqualTo(PermissionGap.Kind.ROLE_UNREACHABLE);
    }
}
