package com.xammer.cloud.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * A DBOps finding that someone on the account marked Done or Snoozed. Findings are recomputed
 * from live data on every read, so this only records the mark: the page still reopens a Done
 * finding when data collected after the mark shows the problem again. Shared by everyone who can
 * open the account, instead of being kept in one browser.
 */
@Entity
@Table(name = "dbops_finding_status",
        uniqueConstraints = @UniqueConstraint(name = "uq_dbops_finding_status", columnNames = {"cloud_account_id", "fix_id"}))
public class DbFindingStatus {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;

    /** The finding's id as the page builds it, e.g. "db-1|index-unused|public.idx_a". */
    @Column(name = "fix_id", nullable = false, length = 400)
    private String fixId;

    /** done | snoozed */
    @Column(name = "status", nullable = false, length = 16)
    private String status;

    /** When it was marked, UTC. */
    @Column(name = "marked_at", nullable = false)
    private LocalDateTime markedAt;

    /** Snoozed until, UTC; null for done. */
    @Column(name = "snoozed_until")
    private LocalDateTime snoozedUntil;

    @Column(name = "marked_by_user_id")
    private Long markedByUserId;

    @Column(name = "marked_by", length = 254)
    private String markedBy;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getCloudAccountId() { return cloudAccountId; }
    public void setCloudAccountId(Long cloudAccountId) { this.cloudAccountId = cloudAccountId; }
    public String getFixId() { return fixId; }
    public void setFixId(String fixId) { this.fixId = fixId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getMarkedAt() { return markedAt; }
    public void setMarkedAt(LocalDateTime markedAt) { this.markedAt = markedAt; }
    public LocalDateTime getSnoozedUntil() { return snoozedUntil; }
    public void setSnoozedUntil(LocalDateTime snoozedUntil) { this.snoozedUntil = snoozedUntil; }
    public Long getMarkedByUserId() { return markedByUserId; }
    public void setMarkedByUserId(Long markedByUserId) { this.markedByUserId = markedByUserId; }
    public String getMarkedBy() { return markedBy; }
    public void setMarkedBy(String markedBy) { this.markedBy = markedBy; }
}
