package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.Sig;
import com.xammer.cloud.service.autospotting.aws.StackCapabilities;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulProperties.Severity;
import com.xammer.cloud.service.autospotting.spi.EligibilityResult.Check;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The stateful eligibility rules (design.md 7.1, 7.2, 7.3), a pure function of already-read inputs so it serves
 * LIST, PLAN and CONFIRM alike. A read that failed is a blocked {@code CHECK_FAILED}, never a pass. Severities
 * come from {@link StatefulProperties} (the PD answers); the "cannot proceed" codes are fixed and not
 * configurable (PD-41), and {@code STATEFUL_AZ_COVERAGE} is information only.
 *
 * <p>Carryover finding 6: the device lookup by {@code /dev/disk/by-id/nvme-...} exists only on Nitro, so a group
 * whose current or candidate instance types are not Nitro gets the fixed blocker {@code STATEFUL_NOT_NITRO}.
 */
public final class AwsStatefulEligibility {

    /** The acknowledgements every declared group gives (design.md 7.3). */
    public static final List<String> BASE_ACKS = List.of("ACK_ROOT_NOT_PRESERVED", "ACK_AZ_BOUND", "ACK_APP_FLUSH",
            "ACK_WRITE_PAUSE", "ACK_XAMOPS_OUTAGE", "ACK_PERMISSIONS", "ACK_APP_NOT_AUTOSTART", "ACK_SLOTS_INTERCHANGEABLE");
    public static final String ACK_HEALTH = "ACK_HEALTH_CONTRACT";
    public static final String ACK_INSTANCE_STORE = "ACK_INSTANCE_STORE_NOT_PRESERVED";
    /** The explicit choice for a suspected group that is not stateful (PD-02). */
    public static final String ACK_STATELESS = "ACK_STATELESS_GROUP";
    /** The first release version that carries the stateful capability. */
    public static final String MINIMUM_STACK_VERSION = "rw-2026.12.1";

    private AwsStatefulEligibility() {
    }

    /** A slot volume as read: its tags are valid, or not. */
    public record SlotVolume(String id, String az, boolean multiAttach, String attachedInstanceId,
                             Boolean deleteOnTermination, boolean tagsValid, String slotName) {
    }

    public record Inputs(
            boolean declared,
            boolean statelessAcknowledged,
            boolean dataOnInstanceStore,
            /** Acknowledgements the user gave; null when the request carries none (a plan view). */
            Set<String> acknowledgements,
            Sig<List<SlotVolume>> slotVolumes,
            /** A persistent non-root volume is attached or mapped (a suspicion signal only). */
            Sig<Boolean> persistentDataVolumes,
            boolean instanceStoreMapping,
            boolean hintTag,
            Sig<Set<String>> instancesNotOnlineInSsm,
            boolean elbHealthWithTargets,
            List<String> inServiceInstances,
            Map<String, String> inServiceAz,
            Set<String> groupAzs,
            Sig<List<String>> nonNitroTypes,
            String stackVersion,
            Boolean stackFeatureEnabled,
            boolean eventPathActive,
            Sig<Boolean> regionReady,
            String region,
            Sig<Boolean> hookConflict,
            int maxSlots,
            long maxVolumeSizeGib) {
        public Inputs {
            inServiceInstances = inServiceInstances == null ? List.of() : List.copyOf(inServiceInstances);
            inServiceAz = inServiceAz == null ? Map.of() : Map.copyOf(inServiceAz);
            groupAzs = groupAzs == null ? Set.of() : Set.copyOf(groupAzs);
        }
    }

    /** What the rules found. {@code requiredAcks} is what the plan lists; {@code missingAcks} is what confirm lacks. */
    public record Findings(List<Check> blockers, List<Check> warnings, List<String> requiredAcks, List<String> missingAcks) {
        public static Findings none() {
            return new Findings(List.of(), List.of(), List.of(), List.of());
        }

        public boolean any() {
            return !blockers.isEmpty() || !warnings.isEmpty();
        }
    }

