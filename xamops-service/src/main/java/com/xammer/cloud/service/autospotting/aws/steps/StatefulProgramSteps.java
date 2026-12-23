package com.xammer.cloud.service.autospotting.aws.steps;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.autospotting.aws.AwsGroupFacts;
import com.xammer.cloud.service.autospotting.aws.AwsProgram;
import com.xammer.cloud.service.autospotting.aws.AwsReadOnlyView;
import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.stateful.HandoffCodes;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulProperties;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptInState;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.SlotState;
import com.xammer.cloud.service.autospotting.aws.stateful.SsmCommands;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulEventSink;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.autoscaling.model.CreateOrUpdateTagsRequest;
import software.amazon.awssdk.services.autoscaling.model.DeleteLifecycleHookRequest;
import software.amazon.awssdk.services.autoscaling.model.DeleteTagsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeLifecycleHooksRequest;
import software.amazon.awssdk.services.autoscaling.model.LifecycleHook;
import software.amazon.awssdk.services.autoscaling.model.PutLifecycleHookRequest;
import software.amazon.awssdk.services.autoscaling.model.Tag;
import software.amazon.awssdk.services.ec2.model.DescribeVolumesRequest;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Volume;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The program steps of stateful data preservation (stateful design 9.1). ENABLE gets, only when the group has an
 * opt-in row: {@code STATEFUL_PREFLIGHT}, {@code TAG_GROUP}, {@code INSTALL_HOOKS}, {@code REGISTER_SLOTS},
 * {@code CLEAR_FIRST_USE_TAG}, before {@code UPDATE_DISTRIBUTION}. REVERT and the ENABLE compensation get the
 * removal sequence in a defined order (carryover finding 1):
 *
 * <ol>
 *   <li>{@code REMOVE_LAUNCH_HOOK}: no new launch is held from now on;</li>
 *   <li>{@code WAIT_NO_HANDOFF}: in-flight handoffs finish. Their terminate hooks still exist, so a donor that
 *       is being fenced is not left half way. Bounded by {@code wait-no-handoff-timeout} (finding 10); on timeout
 *       the step fails {@code WAIT_NO_HANDOFF_TIMEOUT} and the hooks stay, data first;</li>
 *   <li>{@code REMOVE_TERM_HOOK};</li>
 *   <li>{@code UNTAG_GROUP}, last: the group tag is what the hook statement is conditioned on;</li>
 *   <li>{@code STATEFUL_OPT_OUT}: database rows only.</li>
 * </ol>
 * Every step is idempotent and check-before-act, and none deletes customer data.
 */
public final class StatefulProgramSteps {

    public static final String PREFLIGHT = "STATEFUL_PREFLIGHT";
    public static final String TAG_GROUP = "TAG_GROUP";
    public static final String INSTALL_HOOKS = "INSTALL_HOOKS";
    public static final String REGISTER_SLOTS = "REGISTER_SLOTS";
    public static final String CLEAR_FIRST_USE_TAG = "CLEAR_FIRST_USE_TAG";
    public static final String REMOVE_LAUNCH_HOOK = "REMOVE_LAUNCH_HOOK";
    public static final String WAIT_NO_HANDOFF = "WAIT_NO_HANDOFF";
    public static final String REMOVE_TERM_HOOK = "REMOVE_TERM_HOOK";
    public static final String UNTAG_GROUP = "UNTAG_GROUP";
    public static final String OPT_OUT = "STATEFUL_OPT_OUT";
    public static final String TAG_KEY = "xamops:autospotting:stateful";

    private static final Logger log = LoggerFactory.getLogger(StatefulProgramSteps.class);
    private static final UUID NO_SLOT = new UUID(0L, 0L);

    private StatefulProgramSteps() {
    }

    /** The opt-in program steps for ENABLE, in order. */
    public static List<com.xammer.cloud.service.autospotting.spi.Step> enableSteps(AwsStepServices services, AwsProgram p) {
        return List.of(new Preflight(services, p), new TagGroup(services, p), new InstallHooks(services, p),
                new RegisterSlots(services, p), new ClearFirstUseTag(services, p));
    }

