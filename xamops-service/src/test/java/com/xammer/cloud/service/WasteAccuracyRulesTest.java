package com.xammer.cloud.service;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.model.Snapshot;
import software.amazon.awssdk.services.ecr.model.ImageDetail;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Pure rules behind the AWS waste detectors and the EC2 price lookup. */
class WasteAccuracyRulesTest {

    private static final Instant CUTOFF = Instant.now().minus(90, ChronoUnit.DAYS);
    private static final Instant OLD = CUTOFF.minus(30, ChronoUnit.DAYS);
    private static final Instant RECENT = Instant.now().minus(2, ChronoUnit.DAYS);

    @Test
    void ecrRepositoryPulledRecentlyIsNotStaleEvenIfPushedLongAgo() {
        ImageDetail pulledYesterday = ImageDetail.builder().imagePushedAt(OLD).lastRecordedPullTime(RECENT).build();
        assertThat(OptimizationService.isStaleEcrRepository(List.of(pulledYesterday), CUTOFF)).isFalse();
    }

    @Test
    void ecrRepositoryNeitherPushedNorPulledIsStale() {
        ImageDetail untouched = ImageDetail.builder().imagePushedAt(OLD).lastRecordedPullTime(OLD).build();
        ImageDetail neverPulled = ImageDetail.builder().imagePushedAt(OLD).build();
        assertThat(OptimizationService.isStaleEcrRepository(List.of(untouched, neverPulled), CUTOFF)).isTrue();
        assertThat(OptimizationService.isStaleEcrRepository(List.of(), CUTOFF)).isTrue();
    }

    @Test
    void snapshotSizeIsTheDataWrittenNotTheVolumeSize() {
        Snapshot written = Snapshot.builder().volumeSize(500).fullSnapshotSizeInBytes(20L * 1024 * 1024 * 1024).build();
        Snapshot unknown = Snapshot.builder().volumeSize(500).build();
        assertThat(OptimizationService.snapshotStoredGb(written)).isEqualTo(20.0);
        assertThat(OptimizationService.snapshotStoredGb(unknown)).isEqualTo(500.0);
    }

    @Test
    void copiedSnapshotPlaceholderVolumeIsNotASharedSource() {
        assertThat(OptimizationService.isRealSourceVolume("vol-0abc")).isTrue();
        assertThat(OptimizationService.isRealSourceVolume("vol-ffffffff")).isFalse();
        assertThat(OptimizationService.isRealSourceVolume(null)).isFalse();
    }

    @Test
    void idleWindowNeedsAResourceOlderThanTheWindow() {
        assertThat(OptimizationService.olderThan(OLD, CUTOFF)).isTrue();
        assertThat(OptimizationService.olderThan(RECENT, CUTOFF)).isFalse();
        assertThat(OptimizationService.olderThan(null, CUTOFF)).isFalse();
    }

    @Test
    void ec2PlatformsMapToPriceListAttributes() {
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Linux/UNIX"))
                .contains(PricingService.Ec2PriceProduct.LINUX);
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails(null))
                .contains(PricingService.Ec2PriceProduct.LINUX);
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Windows"))
                .contains(new PricingService.Ec2PriceProduct("Windows", "NA", "No License required"));
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Windows BYOL"))
                .contains(new PricingService.Ec2PriceProduct("Windows", "NA", "Bring your own license"));
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Windows with SQL Server Standard"))
                .contains(new PricingService.Ec2PriceProduct("Windows", "SQL Std", "No License required"));
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Red Hat Enterprise Linux"))
                .contains(new PricingService.Ec2PriceProduct("RHEL", "NA", null));
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Red Hat Enterprise Linux with HA"))
                .contains(new PricingService.Ec2PriceProduct("Red Hat Enterprise Linux with HA", "NA", null));
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("SUSE Linux"))
                .contains(new PricingService.Ec2PriceProduct("SUSE", "NA", null));
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Red Hat BYOL Linux"))
                .contains(PricingService.Ec2PriceProduct.LINUX);
        // Unknown platforms are not priced as Linux.
        assertThat(PricingService.Ec2PriceProduct.fromPlatformDetails("Something New")).isEqualTo(Optional.empty());
    }
}
