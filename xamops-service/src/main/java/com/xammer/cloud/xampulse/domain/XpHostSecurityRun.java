package com.xammer.cloud.xampulse.domain;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;
/**
 * Maps xp_host_security_run. Tenant key (and id) is cloudAccountId. The outcome of the latest host security rule run
 * of one account: when it ran, when a run last had no failed read, which reads failed (comma-separated
 * {@code failures}, {@code events}, {@code run}; null when none) and the short exception class of the first failure.
 */
@Entity
@Table(name = "xp_host_security_run")
@Getter
@Setter
@NoArgsConstructor
public class XpHostSecurityRun {
    @Id
    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;
    @Column(name = "last_run_at", nullable = false)
    private Instant lastRunAt;
    @Column(name = "last_ok_at")
    private Instant lastOkAt;
    @Column(name = "failed_reads", length = 64)
    private String failedReads;
    @Column(name = "reason", length = 64)
    private String reason;
}
