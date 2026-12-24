package com.xammer.cloud.xamai.sre;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** One automatic, view-only XamAI investigation of a XamPulse incident. See V20261225_1__xamai_sre_investigation.sql. */
@Entity
@Table(name = "xamai_investigation")
@Getter
@Setter
public class XamaiInvestigation {

    public enum Status { PENDING, RUNNING, DONE, FAILED, SKIPPED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "incident_id", nullable = false, unique = true)
    private Long incidentId;

    /** Copied from the stored incident; the only account the investigation's tools may read. */
    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "probable_cause", columnDefinition = "text")
    private String probableCause;

    /** HIGH, MEDIUM or LOW, as stated by the model; null when it gave none. */
    @Column(name = "confidence", length = 8)
    private String confidence;

    /** The full written investigation. */
    @Column(name = "report", columnDefinition = "text")
    private String report;

    @Column(name = "steps_json", columnDefinition = "text")
    private String stepsJson;

    @Column(name = "sources_json", columnDefinition = "text")
    private String sourcesJson;

    /** Runtime, model calls, tokens and latency of the run, as JSON (XamAiService.Trace). */
    @Column(name = "trace_json", columnDefinition = "text")
    private String traceJson;

    @Column(name = "protection", length = 64)
    private String protection;

    /** Why it failed or was skipped; safe to show (no stack traces). */
    @Column(name = "error", columnDefinition = "text")
    private String error;

    /** AUTO (incident opened), BACKFILL (open incident seen without one), or RERUN (a user asked). */
    @Column(name = "trigger_reason", nullable = false, length = 16)
    private String triggerReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;
}
