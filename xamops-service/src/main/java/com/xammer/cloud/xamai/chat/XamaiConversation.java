package com.xammer.cloud.xamai.chat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** One saved XamAI chat of one user. See V20261231_13__xamai_chat.sql. */
@Entity
@Table(name = "xamai_conversation")
@Getter
@Setter
public class XamaiConversation {

    /** A random UUID, so ids cannot be guessed or counted. */
    @Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "client_id", nullable = false)
    private Long clientId;

    /** The signed-in user's id; chats are private to their user. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** The first question, clipped; shown in the Recent list. */
    @Column(name = "title", length = 120, nullable = false)
    private String title;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
