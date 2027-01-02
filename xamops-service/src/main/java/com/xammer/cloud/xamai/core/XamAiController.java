package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xamai.chat.XamAiConversationService;
import com.xammer.cloud.xamai.chat.XamAiLimiter;
import com.xammer.cloud.xamai.spi.ModelProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * XamAI chat. {@code POST /api/xamai/chat} answers in one response; {@code POST /api/xamai/chat/stream} sends each
 * step as it runs (server-sent events: {@code step}, then {@code answer} or {@code error}) and stops the answer when the
 * browser disconnects. Both save the question to the user's chats, apply the use limits, and answer only for the
 * signed-in user's own accounts.
 */
@RestController
@RequestMapping("/api/xamai")
public class XamAiController {

    private static final Logger log = LoggerFactory.getLogger(XamAiController.class);

    private final XamAiService xamAiService;
    private XamAiConversationService conversations;
    private XamAiLimiter limiter;
    private ExecutorService chatExecutor;
    private ObjectMapper mapper = new ObjectMapper();

    public XamAiController(XamAiService xamAiService) {
        this.xamAiService = xamAiService;
    }

    @Autowired(required = false)
    void setConversations(XamAiConversationService conversations) {
        this.conversations = conversations;
    }

    @Autowired(required = false)
    void setLimiter(XamAiLimiter limiter) {
        this.limiter = limiter;
    }

    @Autowired(required = false)
    void setChatExecutor(@Qualifier("xamaiChatExecutor") ExecutorService chatExecutor) {
        this.chatExecutor = chatExecutor;
    }

    // The parameter must be named objectMapper: two ObjectMapper beans exist (objectMapper, redisObjectMapper)
    // and Spring picks between them by parameter name. Any other name fails startup.
    @Autowired(required = false)
    void setMapper(ObjectMapper objectMapper) {
        this.mapper = objectMapper;
    }

    /**
     * @param accountId      the account selected in the UI (AWS account id or Azure subscription id); optional
     * @param accountIds     all accounts selected in the UI, main one first; optional, wins over accountId
     * @param history        earlier turns, oldest first; optional, untrusted, ignored when conversationId is a saved chat
     * @param context        the page the user is on, e.g. "Cost"; optional
     * @param conversationId a saved chat of this user to continue; optional
     * @param timeZone       the browser's IANA time zone, e.g. "Asia/Kolkata"; optional
     */
    public record ChatRequest(String message, String accountId, List<String> accountIds,
                              List<XamAiService.Turn> history, String context, String conversationId, String timeZone) {
        public ChatRequest(String message, String accountId, List<XamAiService.Turn> history, String context) {
            this(message, accountId, null, history, context, null, null);
        }

        List<String> selected() {
            List<String> out = new ArrayList<>();
            if (accountIds != null) out.addAll(accountIds);
            if (out.isEmpty() && accountId != null) out.add(accountId);
            return out;
        }
    }

