package com.xammer.cloud.domain.call;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/**
 * One person's relationship to a call: who was rung, who answered, who missed it.
 *
 * Rows are written up front for the whole ring set, so an unanswered call leaves
 * a MISSED row per recipient with no extra bookkeeping — that is the missed-call
 * feed.
 */
@Entity
@Table(name = "call_participant")
@Getter
@Setter
public class CallParticipant {

    public enum Party {
        INITIATOR,
        ADMIN,
        CUSTOMER
    }

    public enum Outcome {
        JOINED,
        DECLINED,
        MISSED,
        /** Initiator hung up before this participant acted. */
        CANCELLED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "call_session_id", nullable = false)
    private Long callSessionId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String username;

    @Column(name = "display_name")
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private Party party;

    /** False for the initiator, true for everyone in the fan-out set. */
    @Column(name = "was_rung", nullable = false)
    private boolean wasRung;

    /** Null while the call is still live and this participant's fate is undecided. */
    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private Outcome outcome;

    @Column(name = "joined_at")
    private LocalDateTime joinedAt;

    @Column(name = "left_at")
    private LocalDateTime leftAt;

    /**
     * Last heartbeat received while this participant was in the room.
     *
     * The browser is the only thing that knows it is still on a call, and it does
     * not always get to say goodbye — a killed tab or a dead network produces no
     * leave request at all. Without a liveness signal the session stays ACTIVE
     * forever and blocks every future call on the ticket, so the sweeper uses this
     * to decide when a room has actually emptied. Seeded on join so a call that
     * has not heartbeat yet is never mistaken for an abandoned one.
     */
    @Column(name = "last_seen_at")
    private LocalDateTime lastSeenAt;
    /**
     * When this user cleared the missed call from their bell; null while unseen.
     *
     * Only meaningful on MISSED rows. Kept on the server so a cleared call stays
     * cleared across reloads, tabs and devices.
     */
    @Column(name = "dismissed_at")
    private LocalDateTime dismissedAt;

    /** True when this row represents someone currently occupying the room. */
    public boolean isInRoom() {
        return outcome == Outcome.JOINED && leftAt == null;
    }
}