    public static Findings evaluate(Inputs in, StatefulProperties p) {
        List<Check> blockers = new ArrayList<>();
        List<Check> warnings = new ArrayList<>();
        Set<String> required = new LinkedHashSet<>();
        boolean suspected = suspected(in);
        if (!in.declared()) {
            if (suspected && !in.statelessAcknowledged()) {
                emit(blockers, warnings, required, p.suspectedSeverity(), "STATEFUL_SUSPECTED", null,
                        "This group looks like it keeps data on a disk (a persistent data volume, instance store or a "
                                + "stateful hint tag). Choose one: declare it stateful and prepare it, or confirm that it is stateless.");
            }
            return finish(blockers, warnings, required, in);
        }
        // A declaration is recorded: the pre-checks.
        List<String> failed = new ArrayList<>();
        stackRules(in, blockers, failed);
        if (in.slotVolumes() instanceof Sig.Failed<List<SlotVolume>>) {
            blockers.add(Check.failed("b-CHECK_FAILED-STATEFUL_SLOT_VOLUMES", "Could not read the slot volumes.",
                    ((Sig.Failed<?>) in.slotVolumes()).kind()));
        } else if (in.slotVolumes() instanceof Sig.Ok<List<SlotVolume>> ok) {
            volumeRules(in, p, ok.value(), blockers, warnings, required, failed);
        }
        if (in.instancesNotOnlineInSsm() instanceof Sig.Ok<Set<String>> ssm && !ssm.value().isEmpty()) {
            failed.add("STATEFUL_NO_SSM");
            emit(blockers, warnings, required, p.noSsmSeverity(), "STATEFUL_NO_SSM", null,
                    "These instances are not Online in Systems Manager: " + String.join(", ", new java.util.TreeSet<>(ssm.value()))
                            + ". The SSM agent and an instance profile with SSM access are required.");
        } else if (in.instancesNotOnlineInSsm() instanceof Sig.Failed<Set<String>> f) {
            blockers.add(Check.failed("b-CHECK_FAILED-STATEFUL_SSM", "Could not read Systems Manager status.", f.kind()));
        }
        if (in.elbHealthWithTargets()) {
            emit(blockers, warnings, required, p.healthContractSeverity(), "STATEFUL_HEALTH_CONTRACT", ACK_HEALTH,
                    "This group uses load balancer health checks. The application must keep answering health while a "
                            + "slot is fenced, or Auto Scaling may replace the old instance during a move.");
        }
        if (in.dataOnInstanceStore() || (in.instanceStoreMapping() && in.declared())) {
            emit(blockers, warnings, required, p.instanceStoreSeverity(), "STATEFUL_INSTANCE_STORE", ACK_INSTANCE_STORE,
                    "Instance store is erased when an instance stops or terminates. Nothing XamOps does can keep it.");
        }
        if (in.hookConflict() instanceof Sig.Ok<Boolean> hc && hc.value()) {
            blockers.add(Check.of("b-STATEFUL_HOOK_CONFLICT", "STATEFUL_HOOK_CONFLICT",
                    "A lifecycle hook with the same transition and a conflicting name exists, or two more hooks would exceed the 50-hook limit."));
        }
        if (in.nonNitroTypes() instanceof Sig.Ok<List<String>> nn && !nn.value().isEmpty()) {
            blockers.add(Check.of("b-STATEFUL_NOT_NITRO", "STATEFUL_NOT_NITRO",
                    "Slot volumes are found by their NVMe device id, which exists only on Nitro instances. Not Nitro: "
                            + String.join(", ", nn.value()) + "."));
        } else if (in.nonNitroTypes() instanceof Sig.Failed<List<String>> f) {
            blockers.add(Check.failed("b-CHECK_FAILED-STATEFUL_NITRO", "Could not check the instance types.", f.kind()));
        }
        if (!in.eventPathActive()) {
            blockers.add(Check.of("b-STATEFUL_EVENT_PATH_NOT_ACTIVE", "STATEFUL_EVENT_PATH_NOT_ACTIVE",
                    "XamOps is not consuming Auto Scaling lifecycle events for this account, so a held launch would wait for its timeout."));
        }
        if (in.regionReady() instanceof Sig.Ok<Boolean> rr && !rr.value()) {
            blockers.add(Check.of("b-STATEFUL_REGION_NOT_READY", "STATEFUL_REGION_NOT_READY",
                    "The region " + in.region() + " has no matching handoff document or no enabled lifecycle rule. Update the stack."));
        } else if (in.regionReady() instanceof Sig.Failed<Boolean> f) {
            blockers.add(Check.failed("b-CHECK_FAILED-STATEFUL_REGION", "Could not check the region.", f.kind()));
        }
        if (!failed.isEmpty()) {
            emit(blockers, warnings, required, p.unpreparedSeverity(), "STATEFUL_DECLARED_UNPREPARED", null,
                    "The declared group is not prepared yet. Failed checks: " + String.join(", ", failed) + ".");
        }
        required.addAll(BASE_ACKS);
        return finish(blockers, warnings, required, in);
    }

    private static void stackRules(Inputs in, List<Check> blockers, List<String> failed) {
        if (!StackCapabilities.atLeast(in.stackVersion(), MINIMUM_STACK_VERSION)) {
            blockers.add(Check.of("b-STATEFUL_STACK_TOO_OLD", "STATEFUL_STACK_TOO_OLD",
                    "The XamOps stack in this account is older than " + MINIMUM_STACK_VERSION
                            + ", so the permissions for data preservation are missing. Update the stack."));
        } else if (!Boolean.TRUE.equals(in.stackFeatureEnabled())) {
            blockers.add(Check.of("b-STATEFUL_STACK_DISABLED", "STATEFUL_STACK_DISABLED",
                    "The stack is up to date but its stateful option (EnableAutoSpottingStateful) is off, so the document and the "
                            + "rule are not deployed. Turn it on and update the stack."));
        }
    }