    public record Feedback(String rating, String note) {}

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody ChatRequest request, @AuthenticationPrincipal ClientUserDetails user) {
        if (user == null || user.getClientId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not signed in"));
        }
        XamAiLimiter.Permit permit;
        try {
            permit = acquire(user);
        } catch (XamAiLimiter.LimitException e) {
            return limited(e);
        }
        try {
            return ResponseEntity.ok(answer(request, user, XamAiService.Progress.NONE, () -> false));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "XamAI is not configured on this environment."));
        } catch (ModelProviderException e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", "The AI service is unavailable. Try again shortly."));
        } finally {
            permit.close();
        }
    }

    @PostMapping("/chat/stream")
    public ResponseEntity<?> stream(@RequestBody ChatRequest request, @AuthenticationPrincipal ClientUserDetails user) {
        if (user == null || user.getClientId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", "Not signed in"));
        }
        if (request == null || request.message() == null || request.message().isBlank()) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(Map.of("error", "message is required"));
        }
        XamAiLimiter.Permit permit;
        try {
            permit = acquire(user);
        } catch (XamAiLimiter.LimitException e) {
            return limited(e);
        }
        SseEmitter emitter = new SseEmitter(xamAiService.deadlineMs() + 30_000L);
        AtomicBoolean gone = new AtomicBoolean();
        emitter.onCompletion(() -> gone.set(true));
        emitter.onTimeout(() -> gone.set(true));
        emitter.onError(e -> gone.set(true));

        Runnable work = () -> {
            try {
                Map<String, Object> body = answer(request, user, (step, done) -> {
                    Map<String, Object> ev = new LinkedHashMap<>();
                    ev.put("tool", step.tool());
                    ev.put("label", step.label());
                    ev.put("link", step.link());
                    ev.put("status", !done ? "running" : step.withheld() ? "withheld" : "done");
                    send(emitter, gone, "step", ev);
                }, gone::get);
                send(emitter, gone, "answer", body);
                emitter.complete();
            } catch (IllegalArgumentException e) {
                fail(emitter, gone, e.getMessage());
            } catch (IllegalStateException e) {
                fail(emitter, gone, "XamAI is not configured on this environment.");
            } catch (ModelProviderException e) {
                fail(emitter, gone, "The AI service is unavailable. Try again shortly.");
            } catch (RuntimeException e) {
                log.warn("XamAI stream failed: {}", e.toString());
                fail(emitter, gone, "XamAI could not finish this answer. Try again.");
            } finally {
                permit.close();
            }
        };
        try {
            if (chatExecutor == null) {
                work.run();
            } else {
                chatExecutor.execute(work);
            }
        } catch (RejectedExecutionException e) {
            permit.close();
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.RETRY_AFTER, "15")
                    .body(Map.of("error", "XamAI is busy right now. Try again in a few seconds.", "retryAfterSeconds", 15));
        }
        // nginx must pass each event on at once instead of buffering the response.
        return ResponseEntity.ok().header("X-Accel-Buffering", "no").header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .contentType(MediaType.TEXT_EVENT_STREAM).body(emitter);
    }

    @GetMapping("/conversations")
    public ResponseEntity<?> recent(@AuthenticationPrincipal ClientUserDetails user) {
        if (conversations == null) return ResponseEntity.ok(List.of());
        return ResponseEntity.ok(conversations.recent(user));
    }

    @GetMapping("/conversations/{id}")
    public ResponseEntity<?> open(@PathVariable String id, @AuthenticationPrincipal ClientUserDetails user) {
        if (conversations == null) return ResponseEntity.notFound().build();
        return conversations.open(user, id).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/conversations/{id}")
    public ResponseEntity<?> delete(@PathVariable String id, @AuthenticationPrincipal ClientUserDetails user) {
        if (conversations == null || !conversations.delete(user, id)) return ResponseEntity.notFound().build();
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/turns/{id}/feedback")
    public ResponseEntity<?> feedback(@PathVariable Long id, @RequestBody Feedback body,
                                      @AuthenticationPrincipal ClientUserDetails user) {
        if (conversations == null) return ResponseEntity.notFound().build();
        try {
            return conversations.feedback(user, id, body == null ? null : body.rating(), body == null ? null : body.note())
                    ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** Runs one answer, saves it to the user's chat and returns the answer with the chat and turn ids. */
    private Map<String, Object> answer(ChatRequest request, ClientUserDetails user, XamAiService.Progress progress,
                                       java.util.function.BooleanSupplier cancelled) {
        List<XamAiService.Turn> history = request.history();
        String conversationId = request.conversationId();
        if (conversations != null && conversationId != null) {
            // A saved chat's own turns replace whatever the browser sent, so earlier answers cannot be made up.
            var saved = conversations.history(user, conversationId);
            if (saved.isPresent()) {
                history = saved.get();
            } else {
                conversationId = null;
            }
        }
        List<String> selected = request.selected();
        XamAiService.AgentAnswer a = xamAiService.chat(user, withPageContext(request.message(), request.context()),
                new XamAiService.Ask(selected, history, request.timeZone(), progress, cancelled));
        if (limiter != null) {
            limiter.recordTokens(user, (long) a.trace().inputTokens() + a.trace().outputTokens());
        }
        Map<String, Object> body = mapper.convertValue(a, LinkedHashMap.class);
        if (conversations != null && !a.cancelled()) {
            try {
                XamAiConversationService.Saved s = conversations.save(user, conversationId, request.message().trim(),
                        request.context(), selected, a);
                if (s != null) {
                    body.put("conversationId", s.conversationId());
                    body.put("turnId", s.turnId());
                }
            } catch (RuntimeException e) {
                // Saving must never cost the user their answer.
                log.warn("XamAI could not save a chat turn: {}", e.toString());
            }
        }
        return body;
    }

    private XamAiLimiter.Permit acquire(ClientUserDetails user) {
        return limiter == null ? () -> {} : limiter.acquire(user);
    }

    private static ResponseEntity<?> limited(XamAiLimiter.LimitException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfterSeconds()))
                .body(Map.of("error", e.getMessage(), "retryAfterSeconds", e.retryAfterSeconds()));
    }

    private void send(SseEmitter emitter, AtomicBoolean gone, String name, Object data) {
        if (gone.get()) return;
        try {
            emitter.send(SseEmitter.event().name(name).data(mapper.writeValueAsString(data), MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            // The browser closed the stream (Stop, New chat, closed tab): stop the answer at its next step.
            gone.set(true);
        }
    }

    private void fail(SseEmitter emitter, AtomicBoolean gone, String message) {
        send(emitter, gone, "error", Map.of("error", message == null ? "XamAI could not answer." : message));
        try {
            emitter.complete();
        } catch (RuntimeException ignored) {
            // already closed
        }
    }

    static final int MAX_CONTEXT_CHARS = XamAiService.MAX_CONTEXT_CHARS;

    /** See {@link XamAiService#withPageContext}. */
    static String withPageContext(String message, String context) {
        return XamAiService.withPageContext(message, context);
    }
}