    /** The removal sequence for REVERT and the ENABLE compensation; {@code deleteOptIn} is true for REVERT. */
    public static List<com.xammer.cloud.service.autospotting.spi.Step> removalSteps(AwsStepServices services, AwsProgram p,
                                                                                    boolean deleteOptIn) {
        return List.of(new RemoveHook(services, p, true), new WaitNoHandoff(services, p), new RemoveHook(services, p, false),
                new UntagGroup(services, p), new OptOut(services, p, deleteOptIn));
    }

    /** True when the group has an opt-in row and the flag is on: the programs then carry the stateful steps. */
    public static boolean applies(AwsStepServices services, UUID groupId) {
        StatefulProperties props = services.statefulProperties();
        StatefulStore store = services.statefulStore();
        return props != null && props.enabled() && store != null
                && store.optIn(groupId).map(o -> o.state() != OptInState.STATELESS).orElse(false);
    }

    /** True when the removal sequence has something to remove: the opt-in row says the tag or a hook was installed. */
    public static boolean needsRemoval(AwsStepServices services, UUID groupId) {
        StatefulProperties props = services.statefulProperties();
        StatefulStore store = services.statefulStore();
        return props != null && props.enabled() && store != null
                && store.optIn(groupId).map(o -> o.state() != OptInState.STATELESS
                        && (o.tagged() || o.hooksInstalled() || o.state() != OptInState.DECLARED)).orElse(false);
    }

    // ---- shared base ---------------------------------------------------------------------------

    abstract static class Base extends AwsStep {
        Base(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        AwsStatefulClient client(StepContext ctx) {
            CloudAccount account = account().orElseThrow(() -> new IllegalStateException("account missing"));
            return services.stateful(account, program.region(), program.groupName());
        }

        StatefulStore store() {
            return services.statefulStore();
        }

        StatefulProperties props() {
            return services.statefulProperties();
        }

        @Override
        public String describeIntent(StepContext ctx) {
            return name();
        }
    }

    // ---- ENABLE --------------------------------------------------------------------------------

