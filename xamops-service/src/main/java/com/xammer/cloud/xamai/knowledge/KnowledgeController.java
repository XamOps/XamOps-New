package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.security.ClientUserDetails;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.function.Supplier;

/**
 * The knowledge base API: XamAI's drafted causes and fixes of resolved incidents and closed tickets, their review, and
 * "seen before" matches. Access rules live in {@link KnowledgeService}. Errors are {@code {"error": "..."}}.
 */
@RestController("xamaiKnowledgeController")
@RequestMapping("/api/xamai/knowledge")
public class KnowledgeController {

    private final KnowledgeService service;

    public KnowledgeController(KnowledgeService service) {
        this.service = service;
    }

    /** Body of a reject. */
    public record RejectRequest(String note) {}

    @GetMapping("/entries")
    public ResponseEntity<?> list(@AuthenticationPrincipal ClientUserDetails user,
                                  @RequestParam(required = false) String status,
                                  @RequestParam(required = false) String type,
                                  @RequestParam(defaultValue = "0") int page) {
        return respond(user, () -> service.list(user, status, type, page));
    }

    @GetMapping("/entries/{id}")
    public ResponseEntity<?> get(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id) {
        return respond(user, () -> service.get(user, id));
    }

    @PutMapping("/entries/{id}")
    public ResponseEntity<?> edit(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id,
                                  @RequestBody(required = false) KnowledgeService.EditRequest body) {
        if (body == null) {
            return error(HttpStatus.BAD_REQUEST, "A title, cause or fix is required.");
        }
        return respond(user, () -> service.edit(user, id, body));
    }

    @PostMapping("/entries/{id}/approve")
    public ResponseEntity<?> approve(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id,
                                     @RequestBody(required = false) KnowledgeService.EditRequest body) {
        return respond(user, () -> service.approve(user, id, body));
    }

    @PostMapping("/entries/{id}/reject")
    public ResponseEntity<?> reject(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id,
                                    @RequestBody(required = false) RejectRequest body) {
        return respond(user, () -> service.reject(user, id, body == null ? null : body.note()));
    }

    @GetMapping("/incidents/{incidentId}")
    public ResponseEntity<?> incident(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long incidentId) {
        return respond(user, () -> service.forIncident(user, incidentId));
    }

    @GetMapping("/tickets/{ticketId}")
    public ResponseEntity<?> ticket(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long ticketId) {
        return respond(user, () -> service.forTicket(user, ticketId, isBillopsAdmin(user)));
    }

    // ─── Helpers ──────────────────────────────────────────────────

    private ResponseEntity<?> respond(ClientUserDetails user, Supplier<Object> call) {
        if (user == null || user.getClientId() == null) {
            return error(HttpStatus.UNAUTHORIZED, "Not signed in");
        }
        try {
            return ResponseEntity.ok(call.get());
        } catch (KnowledgeException e) {
            return error(HttpStatus.valueOf(e.status()), e.getMessage());
        }
    }

    /** The same rule TicketController uses for a ticket's viewer. */
    private static boolean isBillopsAdmin(ClientUserDetails user) {
        if (user == null || user.getAuthorities() == null) return false;
        for (GrantedAuthority a : user.getAuthorities()) {
            if ("ROLE_BILLOPS_ADMIN".equals(a.getAuthority())) return true;
        }
        return false;
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
