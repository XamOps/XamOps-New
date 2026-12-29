package com.xammer.cloud.service.autospotting.aws.connection;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.FeatureConnection;
import com.xammer.cloud.repository.FeatureConnectionRepository;
import com.xammer.cloud.service.autospotting.AutoSpottingBlockedException;
import com.xammer.cloud.service.autospotting.aws.AwsSessionPolicies;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity.Kind;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AutoSpottingIdentityResolverTest {
    private final FeatureConnectionRepository repo = mock(FeatureConnectionRepository.class);
    private final AutoSpottingIdentityResolver resolver = new AutoSpottingIdentityResolver(repo);

    private static CloudAccount account(String accessType) {
        CloudAccount a = new CloudAccount();
        a.setId(5L);
        a.setProvider("AWS");
        a.setAccessType(accessType);
        a.setRoleArn("arn:aws:iam::111111111111:role/XamOpsReadOnly");
        a.setExternalId("rw-or-ro-external-id");
        a.setStackId("arn:aws:cloudformation:ap-south-1:111111111111:stack/own/1");
        a.setStackRegion("ap-south-1");
        a.setStackTemplateVersion("rw-2026.12.1");
        return a;
    }

    private static FeatureConnection row(String state, Boolean verified) {
        FeatureConnection c = new FeatureConnection();
        c.setCloudAccountId(5L);
        c.setState(state);
        c.setRoleArn("arn:aws:iam::111111111111:role/XamOpsAutoSpottingRole");
        c.setExternalId("as-external-id");
        c.setStackId("arn:aws:cloudformation:ap-south-1:111111111111:stack/as/2");
        c.setStackRegion("ap-south-1");
        c.setTemplateVersion("as-2026.12.1");
        c.setPermissionsVerified(verified);
        return c;
    }

    private void connection(FeatureConnection c) {
        when(repo.findByCloudAccountIdAndFeature(eq(5L), any())).thenReturn(Optional.ofNullable(c));
    }

    @Test
    void aReadWriteAccountIsFullAndTheConnectionRowIsIgnored() {
        connection(row("CONNECTED", true));
        AutoSpottingIdentity id = resolver.resolve(account(" Read-Write "));
        assertThat(id.kind()).isEqualTo(Kind.FULL);
        assertThat(id.simulateTargetArn()).isEqualTo("arn:aws:iam::111111111111:role/XamOpsReadOnly");
        assertThat(id.templateFamily()).isEqualTo("rw");
        assertThat(id.eventsStack().stackId()).contains("stack/own");
        verify(repo, never()).findByCloudAccountIdAndFeature(anyLong(), any());
    }

    @Test
    void aConnectedAccountWithPermissionsVerifiedTrueOrNullIsAutoSpottingOnly() {
        for (Boolean verified : new Boolean[] {true, null}) {
            resolver.invalidate(5L);
            connection(row("CONNECTED", verified));
            AutoSpottingIdentity id = resolver.resolve(account("read-only"));
            assertThat(id.kind()).as("verified=" + verified).isEqualTo(Kind.AUTOSPOTTING_ONLY);
            assertThat(id.simulateTargetArn()).endsWith("role/XamOpsAutoSpottingRole");
            assertThat(id.templateFamily()).isEqualTo("as");
            assertThat(id.templateVersion()).isEqualTo("as-2026.12.1");
            assertThat(id.eventsStack().stackId()).contains("stack/as");
        }
    }

    @Test
    void permissionsVerifiedFalseResolvesToReadOnly() {
        connection(row("CONNECTED", false));
        assertThat(resolver.resolve(account("read-only")).kind()).isEqualTo(Kind.READ_ONLY);
    }

    @Test
    void everyOtherStateIsReadOnly() {
        for (String state : new String[] {"PENDING", "STACK_UNREADABLE", "ROLE_MISSING", "DISCONNECTED"}) {
            resolver.invalidate(5L);
            connection(row(state, true));
            assertThat(resolver.resolve(account("read-only")).kind()).as(state).isEqualTo(Kind.READ_ONLY);
        }
        resolver.invalidate(5L);
        connection(null);
        assertThat(resolver.resolve(account("read-only")).kind()).isEqualTo(Kind.READ_ONLY);
    }

    @Test
    void theIdentityIsCachedUntilInvalidated() {
        connection(row("CONNECTED", true));
        resolver.resolve(account("read-only"));
        resolver.resolve(account("read-only"));
        verify(repo, times(1)).findByCloudAccountIdAndFeature(eq(5L), any());
        resolver.invalidate(5L);
        resolver.resolve(account("read-only"));
        verify(repo, times(2)).findByCloudAccountIdAndFeature(eq(5L), any());
    }

    @Test
    void aDatabaseFailurePropagatesInsteadOfFallingBackToReadOnly() {
        when(repo.findByCloudAccountIdAndFeature(eq(5L), any())).thenThrow(new IllegalStateException("db down"));
        assertThatThrownBy(() -> resolver.resolve(account("read-only"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aNonAwsAccountIsRefused() {
        CloudAccount gcp = account("read-only");
        gcp.setProvider("GCP");
        assertThatThrownBy(() -> resolver.resolve(gcp)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void writeCredentialsComeFromTheConnectionForAutoSpottingOnly() {
        connection(row("CONNECTED", true));
        AutoSpottingWriteCredentials c = resolver.writeCredentials(account("read-only"));
        assertThat(c.roleArn()).endsWith("role/XamOpsAutoSpottingRole");
        assertThat(c.externalId()).isEqualTo("as-external-id");
        assertThat(c.sessionName()).isEqualTo(AwsSessionPolicies.SESSION_NAME);
        assertThat(c.toString()).doesNotContain("as-external-id");
    }

    @Test
    void writeCredentialsForFullUseTheStoredRole() {
        AutoSpottingWriteCredentials c = resolver.writeCredentials(account("read-write"));
        assertThat(c.roleArn()).endsWith("role/XamOpsReadOnly");
        assertThat(c.externalId()).isEqualTo("rw-or-ro-external-id");
    }

    @Test
    void writeCredentialsForReadOnlyAreRefused() {
        connection(null);
        assertThatThrownBy(() -> resolver.writeCredentials(account("read-only")))
                .isInstanceOf(AutoSpottingBlockedException.class)
                .hasMessageNotContaining("AutoSpotting only");
    }

    @Test
    void theRefusalOffersTheConnectionOnlyWhenTheFlagIsOn() {
        connection(null);
        AsConnectionProperties on = new AsConnectionProperties(true, "*", "https://t/x.yml", "https://t/n.yaml",
                "ap-south-1", "", "XamOpsAutoSpottingRole", "", "", java.time.Duration.ofHours(24),
                java.time.Duration.ofDays(7), java.time.Duration.ofDays(30), java.time.Duration.ofSeconds(10), 3, 10);
        resolver.setProperties(on);
        assertThatThrownBy(() -> resolver.writeCredentials(account("read-only")))
                .isInstanceOf(AutoSpottingBlockedException.class)
                .hasMessageContaining("enable AutoSpotting only");
    }

    @Test
    void resolveNeverWrites() {
        connection(row("CONNECTED", true));
        resolver.resolve(account("read-only"));
        verify(repo, never()).save(any());
    }

    // ---- rotation fallback (OPEN-2) ----
    private static final java.time.Instant NOW = java.time.Instant.parse("2027-01-10T10:00:00Z");

    private AutoSpottingWriteCredentials writeCreds(String next, java.time.Instant expires) {
        FeatureConnection c = row("CONNECTED", true);
        c.setNextExternalId(next);
        c.setPendingExpiresAt(expires);
        connection(c);
        resolver.invalidate(5L);
        resolver.setClock(java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        return resolver.writeCredentials(account("read-only"));
    }

    @Test
    void anUnexpiredNextExternalIdIsOfferedAsTheFallback() {
        AutoSpottingWriteCredentials w = writeCreds("next-id", NOW.plusSeconds(60));
        assertThat(w.externalId()).isEqualTo("as-external-id");
        assertThat(w.fallbackExternalId()).isEqualTo("next-id");
        assertThat(w.fallbackExpiresAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(w.toString()).doesNotContain("next-id").doesNotContain("as-external-id");
    }

    @Test
    void anExpiredNextExternalIdIsNeverOffered() {
        assertThat(writeCreds("next-id", NOW).fallbackExternalId()).isNull();
        assertThat(writeCreds("next-id", NOW.minusSeconds(1)).fallbackExternalId()).isNull();
    }

    @Test
    void aNextExternalIdWithoutAnExpiryIsNeverOffered() {
        assertThat(writeCreds("next-id", null).fallbackExternalId()).isNull();
    }

    @Test
    void noNextExternalIdMeansNoFallback() {
        assertThat(writeCreds(null, NOW.plusSeconds(60)).fallbackExternalId()).isNull();
        assertThat(writeCreds(" ", NOW.plusSeconds(60)).fallbackExternalId()).isNull();
    }
}
