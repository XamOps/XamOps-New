package com.xammer.cloud.xamai.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xamai.core.XamAiService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Saved XamAI chats. Each chat belongs to one user of one client and only that user can list, open, continue, rate or
 * delete it. When a question names a saved chat, its earlier turns come from here, not from the browser, so a client
 * cannot put words in XamAI's mouth. Chats older than {@code xamai.chat.retention-days} are deleted every night.
 */
@Service
public class XamAiConversationService {

    private static final Logger log = LoggerFactory.getLogger(XamAiConversationService.class);
    static final int RECENT = 30;
    static final int MAX_TITLE = 120;

    private final XamaiConversationRepository conversations;
    private final XamaiChatTurnRepository turns;
    private final ObjectMapper mapper;
    private final int retentionDays;

    // The parameter must be named objectMapper: two ObjectMapper beans exist (objectMapper, redisObjectMapper)
    // and Spring picks between them by parameter name. Any other name fails startup.
    public XamAiConversationService(XamaiConversationRepository conversations, XamaiChatTurnRepository turns,
                                    ObjectMapper objectMapper, @Value("${xamai.chat.retention-days:90}") int retentionDays) {
        this.conversations = conversations;
        this.turns = turns;
        this.mapper = objectMapper;
        this.retentionDays = Math.max(1, retentionDays);
    }

    public record Summary(String id, String title, Instant updatedAt) {}

    public record TurnView(Long id, String question, String context, String answer, String outcome,
                           Map<String, Object> details, String feedback, Instant createdAt) {}

    public record Detail(String id, String title, List<TurnView> turns) {}

    static boolean signedIn(ClientUserDetails user) {
        return user != null && user.getClientId() != null && user.getId() != null;
    }

    @Transactional(readOnly = true)
    public List<Summary> recent(ClientUserDetails user) {
        if (!signedIn(user)) return List.of();
        return conversations.findByClientIdAndUserIdOrderByUpdatedAtDesc(user.getClientId(), user.getId(),
                PageRequest.of(0, RECENT)).stream().map(c -> new Summary(c.getId(), c.getTitle(), c.getUpdatedAt())).toList();
    }

    @Transactional(readOnly = true)
    public Optional<Detail> open(ClientUserDetails user, String id) {
        return owned(user, id).map(c -> new Detail(c.getId(), c.getTitle(),
                turns.findByConversationIdOrderByIdAsc(c.getId()).stream().map(this::view).toList()));
    }

    /** The saved chat's earlier turns, oldest first, as history for the next question; empty if not this user's. */
    @Transactional(readOnly = true)
    public Optional<List<XamAiService.Turn>> history(ClientUserDetails user, String id) {
        return owned(user, id).map(c -> {
            List<XamAiService.Turn> out = new ArrayList<>();
            for (XamaiChatTurn t : turns.findByConversationIdOrderByIdAsc(c.getId())) {
                out.add(new XamAiService.Turn("user", t.getQuestion(), t.getPageContext()));
                if ("ANSWERED".equals(t.getOutcome()) && t.getAnswer() != null) {
                    out.add(new XamAiService.Turn("assistant", t.getAnswer()));
                }
            }
            return out;
        });
    }

