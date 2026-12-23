package com.xammer.cloud.service.autospotting.aws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.autospotting.aws.AwsEligibilityRules.QuotaInfo;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.switches.AutoSpottingSwitchProperties;
import com.xammer.cloud.service.autospotting.spi.EligibilityResult;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService.PriceKey;
import com.xammer.cloud.service.autospotting.spi.EstimatePriceService.PricedRate;
import com.xammer.cloud.service.autospotting.spi.EvalMode;
import com.xammer.cloud.service.autospotting.spi.GroupRef;
import com.xammer.cloud.service.autospotting.spi.GroupStatus;
import com.xammer.cloud.service.autospotting.spi.OperationContext;
import com.xammer.cloud.service.autospotting.spi.PlanBody;
import com.xammer.cloud.service.autospotting.spi.PlanOptions;
import com.xammer.cloud.service.autospotting.spi.PlanRequest;
import com.xammer.cloud.service.autospotting.spi.Profile;
import com.xammer.cloud.service.autospotting.spi.ReadOnlyCloudView;
import com.xammer.cloud.service.autospotting.spi.ReconcileAction;
import com.xammer.cloud.service.autospotting.spi.SnapshotPayload;
import com.xammer.cloud.service.autospotting.spi.SpotProvider;
import com.xammer.cloud.service.autospotting.spi.StepProgram;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The AWS {@link SpotProvider} (design-aws.md §2.1). Thin: it delegates to the evaluator, status
 * reader, snapshot codec, type selector and estimate service. <strong>Read only in this phase.</strong>
 *
 * <ul>
 *   <li>{@code checkEligibility}, {@code createPlan}, {@code takeSnapshot}, {@code getStatus} read
 *       through an {@link AwsReadOnlyView} built from the stored read role at runtime; no mutating
 *       client is reachable from them (AC-PLN-01).</li>
 *   <li>{@code reconcile} is a pure decision. Health decisions return no fallback action until
 *       Phase 20.</li>
 *   <li>{@code executeConversion} returns the {@link AwsStepLibrary} program and {@code restore} the
 *       REVERT program ({@link AwsRestoreProgram}), but only while {@link AwsProviderGate} is open: both
 *       {@code autospotting.aws.v2-mutations-enabled} and {@code autospotting.aws.conversions-enabled}
 *       stay false until Phase 23, so each refuses with {@code AS_PROVIDER_NOT_READY} (the second lock
 *       behind switch (p) on the confirm path).</li>
 * </ul>
 */
@Component
public class AwsSpotProvider implements SpotProvider {

    static final int SNAPSHOT_SCHEMA = AwsSnapshotCodec.SCHEMA_VERSION;
    static final double HOURS_PER_MONTH = 730.0;
    static final String SPOT_STRATEGY = "price-capacity-optimized";
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    private final CloudAccountRepository accounts;
    private final AwsViewSource views;
    private final AwsEligibilityEvaluator evaluator;
    private final AwsGroupStatusReader statusReader;
    private final AwsEstimatePriceService prices;
    private final AutoSpottingSwitchProperties switchProperties;
    private final AwsProviderGate gate;
    private final AwsStepLibrary library;
    private final AwsRevertProgramFactory revertPrograms;
    private final AwsRolloutEvaluator rollout;
    private final AwsFallbackRules fallbackRules;
    private final AwsFallbackPrograms fallbackPrograms;
    private final AwsLaunchEventRecorder events;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public AwsSpotProvider(CloudAccountRepository accounts, AwsViewSource views, AwsEligibilityEvaluator evaluator,
                           AwsGroupStatusReader statusReader, AwsEstimatePriceService prices,
                           AutoSpottingSwitchProperties switchProperties, AwsProviderGate gate,
                           AwsStepLibrary library, AwsRevertProgramFactory revertPrograms,
                           AwsRolloutEvaluator rollout, AwsFallbackRules fallbackRules,
                           AwsFallbackPrograms fallbackPrograms, AwsLaunchEventRecorder events) {
        this(accounts, views, evaluator, statusReader, prices, switchProperties, gate, library, revertPrograms,
                rollout, fallbackRules, fallbackPrograms, events, Clock.systemUTC());
    }

    AwsSpotProvider(CloudAccountRepository accounts, AwsViewSource views, AwsEligibilityEvaluator evaluator,
                    AwsGroupStatusReader statusReader, AwsEstimatePriceService prices,
                    AutoSpottingSwitchProperties switchProperties, AwsProviderGate gate, AwsStepLibrary library,
                    AwsRevertProgramFactory revertPrograms, AwsRolloutEvaluator rollout,
                    AwsFallbackRules fallbackRules, AwsFallbackPrograms fallbackPrograms,
                    AwsLaunchEventRecorder events, Clock clock) {
        this.clock = clock;
        this.fallbackRules = fallbackRules;
        this.fallbackPrograms = fallbackPrograms;
        this.events = events;
        this.accounts = accounts;
        this.views = views;
        this.evaluator = evaluator;
        this.statusReader = statusReader;
        this.prices = prices;
        this.switchProperties = switchProperties;
        this.gate = gate;
        this.library = library;
        this.revertPrograms = revertPrograms;
        this.rollout = rollout;
    }

    @Override
    public Provider provider() {
        return Provider.AWS;
    }

    // ---- eligibility ----

    @Override
    public EligibilityResult checkEligibility(GroupRef ref, ReadOnlyCloudView view, Profile profile, EvalMode mode) {
        return checkEligibility(ref, view, profile, mode, PlanOptions.none());
    }

