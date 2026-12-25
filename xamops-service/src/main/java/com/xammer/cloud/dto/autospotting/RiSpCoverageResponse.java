package com.xammer.cloud.dto.autospotting;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

@Data
public class RiSpCoverageResponse {

    @JsonProperty("account_id")
    private String accountId;

    @JsonProperty("collected_at")
    private String collectedAt;

    @JsonProperty("has_billing_access")
    private Boolean hasBillingAccess;

    /**
     * Whether the account has any Reserved Instances or Savings Plans: true, false, or null when it could not be
     * read (the percentages are then null too, never 0). {@code has_ri} and {@code has_sp} say which.
     */
    @JsonProperty("has_commitments")
    private Boolean hasCommitments;
    @JsonProperty("has_ri")
    private Boolean hasRi;
    @JsonProperty("has_sp")
    private Boolean hasSp;
    /** A plain sentence when Cost Explorer could not be read (never the raw AWS message). */
    @JsonProperty("coverage_error")
    private String coverageError;
    /** Despite the name this holds RI <em>coverage</em> (the legacy page's field); null when there are no RIs or it is unknown. */
    @JsonProperty("total_ri_utilization_percent")
    private Double totalRiUtilizationPercent;

    /** SP <em>coverage</em> under the legacy name; null when there are no Savings Plans or it is unknown. */
    @JsonProperty("total_sp_utilization_percent")
    private Double totalSpUtilizationPercent;

    /** How much of the purchased RI hours were used (null when the account has no RIs or it is unknown). */
    @JsonProperty("ri_utilization_percent")
    private Double riUtilizationPercent;
    /** How much of the Savings Plans commitment was used (null when there are no plans or it is unknown). */
    @JsonProperty("sp_utilization_percent")
    private Double spUtilizationPercent;
    @JsonProperty("ri_coverages")
    private List<RiCoverage> riCoverages;

    @JsonProperty("sp_coverages")
    private List<SpCoverage> spCoverages;

    @JsonProperty("ri_utilizations")
    private List<Object> riUtilizations; // Empty in sample, using Object for now

    @JsonProperty("sp_utilizations")
    private List<Object> spUtilizations; // Empty in sample, using Object for now

    @JsonProperty("underutilized_families")
    private Object underutilizedFamilies; // null in sample

    @Data
    public static class RiCoverage {
        @JsonProperty("instance_type")
        private String instanceType;

        @JsonProperty("instance_family")
        private String instanceFamily;

        @JsonProperty("region")
        private String region;

        @JsonProperty("availability_zone")
        private String availabilityZone;

        @JsonProperty("scope")
        private String scope;

        @JsonProperty("coverage_percent")
        private Double coveragePercent;
    }

    @Data
    public static class SpCoverage {
        @JsonProperty("plan_type")
        private String planType;

        @JsonProperty("coverage_percent")
        private Double coveragePercent;
    }
}
