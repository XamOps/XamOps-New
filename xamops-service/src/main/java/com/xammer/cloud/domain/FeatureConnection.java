package com.xammer.cloud.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.xammer.cloud.domain.converter.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * A feature-scoped write connection into a read-only AWS account (the AutoSpotting-only stack). One row per
 * (cloud account, feature). Only the {@code service.autospotting.aws.connection} package reads it or the
 * ExternalId (architecture test). No {@code toString}: the ExternalId must never reach a log line.
 */
@Entity
@Table(name = "feature_connection")
@Getter
@Setter
@NoArgsConstructor
public class FeatureConnection {
    public static final String FEATURE_AUTOSPOTTING = "AUTOSPOTTING";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;

    @Column(nullable = false, length = 32)
    private String feature = FEATURE_AUTOSPOTTING;

    /** PENDING, CONNECTED, STACK_UNREADABLE, ROLE_MISSING or DISCONNECTED. */
    @Column(nullable = false, length = 24)
    private String state;

    @JsonIgnore
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "external_id", columnDefinition = "TEXT")
    private String externalId;

    /** The ExternalId of a pending owner rotation; promoted once the role accepts it. */
    @JsonIgnore
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "next_external_id", columnDefinition = "TEXT")
    private String nextExternalId;

    @Column(name = "role_arn", length = 2048)
    private String roleArn;

    @Column(name = "role_name", nullable = false, length = 64)
    private String roleName;

    @Column(name = "stack_name", nullable = false, length = 128)
    private String stackName;

    @Column(name = "stack_id", length = 2048)
    private String stackId;

    @Column(name = "stack_region", length = 32)
    private String stackRegion;

    @Column(name = "template_version", length = 32)
    private String templateVersion;

    @Column(name = "forwarder_role_id", length = 128)
    private String forwarderRoleId;

    @Column(name = "stack_status", length = 48)
    private String stackStatus;

    /** Null = unknown, true = simulated ok, false = simulated denied. */
    @Column(name = "permissions_verified")
    private Boolean permissionsVerified;

    @Column(name = "missing_actions", columnDefinition = "TEXT")
    private String missingActions;

    @Column(name = "failure_code", length = 48)
    private String failureCode;

    @Column(name = "consecutive_failures", nullable = false)
    private int consecutiveFailures;

    @Column(name = "pending_expires_at")
    private Instant pendingExpiresAt;

    @Column(name = "role_missing_since")
    private Instant roleMissingSince;

    /** First failed role check of the current run of failures; null while checks pass. Starts the ROLE_MISSING gap. */
    @Column(name = "check_failing_since")
    private Instant checkFailingSince;

    @Column(name = "last_probe_at")
    private Instant lastProbeAt;

    @Column(name = "last_verified_at")
    private Instant lastVerifiedAt;

    @Column(name = "connected_at")
    private Instant connectedAt;

    @Column(name = "disconnected_at")
    private Instant disconnectedAt;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "quick_create_window_start")
    private Instant quickCreateWindowStart;

    @Column(name = "quick_create_count", nullable = false)
    private int quickCreateCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