    @Override
    public EligibilityResult checkEligibility(GroupRef ref, ReadOnlyCloudView view, Profile profile, EvalMode mode,
                                              PlanOptions options) {
        Optional<CloudAccount> account = account(ref.cloudAccountId());
        if (account.isEmpty()) {
            return new EligibilityResult(List.of(EligibilityResult.Check.failed("b-CHECK_FAILED-ACCOUNT",
                    "The connected account could not be found.", ErrorKind.NOT_FOUND)), List.of(), List.of());
        }
        boolean allowBurstable = options != null && options.effectiveAllowBurstable();
        AwsEligibilityEvaluator.Evaluation ev = evaluator.evaluate(account.get(), ref.groupKey(), profile, mode,
                allowBurstable, allowBurstable || options == null ? List.of() : options.storedBurstableAdded());
        EligibilityResult result = withConfigStillOnGroup(reapplyEligibility(ev.result(), options), options);
        return AwsMaintenancePolicy.withoutOwnedBlocker(result, ownsPolicy(options, ev.group()));
    }
    /** Blockers of the default profile that say nothing about a re-apply, whose target is the group's stored config. */
    private static final java.util.Set<String> PROFILE_BLOCKERS = java.util.Set.of("PROFILE_NO_SPOT", "DESIRED_TOO_SMALL");
    private static EligibilityResult withoutProfileBlockers(EligibilityResult r) {
        return new EligibilityResult(r.blockers().stream().filter(b -> !PROFILE_BLOCKERS.contains(b.code())).toList(),
                r.warnings(), r.deferred());
    }
    /** Target key carrying the owned fields an ACCEPT_BASELINE takes from the customer; the core moves it to accepted_fields. */
    public static final String ACCEPTED_FIELDS_KEY = "acceptedFields";
    /**
     * The ACCEPT_BASELINE target (design-core.md 5.2, D-23d-05): the live configuration as the new baseline. With
     * config_mode MANAGED it is the live owned fields; with FALLBACK it is desired_config with the accepted non-Spot
     * fields (launch template, instance types, a customer maintenance policy) taken from the group, its Spot settings unchanged for the next FALLBACK_EXIT. Every
     * owned field whose live value differs from the stored target is listed under {@link #ACCEPTED_FIELDS_KEY}.
     */
    static ObjectNode baselineTarget(AwsGroupFacts g, PlanOptions options) {
        if (g == null || !g.mixedInstancesPolicy()) {
            return null;
        }
        JsonNode stored = null;
        try {
            stored = options == null || options.desiredConfigJson() == null ? null
                    : JSON.readTree(options.desiredConfigJson());
        } catch (JsonProcessingException ignored) {
            // treated as nothing stored
        }
        boolean fallback = options != null && options.reapplyConfigMode()
                == com.xammer.cloud.domain.autospotting.ConfigMode.FALLBACK;
        ObjectNode liveSpec = spec(g.launchTemplate());
        boolean livePolicyOwned = java.util.Objects.equals(g.minHealthyPercentage(), AwsMaintenancePolicy.OWNED_MIN)
                && java.util.Objects.equals(g.maxHealthyPercentage(), AwsMaintenancePolicy.OWNED_MAX);
        ArrayNode accepted = JSON.createArrayNode();
        ObjectNode target;
        if (fallback && stored instanceof ObjectNode o && o.path("instancesDistribution").isObject()) {
            target = o.deepCopy();
            if (!java.util.Objects.equals(stored.get("launchTemplate"), liveSpec)) {
                accepted.addObject().put("field", "launchTemplate").set("value", liveSpec);
            }
            target.set("launchTemplate", liveSpec);
            // Every accepted non-Spot field, as in MANAGED: the next FALLBACK_EXIT writes desired_config whole.
            JsonNode liveOverrides = strings(g.overrideTypes());
            if (!java.util.Objects.equals(stored.get("overrides"), liveOverrides)) {
                accepted.addObject().put("field", "overrides").set("value", liveOverrides);
            }
            target.set("overrides", liveOverrides);
            if (AwsMaintenancePolicy.owns(stored) && !livePolicyOwned) {
                // The customer changed XamOps' 100/200: the policy is theirs, so the exit no longer sends it.
                target.remove(AwsMaintenancePolicy.KEY);
                accepted.addObject().put("field", AwsMaintenancePolicy.KEY).set("value", JSON.createObjectNode()
                        .put("min", g.minHealthyPercentage()).put("max", g.maxHealthyPercentage()));
            }
        } else {
            target = currentNode(g, false);
            target.remove("min");
            target.remove("max");
            target.remove("desired");
            if (stored != null) {
                if (!java.util.Objects.equals(stored.get("launchTemplate"), liveSpec)) {
                    accepted.addObject().put("field", "launchTemplate").set("value", liveSpec);
                }
                if (!java.util.Objects.equals(stored.get("overrides"), target.get("overrides"))) {
                    accepted.addObject().put("field", "overrides").set("value", target.get("overrides"));
                }
                if (stored.has("options")) {
                    target.set("options", stored.get("options"));
                }
            }
            if (AwsMaintenancePolicy.owns(stored) && livePolicyOwned) {
                target.set(AwsMaintenancePolicy.KEY, AwsMaintenancePolicy.ownedNode());
            } else if (AwsMaintenancePolicy.owns(stored)) {
                // The customer changed XamOps' 100/200: the live policy is theirs from now on, and revert keeps it.
                accepted.addObject().put("field", AwsMaintenancePolicy.KEY).set("value", JSON.createObjectNode()
                        .put("min", g.minHealthyPercentage()).put("max", g.maxHealthyPercentage()));
            }
        }
        target.remove(PlanOptions.CONFIG_ON_GROUP);
        target.remove(PlanOptions.CONFIG_ON_GROUP_REASON);
        target.set(ACCEPTED_FIELDS_KEY, accepted);
        return target;
    }
    /** A drift re-apply is judged on its own target, not on the default profile (D-23d-04). */
    static EligibilityResult reapplyEligibility(EligibilityResult r, PlanOptions options) {
        if (options == null || !options.reapply() || r == null) {
            return r;
        }
        java.util.List<EligibilityResult.Check> blockers = new java.util.ArrayList<>(
                r.blockers().stream().filter(b -> !PROFILE_BLOCKERS.contains(b.code())).toList());
        if (reapplyTarget(options) == null) {
            // Nothing stored to put back: refuse, rather than fall through to a default profile (D-23d-04).
            blockers.add(EligibilityResult.Check.of("b-NO_STORED_CONFIG", "NO_STORED_CONFIG",
                    "XamOps has no stored configuration for this group to re-apply. Accept the current settings as the baseline, or pick a profile."));
        }
        return new EligibilityResult(blockers, r.warnings(), r.deferred());
    }
    /**
     * The target of a drift re-apply (design-core 2.2 notes): {@code desired_config} for MANAGED, and for FALLBACK the
     * fallback configuration derived from it (100% On-Demand above base, design-aws 6.4). Null when nothing is stored.
     */
    static ObjectNode reapplyTarget(PlanOptions options) {
        if (options == null || !options.reapply() || options.desiredConfigJson() == null) {
            return null;
        }
        try {
            JsonNode stored = JSON.readTree(options.desiredConfigJson());
            if (!(stored instanceof ObjectNode o) || !o.path("instancesDistribution").isObject()) {
                return null;
            }
            ObjectNode target = o.deepCopy();
            target.remove(PlanOptions.CONFIG_ON_GROUP);
            target.remove(PlanOptions.CONFIG_ON_GROUP_REASON);
            if (options.reapplyConfigMode() == com.xammer.cloud.domain.autospotting.ConfigMode.FALLBACK) {
                ((ObjectNode) target.get("instancesDistribution")).put("onDemandPercentageAboveBaseCapacity", 100);
            }
            return target;
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    // ---- plan ----

    @Override
    public PlanBody createPlan(PlanRequest req, ReadOnlyCloudView view) {
        CloudAccount account = account(req.ref().cloudAccountId()).orElseThrow(() ->
                new AutoSpottingApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Account not found."));
        if (req.kind() == OperationKind.REVERT) {
            // A revert is never blocked by the conversion-only checks (DR-03): its own plan, read only.
            return revertPrograms.plan(req, account);
        }
        Profile profile = req.profile() == null ? new Profile("conservative", null) : req.profile();
        PlanOptions options = req.options();
        // The overall plan deadline bounds the whole plan; each pricing step has its own, shorter budget that
        // starts when pricing starts (eligibility alone can take longer than the pricing budget).
        long planDeadline = System.nanoTime() + planBudgetNanos;
        AwsEligibilityEvaluator.Evaluation ev = evaluator.evaluate(account, req.ref().groupKey(), profile,
                EvalMode.PLAN, options.effectiveAllowBurstable(),
                options.effectiveAllowBurstable() ? List.of() : options.storedBurstableAdded(), planDeadline);
        AwsGroupFacts g = ev.group();
        boolean originalBurstable = ev.typePlan() != null && ev.typePlan().originalBurstable();
        if (options.explicitlyAllowsBurstable() && ev.typePlan() != null && !originalBurstable) {
            // AD-09: the option only widens a burstable original's list; it never adds burstable to anything else.
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "BURSTABLE_NOT_APPLICABLE",
                    "This group does not use a burstable instance type, so burstable alternatives do not apply.");
        }
        boolean allowBurstable = options.effectiveAllowBurstable() && originalBurstable;
        boolean ownsPolicy = ownsPolicy(options, g);
        if (g == null || ev.rawGroup() == null) {
            // Not found or unreadable: the eligibility already says why; the body carries no cloud facts.
            return new PlanBody(null, null, null, null, ev.result(), null, List.of(), null, null, null);
        }
        AwsEligibilityRules.ProfileChoice choice = AwsEligibilityEvaluator.profileChoice(profile);
        AwsProfiles.ProfileParams params = choice != null && choice.params() != null ? choice.params()
                : AwsProfiles.byName(AwsProfiles.preselectedDefault());
        int spotTarget = g.desired() <= 1 ? 0 : AwsProfiles.spotCount(g.desired(), params.base(), params.percentAboveBase());

        String current = write(currentNode(g, ownsPolicy));
        List<String> chosenTypes = chosenTypes(profile, options, ev, req.kind());
        ObjectNode target = targetNode(g, ev, params, allowBurstable, ownsPolicy,
                options.storedBurstableAdded(), chosenTypes);
        ObjectNode reapply = req.kind() == OperationKind.CONFIG_APPLY ? reapplyTarget(options)
                : req.kind() == OperationKind.ACCEPT_BASELINE ? baselineTarget(g, options) : null;
        if (reapply != null) {
            // D-23d-04: re-apply puts back what XamOps stored for the group's config_mode, not a default profile.
            target = reapply;
            JsonNode d = reapply.path("instancesDistribution");
            int base = d.path("onDemandBaseCapacity").asInt(params.base());
            int pct = d.path("onDemandPercentageAboveBaseCapacity").asInt(params.percentAboveBase());
            params = new AwsProfiles.ProfileParams(params.name(), base, pct, base == 0 && pct == 0);
            spotTarget = g.desired() <= 1 ? 0 : AwsProfiles.spotCount(g.desired(), base, pct);
        }
        String diff = write(diffNode(g, target));

        SnapshotPayload snapshot = snapshotFor(g, ev);
        PlanBody.Rollout rollout = rollout(g, ev, spotTarget);
        // Started here, when pricing starts; never later than the overall plan deadline (already past: Not priced).
        long priceDeadline = Math.min(planDeadline, System.nanoTime() + typePriceBudgetNanos);
        List<PlanBody.Estimate> estimates = estimates(account, g, ev, priceDeadline);
        String floor = write(JSON.createObjectNode()
                .put("profile", params.name().name())
                .put("baseCapacity", params.base())
                .put("instanceType", ev.launch() == null ? null : ev.launch().instanceType())
                .put("onDemandCount", Math.max(0, g.desired() - spotTarget))
                .put("fullSpot", params.base() == 0)
                .put("allocationStrategy", "prioritized"));
        String revert = write(JSON.createObjectNode()
                .put("program", "REVERT")
                .put("method", "RESTORE_SNAPSHOT")
                .put("exact", snapshot.exact()));
        EligibilityResult eligibility = req.kind() == OperationKind.ENABLE || req.kind() == OperationKind.ADOPT
                ? withConfigStillOnGroup(ev.result(), options)
                : req.kind() == OperationKind.ACCEPT_BASELINE ? withoutProfileBlockers(ev.result())
                : reapplyEligibility(ev.result(), options);
        if (chosenTypes != null && reapply == null && chosenTypes.size() < AwsTypeSelector.CHOSEN_WARN_BELOW) {
            java.util.List<EligibilityResult.Check> warnings = new ArrayList<>(eligibility.warnings());
            warnings.add(AwsEligibilityRules.warning("FEW_TYPES_CHOSEN", "Only " + chosenTypes.size()
                    + " instance types are selected. Spot capacity is lower with fewer types.", String.join(",", chosenTypes)));
            eligibility = new EligibilityResult(eligibility.blockers(), warnings, eligibility.deferred());
        }
        return new PlanBody(current, write(target), diff, snapshot, AwsMaintenancePolicy.withoutOwnedBlocker(eligibility, ownsPolicy), rollout, estimates, floor, null, revert,
                g.arn()).withOptions(optionsJson(account, allowBurstable, ev, overridesOf(target), priceDeadline));
    }


    /**
     * Whether XamOps owns the live maintenance policy: the stored claim, only under management (D-23b-01). While a
     * drain-only revert left the configuration on the group (configOnGroup), the live policy must also still be
     * XamOps' 100/200: a policy the customer set since is theirs, in plans and status alike (review #5).
     */
    static boolean ownsPolicy(PlanOptions options, AwsGroupFacts g) {
        if (options == null || !AwsMaintenancePolicy.owns(options.ownershipConfigJson())) {
            return false;
        }
        if (!options.configOnGroup() || g == null) {
            return true;
        }
        return java.util.Objects.equals(g.minHealthyPercentage(), AwsMaintenancePolicy.OWNED_MIN)
                && java.util.Objects.equals(g.maxHealthyPercentage(), AwsMaintenancePolicy.OWNED_MAX);
    }

    /** Blocker code: XamOps' configuration is still on the group after a drain-only revert (D-23b-03, option b). */
    public static final String CONFIG_STILL_ON_GROUP = PlanOptions.BLOCKER_CONFIG_STILL_ON_GROUP;

    /**
     * D-23b-03, option (b), the user's decision of 2026-11-25. After a drain-only revert XamOps' mixed policy, its
     * types and its 100/200 are still on the group ({@code configOnGroup}), so a new ENABLE or ADOPT is blocked until
     * the exact revert (GR-02) has restored the original saved before the first enable. The text names what the
     * customer can do: for PASSROLE_DENIED, grant iam:PassRole; for CHECK_FAILED, nothing to grant, just revert;
     * when the saved original cannot be read the revert is blocked too, so it says so and points to support.
     * Applied by plans, by checkEligibility and by the group list and detail rows (one rule, review #1).
     */
    EligibilityResult withConfigStillOnGroup(EligibilityResult r, PlanOptions options) {
        return withConfigStillOnGroup(r, options, revertPrograms::originalReadable);
    }
    private EligibilityResult withConfigStillOnGroup(EligibilityResult r, PlanOptions options,
                                                     java.util.function.Predicate<java.util.UUID> readable) {
        if (r == null || options == null || !options.configOnGroup()) {
            return r;
        }
        String text = configStillOnGroupText(options.configOnGroupReason(),
                options.originalLinked() && readable.test(options.groupId()));
        // First, so the row's enableBlockedBy and a confirm refusal name it (review #4).
        List<EligibilityResult.Check> blockers = new ArrayList<>(r.blockers());
        blockers.add(0, EligibilityResult.Check.of("b-" + CONFIG_STILL_ON_GROUP, CONFIG_STILL_ON_GROUP, text));
        return new EligibilityResult(blockers, r.warnings(), r.deferred());
    }

    static String configStillOnGroupText(String reason, boolean originalReadable) {
        if (!originalReadable) {
            return "XamOps' configuration is still on this group, and the original configuration XamOps saved before "
                    + "it first enabled this group is missing or can't be read, so XamOps can't restore it. Contact support.";
        }
        if ("CHECK_FAILED".equals(reason)) {
            return "XamOps' configuration is still on this group. The last revert couldn't check its permissions, so it "
                    + "only moved the group to On-Demand. Run Revert first to restore the original.";
        }
        if ("PASSROLE_DENIED".equals(reason)) {
            return "XamOps' configuration is still on this group. Grant iam:PassRole and run Revert first.";
        }
        return "XamOps' configuration is still on this group. Run Revert first to restore the original; if it asks "
                + "for iam:PassRole, grant it to the connection role.";
    }

    /** The row-level blockers a group row shows (list and detail): the same CONFIG_STILL_ON_GROUP rule as plans. */
    public EligibilityResult withRowBlockers(EligibilityResult r, SpotGroup row) {
        return row == null ? r : withConfigStillOnGroup(r, PlanOptions.forGroup(null, row));
    }
    /**
     * The groups among {@code rows} whose original is readable, read once for a whole list. Only rows that show the
     * CONFIG_STILL_ON_GROUP blocker with a linked original need the answer (23b Low 7).
     */
    public java.util.Set<java.util.UUID> readableOriginals(java.util.Collection<SpotGroup> rows) {
        java.util.List<java.util.UUID> ids = rows.stream().map(r -> PlanOptions.forGroup(null, r))
                .filter(o -> o.configOnGroup() && o.originalLinked()).map(PlanOptions::groupId).toList();
        return ids.isEmpty() ? java.util.Set.of() : revertPrograms.readableOriginals(ids);
    }
    /** {@link #withRowBlockers(EligibilityResult, SpotGroup)} with the readable originals of the whole list. */
    public EligibilityResult withRowBlockers(EligibilityResult r, SpotGroup row,
                                             java.util.Set<java.util.UUID> readableOriginals) {
        return row == null ? r : withConfigStillOnGroup(r, PlanOptions.forGroup(null, row), readableOriginals::contains);
    }

    private static List<String> overridesOf(ObjectNode target) {
        List<String> out = new ArrayList<>();
        target.path("overrides").forEach(n -> out.add(n.asText()));
        return out;
    }
    /** Total time the per-type On-Demand price lookups may take for one plan; later types are "Not priced". */
    private static final long TYPE_PRICE_BUDGET_NANOS = 5_000_000_000L;
    /** Lookups run side by side on a small bounded pool, so ~25 candidates cost a few calls' time, not 25. */
    private static final int TYPE_PRICE_PARALLELISM = 8;
    private static final java.util.concurrent.ExecutorService TYPE_PRICE_POOL = newTypePricePool();
    private long typePriceBudgetNanos = TYPE_PRICE_BUDGET_NANOS;
    /** The whole plan (eligibility, then pricing) stays inside this, under the client's 45 s timeout. */
    private static final long PLAN_OVERALL_BUDGET_NANOS = java.time.Duration.ofSeconds(38).toNanos();
    private long planBudgetNanos = PLAN_OVERALL_BUDGET_NANOS;

    /** For tests: the overall plan budget. */
    void planBudget(java.time.Duration budget) {
        this.planBudgetNanos = budget.toNanos();
    }

    /** For tests: the remaining-time budget for one plan's candidate On-Demand lookups. */
    void typePriceBudget(java.time.Duration budget) {
        this.typePriceBudgetNanos = budget.toNanos();
    }

    private static java.util.concurrent.ExecutorService newTypePricePool() {
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(TYPE_PRICE_PARALLELISM,
                TYPE_PRICE_PARALLELISM, 30, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                    Thread t = new Thread(r, "as-type-price-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }
    /** The customer choices and what they can still choose (AD-09): the dialog's burstable control and type picker read it. */
    private String optionsJson(CloudAccount account, boolean allowBurstable, AwsEligibilityEvaluator.Evaluation ev,
                               List<String> targetOverrides, long priceDeadline) {
        ObjectNode o = JSON.createObjectNode();
        o.put("allowBurstable", allowBurstable);
        boolean applicable = ev.typePlan() != null && ev.typePlan().originalBurstable();
        o.put("burstableApplicable", applicable);
        o.set("burstableAlternatives", strings(ev.typePlan() == null ? List.of() : ev.typePlan().burstableAlternatives()));
        o.set("burstableAdded", strings(ev.typePlan() == null ? List.of() : ev.typePlan().burstableSelected()));
        List<String> selectable = selectableTypes(ev.group(), ev);
        o.set("selectableTypes", strings(selectable));
        // AWS chooses this group's types from its attribute requirements: the picker is read-only (PD-20a).
        o.put("typesAttributeBased", ev.group() != null && ev.group().attributeBasedOverrides());
        String original = originalOf(ev);
        o.put("originalType", original);
        o.set("typeChoices", typeChoices(account, ev, selectable, targetOverrides, original, priceDeadline));
        return write(o);
    }
    /** On-Demand lookup that gives up at the shared plan deadline: past it the answer is "Not priced", never a wait. */
    private PricedRate onDemandWithin(CloudAccount account, PriceKey key, long deadline) {
        java.util.concurrent.Future<PricedRate> f = TYPE_PRICE_POOL.submit(() -> prices.onDemand(account, key));
        try {
            PricedRate r = f.get(Math.max(deadline - System.nanoTime(), 0), java.util.concurrent.TimeUnit.NANOSECONDS);
            return r == null ? PricedRate.unavailable(AwsEstimatePriceService.SOURCE_OD) : r;
        } catch (java.util.concurrent.TimeoutException e) {
            f.cancel(true);
        } catch (InterruptedException e) {
            f.cancel(true);
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | RuntimeException e) {
            // fall through: Not priced
        }
        return PricedRate.unavailable(AwsEstimatePriceService.SOURCE_OD);
    }
    /** Spot lookup inside the shared pricing budget; past it the estimate is "Not priced". */
    private PricedRate spotWithin(CloudAccount account, PriceKey key, long deadline) {
        java.util.concurrent.Future<PricedRate> f = TYPE_PRICE_POOL.submit(() -> prices.spot(account, key));
        try {
            PricedRate r = f.get(Math.max(deadline - System.nanoTime(), 0), java.util.concurrent.TimeUnit.NANOSECONDS);
            return r == null ? PricedRate.unavailable(AwsEstimatePriceService.SOURCE_SPOT) : r;
        } catch (java.util.concurrent.TimeoutException e) {
            f.cancel(true);
        } catch (InterruptedException e) {
            f.cancel(true);
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | RuntimeException e) {
            // fall through: Not priced
        }
        return PricedRate.unavailable(AwsEstimatePriceService.SOURCE_SPOT);
    }
    /** One entry per selectable type: facts, Spot and On-Demand price (null = not priced), and whether it is picked. */
    private ArrayNode typeChoices(CloudAccount account, AwsEligibilityEvaluator.Evaluation ev, List<String> selectable,
                                  List<String> targetOverrides, String original, long deadline) {
        ArrayNode out = JSON.createArrayNode();
        java.util.Map<String, AwsPlanReader.TypeOption> facts = new java.util.HashMap<>();
        if (ev.typePlan() != null) {
            ev.typePlan().eligible().forEach(t -> facts.put(t.type(), t));
        }
        List<String> live = ev.group() == null ? List.of() : ev.group().overrideTypes();
        EstimatePriceService.Platform platform = ev.launch() == null ? null
                : AwsEstimatePriceService.platformOf(ev.launch().platformDetails());
        // Types without an eligibility median (its Spot read failed or timed out) get one batched read here.
        java.util.Map<String, BigDecimal> spotFill = new java.util.HashMap<>();
        if (platform != null && ev.group() != null && !ev.group().availabilityZones().isEmpty()) {
            List<String> need = new ArrayList<>();
            for (String type : selectable) {
                AwsPlanReader.TypeOption f = facts.get(type);
                if (f != null && f.spotMedianPerHour() == null) {
                    need.add(type);
                }
            }
            if (original != null && !need.contains(original) && !facts.containsKey(original) && !need.isEmpty()) {
                need.add(original);
            }
            if (!need.isEmpty()) {
                // On the pool like the On-Demand reads: a hung EC2 spot-price read must not outlive the budget.
                String region = ev.group().region();
                List<String> zones = new ArrayList<>(ev.group().availabilityZones());
                java.util.concurrent.Future<java.util.Map<String, BigDecimal>> spotRead = TYPE_PRICE_POOL.submit(
                        () -> prices.medianSpotByType(account, region, zones, need, platform, deadline));
                try {
                    spotFill.putAll(spotRead.get(Math.max(deadline - System.nanoTime(), 0),
                            java.util.concurrent.TimeUnit.NANOSECONDS));
                } catch (java.util.concurrent.TimeoutException e) {
                    spotRead.cancel(true); // Not priced: the types keep a null spotPerHour
                } catch (InterruptedException e) {
                    spotRead.cancel(true);
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.ExecutionException | RuntimeException e) {
                    // Not priced: the plan never fails on pricing.
                }
            }
        }
        // Start every lookup first (bounded parallelism), then collect each within the one shared budget.
        java.util.Map<String, java.util.concurrent.Future<BigDecimal>> lookups = new java.util.HashMap<>();
        if (platform != null && ev.group() != null) {
            String region = ev.group().region();
            for (String type : selectable.stream().limit(AwsTypeSelector.MAX_TYPES).toList()) {
                lookups.put(type, TYPE_PRICE_POOL.submit(() -> {
                    PricedRate r = prices.onDemand(account, new PriceKey(region, null, type, platform, "Shared"));
                    return r != null && r.priced() ? r.ratePerHour() : null;
                }));
            }
        }
        for (String type : selectable) {
            AwsPlanReader.TypeOption f = facts.get(type);
            ObjectNode n = out.addObject();
            n.put("type", type);
            if (f == null) {
                n.putNull("vcpu").putNull("memoryMib").putNull("architecture").putNull("burstable");
            } else {
                n.put("vcpu", f.vcpu()).put("memoryMib", f.memoryMib()).put("architecture", f.architecture())
                        .put("burstable", f.burstable());
            }
            BigDecimal spotMedian = f != null && f.spotMedianPerHour() != null ? f.spotMedianPerHour()
                    : spotFill.get(type);
            if (spotMedian == null) {
                n.putNull("spotPerHour");
            } else {
                n.put("spotPerHour", spotMedian);
            }
            BigDecimal od = null;
            java.util.concurrent.Future<BigDecimal> lookup = lookups.get(type);
            if (lookup != null) {
                try {
                    long left = deadline - System.nanoTime();
                    od = lookup.get(Math.max(left, 0), java.util.concurrent.TimeUnit.NANOSECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    lookup.cancel(true); // not ready within the budget: "Not priced", never 0
                } catch (InterruptedException e) {
                    lookup.cancel(true);
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.ExecutionException | RuntimeException e) {
                    od = null;
                }
            }
            if (od == null) {
                n.putNull("onDemandPerHour");
            } else {
                n.put("onDemandPerHour", od);
            }
            n.put("selected", targetOverrides.contains(type));
            n.put("current", live.contains(type));
            n.put("original", type.equals(original));
        }
        return out;
    }
    private static ObjectNode currentNode(AwsGroupFacts g, boolean ownsPolicy) {
        ObjectNode n = JSON.createObjectNode();
        n.put("shape", g.mixedInstancesPolicy() ? "MIXED_INSTANCES_POLICY" : "LAUNCH_TEMPLATE");
        n.set("launchTemplate", spec(g.launchTemplate()));
        n.set("overrides", strings(g.overrideTypes()));
        if (g.mixedInstancesPolicy()) {
            n.set("instancesDistribution", distribution(g.onDemandAllocationStrategy(), g.onDemandBase(),
                    g.onDemandPercentageAboveBase(), g.spotAllocationStrategy(), g.spotInstancePools()));
        } else {
            n.putNull("instancesDistribution");
        }
        n.put("capacityRebalance", g.capacityRebalance());
        n.put("min", g.min()).put("max", g.max()).put("desired", g.desired());
        if (ownsPolicy) {
            // The saved prior config of a group whose policy XamOps owns carries it, so a compensation keeps 100/200.
            n.set(AwsMaintenancePolicy.KEY, AwsMaintenancePolicy.ownedNode());
        }
        return n;
    }

    /**
     * The target (design-aws.md §2.4, §3.1, §4.4). Owned fields only: never DesiredCapacity, MinSize,
     * MaxSize, health-check fields, AZs or tags, and never {@code SpotMaxPrice}. A group that already
     * has overrides keeps them; types are added only when the list has fewer than 4 and the group does
     * not use attribute-based selection.
     */
    private ObjectNode targetNode(AwsGroupFacts g, AwsEligibilityEvaluator.Evaluation ev, AwsProfiles.ProfileParams p,
                                  boolean allowBurstable, boolean ownsPolicy, List<String> storedBurstableAdded,
                                  List<String> chosenTypes) {
        ObjectNode n = JSON.createObjectNode();
        n.put("shape", "MIXED_INSTANCES_POLICY");
        n.set("launchTemplate", spec(g.launchTemplate()));
        List<String> overrides = new ArrayList<>(g.overrideTypes());
        List<String> burstableAdded = new ArrayList<>();
        if (g.mixedInstancesPolicy() && !allowBurstable) {
            // AD-09: turning the option off removes what XamOps added for it, and only that (a customer's own stay).
            overrides.removeAll(storedBurstableAdded);
        } else if (g.mixedInstancesPolicy()) {
            storedBurstableAdded.stream().filter(overrides::contains).forEach(burstableAdded::add);
        }
        List<String> selected = ev.typePlan() == null ? List.of() : ev.typePlan().selection().types();
        if (!g.mixedInstancesPolicy()) {
            overrides = new ArrayList<>(selected);
            if (allowBurstable) {
                selected.stream().filter(ev.typePlan().burstableSelected()::contains).forEach(burstableAdded::add);
            }
        } else if (!g.attributeBasedOverrides() && overrides.size() < AwsTypeSelector.FEW_TYPES_THRESHOLD) {
            for (String t : selected) {
                if (!overrides.contains(t) && overrides.size() < AwsTypeSelector.MAX_TYPES) {
                    overrides.add(t);
                    if (allowBurstable && ev.typePlan().burstableSelected().contains(t)) {
                        burstableAdded.add(t);
                    }
                }
            }
        }
        if (chosenTypes != null) {
            // The custom profile: the customer's pick from the offered types replaces the list (validated in customTypes).
            final List<String> picked = new ArrayList<>(chosenTypes);
            overrides = new ArrayList<>(picked);
            burstableAdded.removeIf(t -> !picked.contains(t));
            if (allowBurstable && ev.typePlan() != null) {
                picked.stream().filter(t -> ev.typePlan().burstableSelected().contains(t)
                        && !burstableAdded.contains(t)).forEach(burstableAdded::add);
            }
        }
        n.set("overrides", strings(overrides));
        if (g.attributeBasedOverrides()) {
            // AWS picks types from the attribute requirements; the update keeps them and verification checks they stayed.
            n.put("instanceRequirements", g.instanceRequirementsKey());
        }
        String strategy = preservedStrategy(g);
        ObjectNode d = distribution("prioritized", p.base(), p.percentAboveBase(), strategy,
                "lowest-price".equals(strategy) ? g.spotInstancePools() : null);
        n.set("instancesDistribution", d);
        n.put("capacityRebalance", true);
        // AD-08: a group with no maintenance policy gets 100/200, owned by XamOps and restored at revert. A policy
        // XamOps already owns stays owned. A customer's own policy is never in the target.
        if (ownsPolicy || AwsMaintenancePolicy.classify(g) == AwsMaintenancePolicy.Kind.ABSENT) {
            n.set(AwsMaintenancePolicy.KEY, AwsMaintenancePolicy.ownedNode());
        }
        // AD-09: remembered in desired_config.options, so the next plan starts from this choice.
        ObjectNode opts = n.putObject("options");
        opts.put("allowBurstable", allowBurstable);
        if (chosenTypes != null) {
            opts.set("instanceTypes", strings(chosenTypes));
        }
        if (!burstableAdded.isEmpty()) {
            opts.set("burstableAdded", strings(burstableAdded));
        }
        if (g.mixedInstancesPolicy() && !allowBurstable && !storedBurstableAdded.isEmpty()) {
            // The option is being turned off: step 0 reads this to know the plan only retires types, even when
            // none of them is live any more (so "no other type to add" does not block the removal).
            opts.set("burstableRemoved", strings(storedBurstableAdded));
        }
        return n;
    }

    /** The group's original type: the launch template's, else the one its running instances carry. */
    static String originalOf(AwsEligibilityEvaluator.Evaluation ev) {
        if (ev.typePlan() != null && ev.typePlan().resolvedOriginal() != null) {
            return ev.typePlan().resolvedOriginal();
        }
        return ev.launch() == null ? null : ev.launch().instanceType();
    }

    /** Types an edited list may contain: the compatible candidates, the selector's list and the original (not live overrides). */
    static List<String> compatibleTypes(AwsEligibilityEvaluator.Evaluation ev, String original) {
        java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
        if (ev.typePlan() != null) {
            ev.typePlan().eligible().forEach(t -> all.add(t.type()));
            all.addAll(ev.typePlan().selection().types());
        }
        if (original != null) {
            all.add(original);
        }
        return new ArrayList<>(all);
    }

    /** The types a plan can show: every type the selector would accept, its own list and the group's current overrides. */
    static List<String> selectableTypes(AwsGroupFacts g, AwsEligibilityEvaluator.Evaluation ev) {
        java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
        if (ev.typePlan() != null) {
            ev.typePlan().eligible().forEach(t -> all.add(t.type()));
            all.addAll(ev.typePlan().selection().types());
        }
        if (g != null) {
            all.addAll(g.overrideTypes());
        }
        return new ArrayList<>(all);
    }
    /**
     * The instance types the customer chose, or null when the selector's list applies. They come from the profile's
     * {@code instanceTypes} parameter (any profile) or, for a plan that does not say, from the choice remembered in
     * {@code desired_config.options} while the group is under management (Change profile only). An empty list means
     * "back to the selector's list". The choice must come from the selectable types, keep the original type (the
     * On-Demand priority type) and have between {@link AwsTypeSelector#MIN_TYPES} and {@link AwsTypeSelector#MAX_TYPES}
     * entries; the error code is CUSTOM_TYPES_INVALID for the custom profile and INSTANCE_TYPES_INVALID otherwise.
     */
    private static List<String> chosenTypes(Profile profile, PlanOptions options,
                                            AwsEligibilityEvaluator.Evaluation ev, OperationKind kind) {
        if (profile == null) {
            return null;
        }
        boolean custom = profile.id() != null && "custom".equalsIgnoreCase(profile.id().trim());
        String code = custom ? "CUSTOM_TYPES_INVALID" : "INSTANCE_TYPES_INVALID";
        List<String> chosen = new ArrayList<>();
        JsonNode types = null;
        if (profile.parametersJson() != null) {
            try {
                types = JSON.readTree(profile.parametersJson()).path("instanceTypes");
            } catch (java.io.IOException e) {
                throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CUSTOM_PROFILE_INVALID",
                        "The custom settings could not be read.");
            }
        }
        boolean attributeBased = ev.group() != null && ev.group().attributeBasedOverrides();
        String original = originalOf(ev);
        List<String> offered = compatibleTypes(ev, original);
        if (types == null || !types.isArray()) {
            if (attributeBased) {
                return null;
            }
            if (kind != OperationKind.PROFILE_CHANGE || options == null || options.storedInstanceTypes().isEmpty()) {
                return null;
            }
            // Remembered choice: types no longer selectable drop out; a list that became unusable falls back silently.
            options.storedInstanceTypes().stream().filter(offered::contains).filter(t -> !chosen.contains(t))
                    .forEach(chosen::add);
            if (chosen.size() < AwsTypeSelector.MIN_TYPES || (original != null && !chosen.contains(original))) {
                return null;
            }
            return originalFirst(chosen, original);
        }
        types.forEach(t -> {
            if (!chosen.contains(t.asText())) {
                chosen.add(t.asText());
            }
        });
        if (chosen.isEmpty()) {
            return null;
        }
        if (attributeBased) {
            // PD-20a: a concrete list cannot narrow InstanceRequirements, so an edited list would not be enforced.
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TYPES_NOT_EDITABLE_ATTRIBUTE_BASED",
                    "AWS chooses instance types for this group from its attribute requirements, so you can't pick "
                            + "individual types here.");
        }
        List<String> rejected = chosen.stream().filter(t -> !offered.contains(t)).toList();
        if (!rejected.isEmpty()) {
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, code,
                    "These instance types do not fit this group (same vCPU, memory 1x to 2x, same architecture, "
                            + "Spot offered in its zones): " + String.join(", ", rejected) + ".");
        }
        if (original != null && !chosen.contains(original)) {
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, code,
                    "Keep the group's current instance type (" + original + "); it stays the On-Demand type.");
        }
        if (chosen.size() < AwsTypeSelector.MIN_TYPES || chosen.size() > AwsTypeSelector.MAX_TYPES) {
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, code,
                    "Choose between " + AwsTypeSelector.MIN_TYPES + " and " + AwsTypeSelector.MAX_TYPES
                            + " instance types.");
        }
        return originalFirst(chosen, original);
    }
    /** The original first, as the selector does (prioritized On-Demand type). */
    private static List<String> originalFirst(List<String> chosen, String original) {
        List<String> out = new ArrayList<>(chosen);
        if (original != null) {
            out.remove(original);
            out.add(0, original);
        }
        return out;
    }
    /** Strategy preservation (FR-AWS-01): keep capacity-optimized-prioritized and lowest-price; change the rest. */
    static String preservedStrategy(AwsGroupFacts g) {
        String s = g.spotAllocationStrategy();
        if ("capacity-optimized-prioritized".equals(s) || "lowest-price".equals(s)) {
            return s;
        }
        return SPOT_STRATEGY;
    }

    private static ObjectNode distribution(String odStrategy, Integer base, Integer pct, String spotStrategy, Integer pools) {
        ObjectNode d = JSON.createObjectNode();
        d.put("onDemandAllocationStrategy", odStrategy);
        d.put("onDemandBaseCapacity", base);
        d.put("onDemandPercentageAboveBaseCapacity", pct);
        d.put("spotAllocationStrategy", spotStrategy);
        if (pools != null && "lowest-price".equals(spotStrategy)) {
            d.put("spotInstancePools", pools);
        }
        return d; // no SpotMaxPrice, ever (FR-CMP-04)
    }

    private static ArrayNode diffNode(AwsGroupFacts g, ObjectNode target) {
        ArrayNode diff = JSON.createArrayNode();
        addDiff(diff, "shape", g.mixedInstancesPolicy() ? "MIXED_INSTANCES_POLICY" : "LAUNCH_TEMPLATE",
                target.path("shape").asText());
        addDiff(diff, "overrides", String.join(",", g.overrideTypes()), join(target.path("overrides")));
        JsonNode d = target.path("instancesDistribution");
        addDiff(diff, "onDemandAllocationStrategy", g.onDemandAllocationStrategy(),
                d.path("onDemandAllocationStrategy").asText(null));
        addDiff(diff, "onDemandBaseCapacity", str(g.onDemandBase()), str(d.path("onDemandBaseCapacity")));
        addDiff(diff, "onDemandPercentageAboveBaseCapacity", str(g.onDemandPercentageAboveBase()),
                str(d.path("onDemandPercentageAboveBaseCapacity")));
        addDiff(diff, "spotAllocationStrategy", g.spotAllocationStrategy(), d.path("spotAllocationStrategy").asText(null));
        addDiff(diff, "capacityRebalance", String.valueOf(g.capacityRebalance()),
                String.valueOf(target.path("capacityRebalance").asBoolean()));
        if (AwsMaintenancePolicy.hasValue(target)) {
            JsonNode tp = target.path(AwsMaintenancePolicy.KEY);
            addDiff(diff, AwsMaintenancePolicy.KEY, AwsRestoreProgram.policyText(JSON.createObjectNode()
                            .put("min", g.minHealthyPercentage()).put("max", g.maxHealthyPercentage())),
                    "min " + tp.get("min").asInt() + " / max " + tp.get("max").asInt());
        } else if (AwsMaintenancePolicy.classify(g) != AwsMaintenancePolicy.Kind.ABSENT) {
            // A customer's policy is never rewritten; the plan says so instead of staying silent (design-ux-ops 3.5).
            addDiff(diff, AwsMaintenancePolicy.KEY, AwsRestoreProgram.policyText(JSON.createObjectNode()
                    .put("min", g.minHealthyPercentage()).put("max", g.maxHealthyPercentage())), "unchanged");
        }
        return diff;
    }

    private static void addDiff(ArrayNode diff, String field, String from, String to) {
        if (java.util.Objects.equals(from, to)) {
            return;
        }
        ObjectNode n = diff.addObject();
        n.put("field", field);
        n.put("from", from);
        n.put("to", to);
    }

    private SnapshotPayload snapshotFor(AwsGroupFacts g, AwsEligibilityEvaluator.Evaluation ev) {
        Integer version = ev.launch() == null ? null : ev.launch().resolvedVersion();
        String sha = ev.launch() == null ? null : ev.launch().versionSha256();
        AwsSnapshotCodec.Context ctx = new AwsSnapshotCodec.Context(version, sha, null, List.of(), List.of(), List.of());
        return AwsSnapshotCodec.encode(g.region(), ev.rawGroup(), ctx, g.hasLegacyTag() && !g.hasMarker());
    }

    private PlanBody.Rollout rollout(AwsGroupFacts g, AwsEligibilityEvaluator.Evaluation ev, int spotTarget) {
        // Instances to move to Spot: the target Spot count less any Spot already running is unknown
        // here (no market type in the describe), so the plan states the target count.
        ObjectNode q = JSON.createObjectNode();
        if (ev.spotQuota() != null) {
            QuotaInfo s = ev.spotQuota();
            ObjectNode sn = q.putObject("spot");
            sn.put("quotaCode", s.quotaCode()).put("limit", s.limit()).put("usage", s.usage()).put("needed", s.needed());
            sn.put("margin", s.remaining() - s.needed());
        }
        if (ev.odQuota() != null) {
            QuotaInfo o = ev.odQuota();
            ObjectNode on = q.putObject("onDemand");
            on.put("quotaCode", o.quotaCode()).put("limit", o.limit()).put("usage", o.usage())
                    .put("neededForFallback", o.needed());
        }
        q.put("source", ev.spotQuota() == null ? "none" : ev.spotQuota().source());
        q.put("asOf", clock.instant().toString());
        int headroom = Math.max(0, g.max() - g.desired());
        return new PlanBody.Rollout("CAPACITY_REBALANCE_LAUNCH_FIRST", spotTarget, 1, "10 min to 2 h",
                headroom + " instance(s) above desired (max " + g.max() + ")", write(q));
    }

    // ---- estimates (§7.5, core §9.5) ----

    private List<PlanBody.Estimate> estimates(CloudAccount account, AwsGroupFacts g, AwsEligibilityEvaluator.Evaluation ev,
                                              long priceDeadline) {
        List<PlanBody.Estimate> out = new ArrayList<>();
        for (AwsProfiles.EvaluatedProfile p : AwsProfiles.evaluateNamed(g.desired())) {
            String name = p.name().name().toLowerCase(java.util.Locale.ROOT);
            if (p.blocked()) {
                out.add(new PlanBody.Estimate(name, 0.0, "[]"));
                continue;
            }
            out.add(estimate(account, g, ev, name, p.spotCount(), priceDeadline));
        }
        return out;
    }

    /**
     * Monthly savings = Σ over the expected Spot instances of (On-Demand − Spot) × 730 h. If any input
     * is not priced the figure is null, "Not priced", never a partial sum and never 0 (AC-PLN-09).
     */
    PlanBody.Estimate estimate(CloudAccount account, AwsGroupFacts g, AwsEligibilityEvaluator.Evaluation ev,
                               String profile, int spotCount) {
        return estimate(account, g, ev, profile, spotCount, System.nanoTime() + typePriceBudgetNanos);
    }
    private PlanBody.Estimate estimate(CloudAccount account, AwsGroupFacts g, AwsEligibilityEvaluator.Evaluation ev,
                                       String profile, int spotCount, long priceDeadline) {
        AwsLaunchInfo launch = ev.launch();
        if (launch == null || launch.instanceType() == null) {
            return new PlanBody.Estimate(profile, null, "[]");
        }
        EstimatePriceService.Platform platform = AwsEstimatePriceService.platformOf(launch.platformDetails());
        String type = launch.instanceType();
        PricedRate od = onDemandWithin(account, new PriceKey(g.region(), null, type, platform, "Shared"), priceDeadline);
        if (!od.priced()) {
            return new PlanBody.Estimate(profile, null, "[]");
        }
        List<BigDecimal> spots = new ArrayList<>();
        Instant spotAsOf = null;
        for (String az : g.availabilityZones()) {
            PricedRate s = spotWithin(account, new PriceKey(g.region(), az, type, platform, "Shared"), priceDeadline);
            if (!s.priced()) {
                return new PlanBody.Estimate(profile, null, "[]");
            }
            spots.add(s.ratePerHour());
            if (s.asOf() != null && (spotAsOf == null || s.asOf().isBefore(spotAsOf))) {
                spotAsOf = s.asOf();
            }
        }
        if (spots.isEmpty()) {
            return new PlanBody.Estimate(profile, null, "[]");
        }
        spots.sort(BigDecimal::compareTo);
        int n = spots.size();
        BigDecimal median = n % 2 == 1 ? spots.get(n / 2)
                : spots.get(n / 2 - 1).add(spots.get(n / 2)).divide(BigDecimal.valueOf(2), 6, RoundingMode.HALF_UP);
        BigDecimal perInstance = od.ratePerHour().subtract(median).multiply(BigDecimal.valueOf(HOURS_PER_MONTH));
        double monthly = perInstance.multiply(BigDecimal.valueOf(spotCount)).setScale(2, RoundingMode.HALF_UP).doubleValue();
        ArrayNode sources = JSON.createArrayNode();
        sources.addObject().put("source", od.source()).put("asOf", od.asOf() == null ? null : od.asOf().toString());
        sources.addObject().put("source", AwsEstimatePriceService.SOURCE_SPOT)
                .put("asOf", spotAsOf == null ? null : spotAsOf.toString());
        return new PlanBody.Estimate(profile, monthly, write(sources));
    }

    // ---- snapshot ----

    @Override
    public SnapshotPayload takeSnapshot(GroupRef ref, ReadOnlyCloudView view) {
        CloudAccount account = account(ref.cloudAccountId()).orElseThrow(() ->
                new AutoSpottingApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Account not found."));
        String[] parts = AwsEligibilityEvaluator.split(ref.groupKey());
        AwsReadOnlyView v = viewFor(account, parts[0], view);
        AutoScalingGroup raw = statusReader.describeGroup(v, parts[1])
                .orElseThrow(() -> new AwsReadException("DescribeAutoScalingGroups", ErrorKind.NOT_FOUND));
        AwsGroupFacts g = AwsGroupFacts.from(parts[0], raw);
        return AwsSnapshotCodec.encode(parts[0], raw, AwsSnapshotCodec.Context.none(),
                g.hasLegacyTag() && !g.hasMarker());
    }


    /**
     * D-23b-01. A restore program that ran {@link com.xammer.cloud.service.autospotting.aws.steps.RestoreShapeStep}
     * to DONE removed XamOps' configuration (the shape, the types it added, and the maintenance policy it owned, which
     * the restore clears or keeps as the customer's), so those markers go; the remembered {@code allowBurstable}
     * choice stays. Without that step (a drain-only revert, or a failure before the restore) the configuration is still
     * on the group: the markers stay and {@link PlanOptions#CONFIG_ON_GROUP} records it.
     */
    @Override
    public String desiredConfigAfterRestore(String desiredConfigJson, java.util.Set<String> doneSteps) {
        return desiredConfigAfterRestore(desiredConfigJson, doneSteps, null);
    }

    /** PASSROLE_DENIED or CHECK_FAILED from a drain-only revert's target ({@code reasons}), else null. */
    static String drainReason(String restoreTargetJson) {
        if (restoreTargetJson == null) {
            return null;
        }
        try {
            for (JsonNode r : JSON.readTree(restoreTargetJson).path("reasons")) {
                if ("PASSROLE_DENIED".equals(r.asText()) || "CHECK_FAILED".equals(r.asText())
                        || AwsRestoreProgram.ORIGINAL_UNAVAILABLE.equals(r.asText())) {
                    return r.asText();
                }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return null;
        }
        return null;
    }

    @Override
    public String desiredConfigAfterRestore(String desiredConfigJson, java.util.Set<String> doneSteps,
                                            String restoreTargetJson) {
        if (desiredConfigJson == null || desiredConfigJson.isBlank()) {
            return desiredConfigJson;
        }
        JsonNode parsed;
        try {
            parsed = JSON.readTree(desiredConfigJson);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return desiredConfigJson;
        }
        if (!(parsed instanceof ObjectNode n)) {
            return desiredConfigJson;
        }
        boolean restored = doneSteps != null
                && doneSteps.contains(com.xammer.cloud.service.autospotting.aws.steps.RestoreShapeStep.NAME);
        if (!restored) {
            String reason = drainReason(restoreTargetJson);
            boolean flagged = n.path(PlanOptions.CONFIG_ON_GROUP).asBoolean(false);
            if (flagged && (reason == null || reason.equals(n.path(PlanOptions.CONFIG_ON_GROUP_REASON).asText(null)))) {
                return desiredConfigJson;
            }
            n.put(PlanOptions.CONFIG_ON_GROUP, true);
            if (reason != null) {
                n.put(PlanOptions.CONFIG_ON_GROUP_REASON, reason);
            }
            return write(n);
        }
        boolean changed = n.remove(PlanOptions.CONFIG_ON_GROUP) != null;
        if (n.remove(PlanOptions.CONFIG_ON_GROUP_REASON) != null) {
            changed = true;
        }
        if (AwsMaintenancePolicy.owns(n)) {
            n.remove(AwsMaintenancePolicy.KEY);
            changed = true;
        }
        if (n.path("options") instanceof ObjectNode opts) {
            if (opts.remove("burstableAdded") != null) {
                changed = true;
            }
            if (opts.remove("burstableRemoved") != null) {
                changed = true;
            }
        }
        return changed ? write(n) : desiredConfigJson;
    }

    // ---- status ----

    @Override
    public GroupStatus getStatus(SpotGroup group, ReadOnlyCloudView view) {
        CloudAccount account = account(group.getCloudAccountId()).orElseThrow(() ->
                new AwsReadException("account", ErrorKind.NOT_FOUND));
        String[] parts = AwsEligibilityEvaluator.split(group.getGroupKey());
        AwsReadOnlyView v = viewFor(account, parts[0], view);
        // Ownership resolved exactly as planning does (D-23b-01, review #5): the state-aware gate and, while a
        // drain-only revert left the configuration on the group, the live policy must still be XamOps' 100/200.
        Optional<AutoScalingGroup> raw = statusReader.describeGroup(v, parts[1]);
        if (raw.isEmpty()) {
            return withFallbackSignals(group, GroupStatus.notFound(), v, parts[1]);
        }
        boolean owns = ownsPolicy(PlanOptions.forGroup(null, group), AwsGroupFacts.from(v.region(), raw.get()));
        return withFallbackSignals(group, statusReader.read(v, raw.get(), owns), v, parts[1]);
    }

    @Override
    public String liveFingerprintFor(SpotGroup group, String desiredConfigJson, ReadOnlyCloudView view) {
        CloudAccount account = account(group.getCloudAccountId()).orElseThrow(() ->
                new AwsReadException("account", ErrorKind.NOT_FOUND));
        String[] parts = AwsEligibilityEvaluator.split(group.getGroupKey());
        AwsReadOnlyView v = viewFor(account, parts[0], view);
        // desiredConfigJson is the config a succeeding conversion is about to write (its target), not the stored row,
        // so it is read directly: that target is XamOps' configuration on the group by construction (D-23b-01).
        GroupStatus status = statusReader.read(v, parts[1], AwsMaintenancePolicy.owns(desiredConfigJson));
        return status == null || !status.found() ? null : status.liveFingerprint();
    }

    /**
     * The signals only the sweep can add to the status (design-aws.md §6.1, §6.3): when the shortfall began (carried
     * from the previous observation, so two sweeps are needed), the interruption warnings of the last 30 minutes
     * from {@code spot_group_event}, and, for a FALLBACK group past its dwell, the Spot placement score. A score
     * that cannot be read leaves it out and the exit is time-based (§6.5). Read only.
     */
    private GroupStatus withFallbackSignals(SpotGroup group, GroupStatus status, AwsReadOnlyView view, String name) {
        if (status == null || !status.found() || status.healthJson() == null) {
            return status;
        }
        try {
            Instant now = clock.instant();
            ObjectNode health = (ObjectNode) JSON.readTree(status.healthJson());
            JsonNode capacity = status.capacityJson() == null ? JSON.createObjectNode() : JSON.readTree(status.capacityJson());
            int desired = capacity.path("desired").asInt(0);
            int healthy = health.hasNonNull("healthyInService") ? health.path("healthyInService").asInt(0)
                    : health.path("inService").asInt(0);
            boolean shortNow = healthy < desired;
            Instant since = null;
            if (shortNow) {
                JsonNode prior = group.getHealthState() == null ? null : JSON.readTree(group.getHealthState());
                since = prior == null ? null : instant(prior, "shortfallSince");
                since = since == null ? now : since;
            }
            health.put("observedAt", now.toString());
            health.put("shortfallSince", since == null ? null : since.toString());
            health.put("interruptions30m", interruptions(group, now));
            if (group.getState() == GroupState.FALLBACK && group.getStateChangedAt() != null
                    && !group.getStateChangedAt().plus(fallbackRules.properties().dwell()).isAfter(now)) {
                Integer score = statusReader.placementScore(view, name, desired);
                if (score != null) {
                    health.put("placementScore", score);
                }
            }
            return new GroupStatus(true, status.liveFingerprint(), JSON.writeValueAsString(health),
                    status.capacityJson(), status.foreignActivity());
        } catch (JsonProcessingException | RuntimeException e) {
            return status; // the signals are an addition: the base status stands
        }
    }

    private int interruptions(SpotGroup group, Instant now) {
        if (events == null || group.getId() == null) {
            return 0;
        }
        try {
            return events.interruptionsSince(group.getId(), now.minus(fallbackRules.properties().stormWindow()));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    // ---- reconcile: a pure decision ----

    @Override
    public List<ReconcileAction> reconcile(SpotGroup group, GroupStatus status) {
        if (status == null || !status.found() || status.healthJson() == null) {
            return List.of();
        }
        GroupState state = group.getState();
        try {
            JsonNode health = JSON.readTree(status.healthJson());
            JsonNode capacity = status.capacityJson() == null ? null : JSON.readTree(status.capacityJson());
            int desired = capacity == null ? 0 : capacity.path("desired").asInt(0);
            List<ReconcileAction> actions = new ArrayList<>();
            // The in-flight shortage rule (design-aws.md §2.5, core §4.7): a switch-paused op makes no polls,
            // so the same rule WAIT_ROLLOUT uses is evaluated here from the status the sweep just read.
            if (state == GroupState.APPLYING && health.hasNonNull("healthyInService")
                    && rollout.shortage(clock.instant(), desired, health.path("healthyInService").asInt(0),
                            instant(health, "spotFailureStreakSince"), instant(health, "lastSpotFailureAt"))) {
                actions.add(ReconcileAction.REQUEST_COMPENSATION);
                actions.add(ReconcileAction.ALERT);
            }
            // Fallback and health decisions (design-aws.md §6.3, §6.5). The core refuses a fallback that the
            // preemption rules do not allow (ENABLE and ADOPT are never preempted), so a shortage during an
            // ENABLE still compensates through the rule above.
            AwsFallbackRules.Decision d = fallbackRules.evaluate(state, group.getPauseReason(),
                    group.getPausedFromState(), group.getConfigMode(), group.getStateChangedAt(),
                    AwsFallbackRules.signals(clock.instant(), status.healthJson(), status.capacityJson()));
            actions.addAll(d.actions());
            return actions;
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    // ---- mutating programs: gated ----

    @Override
    public StepProgram executeConversion(OperationContext op) {
        gate.requireOpen();
        if (AwsFallbackPrograms.supports(op.kind())) {
            return fallbackPrograms.program(op);
        }
        return library.program(op);
    }

    @Override
    public StepProgram restore(OperationContext op, SnapshotPayload snapshot) {
        gate.requireOpen();
        return revertPrograms.program(op, snapshot);
    }

    // ---- helpers ----

    private static Instant instant(JsonNode n, String field) {
        String v = n.path(field).asText(null);
        if (v == null) {
            return null;
        }
        try {
            return Instant.parse(v);
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    private Optional<CloudAccount> account(Long id) {
        return id == null ? Optional.empty() : accounts.findById(id);
    }

    private AwsReadOnlyView viewFor(CloudAccount account, String region, ReadOnlyCloudView passed) {
        if (passed instanceof AwsReadOnlyView v && region.equals(v.region())) {
            return v;
        }
        return views.view(account, region);
    }

    private static ObjectNode spec(AwsGroupFacts.LtSpec s) {
        if (s == null) {
            return null;
        }
        ObjectNode n = JSON.createObjectNode();
        n.put("id", s.id());
        n.put("name", s.name());
        n.put("version", s.version());
        return n;
    }

    private static ArrayNode strings(List<String> values) {
        ArrayNode a = JSON.createArrayNode();
        values.forEach(a::add);
        return a;
    }

    private static String join(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return String.join(",", out);
    }

    private static String str(Integer i) {
        return i == null ? null : String.valueOf(i);
    }

    private static String str(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() ? null : n.asText();
    }

    private static String write(JsonNode n) {
        try {
            return JSON.writeValueAsString(JSON.treeToValue(n, Object.class));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("plan serialization failed", e);
        }
    }
}
