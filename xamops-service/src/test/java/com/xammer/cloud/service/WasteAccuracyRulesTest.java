package com.xammer.cloud.service;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.computeoptimizer.model.VolumeConfiguration;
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
    void newestSnapshotOfADeletedVolumeIsKeptButOlderOnesAreNot() {
        Snapshot oldOfGone = Snapshot.builder().snapshotId("snap-1").volumeId("vol-gone").startTime(OLD).build();
        Snapshot newOfGone = Snapshot.builder().snapshotId("snap-2").volumeId("vol-gone").startTime(RECENT).build();
        Snapshot ofLive = Snapshot.builder().snapshotId("snap-3").volumeId("vol-live").startTime(OLD).build();
        Snapshot copy = Snapshot.builder().snapshotId("snap-4").volumeId("vol-ffffffff").startTime(OLD).build();

        assertThat(OptimizationService.newestSnapshotPerMissingVolume(
                List.of(oldOfGone, newOfGone, ofLive, copy), java.util.Set.of("vol-live")))
                .containsExactlyInAnyOrder("snap-2", "snap-4");
    }

    @Test
    void legacyEuBucketLocationMapsToItsRegion() {
        assertThat(OptimizationService.bucketRegionOf(null)).isEqualTo("us-east-1");
        assertThat(OptimizationService.bucketRegionOf("")).isEqualTo("us-east-1");
        assertThat(OptimizationService.bucketRegionOf("EU")).isEqualTo("eu-west-1");
        assertThat(OptimizationService.bucketRegionOf("ap-south-1")).isEqualTo("ap-south-1");
    }

    @Test
    void ebsReasonSaysWhatChanges() {
        VolumeConfiguration current = VolumeConfiguration.builder().volumeType("gp3").volumeSize(300)
                .volumeBaselineIOPS(6000).volumeBaselineThroughput(250).build();
        VolumeConfiguration target = current.toBuilder().volumeBaselineIOPS(3000).volumeBaselineThroughput(253).build();
        assertThat(OptimizationService.volumeChangeReason(current, target, "NotOptimized"))
                .isEqualTo("Lower IOPS 6000 -> 3000; Raise throughput 250 -> 253 MiB/s");
        VolumeConfiguration gp2 = VolumeConfiguration.builder().volumeType("gp2").volumeSize(100).build();
        assertThat(OptimizationService.volumeChangeReason(gp2, gp2.toBuilder().volumeType("gp3").build(), "NotOptimized"))
                .isEqualTo("Change type gp2 -> gp3");
        assertThat(OptimizationService.volumeChangeReason(gp2, gp2, "NotOptimized")).isEqualTo("NotOptimized");
    }

    @Test
    void ebsLabelShowsIopsWhenOnlyIopsChange() {
        VolumeConfiguration current = VolumeConfiguration.builder().volumeType("io1").volumeSize(500)
                .volumeBaselineIOPS(10000).build();
        VolumeConfiguration target = VolumeConfiguration.builder().volumeType("io1").volumeSize(500)
                .volumeBaselineIOPS(3000).build();
        assertThat(OptimizationService.volumeLabel(current, target)).isEqualTo("io1 - 500GiB / 10000 IOPS");
        assertThat(OptimizationService.volumeLabel(target, current)).isEqualTo("io1 - 500GiB / 3000 IOPS");
        // Unchanged IOPS are left out.
        VolumeConfiguration gp3 = VolumeConfiguration.builder().volumeType("gp3").volumeSize(100)
                .volumeBaselineIOPS(3000).build();
        assertThat(OptimizationService.volumeLabel(gp3, gp3.toBuilder().volumeSize(50).build()))
                .isEqualTo("gp3 - 100GiB");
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