    /**
     * Saves one question and its answer, starting a new chat when {@code conversationId} is null or not this user's.
     *
     * @return the chat id and the saved turn id; null when the user has no id to save under
     */
    @Transactional
    public Saved save(ClientUserDetails user, String conversationId, String question, String context,
                      List<String> accountIds, XamAiService.AgentAnswer answer) {
        if (!signedIn(user)) return null;
        Instant now = Instant.now();
        XamaiConversation c = owned(user, conversationId).orElseGet(() -> {
            XamaiConversation fresh = new XamaiConversation();
            fresh.setId(UUID.randomUUID().toString());
            fresh.setClientId(user.getClientId());
            fresh.setUserId(user.getId());
            fresh.setTitle(clip(question.replaceAll("\\s+", " ").trim(), MAX_TITLE));
            fresh.setCreatedAt(now);
            return fresh;
        });
        c.setUpdatedAt(now);
        conversations.save(c);

        XamaiChatTurn t = new XamaiChatTurn();
        t.setConversationId(c.getId());
        t.setClientId(user.getClientId());
        t.setUserId(user.getId());
        t.setQuestion(question);
        t.setPageContext(context == null ? null : clip(context, 160));
        t.setAccountIds(accountIds == null || accountIds.isEmpty() ? null : clip(String.join(",", accountIds), 512));
        t.setAnswer(answer.answer());
        t.setOutcome(outcome(answer));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("steps", answer.steps());
        details.put("sources", answer.sources());
        details.put("notices", answer.notices());
        details.put("protection", answer.protection());
        try {
            t.setDetailsJson(mapper.writeValueAsString(details));
        } catch (Exception e) {
            t.setDetailsJson(null);
        }
        t.setTools(clip(String.join(",", answer.steps().stream().map(XamAiService.AgentStep::tool).toList()), 1024));
        t.setInputTokens(answer.trace().inputTokens());
        t.setOutputTokens(answer.trace().outputTokens());
        t.setLatencyMs(answer.trace().latencyMs());
        t.setCreatedAt(now);
        turns.save(t);
        return new Saved(c.getId(), t.getId());
    }

    public record Saved(String conversationId, Long turnId) {}

    /** Records a thumbs up or down on one of this user's answers. */
    @Transactional
    public boolean feedback(ClientUserDetails user, Long turnId, String rating, String note) {
        if (!signedIn(user) || turnId == null) return false;
        String r = rating == null ? "" : rating.trim().toUpperCase();
        if (!r.equals("UP") && !r.equals("DOWN") && !r.equals("NONE")) {
            throw new IllegalArgumentException("rating must be up, down or none");
        }
        return turns.findByIdAndClientIdAndUserId(turnId, user.getClientId(), user.getId()).map(t -> {
            t.setFeedback(r.equals("NONE") ? null : r);
            t.setFeedbackNote(note == null || note.isBlank() || r.equals("NONE") ? null : clip(note.trim(), 1000));
            turns.save(t);
            log.info("XamAI feedback: turn={} rating={}", turnId, r);
            return true;
        }).orElse(false);
    }

    @Transactional
    public boolean delete(ClientUserDetails user, String id) {
        return owned(user, id).map(c -> {
            turns.deleteByConversationId(c.getId());
            conversations.delete(c);
            return true;
        }).orElse(false);
    }

    /** Deletes chats nobody has added to for {@code xamai.chat.retention-days}. Runs nightly at 02:30 server time. */
    @Scheduled(cron = "${xamai.chat.purge-cron:0 30 2 * * *}")
    @Transactional
    public void purge() {
        Instant before = Instant.now().minus(Duration.ofDays(retentionDays));
        int t = turns.deleteForConversationsOlderThan(before);
        int c = conversations.deleteOlderThan(before);
        if (c > 0) {
            log.info("XamAI chat purge: {} chats and {} turns older than {} days deleted", c, t, retentionDays);
        }
    }

    private Optional<XamaiConversation> owned(ClientUserDetails user, String id) {
        if (!signedIn(user) || id == null || id.isBlank() || id.length() > 36) return Optional.empty();
        return conversations.findByIdAndClientIdAndUserId(id.trim(), user.getClientId(), user.getId());
    }

    @SuppressWarnings("unchecked")
    private TurnView view(XamaiChatTurn t) {
        Map<String, Object> details = Map.of();
        if (t.getDetailsJson() != null) {
            try {
                details = mapper.readValue(t.getDetailsJson(), Map.class);
            } catch (Exception e) {
                details = Map.of();
            }
        }
        return new TurnView(t.getId(), t.getQuestion(), t.getPageContext(), t.getAnswer(), t.getOutcome(), details,
                t.getFeedback() == null ? null : t.getFeedback().toLowerCase(), t.getCreatedAt());
    }

    static String outcome(XamAiService.AgentAnswer a) {
        if (a.blocked()) return "BLOCKED";
        if (a.cancelled()) return "CANCELLED";
        if (a.stoppedEarly()) return "STOPPED";
        return "ANSWERED";
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
