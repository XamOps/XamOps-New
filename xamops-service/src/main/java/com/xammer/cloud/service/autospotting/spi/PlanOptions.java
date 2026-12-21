package com.xammer.cloud.service.autospotting.spi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;

/**
 * Customer choices that ride on a plan request (design-aws.md AD-09, design-core.md §7.3). Cloud-neutral: the
 * core passes them through and only the provider reads them.
 *
 * <p>{@code allowBurstable} is the value the customer sent on this request, or null when they did not say.
 * {@code desiredConfigJson} is the group's stored {@code desired_config}, whose {@code options} remember the
 * last confirmed choice, so a later plan starts from it. There is no account-level default.
 *
 * <p>{@code underManagement} says whether XamOps' configuration is on the group now (D-23b-01). Only then do the
 * ownership markers in {@code desired_config} (the burstable types XamOps added, AWS's owned maintenance policy)
 * describe the live group. It is true in the managed states, and after a restore program that left XamOps'
 * configuration on the group (a drain-only revert), which the provider records as {@link #CONFIG_ON_GROUP}.
 * Otherwise (before a first enable, after a full revert, a legacy row) the provider decides ownership from the live
 * group alone, so a setting the customer makes after a revert is never treated as XamOps'.
 *
 * <p>There is deliberately no constructor that defaults {@code underManagement}: production code builds the options
 * with {@link #forGroup} or {@link #none()}, so the pre-fix reading cannot come back through a convenience call.
 */
