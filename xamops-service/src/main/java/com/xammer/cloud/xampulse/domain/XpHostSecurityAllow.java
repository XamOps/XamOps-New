package com.xammer.cloud.xampulse.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Maps xp_host_security_allow. Tenant key is cloudAccountId. One allow-list entry of the host security rules: kind
 * {@link #KIND_CIDR} (a normalised network, e.g. 203.0.113.0/24) or {@link #KIND_USER} (a user name).
 */
@Entity
@Table(name = "xp_host_security_allow")
@Getter
@Setter
@NoArgsConstructor
public class XpHostSecurityAllow {

    public static final String KIND_CIDR = "CIDR";
    public static final String KIND_USER = "USER";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;

    @Column(name = "kind", nullable = false, length = 8)
    private String kind;

    @Column(name = "value", nullable = false, length = 64)
    private String value;

    @Column(name = "note", length = 200)
    private String note;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
