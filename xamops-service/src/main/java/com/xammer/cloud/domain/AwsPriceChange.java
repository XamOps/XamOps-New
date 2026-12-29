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
 * A change to a stored AWS list price: what it was, what it became and when the catalog saw it. Lets any
 * figure the Waste page showed be traced to the price it used.
 */
@Entity
@Table(name = "aws_price_change")
@Getter
@Setter
@NoArgsConstructor
public class AwsPriceChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "price_key", nullable = false, columnDefinition = "VARCHAR(512)")
    private String priceKey;

    @Column(name = "old_status", nullable = false, columnDefinition = "VARCHAR(16)")
    private String oldStatus;

    @Column(name = "new_status", nullable = false, columnDefinition = "VARCHAR(16)")
    private String newStatus;

    @Column(name = "old_tiers_json", columnDefinition = "TEXT")
    private String oldTiersJson;

    @Column(name = "new_tiers_json", columnDefinition = "TEXT")
    private String newTiersJson;

    @Column(name = "changed_at", nullable = false, columnDefinition = "TIMESTAMPTZ")
    private Instant changedAt;
}
