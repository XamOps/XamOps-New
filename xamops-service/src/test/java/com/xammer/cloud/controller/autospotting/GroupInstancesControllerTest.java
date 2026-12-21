package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.GroupInstancesDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.aws.AwsGroupInstancesReader;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The instances endpoint: tenancy first, AWS only, a validated key, errors passed through, no-store. */
class GroupInstancesControllerTest {

    private final CloudAccountAccessService access = mock(CloudAccountAccessService.class);
    private final AwsGroupInstancesReader reader = mock(AwsGroupInstancesReader.class);
    private final GroupInstancesController controller = new GroupInstancesController(access, reader);
    private final ClientUserDetails user = mock(ClientUserDetails.class);

    private CloudAccount account(String provider) {
        CloudAccount a = new CloudAccount();
        a.setId(7L);
        a.setProvider(provider);
        when(access.requireAccess(user, 7L)).thenReturn(a);
        return a;
    }

    @Test
    void anotherTenantsAccountIsDeniedBeforeAnyRead() {
        when(access.requireAccess(user, 99L)).thenThrow(new AccessDeniedException("no"));
        assertThatThrownBy(() -> controller.instances(99L, "us-east-1/web", null, user))
                .isInstanceOf(AccessDeniedException.class);
        verify(reader, never()).read(any(), anyString(), anyBoolean());
    }

    @Test
    void aGcpAccountIsNotSupportedAndNothingIsRead() {
        account("GCP");
        assertThatThrownBy(() -> controller.instances(7L, "us-central1/mig", null, user))
                .isInstanceOfSatisfying(AutoSpottingApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("AS_INSTANCES_NOT_SUPPORTED");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                });
        verify(reader, never()).read(any(), anyString(), anyBoolean());
    }

    @Test
    void badGroupKeysAreRefused() {
        account("AWS");
        for (String bad : List.of("../x", "web", "/web", "us-east-1/", "US-EAST-1/web", "us-east-1/a\u0001b")) {
            assertThatThrownBy(() -> controller.instances(7L, bad, null, user)).as(bad)
                    .isInstanceOfSatisfying(AutoSpottingApiException.class, e -> {
                        assertThat(e.getCode()).isEqualTo("CHECK_FAILED");
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    });
        }
        verify(reader, never()).read(any(), anyString(), anyBoolean());
    }

    @Test
    void readerErrorsPassThrough() {
        CloudAccount a = account("AWS");
        when(reader.read(a, "us-east-1/web", false)).thenThrow(new AutoSpottingApiException(HttpStatus.BAD_GATEWAY,
                "CLOUD_READ_FAILED", "XamOps couldn't read this group's instances right now (PERMISSION)."));
        when(reader.read(a, "us-east-1/gone", false)).thenThrow(new AutoSpottingApiException(HttpStatus.NOT_FOUND,
                "NOT_FOUND", "Group not found."));
        assertThatThrownBy(() -> controller.instances(7L, "us-east-1/web", null, user)).extracting("code")
                .isEqualTo("CLOUD_READ_FAILED");
        assertThatThrownBy(() -> controller.instances(7L, "us-east-1/gone", null, user)).extracting("code")
                .isEqualTo("NOT_FOUND");
    }

    @Test
    void successReturnsTheListWithNoStoreAndNoCacheRefreshes() {
        CloudAccount a = account("AWS");
        GroupInstancesDto dto = new GroupInstancesDto("us-east-1/web", Instant.now(),
                new GroupInstancesDto.Summary(1, 0, 1, 0), List.of(new GroupInstancesDto.Item("i-1", "m5.large", "SPOT",
                "us-east-1a", "InService", "Healthy", Instant.now(), false)));
        when(reader.read(eq(a), eq("us-east-1/web"), anyBoolean())).thenReturn(dto);
        ResponseEntity<GroupInstancesDto> r = controller.instances(7L, "us-east-1/web", null, user);
        assertThat(r.getBody()).isEqualTo(dto);
        assertThat(r.getHeaders().getCacheControl()).isEqualTo("no-store");
        controller.instances(7L, "us-east-1/web", "no-cache", user);
        verify(reader).read(a, "us-east-1/web", true);
    }
}
