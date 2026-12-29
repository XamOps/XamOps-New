package com.xammer.cloud.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * A Kytte agent key issued to a {@link KytteCustomer} from BillOps admin. Only Kytte's key id, name and
 * prefix are kept: the key itself is shown once when it is created and never stored.
 */
@Entity
@Table(name = "kytte_customer_key")
@Getter
@Setter
@NoArgsConstructor
public class KytteCustomerKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "kytte_key_id", nullable = false, length = 80, unique = true)
    private String kytteKeyId;

    @Column(nullable = false, length = 80)
    private String name;

    @Column(length = 40)
    private String prefix;

    /** The agent_name the setup snippet tells the customer's agent to send. */
    @Column(name = "agent_name", nullable = false, length = 80)
    private String agentName;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoked_by_user_id")
    private Long revokedByUserId;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
