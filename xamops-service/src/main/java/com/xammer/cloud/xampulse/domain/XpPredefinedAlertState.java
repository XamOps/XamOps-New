package com.xammer.cloud.xampulse.domain;

import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Durable repeat qualification state for one predefined condition and resource. */
@Entity
@Table(name = "xp_predefined_alert_state")
@Getter
@Setter
@NoArgsConstructor
public class XpPredefinedAlertState {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cloud_account_id")
    private Long cloudAccountId;

    @Column(name = "condition_key")
    private String conditionKey;

    @Column(name = "resource_key")
    private String resourceKey;

    @Column(name = "instance_id")
    private String instanceId;

    @Column(name = "occurrence_1_at")
    private Instant occurrence1At;

    @Column(name = "occurrence_2_at")
    private Instant occurrence2At;

    @Column(name = "occurrence_3_at")
    private Instant occurrence3At;

    @Column(name = "last_signal_at")
    private Instant lastSignalAt;

    @Column(name = "active_incident_id")
    private Long activeIncidentId;

    /** Healthy again, continuously since this time; null while breaching or before any health evidence. */
    @Column(name = "recovered_at")
    private Instant recoveredAt;
    @Column(name = "updated_at")
    private Instant updatedAt;

    @Version
    private long version;
}
