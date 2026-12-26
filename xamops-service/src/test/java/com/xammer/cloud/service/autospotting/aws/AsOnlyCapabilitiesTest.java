package com.xammer.cloud.service.autospotting.aws;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The AutoSpotting-only capability table (design 5.10 and section 17 OQ-24, OQ-40). */
class AsOnlyCapabilitiesTest {
    @Test
    void versionCompareUsesTheAsPrefix() {
        assertThat(AsOnlyCapabilities.atLeast("as-2026.12.1", "as-2026.12.1")).isTrue();
        assertThat(AsOnlyCapabilities.atLeast("as-2027.01.1", "as-2026.12.1")).isTrue();
        assertThat(AsOnlyCapabilities.atLeast("as-2026.11.9", "as-2026.12.1")).isFalse();
        assertThat(AsOnlyCapabilities.atLeast("rw-2026.12.1", "as-2026.12.1")).isFalse();
        assertThat(AsOnlyCapabilities.atLeast("garbage", "as-2026.12.1")).isFalse();
    }

    @Test
    void aNullVersionIsNotOlderThanAnything() {
        assertThat(AsOnlyCapabilities.missingForConversion(null)).isEmpty();
        assertThat(AsOnlyCapabilities.missingForUpdate(null)).isEmpty();
    }

    @Test
    void anOlderRecordedVersionListsEveryCapabilityForTheUpdateBanner() {
        assertThat(AsOnlyCapabilities.missingForUpdate("as-2026.11.1"))
                .containsExactly(AsOnlyCapabilities.values());
        assertThat(AsOnlyCapabilities.missingForUpdate("as-2026.12.1")).isEmpty();
    }

    @Test
    void conversionIsBlockedOnlyForSecurityRelevantCapabilities() {
        // Nothing is marked security relevant at the first version, so an older stack warns and does not block.
        for (AsOnlyCapabilities c : AsOnlyCapabilities.values()) {
            assertThat(c.requiredForConversion()).isEqualTo(c.securityRelevant());
        }
        assertThat(AsOnlyCapabilities.missingForConversion("as-2026.11.1"))
                .allMatch(AsOnlyCapabilities::securityRelevant);
    }

    @Test
    void latestVersionIsTheTemplateVersion() {
        assertThat(AsOnlyCapabilities.latestVersion()).isEqualTo("as-2026.12.1");
        assertThat(AsOnlyCapabilities.MINIMUM_VERSION).isEqualTo(AsOnlyCapabilities.latestVersion());
    }
}