public record PlanOptions(Boolean allowBurstable, String desiredConfigJson, boolean underManagement,
                          boolean originalLinked, java.util.UUID groupId,
                          com.xammer.cloud.domain.autospotting.ConfigMode reapplyConfigMode) {
    /** Options that are not a drift re-apply. */
    public PlanOptions(Boolean allowBurstable, String desiredConfigJson, boolean underManagement,
                       boolean originalLinked, java.util.UUID groupId) {
        this(allowBurstable, desiredConfigJson, underManagement, originalLinked, groupId, null);
    }
    /**
     * These options as a drift re-apply (design-core 2.2 notes, D-23d-04): a CONFIG_APPLY from PAUSED(DRIFT) with no
     * profile or edit. Its target is the stored configuration of {@code configMode} (desired_config for MANAGED, the
     * fallback configuration derived from it for FALLBACK), never a default profile.
     */
    public PlanOptions asReapply(com.xammer.cloud.domain.autospotting.ConfigMode configMode) {
        return new PlanOptions(allowBurstable, desiredConfigJson, underManagement, originalLinked, groupId,
                configMode == null ? com.xammer.cloud.domain.autospotting.ConfigMode.MANAGED : configMode);
    }
    /** True for a drift re-apply ({@link #asReapply}). */
    public boolean reapply() {
        return reapplyConfigMode != null;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Top-level {@code desired_config} key a provider writes when a restore program ended without removing
     * XamOps' configuration from the group (e.g. a drain-only revert): its ownership markers still apply.
     */
    public static final String CONFIG_ON_GROUP = "configOnGroup";

    /** Why the drain-only revert left the configuration: PASSROLE_DENIED, CHECK_FAILED or ORIGINAL_UNAVAILABLE (absent on older rows). */
    public static final String CONFIG_ON_GROUP_REASON = "configOnGroupReason";

    /**
     * Blocker code for ENABLE / ADOPT while {@link #CONFIG_ON_GROUP} is set (D-23b-03 option b). Provider-neutral:
     * the core keeps such a group out of PLANNED so the exact revert stays available.
     */
    public static final String BLOCKER_CONFIG_STILL_ON_GROUP = "CONFIG_STILL_ON_GROUP";

    /** The states in which XamOps' configuration is on the group (no revert or first enable has removed it). */
    private static final java.util.Set<GroupState> MANAGED = java.util.EnumSet.of(GroupState.APPLYING,
            GroupState.ACTIVE, GroupState.DEGRADED, GroupState.FALLBACK, GroupState.PAUSED, GroupState.REVERTING,
            GroupState.FAILED);

    /**
     * Options with no linked original snapshot known ({@code originalLinked=false}). {@code originalLinked} only
     * chooses the text of the CONFIG_STILL_ON_GROUP blocker (D-23b-03 option b).
     */
    public PlanOptions(Boolean allowBurstable, String desiredConfigJson, boolean underManagement) {
        this(allowBurstable, desiredConfigJson, underManagement, false, null);
    }

    public static PlanOptions none() {
        return new PlanOptions(null, null, false, false, null);
    }

    /** The options for a plan on {@code group} (null when it has no row yet). */
    public static PlanOptions forGroup(Boolean allowBurstable, SpotGroup group) {
        if (group == null) {
            return new PlanOptions(allowBurstable, null, false, false, null);
        }
        return new PlanOptions(allowBurstable, group.getDesiredConfig(),
                isUnderManagement(group.getState(), group.getDesiredConfig()), group.getSnapshotId() != null,
                group.getId());
    }

    /** True in a managed state, or when {@code desiredConfigJson} records {@link #CONFIG_ON_GROUP}. */
    public static boolean isUnderManagement(GroupState state, String desiredConfigJson) {
        if (state != null && MANAGED.contains(state)) {
            return true;
        }
        if (state == GroupState.GONE || desiredConfigJson == null || desiredConfigJson.isBlank()) {
            return false;
        }
        try {
            return JSON.readTree(desiredConfigJson).path(CONFIG_ON_GROUP).asBoolean(false);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return false;
        }
    }

    /**
     * The group's {@code desired_config} when its ownership markers describe the live group, else null. Every
     * reader of those markers on a group row goes through this (plans, status, drift), so they cannot disagree.
     */
    public static String ownershipConfigJson(SpotGroup group) {
        return group == null ? null : forGroup(null, group).ownershipConfigJson();
    }

    /** {@code desired_config} when its ownership markers apply to the live group, else null. */
    public String ownershipConfigJson() {
        return underManagement ? desiredConfigJson : null;
    }


    /** {@link #CONFIG_ON_GROUP_REASON} from the stored config (PASSROLE_DENIED, CHECK_FAILED, ORIGINAL_UNAVAILABLE), or null. */
    public String configOnGroupReason() {
        if (!configOnGroup()) {
            return null;
        }
        try {
            return JSON.readTree(desiredConfigJson).path(CONFIG_ON_GROUP_REASON).asText(null);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return null;
        }
    }

    /**
     * True when the stored config says a restore program left XamOps' configuration on the group (a drain-only
     * revert, D-23b-03): its ownership markers still describe the live group.
     */
    public boolean configOnGroup() {
        if (!underManagement || desiredConfigJson == null || desiredConfigJson.isBlank()) {
            return false;
        }
        try {
            return JSON.readTree(desiredConfigJson).path(CONFIG_ON_GROUP).asBoolean(false);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return false;
        }
    }

    /** The choice stored in {@code desired_config.options}, or false. */
    public boolean storedAllowBurstable() {
        if (desiredConfigJson == null || desiredConfigJson.isBlank()) {
            return false;
        }
        try {
            JsonNode n = JSON.readTree(desiredConfigJson);
            return n.path("options").path("allowBurstable").asBoolean(false);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return false;
        }
    }

    /**
     * The burstable types XamOps added in the last confirmed plan (desired_config.options.burstableAdded), or empty
     * when the group is not under management (a revert removed them; a type there now is the customer's).
     */
    public java.util.List<String> storedBurstableAdded() {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (!underManagement || desiredConfigJson == null || desiredConfigJson.isBlank()) {
            return out;
        }
        try {
            JSON.readTree(desiredConfigJson).path("options").path("burstableAdded")
                    .forEach(n -> out.add(n.asText()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            out.clear();
        }
        return out;
    }
    /**
     * The instance types the customer chose in the last confirmed plan (desired_config.options.instanceTypes), or empty
     * when the group is not under management (a revert removed them; the overrides there now are the customer's).
     */
    public java.util.List<String> storedInstanceTypes() {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (!underManagement || desiredConfigJson == null || desiredConfigJson.isBlank()) {
            return out;
        }
        try {
            JSON.readTree(desiredConfigJson).path("options").path("instanceTypes")
                    .forEach(n -> out.add(n.asText()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            out.clear();
        }
        return out;
    }
    /** Request value, else the stored choice, else false. */
    public boolean effectiveAllowBurstable() {
        return allowBurstable != null ? allowBurstable : storedAllowBurstable();
    }

    /** True when the customer asked for the option on this request. */
    public boolean explicitlyAllowsBurstable() {
        return Boolean.TRUE.equals(allowBurstable);
    }
}
