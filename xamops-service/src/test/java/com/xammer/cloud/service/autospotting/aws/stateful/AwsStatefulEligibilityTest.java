package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.Sig;
import com.xammer.cloud.service.autospotting.aws.stateful.AwsStatefulEligibility.Findings;
import com.xammer.cloud.service.autospotting.aws.stateful.AwsStatefulEligibility.Inputs;
import com.xammer.cloud.service.autospotting.aws.stateful.AwsStatefulEligibility.SlotVolume;
import com.xammer.cloud.service.autospotting.spi.EligibilityResult.Check;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Each code at its approved severity (PD-01, 02, 04, 08, 21, 37 to 39, 41), and the Nitro rule (carryover 6). */
class AwsStatefulEligibilityTest {

    private final StatefulProperties props = StatefulProperties.approvedDefaults();

    private static SlotVolume vol(String id, String az, String owner) {
        return new SlotVolume(id, az, false, owner, owner == null ? null : Boolean.FALSE, true, "s-" + id);
    }

    private Inputs base(boolean declared) {
        return new Inputs(declared, false, false, Set.of(), Sig.ok(List.of(vol("vol-a", "ap-south-1a", "i-1"), vol("vol-b", "ap-south-1b", "i-2"))),
                Sig.ok(false), false, false, Sig.ok(Set.of()), false, List.of("i-1", "i-2"), Map.of("i-1", "ap-south-1a", "i-2", "ap-south-1b"),
                Set.of("ap-south-1a", "ap-south-1b"), Sig.ok(List.of()), "rw-2026.12.1", Boolean.TRUE, true, Sig.ok(true), "ap-south-1",
                Sig.ok(false), 20, 65536);
    }

    private static boolean has(List<Check> l, String code) {
        return l.stream().anyMatch(c -> c.code().equals(code));
    }

    private Inputs with(Inputs b, java.util.function.UnaryOperator<InputsBuilder> f) {
        return f.apply(new InputsBuilder(b)).build();
    }

    /** A tiny copy-with helper, since the record has many components. */
    static final class InputsBuilder {
        boolean declared, statelessAck, dataOnInstanceStore, instanceStoreMapping, hint, elb, eventPath;
        Set<String> acks;
        Sig<List<SlotVolume>> slots;
        Sig<Boolean> persistent, regionReady, hookConflict;
        Sig<Set<String>> notOnline;
        List<String> inService;
        Map<String, String> azOf;
        Set<String> azs;
        Sig<List<String>> nonNitro;
        String version;
        Boolean featureEnabled;
        String region;
        int maxSlots;
        long maxSize;

        InputsBuilder(Inputs i) {
            declared = i.declared(); statelessAck = i.statelessAcknowledged(); dataOnInstanceStore = i.dataOnInstanceStore();
            acks = i.acknowledgements(); slots = i.slotVolumes(); persistent = i.persistentDataVolumes();
            instanceStoreMapping = i.instanceStoreMapping(); hint = i.hintTag(); notOnline = i.instancesNotOnlineInSsm();
            elb = i.elbHealthWithTargets(); inService = i.inServiceInstances(); azOf = i.inServiceAz(); azs = i.groupAzs();
            nonNitro = i.nonNitroTypes(); version = i.stackVersion(); featureEnabled = i.stackFeatureEnabled();
            eventPath = i.eventPathActive(); regionReady = i.regionReady(); region = i.region(); hookConflict = i.hookConflict();
            maxSlots = i.maxSlots(); maxSize = i.maxVolumeSizeGib();
        }

        Inputs build() {
            return new Inputs(declared, statelessAck, dataOnInstanceStore, acks, slots, persistent, instanceStoreMapping, hint,
                    notOnline, elb, inService, azOf, azs, nonNitro, version, featureEnabled, eventPath, regionReady, region,
                    hookConflict, maxSlots, maxSize);
        }
    }

