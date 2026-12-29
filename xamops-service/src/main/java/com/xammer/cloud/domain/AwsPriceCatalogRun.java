package com.xammer.cloud.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * The single row that decides which server runs the price catalog's nightly check, and remembers when the
 * last checks finished. A server runs the job only after claiming this row with one atomic update, so
 * several servers in an Auto Scaling group never ask AWS the same questions at once.
 */
@Entity
@Table(name = "aws_price_catalog_run")
@Getter
@Setter
@NoArgsConstructor
public class AwsPriceCatalogRun {

    /** Always {@link #SINGLETON_ID}. */
    public static final short SINGLETON_ID = 1;

    @Id
    @Column(name = "id", columnDefinition = "SMALLINT")
    private Short id;

    /** The server running the job now, or null. */
    @Column(name = "owner", columnDefinition = "VARCHAR(128)")
    private String owner;

    /** When the running job started, or null. A start older than the lease counts as abandoned. */
    @Column(name = "started_at", columnDefinition = "TIMESTAMPTZ")
    private Instant startedAt;

    @Column(name = "last_change_check_at", columnDefinition = "TIMESTAMPTZ")
    private Instant lastChangeCheckAt;

    /** When the last full re-check of every stored price finished; the next one runs in a new month. */
    @Column(name = "last_full_check_at", columnDefinition = "TIMESTAMPTZ")
    private Instant lastFullCheckAt;

    /** One line on how the last run went. */
    @Column(name = "last_outcome", columnDefinition = "TEXT")
    private String lastOutcome;
}
