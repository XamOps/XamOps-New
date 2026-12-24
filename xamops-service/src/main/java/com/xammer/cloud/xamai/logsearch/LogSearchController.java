package com.xammer.cloud.xamai.logsearch;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** XamPulse Logs: plain English to a log query, written by XamAI. It returns the query; it does not search. */
@RestController("xamaiLogSearchController")
@RequestMapping("/api/xamai/logs")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class LogSearchController {

    private final LogQueryTranslator translator;

    public LogSearchController(LogQueryTranslator translator) {
        this.translator = translator;
    }

    /** @param accountIds XamPulse (cloud_account) ids shown on the Logs page */
    public record TranslateRequest(String text, List<Long> accountIds) {}

    @PostMapping("/translate")
    public ResponseEntity<?> translate(@AuthenticationPrincipal ClientUserDetails user, @RequestBody TranslateRequest req) {
        if (user == null || user.getClientId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not signed in"));
        }
        if (req == null || req.accountIds() == null || req.accountIds().isEmpty() || req.accountIds().size() > 20) {
            return ResponseEntity.badRequest().body(Map.of("error", "Choose an account."));
        }
        try {
            LogQueryTranslator.Translation t = translator.translate(user, req.accountIds(), req.text());
            return ResponseEntity.ok(Map.of("query", t.query(), "minutes", t.minutes(), "explanation", t.explanation()));
        } catch (LogQueryTranslator.TranslationRefused e) {
            return ResponseEntity.unprocessableEntity().body(Map.of("error", e.getMessage()));
        } catch (XamPulseException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Account not found"));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "XamAI is not configured on this environment."));
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", "XamAI is unavailable. Try again shortly."));
        }
    }
}