    private static void volumeRules(Inputs in, StatefulProperties p, List<SlotVolume> vols, List<Check> blockers,
                                    List<Check> warnings, Set<String> required, List<String> failed) {
        if (vols.isEmpty()) {
            failed.add("STATEFUL_NO_PRESERVABLE_VOLUME");
            emit(blockers, warnings, required, p.noPreservableVolumeSeverity(), "STATEFUL_NO_PRESERVABLE_VOLUME", "ACK_ROOT_NOT_PRESERVED",
                    "No tagged data volume was found. Data on the root volume cannot be preserved by this mechanism. "
                            + "Create a slot volume, tag it and move the data to it (see the checklist).");
            return;
        }
        if (vols.size() > in.maxSlots()) {
            blockers.add(Check.of("b-STATEFUL_TOO_MANY_SLOTS", "STATEFUL_TOO_MANY_SLOTS",
                    "A group can have at most " + in.maxSlots() + " slots; " + vols.size() + " were found."));
        }
        if (vols.stream().anyMatch(v -> !v.tagsValid())) {
            blockers.add(Check.of("b-STATEFUL_VOLUME_UNTAGGED", "STATEFUL_VOLUME_UNTAGGED",
                    "A slot volume lacks the slot tags or has an invalid tag value, so XamOps cannot know where to attach or mount it."));
        }
        if (vols.stream().anyMatch(v -> Boolean.TRUE.equals(v.deleteOnTermination()))) {
            blockers.add(Check.of("b-STATEFUL_VOLUME_DOT", "STATEFUL_VOLUME_DOT",
                    "A slot volume is set to be deleted when its instance terminates. Turn DeleteOnTermination off."));
        }
        if (vols.stream().anyMatch(SlotVolume::multiAttach)) {
            failed.add("STATEFUL_VOLUME_MULTIATTACH");
            emit(blockers, warnings, required, p.multiattachSeverity(), "STATEFUL_VOLUME_MULTIATTACH", null,
                    "A slot volume is multi-attach. The handoff assumes one writer and does not handle multi-attach volumes.");
        }
        Set<String> inService = new LinkedHashSet<>(in.inServiceInstances());
        if (vols.stream().anyMatch(v -> v.attachedInstanceId() != null && !inService.contains(v.attachedInstanceId()))) {
            blockers.add(Check.of("b-STATEFUL_VOLUME_FOREIGN_OWNER", "STATEFUL_VOLUME_FOREIGN_OWNER",
                    "A slot volume is attached to an instance that is not an in-service instance of this group."));
        }
        long owned = vols.stream().map(SlotVolume::attachedInstanceId).filter(java.util.Objects::nonNull).distinct().count();
        if (vols.size() < in.inServiceInstances().size() || owned < in.inServiceInstances().size()) {
            failed.add("STATEFUL_SLOT_COUNT");
            emit(blockers, warnings, required, p.slotCountSeverity(), "STATEFUL_SLOT_COUNT", null,
                    "There are fewer slots (" + vols.size() + ") than in-service instances (" + in.inServiceInstances().size()
                            + "), or an instance does not own exactly one slot.");
        }
        if (vols.stream().anyMatch(v -> !in.groupAzs().contains(v.az()))) {
            emit(blockers, warnings, required, p.volumeAzSeverity(), "STATEFUL_VOLUME_AZ", null,
                    "A slot volume is in an Availability Zone the group does not use, so no instance of the group can use it.");
        }
        Set<String> slotAzs = new LinkedHashSet<>();
        vols.forEach(v -> slotAzs.add(v.az()));
        Set<String> uncovered = new LinkedHashSet<>(in.groupAzs());
        uncovered.removeAll(slotAzs);
        if (!uncovered.isEmpty()) {
            warnings.add(Check.of("w-stateful-az-coverage", "STATEFUL_AZ_COVERAGE",
                    "These zones have no slot volume: " + String.join(", ", uncovered)
                            + ". An ordinary launch there follows the no-slot rule."));
        }
    }

    private static boolean suspected(Inputs in) {
        boolean persistent = in.persistentDataVolumes() instanceof Sig.Ok<Boolean> ok && ok.value();
        return persistent || in.instanceStoreMapping() || in.hintTag();
    }

    private static void emit(List<Check> blockers, List<Check> warnings, Set<String> required, Severity sev, String code,
                             String ack, String text) {
        switch (sev) {
            case BLOCKER -> blockers.add(Check.of("b-" + code, code, text));
            case ACKNOWLEDGED_WARNING -> {
                warnings.add(Check.of("w-" + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-'), code, text));
                if (ack != null) {
                    required.add(ack);
                }
            }
            case INFO -> warnings.add(Check.of("w-" + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-'), code, text));
        }
    }

    private static Findings finish(List<Check> blockers, List<Check> warnings, Set<String> required, Inputs in) {
        List<String> missing = new ArrayList<>();
        if (in.acknowledgements() != null && in.declared()) {
            for (String a : required) {
                if (!in.acknowledgements().contains(a)) {
                    missing.add(a);
                }
            }
            if (!missing.isEmpty()) {
                blockers.add(Check.of("b-ACK_REQUIRED", "ACK_REQUIRED",
                        "These acknowledgements are required before the group can be converted: " + String.join(", ", missing) + "."));
            }
        }
        return new Findings(blockers, warnings, new ArrayList<>(required), missing);
    }
}
