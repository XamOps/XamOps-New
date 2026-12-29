package com.xammer.cloud.domain;
import jakarta.persistence.Column;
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
 * A period in which XamOps could not control the account's groups through a feature connection. The savings
 * ledger excludes measured time inside it. Append and close only; never deleted (billing record).
 */
@Entity
@Table(name = "feature_connection_control_gap")
@Getter
@Setter
@NoArgsConstructor
public class FeatureConnectionControlGap {
    public static final String ROLE_MISSING = "ROLE_MISSING";
    public static final String STACK_UNREADABLE = "STACK_UNREADABLE";
    public static final String PERMISSIONS_DENIED = "PERMISSIONS_DENIED";
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;
    @Column(nullable = false, length = 32)
    private String feature;
    @Column(nullable = false, length = 32)
    private String reason;
    @Column(name = "started_at", nullable = false)
    private Instant startedAt;
    /** Null while the gap is open. */
    @Column(name = "ended_at")
    private Instant endedAt;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
