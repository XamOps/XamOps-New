package com.xammer.cloud.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * A customer of Kytte Agent Observability that Xammer onboards from BillOps admin. In Kytte a customer is a
 * group: the group's agent keys send the customer's runs, and the group's members see only that data. Until
 * Kytte exposes group endpoints the group is created in Kytte's console and its id is recorded here.
 */
@Entity
@Table(name = "kytte_customer")
@Getter
@Setter
@NoArgsConstructor
public class KytteCustomer {

    public enum Plan {
        STARTER(3), GROWTH(10), ENTERPRISE(50);

        /** The agent-key limit a new customer on this plan starts with. */
        public final int defaultAgentLimit;

        Plan(int defaultAgentLimit) {
            this.defaultAgentLimit = defaultAgentLimit;
        }
    }

    public enum Status { TRIAL, ACTIVE, SUSPENDED }

    /** NOT_CREATED: no Kytte group yet. LINKED: a Kytte group id is recorded. */
    public enum GroupState { NOT_CREATED, LINKED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 120, unique = true)
    private String name;

    @Column(name = "aws_account_id", length = 12)
    private String awsAccountId;

    @Column(name = "contact_email", length = 254)
    private String contactEmail;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Plan plan;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "agent_limit", nullable = false)
    private int agentLimit;

    @Column(name = "kytte_group_id", length = 80)
    private String kytteGroupId;

    @Enumerated(EnumType.STRING)
    @Column(name = "group_state", nullable = false, length = 24)
    private GroupState groupState = GroupState.NOT_CREATED;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        createdAt = updatedAt = Instant.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
