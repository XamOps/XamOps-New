package com.xammer.cloud.controller.autospotting;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.StackCapabilityDto;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.stack.StackDiagnosisService;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
class StackCapabilityControllerTest {
    private final CloudAccountAccessService access = mock(CloudAccountAccessService.class);
    private final StackDiagnosisService diagnosis = mock(StackDiagnosisService.class);
    private final StackCapabilityController controller = new StackCapabilityController(access, diagnosis);
    private static CloudAccount account(String accessType, String version) {
        CloudAccount a = new CloudAccount("Acme", "ext-1", accessType, mock(Client.class));
        a.setStackTemplateVersion(version);
        a.setProvider("AWS");
        return a;
    }
    private static CloudAccount settled(CloudAccount a) {
        a.setStackStatus("CREATE_COMPLETE");
        a.setStackCheckedAt(Instant.now());
        return a;
    }
    private StackCapabilityDto get(CloudAccount a) {
        when(access.requireAccess(any(), any())).thenReturn(a);
        return controller.capabilities(1L, null).getBody();
    }
    /** A diagnosis that stores what StackDiagnosisService.diagnose stores: status, check time and, when read, the version. */
    private void diagnoseReads(String status, String version) {
        doAnswer(inv -> {
            CloudAccount a = inv.getArgument(0);
            a.setStackStatus(status);
            a.setStackCheckedAt(Instant.now());
            if (version != null) {
                a.setStackTemplateVersion(version);
            }
            return null;
        }).when(diagnosis).diagnose(any(CloudAccount.class));
    }
    @Test
    void anOldReadWriteStackNamesWhatIsMissing() {
        StackCapabilityDto dto = StackCapabilityController.describe(settled(account("read-write", null)));
        assertThat(dto.applicable()).isTrue();
        assertThat(dto.updateRequired()).isTrue();
        assertThat(dto.versionStatus()).isEqualTo(StackCapabilityDto.LEGACY);
        assertThat(dto.missing()).extracting(StackCapabilityDto.Missing::code)
                .contains("AS_EVENTS_MULTI_REGION", "AS_PASSROLE_SCOPED", "AS_SIMULATE_SELF", "AS_QUOTA_READS");
        assertThat(dto.latestVersion()).isEqualTo("rw-2026.11.2");
    }
    @Test
    void aStackWithoutTheEventTagLookupIsPromptedToUpdate() {
        StackCapabilityDto dto = StackCapabilityController.describe(account("read-write", "rw-2026.11.1"));
        assertThat(dto.updateRequired()).isTrue();
        assertThat(dto.missing()).extracting(StackCapabilityDto.Missing::code).containsExactly("AS_EVENTS_TAG_LOOKUP");
        assertThat(dto.missing()).extracting(StackCapabilityDto.Missing::requiredForConversion).containsExactly(false);
    }
    @Test
    void aCurrentStackNeedsNoUpdate() {
        StackCapabilityDto dto = StackCapabilityController.describe(account("read-write", "rw-2026.11.2"));
        assertThat(dto.updateRequired()).isFalse();
        assertThat(dto.missing()).isEmpty();
        assertThat(dto.versionStatus()).isEqualTo(StackCapabilityDto.RECORDED);
    }
    @Test
    void aReadOnlyConnectionHasNoStackUpdateForThisPurpose() {
        StackCapabilityDto dto = StackCapabilityController.describe(account("read-only", null));
        assertThat(dto.applicable()).isFalse();
        assertThat(dto.updateRequired()).isFalse();
    }
    /** D-23d-03 as found on UAT: a current stack whose version was never recorded is read from its outputs, not reported as old. */
    @Test
    void aNullVersionIsRefreshedFromTheStackAndThenNeedsNoUpdate() {
        diagnoseReads("CREATE_COMPLETE", "rw-2026.11.2");
        StackCapabilityDto dto = get(account("read-write", null));
        assertThat(dto.templateVersion()).isEqualTo("rw-2026.11.2");
        assertThat(dto.updateRequired()).isFalse();
        assertThat(dto.versionStatus()).isEqualTo(StackCapabilityDto.RECORDED);
    }
    @Test
    void aStackThatCouldNotBeReadIsNotVerifiedAndIsNotToldToUpdate() {
        diagnoseReads("CONNECTION_BROKEN", null);
        StackCapabilityDto dto = get(account("read-write", null));
        assertThat(dto.updateRequired()).isFalse();
        assertThat(dto.missing()).isEmpty();
        assertThat(dto.versionStatus()).isEqualTo(StackCapabilityDto.UNVERIFIED);
    }
    @Test
    void aSettledStackWithNoVersionOutputIsOldAndIsToldToUpdate() {
        diagnoseReads("UPDATE_COMPLETE", null);
        StackCapabilityDto dto = get(account("read-write", null));
        assertThat(dto.updateRequired()).isTrue();
        assertThat(dto.versionStatus()).isEqualTo(StackCapabilityDto.LEGACY);
    }
    @Test
    void aRecentCheckIsNotRepeatedOnEveryPageLoad() {
        CloudAccount a = account("read-write", null);
        a.setStackStatus("UNKNOWN");
        a.setStackCheckedAt(Instant.now());
        get(a);
        verify(diagnosis, never()).diagnose(any(CloudAccount.class));
    }
    @Test
    void aRecordedVersionAndAReadOnlyAccountMakeNoLookup() {
        get(account("read-write", "rw-2026.11.2"));
        get(account("read-only", null));
        verify(diagnosis, never()).diagnose(any(CloudAccount.class));
    }
}
