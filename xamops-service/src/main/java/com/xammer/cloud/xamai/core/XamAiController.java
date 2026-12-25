package com.xammer.cloud.xamai.core;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xamai.spi.ModelProviderException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/xamai")
public class XamAiController {

    private final XamAiService xamAiService;

    public XamAiController(XamAiService xamAiService) {
        this.xamAiService = xamAiService;
    }

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody ChatRequest request,
                                  @AuthenticationPrincipal ClientUserDetails user) {
        if (user == null || user.getClientId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not signed in"));
        }
        try {
            return ResponseEntity.ok(xamAiService.chat(user, withPageContext(request.message(), request.context()), request.accountId(),
                    request.history() == null ? java.util.List.of() : request.history()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "XamAI is not configured on this environment."));
        } catch (ModelProviderException e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", "The AI service is unavailable. Try again shortly."));
        }
    }

    /**
     * @param accountId the account selected in the UI (AWS account id or Azure subscription id); optional
     * @param history   earlier user/assistant turns, oldest first, for follow-up questions; optional, untrusted
     */
    public record ChatRequest(String message, String accountId, java.util.List<XamAiService.Turn> history,
                              String context) {}

    static final int MAX_CONTEXT_CHARS = 120;

    /**
     * Puts the page the user is on (e.g. "Autospotting > e2e-as-asg-sf") in front of their message. It travels inside
     * the user's own message, so it is screened with it and never gains instruction authority. Control characters are
     * dropped and it is capped, so it cannot carry a hidden second message.
     */
    static String withPageContext(String message, String context) {
        if (message == null || message.isBlank() || context == null) return message;
        String clean = context.replaceAll("[\\p{Cntrl}\\[\\]]", " ").replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return message;
        if (clean.length() > MAX_CONTEXT_CHARS) clean = clean.substring(0, MAX_CONTEXT_CHARS);
        return "[Viewing in XamOps: " + clean + "]\n" + message;
    }
}
