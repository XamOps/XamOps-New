package com.xammer.cloud.xampulse.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Maps xp_change_ingest_token. Tenant key is cloudAccountId. Only the SHA-256 hex of the token is stored; the raw
 * value is shown once when it is created.
 */
@Entity
@Table(name = "xp_change_ingest_token")
@Getter
@Setter
@NoArgsConstructor
public class XpChangeIngestToken {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;
    @Column(name = "name", nullable = false, length = 80)
    private String name;
    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;
    @Column(name = "token_prefix", nullable = false, length = 16)
    private String tokenPrefix;
    @Column(name = "created_by")
    private String createdBy;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "last_used_at")
    private Instant lastUsedAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;
}