    /**
     * STATEFUL_PREFLIGHT: the event path first (hooks installed with no handler would hold every launch), then the
     * side-effect-free document action {@code probe} on each in-service instance in HANDOFF_SSM mode. It is a
     * protocol step with its intent recorded because {@code SendCommand} is a write API, but it writes no state, so
     * {@code mutates()} is false and {@code first_mutation_seq} is not stamped (design 9.1).
     */
    public static final class Preflight extends Base {
        public Preflight(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        @Override
        public String name() {
            return PREFLIGHT;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            if (!services.eventPathActive()) {
                return failed(ErrorKind.VALIDATION, "STATEFUL_EVENT_PATH_NOT_ACTIVE",
                        "XamOps is not consuming Auto Scaling lifecycle events for this account, so no hook is installed.");
            }
            CloudAccount account = account().orElse(null);
            if (account == null) {
                return failed(ErrorKind.VALIDATION, "ACCOUNT_MISSING", "The connected account could not be found.");
            }
            AwsReadOnlyView view = services.view(account, program.region());
            var raw = services.statusReader().describeGroup(view, program.groupName());
            if (raw.isEmpty()) {
                return failed(ErrorKind.NOT_FOUND, "GROUP_NOT_FOUND", "The Auto Scaling group no longer exists.");
            }
            AwsGroupFacts facts = AwsGroupFacts.from(program.region(), raw.get());
            String doc = store().documentName(program.groupId());
            SsmCommands ssm = new SsmCommands(client(ctx), services.clock(),
                    d -> sleep(d), props().ssmPollInterval(), doc == null ? props().documentNamePrefix() : doc);
            Duration budget = Duration.ofSeconds(props().probeSeconds());
            for (AwsGroupFacts.InstanceFacts i : facts.instances()) {
                if (!"InService".equals(i.lifecycleState())) {
                    continue;
                }
                ctx.leaseHandle().assertHeld(ctx.callTimeout());
                SsmCommands.Result r = ssm.run(new SsmCommands.Invocation("probe", ctx.idempotencyToken(), i.id(),
                        NO_SLOT.toString(), 0, "/data", List.of("vol-00000000"), List.of("/dev/sdf"), false,
                        (int) budget.toSeconds()), budget);
                if (r.success()) {
                    continue;
                }
                if (r.exitCode() != null && r.exitCode() == 8) {
                    if (props().hookScriptSeverity() == StatefulProperties.Severity.BLOCKER) {
                        return failed(ErrorKind.VALIDATION, "STATEFUL_HOOK_SCRIPT_MISSING",
                                "A hook script is missing or not executable on " + i.id() + ".");
                    }
                    continue;
                }
                return failed(ErrorKind.CONFLICT, "STATEFUL_NO_SSM", "Instance " + i.id() + " did not answer the Systems Manager probe.");
            }
            return done("{\"preflight\":\"ok\"}");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet();
        }
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    /** TAG_GROUP: {@code xamops:autospotting:stateful=true}, {@code PropagateAtLaunch=false} (carryover finding 9). */
    public static final class TagGroup extends Base {
        public TagGroup(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        @Override
        public String name() {
            return TAG_GROUP;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            AwsStatefulClient aws = client(ctx);
            if (tagPresent(aws)) {
                store().setTagged(program.groupId(), true);
                return done("{\"tagged\":true,\"alreadyPresent\":true}");
            }
            // The flag is set before the call: a crash after the call still removes the tag at compensation.
            store().setTagged(program.groupId(), true);
            ctx.leaseHandle().assertHeld(ctx.callTimeout());
            var r = aws.tagGroup(CreateOrUpdateTagsRequest.builder().tags(Tag.builder()
                    .resourceId(program.groupName()).resourceType("auto-scaling-group").key(TAG_KEY).value("true")
                    .propagateAtLaunch(false).build()).build());
            String id = r.responseMetadata() == null ? null : r.responseMetadata().requestId();
            return new StepOutcome.Done("{\"tagged\":true}", id == null ? List.of() : List.of(id));
        }

        private boolean tagPresent(AwsStatefulClient aws) {
            return aws.describeGroupTags(software.amazon.awssdk.services.autoscaling.model.DescribeTagsRequest.builder()
                    .filters(software.amazon.awssdk.services.autoscaling.model.Filter.builder().name("auto-scaling-group")
                            .values(program.groupName()).build(),
                            software.amazon.awssdk.services.autoscaling.model.Filter.builder().name("key").values(TAG_KEY).build())
                    .build()).tags().stream().anyMatch(t -> "true".equals(t.value()));
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return tagPresent(client(ctx)) ? done("{\"tagged\":true,\"adopted\":true}") : notYet();
        }
    }

    /** INSTALL_HOOKS: the launch and terminate hooks, tag before hooks (the hook statement is conditioned on the tag). */
    public static final class InstallHooks extends Base {
        public InstallHooks(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        @Override
        public String name() {
            return INSTALL_HOOKS;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            AwsStatefulClient aws = client(ctx);
            store().setHooksInstalled(program.groupId(), true);
            List<String> ids = new ArrayList<>();
            for (PutLifecycleHookRequest req : requests()) {
                ctx.leaseHandle().assertHeld(ctx.callTimeout());
                try {
                    var r = aws.putLifecycleHook(req);
                    if (r.responseMetadata() != null && r.responseMetadata().requestId() != null) {
                        ids.add(r.responseMetadata().requestId());
                    }
                } catch (software.amazon.awssdk.awscore.exception.AwsServiceException e) {
                    String code = e.awsErrorDetails() == null ? "" : e.awsErrorDetails().errorCode();
                    if ("LimitExceeded".equals(code) || "ValidationError".equals(code)) {
                        return failed(ErrorKind.VALIDATION, "STATEFUL_HOOK_CONFLICT",
                                "The lifecycle hook could not be added: a conflicting hook exists or the hook limit is reached.");
                    }
                    throw e;
                }
            }
            return new StepOutcome.Done("{\"hooks\":2}", ids);
        }

        public List<PutLifecycleHookRequest> requests() {
            StatefulProperties p = props();
            return List.of(
                    PutLifecycleHookRequest.builder().autoScalingGroupName(program.groupName())
                            .lifecycleHookName(StatefulEventSink.LAUNCH_HOOK_NAME)
                            .lifecycleTransition("autoscaling:EC2_INSTANCE_LAUNCHING")
                            .heartbeatTimeout(p.launchHookTimeoutSeconds())
                            .defaultResult(p.launchHookDefault() == StatefulProperties.HookDefault.CONTINUE ? "CONTINUE" : "ABANDON").build(),
                    PutLifecycleHookRequest.builder().autoScalingGroupName(program.groupName())
                            .lifecycleHookName(StatefulEventSink.TERMINATE_HOOK_NAME)
                            .lifecycleTransition("autoscaling:EC2_INSTANCE_TERMINATING")
                            .heartbeatTimeout(p.termHookTimeoutSeconds()).defaultResult("CONTINUE").build());
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            List<LifecycleHook> hooks = client(ctx).describeLifecycleHooks(DescribeLifecycleHooksRequest.builder()
                    .autoScalingGroupName(program.groupName()).build()).lifecycleHooks();
            for (PutLifecycleHookRequest want : requests()) {
                boolean ok = hooks.stream().anyMatch(h -> h.lifecycleHookName().equals(want.lifecycleHookName())
                        && want.lifecycleTransition().equals(h.lifecycleTransition())
                        && want.heartbeatTimeout().equals(h.heartbeatTimeout())
                        && want.defaultResult().equals(h.defaultResult()));
                if (!ok) {
                    return notYet();
                }
            }
            return done("{\"hooks\":2,\"adopted\":true}");
        }
    }

    /** REGISTER_SLOTS: database only. Reads the slot tags once and stores them, with each volume's first-use value. */
    public static final class RegisterSlots extends Base {
        public RegisterSlots(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        @Override
        public String name() {
            return REGISTER_SLOTS;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            AwsStatefulClient aws = client(ctx);
            CloudAccount account = account().orElseThrow();
            AwsReadOnlyView view = services.view(account, program.region());
            var raw = services.statusReader().describeGroup(view, program.groupName());
            if (raw.isEmpty()) {
                return failed(ErrorKind.NOT_FOUND, "GROUP_NOT_FOUND", "The Auto Scaling group no longer exists.");
            }
            java.util.Set<String> inService = new java.util.HashSet<>();
            AwsGroupFacts.from(program.region(), raw.get()).instances().stream()
                    .filter(i -> "InService".equals(i.lifecycleState())).forEach(i -> inService.add(i.id()));
            var vols = aws.describeVolumes(DescribeVolumesRequest.builder()
                    .filters(Filter.builder().name("tag:xamops:slot-group").values(program.groupName()).build()).build()).volumes();
            if (vols.isEmpty()) {
                return failed(ErrorKind.VALIDATION, "STATEFUL_NO_PRESERVABLE_VOLUME", "No tagged slot volume was found.");
            }
            Map<String, List<Volume>> bySlot = new LinkedHashMap<>();
            for (Volume v : vols) {
                String name = tag(v, "xamops:slot");
                if (name == null) {
                    return failed(ErrorKind.VALIDATION, "STATEFUL_VOLUME_UNTAGGED", "A slot volume has no slot name tag.");
                }
                bySlot.computeIfAbsent(name, k -> new ArrayList<>()).add(v);
            }
            if (bySlot.size() > props().maxSlotsPerGroup()) {
                return failed(ErrorKind.VALIDATION, "STATEFUL_TOO_MANY_SLOTS", "The group has more slots than the limit.");
            }
            List<SlotRow> rows = new ArrayList<>();
            int index = 0;
            Instant now = services.clock().instant();
            for (Map.Entry<String, List<Volume>> e : new java.util.TreeMap<>(bySlot).entrySet()) {
                List<Volume> vs = e.getValue();
                if (vs.size() > props().maxVolumesPerSlot()) {
                    return failed(ErrorKind.VALIDATION, "STATEFUL_SLOT_COUNT", "A slot has more volumes than the limit.");
                }
                String owner = null;
                for (Volume v : vs) {
                    if (!v.attachments().isEmpty()) {
                        String inst = v.attachments().get(0).instanceId();
                        if (!inService.contains(inst)) {
                            return failed(ErrorKind.VALIDATION, "STATEFUL_VOLUME_FOREIGN_OWNER",
                                    "A slot volume is attached to an instance that is not in service in this group.");
                        }
                        owner = inst;
                    }
                }
                Map<String, String> devices = new LinkedHashMap<>();
                List<String> ids = new ArrayList<>();
                for (Volume v : vs) {
                    ids.add(v.volumeId());
                    devices.put(v.volumeId(), tag(v, "xamops:slot-device"));
                }
                Volume first = vs.get(0);
                rows.add(new SlotRow(UUID.nameUUIDFromBytes((program.groupId() + "/" + e.getKey()).getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        program.groupId(), e.getKey(), first.availabilityZone(), ids, devices, tag(first, "xamops:slot-mount"),
                        "true".equals(tag(first, "xamops:first-use")), owner == null ? SlotState.AVAILABLE : SlotState.ATTACHED,
                        owner, owner, index++, 0L, owner == null ? now : null, null, now, 0L));
            }
            rows.forEach(r -> store().insertSlot(r));
            store().setOptInState(program.groupId(), OptInState.ACTIVE);
            return done("{\"slots\":" + rows.size() + "}");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet();
        }
    }

    private static String tag(Volume v, String key) {
        return v.tags().stream().filter(t -> key.equals(t.key())).map(software.amazon.awssdk.services.ec2.model.Tag::value)
                .findFirst().orElse(null);
    }

    /** CLEAR_FIRST_USE_TAG: a failure is recorded and never fails ENABLE; the database is the source of truth. */
    public static final class ClearFirstUseTag extends Base {
        public ClearFirstUseTag(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        @Override
        public String name() {
            return CLEAR_FIRST_USE_TAG;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            List<String> ids = new ArrayList<>();
            for (SlotRow s : store().slots(program.groupId())) {
                if (s.firstUse()) {
                    ids.addAll(s.volumeIds());
                }
            }
            if (ids.isEmpty()) {
                return done("{\"cleared\":0}");
            }
            try {
                ctx.leaseHandle().assertHeld(ctx.callTimeout());
                client(ctx).unlabelVolume(software.amazon.awssdk.services.ec2.model.DeleteTagsRequest.builder().resources(ids)
                        .tags(software.amazon.awssdk.services.ec2.model.Tag.builder().key("xamops:first-use").build()).build());
                return done("{\"cleared\":" + ids.size() + "}");
            } catch (software.amazon.awssdk.core.exception.SdkException e) {
                log.warn("CLEAR_FIRST_USE_TAG failed for group {}: {}", program.groupName(), e.toString());
                return done("{\"cleared\":0,\"warning\":\"SLOT_TAG_FAILED\"}");
            }
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet();
        }
    }

    // ---- REVERT and ENABLE compensation --------------------------------------------------------

    /** REMOVE_LAUNCH_HOOK or REMOVE_TERM_HOOK: deleting a missing hook is treated as done. */
    public static final class RemoveHook extends Base {
        private final boolean launch;

        public RemoveHook(AwsStepServices services, AwsProgram program, boolean launch) {
            super(services, program);
            this.launch = launch;
        }

        @Override
        public String name() {
            return launch ? REMOVE_LAUNCH_HOOK : REMOVE_TERM_HOOK;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        private String hookName() {
            return launch ? StatefulEventSink.LAUNCH_HOOK_NAME : StatefulEventSink.TERMINATE_HOOK_NAME;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            AwsStatefulClient aws = client(ctx);
            if (!hookPresent(aws)) {
                return done("{\"removed\":true,\"alreadyAbsent\":true}");
            }
            ctx.leaseHandle().assertHeld(ctx.callTimeout());
            try {
                aws.deleteLifecycleHook(DeleteLifecycleHookRequest.builder().autoScalingGroupName(program.groupName())
                        .lifecycleHookName(hookName()).build());
            } catch (software.amazon.awssdk.awscore.exception.AwsServiceException e) {
                if (e.awsErrorDetails() != null && "ValidationError".equals(e.awsErrorDetails().errorCode())) {
                    return done("{\"removed\":true,\"alreadyAbsent\":true}");
                }
                throw e;
            }
            return done("{\"removed\":true}");
        }

        private boolean hookPresent(AwsStatefulClient aws) {
            return aws.describeLifecycleHooks(DescribeLifecycleHooksRequest.builder().autoScalingGroupName(program.groupName())
                    .lifecycleHookNames(hookName()).build()).lifecycleHooks().stream()
                    .anyMatch(h -> hookName().equals(h.lifecycleHookName()));
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return hookPresent(client(ctx)) ? notYet() : done("{\"removed\":true,\"adopted\":true}");
        }
    }

    private static final Map<String, Instant> WAIT_STARTED = new ConcurrentHashMap<>();

    /**
     * WAIT_NO_HANDOFF: read only. Waits until no non-terminal handoff exists for the group. It has a timeout
     * ({@code wait-no-handoff-timeout}, carryover finding 10): after it the step fails
     * {@code WAIT_NO_HANDOFF_TIMEOUT} with {@link ErrorKind#CONFLICT}, so the operation parks and alerts instead of
     * removing a hook under a running handoff. The terminate hook of a handoff in flight still exists while it waits.
     */
    public static final class WaitNoHandoff extends Base {
        public WaitNoHandoff(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        @Override
        public String name() {
            return WAIT_NO_HANDOFF;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            String key = ctx.operationId() + "/" + ctx.seq();
            Instant now = services.clock().instant();
            Instant started = WAIT_STARTED.computeIfAbsent(key, k -> now);
            if (!store().hasActiveHandoff(program.groupId())) {
                WAIT_STARTED.remove(key);
                return done("{\"handoffs\":0}");
            }
            if (!started.plus(props().waitNoHandoffTimeout()).isAfter(now)) {
                WAIT_STARTED.remove(key);
                return failed(ErrorKind.CONFLICT, HandoffCodes.WAIT_NO_HANDOFF_TIMEOUT,
                        "A handoff is still running. The hooks stay installed until it ends.");
            }
            return new StepOutcome.InProgress(Duration.ofSeconds(5), "{\"waiting\":\"handoff\"}");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet();
        }
    }

    /** UNTAG_GROUP: last, after both hooks are gone. */
    public static final class UntagGroup extends Base {
        public UntagGroup(AwsStepServices services, AwsProgram program) {
            super(services, program);
        }

        @Override
        public String name() {
            return UNTAG_GROUP;
        }

        @Override
        public boolean mutates() {
            return true;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            AwsStatefulClient aws = client(ctx);
            if (!present(aws)) {
                return done("{\"untagged\":true,\"alreadyAbsent\":true}");
            }
            ctx.leaseHandle().assertHeld(ctx.callTimeout());
            aws.untagGroup(DeleteTagsRequest.builder().tags(Tag.builder().resourceId(program.groupName())
                    .resourceType("auto-scaling-group").key(TAG_KEY).build()).build());
            return done("{\"untagged\":true}");
        }

        private boolean present(AwsStatefulClient aws) {
            return !aws.describeGroupTags(software.amazon.awssdk.services.autoscaling.model.DescribeTagsRequest.builder()
                    .filters(software.amazon.awssdk.services.autoscaling.model.Filter.builder().name("auto-scaling-group")
                            .values(program.groupName()).build(),
                            software.amazon.awssdk.services.autoscaling.model.Filter.builder().name("key").values(TAG_KEY).build())
                    .build()).tags().isEmpty();
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return present(client(ctx)) ? notYet() : done("{\"untagged\":true,\"adopted\":true}");
        }
    }

    /** STATEFUL_OPT_OUT: database only. REVERT deletes the opt-in row; an ENABLE compensation keeps it DECLARED. */
    public static final class OptOut extends Base {
        private final boolean delete;

        public OptOut(AwsStepServices services, AwsProgram program, boolean delete) {
            super(services, program);
            this.delete = delete;
        }

        @Override
        public String name() {
            return OPT_OUT;
        }

        @Override
        StepOutcome doExecute(StepContext ctx) {
            store().deleteSlots(program.groupId());
            if (delete) {
                store().deleteOptIn(program.groupId());
            } else {
                store().setTagged(program.groupId(), false);
                store().setHooksInstalled(program.groupId(), false);
                store().setOptInState(program.groupId(), OptInState.DECLARED);
            }
            return done("{\"optIn\":\"" + (delete ? "removed" : "declared") + "\"}");
        }

        @Override
        StepOutcome doProbe(StepContext ctx) {
            return notYet();
        }
    }
}
