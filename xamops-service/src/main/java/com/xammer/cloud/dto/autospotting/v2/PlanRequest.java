package com.xammer.cloud.dto.autospotting.v2;

import com.xammer.cloud.dto.autospotting.v2.validation.AsgName;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * The body of {@code POST /api/autospotting/v2/accounts/{accountId}/plans} (design-core.md §7.1,
 * §11; plan-phase-11.md task 11.5). Identifies the plan kind and the group — by an existing
 * {@code spot_group.id}, or by a validated {@code groupRef} ({@code region/asgName} for AWS;
 * {@code project/location/migName} for GCP) for a group with no row yet — plus the chosen profile.
 * An {@code Idempotency-Key} header is required on the POST (checked by the controller, §3.7).
 *
 * @param kind      the plan kind: ENABLE | ADOPT | CONFIG_APPLY | PROFILE_CHANGE | REVERT |
 *                  ACCEPT_BASELINE | MIG_POLICY_UPDATE (validated against the group's state server-side)
 * @param groupId   an existing group's {@code spot_group.id} (mutually exclusive with {@code groupRef})
 * @param groupRef  the provider group key for a group with no row ({@code region/asgName}, etc.)
 * @param profileId the chosen profile id (conservative preselected, PO-18)
 * @param options   optional customer choices, e.g. {@code {"allowBurstable":true}} (AWS)
 * @param custom    AWS only: the parameters of the {@code custom} profile (On-Demand base, On-Demand percentage above
 *                  base, instance types); present exactly when {@code profileId} is {@code custom}
 * @param policyEdit GCP only: the edited rolling-update fields of a MIG_POLICY_UPDATE or policy-only CONFIG_APPLY
 *                   ({@code {"updatePolicy":{...},"targetSize":n}}, edited fields only), else null
 */
public record PlanRequest(
        @NotNull @Size(min = 1, max = 24) String kind,
        UUID groupId,
        @AsgName String groupRef,
        @Size(max = 64) String profileId,
        java.util.Map<String, Object> policyEdit,
        @jakarta.validation.Valid Options options,
        @jakarta.validation.Valid Custom custom) {
    /** The request without custom parameters. */
    public PlanRequest(String kind, UUID groupId, String groupRef, String profileId,
                       java.util.Map<String, Object> policyEdit, Options options) {
        this(kind, groupId, groupRef, profileId, policyEdit, options, null);
    }

    /** The request without a policy edit (every kind except a GCP update-policy change). */
    public PlanRequest(String kind, UUID groupId, String groupRef, String profileId) {
        this(kind, groupId, groupRef, profileId, null, null);
    }

    /** The request with a policy edit and no options. */
    public PlanRequest(String kind, UUID groupId, String groupRef, String profileId,
                       java.util.Map<String, Object> policyEdit) {
        this(kind, groupId, groupRef, profileId, policyEdit, null);
    }

    /**
     * The {@code custom} profile (AWS): {@code onDemandBase} is {@code OnDemandBaseCapacity} (B),
     * {@code onDemandPercentageAboveBase} is the On-Demand share above it (P), {@code instanceTypes} the override list
     * the customer chose from the types the plan offers (null keeps the type selector's own choice).
     */
    public record Custom(@jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(1000) Integer onDemandBase,
                         @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(100) Integer onDemandPercentageAboveBase,
                         @Size(max = 40) java.util.List<@jakarta.validation.constraints.Pattern(regexp = "^[a-z0-9-]{1,20}\\.[a-z0-9]{1,20}$") String> instanceTypes) {
    }

    /**
     * Customer choices for the plan (AWS only, design-aws.md AD-09). {@code allowBurstable} lets a burstable group
     * gain other burstable types; null means "not said", so the group's last confirmed choice applies.
     * {@code instanceTypes} is the override list the customer chose for any profile (null: not said, so the remembered
     * choice or the type selector's list applies; empty: go back to the selector's list).
     */
    public record Options(Boolean allowBurstable,
                          @Size(max = 40) java.util.List<@jakarta.validation.constraints.Pattern(regexp = "^[a-z0-9-]{1,20}\\.[a-z0-9]{1,20}$") String> instanceTypes,
                          @com.fasterxml.jackson.annotation.JsonIgnore java.util.Map<String, Object> unknown) {
        public Options {
            unknown = unknown == null ? new java.util.LinkedHashMap<>() : unknown;
        }
        public Options(Boolean allowBurstable) {
            this(allowBurstable, null, null);
        }
        public Options(Boolean allowBurstable, java.util.List<String> instanceTypes) {
            this(allowBurstable, instanceTypes, null);
        }
        /** Collects any key the request carried that this record does not name; the controller refuses it (OPTION_UNKNOWN). */
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unknownKey(String key, Object value) {
            unknown.put(key, value);
        }
    }
}