    @Test
    void aFullyPreparedDeclaredGroupHasNoBlocker() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.acks = Set.copyOf(AwsStatefulEligibility.BASE_ACKS); return b; }), props);
        assertThat(f.blockers()).isEmpty();
        assertThat(f.requiredAcks()).containsAll(AwsStatefulEligibility.BASE_ACKS);
    }

    @Test
    void anUndeclaredGroupWithNoSignalsIsLeftAlone() {
        assertThat(AwsStatefulEligibility.evaluate(base(false), props).any()).isFalse();
    }

    @Test
    void aSuspectedGroupMustMakeAnExplicitChoice() {
        Inputs suspected = with(base(false), b -> { b.persistent = Sig.ok(true); return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(suspected, props).blockers(), "STATEFUL_SUSPECTED")).isTrue();
        Inputs hint = with(base(false), b -> { b.hint = true; return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(hint, props).blockers(), "STATEFUL_SUSPECTED")).isTrue();
        Inputs stateless = with(base(false), b -> { b.persistent = Sig.ok(true); b.statelessAck = true; return b; });
        assertThat(AwsStatefulEligibility.evaluate(stateless, props).any()).isFalse();
    }

    @Test
    void aDeclaredGroupWithNoTaggedVolumeIsBlocked() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.slots = Sig.ok(List.of()); return b; }), props);
        assertThat(has(f.blockers(), "STATEFUL_NO_PRESERVABLE_VOLUME")).isTrue();
        assertThat(has(f.blockers(), "STATEFUL_DECLARED_UNPREPARED")).isTrue();
    }

    @Test
    void anInstanceNotOnlineInSsmBlocks() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.notOnline = Sig.ok(Set.of("i-2")); return b; }), props);
        assertThat(has(f.blockers(), "STATEFUL_NO_SSM")).isTrue();
    }

    @Test
    void aMultiAttachVolumeBlocks() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> {
            b.slots = Sig.ok(List.of(new SlotVolume("vol-a", "ap-south-1a", true, "i-1", false, true, "a"), vol("vol-b", "ap-south-1b", "i-2")));
            return b;
        }), props);
        assertThat(has(f.blockers(), "STATEFUL_VOLUME_MULTIATTACH")).isTrue();
    }

    @Test
    void fewerSlotsThanInstancesBlocksAndAVolumeInAnUnusedAzOnlyInforms() {
        Findings fewer = AwsStatefulEligibility.evaluate(with(base(true), b -> {
            b.slots = Sig.ok(List.of(vol("vol-a", "ap-south-1a", "i-1")));
            return b;
        }), props);
        assertThat(has(fewer.blockers(), "STATEFUL_SLOT_COUNT")).isTrue();
        Findings unused = AwsStatefulEligibility.evaluate(with(base(true), b -> {
            b.slots = Sig.ok(List.of(vol("vol-a", "ap-south-1a", "i-1"), vol("vol-b", "ap-south-1b", "i-2"), vol("vol-c", "ap-south-1c", null)));
            return b;
        }), props);
        assertThat(has(unused.blockers(), "STATEFUL_VOLUME_AZ")).isFalse();
        assertThat(has(unused.warnings(), "STATEFUL_VOLUME_AZ")).isTrue();
    }

    @Test
    void azCoverageIsInformationOnly() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> {
            b.azs = Set.of("ap-south-1a", "ap-south-1b", "ap-south-1c");
            b.acks = Set.copyOf(AwsStatefulEligibility.BASE_ACKS);
            return b;
        }), props);
        assertThat(has(f.warnings(), "STATEFUL_AZ_COVERAGE")).isTrue();
        assertThat(has(f.blockers(), "STATEFUL_AZ_COVERAGE")).isFalse();
    }

    @Test
    void healthContractNeedsAnAcknowledgementNotABlocker() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.elb = true; b.acks = Set.copyOf(AwsStatefulEligibility.BASE_ACKS); return b; }), props);
        assertThat(has(f.warnings(), "STATEFUL_HEALTH_CONTRACT")).isTrue();
        assertThat(f.requiredAcks()).contains("ACK_HEALTH_CONTRACT");
        assertThat(f.missingAcks()).containsExactly("ACK_HEALTH_CONTRACT");
        assertThat(has(f.blockers(), "ACK_REQUIRED")).isTrue();
    }

    @Test
    void instanceStoreDataBlocks() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.dataOnInstanceStore = true; return b; }), props);
        assertThat(has(f.blockers(), "STATEFUL_INSTANCE_STORE")).isTrue();
    }

    @Test
    void theFixedCannotProceedCodes() {
        Inputs old = with(base(true), b -> { b.version = "rw-2026.11.2"; return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(old, props).blockers(), "STATEFUL_STACK_TOO_OLD")).isTrue();
        Inputs off = with(base(true), b -> { b.featureEnabled = Boolean.FALSE; return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(off, props).blockers(), "STATEFUL_STACK_DISABLED")).isTrue();
        Inputs path = with(base(true), b -> { b.eventPath = false; return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(path, props).blockers(), "STATEFUL_EVENT_PATH_NOT_ACTIVE")).isTrue();
        Inputs region = with(base(true), b -> { b.regionReady = Sig.ok(false); return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(region, props).blockers(), "STATEFUL_REGION_NOT_READY")).isTrue();
        Inputs dot = with(base(true), b -> { b.slots = Sig.ok(List.of(new SlotVolume("vol-a", "ap-south-1a", false, "i-1", true, true, "a"), vol("vol-b", "ap-south-1b", "i-2"))); return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(dot, props).blockers(), "STATEFUL_VOLUME_DOT")).isTrue();
        Inputs untagged = with(base(true), b -> { b.slots = Sig.ok(List.of(new SlotVolume("vol-a", "ap-south-1a", false, "i-1", false, false, null), vol("vol-b", "ap-south-1b", "i-2"))); return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(untagged, props).blockers(), "STATEFUL_VOLUME_UNTAGGED")).isTrue();
        Inputs foreign = with(base(true), b -> { b.slots = Sig.ok(List.of(vol("vol-a", "ap-south-1a", "i-zzz"), vol("vol-b", "ap-south-1b", "i-2"))); return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(foreign, props).blockers(), "STATEFUL_VOLUME_FOREIGN_OWNER")).isTrue();
        Inputs conflict = with(base(true), b -> { b.hookConflict = Sig.ok(true); return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(conflict, props).blockers(), "STATEFUL_HOOK_CONFLICT")).isTrue();
        Inputs many = with(base(true), b -> { b.maxSlots = 1; return b; });
        assertThat(has(AwsStatefulEligibility.evaluate(many, props).blockers(), "STATEFUL_TOO_MANY_SLOTS")).isTrue();
    }

    @Test
    void aNonNitroTypeIsBlockedBecauseTheDeviceLookupNeedsNvmeById() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.nonNitro = Sig.ok(List.of("m4.large")); return b; }), props);
        assertThat(has(f.blockers(), "STATEFUL_NOT_NITRO")).isTrue();
    }

    @Test
    void aFailedReadBlocksAsCheckFailedNeverAsAPass() {
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.slots = Sig.failed(ErrorKind.PERMISSION); return b; }), props);
        assertThat(f.blockers()).anyMatch(c -> c.code().equals("CHECK_FAILED") && c.errorKind() == ErrorKind.PERMISSION);
        Findings nitro = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.nonNitro = Sig.failed(ErrorKind.TRANSIENT); return b; }), props);
        assertThat(nitro.blockers()).anyMatch(c -> c.code().equals("CHECK_FAILED"));
    }

    @Test
    void theSeveritiesComeFromTheConfigurationNotFromTheCode() {
        StatefulProperties d = StatefulProperties.approvedDefaults();
        StatefulProperties warn = new StatefulProperties(true, d.suspectedSeverity(), d.unpreparedSeverity(), d.noPreservableVolumeSeverity(),
                StatefulProperties.Severity.ACKNOWLEDGED_WARNING, d.multiattachSeverity(), d.healthContractSeverity(), d.slotCountSeverity(),
                d.volumeAzSeverity(), d.hookScriptSeverity(), d.instanceStoreSeverity(), d.slotlessLaunch(), d.plannedLaunchNoSlot(),
                d.launchHookDefault(), d.engagedHookBehavior(), d.engagedBackgroundBehavior(), 600, 300, 300, 60, 30, 10, 30, 60, 60, 30,
                d.hooksDuringFallback(), d.failedHandoffGroupAction(), 2, 2, d.reconcileInterval(), d.strandedAfter(), d.eventLookback(),
                20, 1, 65536L, 8, d.ssmPollInterval(), d.leaseRowRetention(), d.waitNoHandoffTimeout(), "XamOps-StatefulHandoff");
        Findings f = AwsStatefulEligibility.evaluate(with(base(true), b -> { b.notOnline = Sig.ok(Set.of("i-2")); return b; }), warn);
        assertThat(has(f.blockers(), "STATEFUL_NO_SSM")).isFalse();
        assertThat(has(f.warnings(), "STATEFUL_NO_SSM")).isTrue();
    }
}
