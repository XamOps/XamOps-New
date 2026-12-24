package com.xammer.cloud.service.autospotting.aws.stateful;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.autospotting.aws.AwsErrors;
import com.xammer.cloud.service.autospotting.aws.AwsGroupFacts;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulSource;
import com.xammer.cloud.service.autospotting.aws.AwsViewSource;
import com.xammer.cloud.service.autospotting.aws.Sig;
import com.xammer.cloud.service.autospotting.aws.events.AwsEventProperties;
import com.xammer.cloud.service.autospotting.aws.stateful.AwsStatefulEligibility.Findings;
import com.xammer.cloud.service.autospotting.aws.stateful.AwsStatefulEligibility.SlotVolume;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.spi.EvalMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.autoscaling.model.DescribeLifecycleHooksRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesRequest;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Volume;
import software.amazon.awssdk.services.ssm.model.DescribeInstanceInformationRequest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads the stateful detection inputs (design.md 7.1) and runs {@link AwsStatefulEligibility}. A failed read
 * becomes a failed {@link Sig}, so it blocks as {@code CHECK_FAILED} and never passes. LIST mode reads nothing:
 * it is not the place for per-group volume reads, and conversion is blocked at PLAN and CONFIRM (which re-run
 * the rules). With the feature flag off this returns no findings and makes no call (AC-SF-01).
 */
@Component
public class StatefulEligibilityService {

