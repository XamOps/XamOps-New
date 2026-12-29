package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpChangeToken;
import com.xammer.cloud.xampulse.dto.XpChangeTokenInput;
import com.xammer.cloud.xampulse.service.change.ChangeIngestTokenService;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Change ingest tokens for the Setup page (admin only: a token lets a pipeline write the account's change history).
 * A new token's raw value is in the create response only; lists show its name and prefix.
 */
@RestController("xpChangeTokensController")
@RequestMapping("/api/xamops/xampulse/change-tokens")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseChangeTokensController {

    private final ChangeIngestTokenService tokens;
    private final AuditService audit;

    public XamPulseChangeTokensController(ChangeIngestTokenService tokens, AuditService audit) {
        this.tokens = tokens;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize(XamPulseRoles.ADMIN)
    public List<XpChangeToken> list(@AuthenticationPrincipal ClientUserDetails user, @RequestParam Long accountId) {
        return tokens.list(user, accountId);
    }

    @PostMapping
    @PreAuthorize(XamPulseRoles.ADMIN)
    public ResponseEntity<XpChangeToken> create(@AuthenticationPrincipal ClientUserDetails user, @Valid @RequestBody XpChangeTokenInput body,
                                                HttpServletRequest http) {
        XpChangeToken created = tokens.create(user, body.accountId(), body.name());
        audit.record(user, created.accountId(), "changes.token.create", "change-token:" + created.id(), XamPulseControllerSupport.ip(http));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(created);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(XamPulseRoles.ADMIN)
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id, HttpServletRequest http) {
        Long accountId = tokens.revoke(user, id);
        audit.record(user, accountId, "changes.token.revoke", "change-token:" + id, XamPulseControllerSupport.ip(http));
        return ResponseEntity.noContent().build();
    }
}
