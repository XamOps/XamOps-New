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
 * One AWS list price as last read from the Price List API, shared by every account: list prices do not
 * depend on who asks. Written only by {@code AwsPriceCatalogStore}; see {@code AwsPriceCatalog}.
 *
 * <p>Column definitions are spelled out so the table is the same whether Flyway or Hibernate
 * ({@code ddl-auto=update}, local and UAT) creates it first.
 */
@Entity
@Table(name = "aws_price_catalog")
@Getter
@Setter
@NoArgsConstructor
public class AwsPriceCatalogEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code PriceQuery.key()}: service, region, usage type, unit and filters. */
    @Column(name = "price_key", nullable = false, unique = true, columnDefinition = "VARCHAR(512)")
    private String priceKey;

    @Column(name = "service_code", nullable = false, columnDefinition = "VARCHAR(64)")
    private String serviceCode;

    @Column(name = "region_code", nullable = false, columnDefinition = "VARCHAR(32)")
    private String regionCode;

    /** The query as JSON, so the nightly job can ask AWS the same question again. */
    @Column(name = "query_json", nullable = false, columnDefinition = "TEXT")
    private String queryJson;

    /** FOUND, NOT_FOUND or AMBIGUOUS. */
    @Column(name = "status", nullable = false, columnDefinition = "VARCHAR(16)")
    private String status;

    @Column(name = "unit", nullable = false, columnDefinition = "VARCHAR(32)")
    private String unit;

    /** The price's tiers as JSON; null unless FOUND. */
    @Column(name = "tiers_json", columnDefinition = "TEXT")
    private String tiersJson;

    @Column(name = "sku", columnDefinition = "VARCHAR(64)")
    private String sku;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    /** Why the selection came out as it did, for whoever reads the table. */
    @Column(name = "detail", columnDefinition = "TEXT")
    private String detail;

    /** The newest publication date among the products AWS returned when this was read. */
    @Column(name = "published_at", columnDefinition = "TIMESTAMPTZ")
    private Instant publishedAt;

    @Column(name = "checked_at", nullable = false, columnDefinition = "TIMESTAMPTZ")
    private Instant checkedAt;

    @Column(name = "changed_at", nullable = false, columnDefinition = "TIMESTAMPTZ")
    private Instant changedAt;

    @Column(name = "created_at", nullable = false, columnDefinition = "TIMESTAMPTZ")
    private Instant createdAt;
}