    private static final Logger log = LoggerFactory.getLogger(StatefulEligibilityService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    static final Pattern SLOT_NAME = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    static final Pattern SLOT_DEVICE = Pattern.compile("^/dev/(sd[a-z]|xvd[a-z])$");
    static final Pattern SLOT_MOUNT = Pattern.compile("^/[A-Za-z0-9/_.-]{1,255}$");

    private final StatefulProperties props;
    private final StatefulStore store;
    private final AwsStatefulSource stateful;
    private final AwsViewSource views;
    private final AwsEventProperties eventProperties;

    public StatefulEligibilityService(StatefulProperties props, StatefulStore store, AwsStatefulSource stateful,
                                      AwsViewSource views, AwsEventProperties eventProperties) {
        this.props = props;
        this.store = store;
        this.stateful = stateful;
        this.views = views;
        this.eventProperties = eventProperties;
    }

    /** The findings for one group. Empty when the feature is off or the mode is LIST. */
    public Findings evaluate(CloudAccount account, AwsGroupFacts group, EvalMode mode) {
        if (!props.enabled() || mode == EvalMode.LIST || group == null
                || (!props.accountAllowed(account.getId()) && store.optInForGroupKey(account.getId(), group.groupKey()).isEmpty())) {
            return Findings.none();
        }
        try {
            return AwsStatefulEligibility.evaluate(read(account, group), props);
        } catch (RuntimeException e) {
            log.warn("stateful eligibility read for {} failed: {}", group.groupKey(), e.toString());
            return new Findings(List.of(com.xammer.cloud.service.autospotting.spi.EligibilityResult.Check.failed(
                    "b-CHECK_FAILED-STATEFUL", "Could not run the stateful checks.",
                    com.xammer.cloud.service.autospotting.spi.ErrorKind.TRANSIENT)), List.of(), List.of(), List.of());
        }
    }

    AwsStatefulEligibility.Inputs read(CloudAccount account, AwsGroupFacts group) {
        OptIn optIn = store.optInForGroupKey(account.getId(), group.groupKey()).orElse(null);
        boolean declared = optIn != null && optIn.state() != StatefulRecords.OptInState.STATELESS;
        Set<String> acks = null;
        boolean statelessAck = false;
        boolean instanceStoreData = false;
        if (optIn != null) {
            Set<String> parsed = new HashSet<>();
            try {
                var node = JSON.readTree(optIn.ackJson());
                node.path("acknowledgements").forEach(n -> parsed.add(n.asText()));
                statelessAck = optIn.state() == StatefulRecords.OptInState.STATELESS
                        || node.path("statelessAcknowledged").asBoolean(false);
                instanceStoreData = node.path("dataOnInstanceStore").asBoolean(false);
            } catch (Exception e) {
                parsed.clear();
            }
            acks = parsed;
        }
        var aws = stateful.statefulClient(account, group.region(), group.name());
        var view = views.view(account, group.region());
        List<String> inService = new ArrayList<>();
        Map<String, String> azOf = new java.util.HashMap<>();
        Set<String> types = new LinkedHashSet<>();
        for (AwsGroupFacts.InstanceFacts i : group.instances()) {
            if ("InService".equals(i.lifecycleState())) {
                inService.add(i.id());
                azOf.put(i.id(), i.az());
            }
            if (i.type() != null) {
                types.add(i.type());
            }
        }
        types.addAll(group.overrideTypes());

        Sig<List<SlotVolume>> slots = attempt(() -> slotVolumes(aws, group.name()));
        Sig<Boolean> persistent = attempt(() -> persistentData(aws, inService));
        Sig<Set<String>> notOnline = attempt(() -> notOnline(aws, inService));
        Sig<TypeFacts> typeFacts = attempt(() -> typeFacts(view, types));
        Sig<List<String>> nonNitro = typeFacts instanceof Sig.Ok<TypeFacts> tf ? Sig.ok(tf.value().nonNitro())
                : Sig.failed(((Sig.Failed<TypeFacts>) typeFacts).kind());
        boolean instanceStoreTypes = typeFacts instanceof Sig.Ok<TypeFacts> tf2 && tf2.value().instanceStore();
        String doc = account.getAsStatefulDocumentName() == null || account.getAsStatefulDocumentName().isBlank()
                ? props.documentNamePrefix() : account.getAsStatefulDocumentName();
        Sig<Boolean> regionReady = attempt(() -> regionReady(aws, doc));
        Sig<Boolean> hookConflict = attempt(() -> hookConflict(aws, group.name()));
        final boolean statelessAcknowledged = statelessAck;
        final boolean dataOnInstanceStore = instanceStoreData;
        boolean hint = group.tags().containsKey("xamops:stateful-hint");
        boolean elb = "ELB".equalsIgnoreCase(group.healthCheckType())
                && (!group.targetGroupArns().isEmpty() || !group.loadBalancerNames().isEmpty());
        return new AwsStatefulEligibility.Inputs(declared, statelessAcknowledged, dataOnInstanceStore, acks, slots, persistent,
                instanceStoreTypes, hint, notOnline, elb, inService, azOf, group.availabilityZones(), nonNitro,
                account.getStackTemplateVersion(), stackFeatureEnabled(account), eventPathActive(), regionReady,
                group.region(), hookConflict,
                props.maxSlotsPerGroup(), props.maxVolumeSizeGib());
    }

    private boolean eventPathActive() {
        return eventProperties.enabled() && !eventProperties.queueUrl().isBlank() && !eventProperties.recordOnly();
    }

    /** The stack output {@code AutoSpottingStatefulEnabled}, as recorded on the account when the stack was read. */
    private Boolean stackFeatureEnabled(CloudAccount account) {
        try {
            return "true".equalsIgnoreCase(account.getAsStatefulEnabled());
        } catch (RuntimeException e) {
            return Boolean.FALSE;
        }
    }

    private List<SlotVolume> slotVolumes(com.xammer.cloud.service.autospotting.aws.AwsStatefulClient aws, String group) {
        List<SlotVolume> out = new ArrayList<>();
        var res = aws.describeVolumes(DescribeVolumesRequest.builder()
                .filters(Filter.builder().name("tag:xamops:slot-group").values(group).build()).build());
        for (Volume v : res.volumes()) {
            Map<String, String> tags = new java.util.HashMap<>();
            v.tags().forEach(t -> tags.put(t.key(), t.value()));
            boolean valid = tags.get("xamops:slot") != null && SLOT_NAME.matcher(tags.get("xamops:slot")).matches()
                    && tags.get("xamops:slot-device") != null && SLOT_DEVICE.matcher(tags.get("xamops:slot-device")).matches()
                    && tags.get("xamops:slot-mount") != null && SLOT_MOUNT.matcher(tags.get("xamops:slot-mount")).matches()
                    && !tags.get("xamops:slot-mount").contains("..") && v.size() != null && v.size() <= props.maxVolumeSizeGib();
            String attached = v.attachments().isEmpty() ? null : v.attachments().get(0).instanceId();
            Boolean dot = v.attachments().isEmpty() ? null : v.attachments().get(0).deleteOnTermination();
            out.add(new SlotVolume(v.volumeId(), v.availabilityZone(), Boolean.TRUE.equals(v.multiAttachEnabled()), attached,
                    dot, valid, tags.get("xamops:slot")));
        }
        return out;
    }

    private Boolean persistentData(com.xammer.cloud.service.autospotting.aws.AwsStatefulClient aws, List<String> instances) {
        if (instances.isEmpty()) {
            return Boolean.FALSE;
        }
        var res = aws.describeInstances(DescribeInstancesRequest.builder().instanceIds(instances).build());
        for (var r : res.reservations()) {
            for (var i : r.instances()) {
                for (var m : i.blockDeviceMappings()) {
                    boolean root = m.deviceName().equals(i.rootDeviceName());
                    if (!root && m.ebs() != null && Boolean.FALSE.equals(m.ebs().deleteOnTermination())) {
                        return Boolean.TRUE;
                    }
                }
            }
        }
        return Boolean.FALSE;
    }

    private Set<String> notOnline(com.xammer.cloud.service.autospotting.aws.AwsStatefulClient aws, List<String> instances) {
        if (instances.isEmpty()) {
            return Set.of();
        }
        Set<String> online = new HashSet<>();
        var res = aws.describeInstanceInformation(DescribeInstanceInformationRequest.builder()
                .filters(f -> f.key("InstanceIds").values(instances)).build());
        res.instanceInformationList().forEach(i -> {
            if ("Online".equals(i.pingStatusAsString())) {
                online.add(i.instanceId());
            }
        });
        Set<String> missing = new LinkedHashSet<>(instances);
        missing.removeAll(online);
        return missing;
    }

    /** Of the group's current and candidate types: the non-Nitro ones (carryover finding 6), and whether any has instance store. */
    record TypeFacts(List<String> nonNitro, boolean instanceStore) {
    }

    private TypeFacts typeFacts(com.xammer.cloud.service.autospotting.aws.AwsReadOnlyView view, Set<String> types) {
        if (types.isEmpty()) {
            return new TypeFacts(List.of(), false);
        }
        List<String> out = new ArrayList<>();
        boolean[] store = {false};
        var res = view.ec2().describeInstanceTypes(DescribeInstanceTypesRequest.builder().instanceTypesWithStrings(types).build());
        res.instanceTypes().forEach(t -> {
            if (t.hypervisor() == null || !"nitro".equalsIgnoreCase(t.hypervisorAsString())) {
                out.add(t.instanceTypeAsString());
            }
            if (Boolean.TRUE.equals(t.instanceStorageSupported())) {
                store[0] = true;
            }
        });
        return new TypeFacts(out, store[0]);
    }

    /**
     * The group's region has the shipped document (Active, with the version marker) and the lifecycle-action rule
     * (ENABLED). The rule carries the same suffix as the document name (design 8.3).
     */
    private Boolean regionReady(com.xammer.cloud.service.autospotting.aws.AwsStatefulClient aws, String documentName) {
        try {
            var d = aws.describeDocument(software.amazon.awssdk.services.ssm.model.DescribeDocumentRequest.builder()
                    .name(documentName).build()).document();
            if (d == null || !"Active".equals(d.statusAsString()) || d.description() == null
                    || !d.description().startsWith(StatefulDocument.VERSION)) {
                return Boolean.FALSE;
            }
        } catch (software.amazon.awssdk.services.ssm.model.InvalidDocumentException e) {
            return Boolean.FALSE;
        }
        String suffix = documentName.startsWith(props.documentNamePrefix()) ? documentName.substring(props.documentNamePrefix().length()) : "";
        try {
            var rule = aws.describeRule(software.amazon.awssdk.services.eventbridge.model.DescribeRuleRequest.builder()
                    .name("xamops-as-asg-lifecycle-action" + suffix).build());
            return rule.state() == software.amazon.awssdk.services.eventbridge.model.RuleState.ENABLED;
        } catch (software.amazon.awssdk.services.eventbridge.model.ResourceNotFoundException e) {
            return Boolean.FALSE;
        }
    }

    private Boolean hookConflict(com.xammer.cloud.service.autospotting.aws.AwsStatefulClient aws, String group) {
        var hooks = aws.describeLifecycleHooks(DescribeLifecycleHooksRequest.builder().autoScalingGroupName(group).build())
                .lifecycleHooks();
        // Our name on the wrong transition is a conflict; so is a group that cannot take two more hooks.
        boolean conflict = hooks.stream().anyMatch(h ->
                (h.lifecycleHookName().equals(StatefulEventSink.LAUNCH_HOOK_NAME)
                        && !"autoscaling:EC2_INSTANCE_LAUNCHING".equals(h.lifecycleTransition()))
                || (h.lifecycleHookName().equals(StatefulEventSink.TERMINATE_HOOK_NAME)
                        && !"autoscaling:EC2_INSTANCE_TERMINATING".equals(h.lifecycleTransition())));
        long theirs = hooks.stream().filter(h -> !h.lifecycleHookName().startsWith("xamops-as-sf-")).count();
        return conflict || theirs + 2 > 50;
    }

    private static <T> Sig<T> attempt(java.util.function.Supplier<T> read) {
        try {
            return Sig.ok(read.get());
        } catch (software.amazon.awssdk.core.exception.SdkException e) {
            return Sig.failed(AwsErrors.classify(e));
        }
    }
}
