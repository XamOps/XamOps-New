package com.xammer.cloud.xamai.knowledge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * The cause and fix of one resolved XamPulse incident or closed support ticket, drafted by XamAI and approved by a
 * person. One row per source. See V20261230_1__xamai_knowledge_entry.sql; this entity mirrors it exactly.
 */
@Entity
@Table(name = "xamai_knowledge_entry",
        uniqueConstraints = @UniqueConstraint(name = "uq_xamai_knowledge_entry_source", columnNames = {"source_type", "source_id"}))
@Getter
@Setter
public class KnowledgeEntry {

    public enum SourceType { INCIDENT, TICKET }

    /** PENDING, SKIPPED and FAILED are drafting states; only APPROVED counts as knowledge. */
    public enum Status { PENDING, DRAFT, APPROVED, REJECTED, SKIPPED, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "client_id", nullable = false)
    private Long clientId;

    /** Incident: always. Ticket: when its account resolves inside the ticket's client. */
    @Column(name = "cloud_account_id")
    private Long cloudAccountId;

    @Column(name = "source_type", nullable = false, length = 16)
    private String sourceType;

    @Column(name = "source_id", nullable = false)
    private Long sourceId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "source_title", length = 300)
    private String sourceTitle;

    /** Signature: "rule:12,pre:cpu_high" (incidents). */
    @Column(name = "alert_keys", columnDefinition = "text")
    private String alertKeys;

    /** Signature: instance ids, comma-joined (incidents). */
    @Column(name = "hosts", columnDefinition = "text")
    private String hosts;

    /** Signature: predefined resource keys, comma-joined (incidents). */
    @Column(name = "resource_keys", columnDefinition = "text")
    private String resourceKeys;

    @Column(name = "title_norm", length = 300)
    private String titleNorm;

    @Column(name = "category", length = 255)
    private String category;

    @Column(name = "service", length = 255)
    private String service;

    @Column(name = "title", length = 200)
    private String title;

    @Column(name = "cause", columnDefinition = "text")
    private String cause;

    @Column(name = "fix", columnDefinition = "text")
    private String fix;

    /** XamAI's original text, kept so edits are visible. */
    @Column(name = "drafted_cause", columnDefinition = "text")
    private String draftedCause;

    @Column(name = "drafted_fix", columnDefinition = "text")
    private String draftedFix;

    @Column(name = "edited", nullable = false)
    private boolean edited;

    /** Incident opened / ticket created. */
    @Column(name = "started_at")
    private Instant startedAt;

    /** Incident resolved / ticket closed. */
    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "minutes_to_resolve")
    private Integer minutesToResolve;

    @Column(name = "drafted_by", nullable = false, length = 32)
    private String draftedBy = "XamAI";

    @Column(name = "drafted_at")
    private Instant draftedAt;

    /** Why drafting failed or was skipped; safe to show. */
    @Column(name = "error", length = 500)
    private String error;

    @Column(name = "protection", length = 64)
    private String protection;

    @Column(name = "trace_json", columnDefinition = "text")
    private String traceJson;

    @Column(name = "reviewed_by", length = 255)
    private String reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "review_note", length = 500)
    private String reviewNote;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;
}
