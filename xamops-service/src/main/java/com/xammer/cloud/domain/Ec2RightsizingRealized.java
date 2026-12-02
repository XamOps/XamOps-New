package com.xammer.cloud.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * An AWS EC2 rightsizing recommendation the customer applied, inside or outside XamOps.
 *
 * <p>Written by {@code Ec2RightsizingRealizationService} when a recommendation disappears on a
 * fresh fetch and the instance's live type exactly equals the recommended type. The costs are
 * the ones the recommendation showed. One row per (account, instance, old type, new type), so a
 * change is never counted twice.
 *
 * <p>Column types match {@code V20261201_1__ec2_rightsizing_realized.sql} so that whichever of
 * Flyway or Hibernate ({@code ddl-auto=update}) creates the table first, the other has nothing to
 * alter. {@code cloudAccountId} is a plain {@code Long} logical FK, matching the repo convention.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "ec2_rightsizing_realized",
        uniqueConstraints = @UniqueConstraint(name = "uq_ec2_rightsizing_realized_change",
                columnNames = {"cloud_account_id", "instance_id", "old_type", "new_type"}),
        indexes = @Index(name = "ix_ec2_rightsizing_realized_account_detected",
                columnList = "cloud_account_id, detected_at DESC"))
public class Ec2RightsizingRealized {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code cloud_account.id}. */
    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;

    @Column(name = "instance_id", nullable = false, length = 32)
    private String instanceId;

    @Column(name = "instance_name", length = 255)
    private String instanceName;

    @Column(name = "region", nullable = false, length = 32)
    private String region;

    /** The type the recommendation was made for, e.g. {@code t3.xlarge}. */
    @Column(name = "old_type", nullable = false, length = 64)
    private String oldType;

    /** The recommended type, which the instance now runs, e.g. {@code r6i.large}. */
    @Column(name = "new_type", nullable = false, length = 64)
    private String newType;

    @Column(name = "old_monthly_cost", nullable = false)
    private Double oldMonthlyCost;

    @Column(name = "new_monthly_cost", nullable = false)
    private Double newMonthlyCost;

    /** Estimated monthly saving in USD, as shown on the recommendation. */
    @Column(name = "monthly_savings", nullable = false)
    private Double monthlySavings;

    /** When XamOps noticed the change, not when the customer made it. */
    @Column(name = "detected_at", nullable = false)
    private Instant detectedAt;
}
