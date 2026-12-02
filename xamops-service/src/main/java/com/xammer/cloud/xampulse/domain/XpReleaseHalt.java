package com.xammer.cloud.xampulse.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Maps xp_release_halt: an agent release halted by the staged rollout. System-wide, not tenant data. */
@Entity
@Table(name = "xp_release_halt")
@Getter
@Setter
@NoArgsConstructor
public class XpReleaseHalt {

    @Id
    @Column(name = "version")
    private String version;

    @Column(name = "halted_at")
    private Instant haltedAt;

    @Column(name = "reason")
    private String reason;

    public XpReleaseHalt(String version, Instant haltedAt, String reason) {
        this.version = version;
        this.haltedAt = haltedAt;
        this.reason = reason;
    }
}
