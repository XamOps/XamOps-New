package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.AsConnectionDto;
import com.xammer.cloud.dto.autospotting.v2.AsDisconnectRequest;
import com.xammer.cloud.dto.autospotting.v2.AsQuickCreateDto;
import com.xammer.cloud.dto.autospotting.v2.AsUpdateGuideDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService;
import com.xammer.cloud.service.autospotting.core.AccountDeletionGuard;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The controller only gates on {@code requireAccess} and forwards; the service applies the connection rules. */
class AsConnectionControllerTest {
    private final CloudAccountAccessService access = mock(CloudAccountAccessService.class);
    private final AsConnectionService service = mock(AsConnectionService.class);
    private final AsConnectionController controller = new AsConnectionController(access, service);
    private final ClientUserDetails user = mock(ClientUserDetails.class);
    private final CloudAccount account = mock(CloudAccount.class);

    private void own() {
        when(access.requireAccess(user, 7L)).thenReturn(account);
    }

    private void foreign() {
        when(access.requireAccess(user, 8L)).thenThrow(new AccessDeniedException("no"));
    }

    private static void assertNoStore(ResponseEntity<?> response) {
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }

    @Test
    void everyEndpointChecksAccessFirstAndSendsNoStore() {
        own();
        AsConnectionDto dto = mock(AsConnectionDto.class);
        AsQuickCreateDto quick = mock(AsQuickCreateDto.class);
        AsUpdateGuideDto guide = mock(AsUpdateGuideDto.class);
        when(service.describe(account, user)).thenReturn(dto);
        when(service.createQuickCreate(account, user)).thenReturn(quick);
        when(service.rotate(account, user)).thenReturn(quick);
        when(service.verify(account, user)).thenReturn(dto);
        when(service.disconnect(account, user, "done", true)).thenReturn(dto);
        when(service.updateGuide(account, user)).thenReturn(guide);

        assertNoStore(controller.describe(7L, user));
        assertNoStore(controller.quickCreate(7L, user));
        assertNoStore(controller.rotate(7L, user));
        assertNoStore(controller.verify(7L, user));
        assertNoStore(controller.disconnect(7L, new AsDisconnectRequest("done", true), user));
        assertNoStore(controller.updateGuide(7L, user));

        verify(access, org.mockito.Mockito.times(6)).requireAccess(user, 7L);
    }

    @Test
    void aForeignAccountIsRefusedBeforeTheServiceIsTouched() {
        foreign();
        List<Runnable> calls = List.of(
                () -> controller.describe(8L, user),
                () -> controller.quickCreate(8L, user),
                () -> controller.rotate(8L, user),
                () -> controller.verify(8L, user),
                () -> controller.disconnect(8L, null, user),
                () -> controller.updateGuide(8L, user));
        for (Runnable call : calls) {
            assertThatThrownBy(call::run).isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(service);
    }

    @Test
    void aMissingDisconnectBodyMeansNoReasonAndNoConfirmation() {
        own();
        controller.disconnect(7L, null, user);
        verify(service).disconnect(account, user, null, false);
    }

    @Test
    void groupsManagedAnswers409WithTheDeletionGuardShape() {
        AccountDeletionGuard.Check check = new AccountDeletionGuard.Check(List.of(), List.of(), "/revert-all");
        ResponseEntity<Map<String, Object>> response =
                controller.groupsManaged(new AsConnectionService.GroupsManagedException(check));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertNoStore(response);
        assertThat(response.getBody()).containsEntry("code", "AS_ONLY_GROUPS_MANAGED")
                .containsEntry("revertAllPath", "/revert-all")
                .containsKeys("detail", "blocking", "stillConverted");
    }
}
