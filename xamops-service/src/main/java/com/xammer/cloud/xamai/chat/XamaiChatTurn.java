package com.xammer.cloud.xamai.chat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * One question and its answer in a saved chat. Also the audit record of who asked what about which accounts and which
 * tools ran. See V20261231_13__xamai_chat.sql.
 */
@Entity
@Table(name = "xamai_chat_turn")
@Getter
@Setter
public class XamaiChatTurn {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "conversation_id", length = 36, nullable = false)
    private String conversationId;

    @Column(name = "client_id", nullable = false)
    private Long clientId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "question", columnDefinition = "text", nullable = false)
    private String question;

    /** The page the user had open, e.g. "Autospotting > e2e-as-asg-sf". */
    @Column(name = "page_context", length = 160)
    private String pageContext;

    /** The selected account ids, comma-separated. */
    @Column(name = "account_ids", length = 512)
    private String accountIds;

    @Column(name = "answer", columnDefinition = "text")
    private String answer;

    /** ANSWERED, BLOCKED, STOPPED, TIMED_OUT, CANCELLED or FAILED. */
    @Column(name = "outcome", length = 16, nullable = false)
    private String outcome;

    /** The answer's steps, sources and notices as JSON, so a reopened chat shows the same "How I got this". */
    @Column(name = "details_json", columnDefinition = "text")
    private String detailsJson;

    @Column(name = "tools", length = 1024)
    private String tools;

    @Column(name = "input_tokens")
    private Integer inputTokens;

    @Column(name = "output_tokens")
    private Integer outputTokens;

    @Column(name = "latency_ms")
    private Long latencyMs;

    /** UP, DOWN or null. */
    @Column(name = "feedback", length = 8)
    private String feedback;

    @Column(name = "feedback_note", length = 1000)
    private String feedbackNote;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
