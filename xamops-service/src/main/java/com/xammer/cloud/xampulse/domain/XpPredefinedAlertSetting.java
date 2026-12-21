package com.xammer.cloud.xampulse.domain;

import com.xammer.cloud.domain.converter.EncryptedStringConverter;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One account's setting for one predefined alert: on or off, its threshold (null: the default), email on or off. */
@Entity
@Table(name = "xp_predefined_alert_setting")
@Getter
@Setter
@NoArgsConstructor
public class XpPredefinedAlertSetting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cloud_account_id", nullable = false)
    private Long cloudAccountId;

    @Column(name = "condition_key", nullable = false)
    private String conditionKey;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Column(name = "threshold")
    private Double threshold;

    @Column(name = "email", nullable = false)
    private boolean email = true;
    /** Who the alert emails (XpEmailRecipients as JSON), encrypted; null: the account's primary user. */
    @Column(name = "email_recipients_enc", columnDefinition = "text")
    @Convert(converter = EncryptedStringConverter.class)
    private String emailRecipientsEnc;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
