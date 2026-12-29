package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpHostSecurity;
import com.xammer.cloud.xampulse.dto.XpHostSecurityAllowList;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.HostSecuritySignals;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import com.xammer.cloud.xampulse.service.security.HostSecurityAllowListService;
import com.xammer.cloud.xampulse.service.security.HostSecurityCoverage;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * The built-in host security rules of one account for the Setup page: which rules run, the observe period, the
 * allow-lists and which hosts the rules can judge. While {@code xampulse.security.host-rules.enabled} is off, GET is
 * {@code {enabled:false}} and nothing is read, and PUT is 404.
 */
@RestController("xpHostSecurityController")
@RequestMapping("/api/xamops/xampulse/accounts/{accountId}/host-security")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseHostSecurityController {

    /** The rules in {@link HostSecuritySignals#RULE_KEYS} order, with the severity each finding is raised at. */
    static final List<XpHostSecurity.Rule> RULES = List.of(
            new XpHostSecurity.Rule(HostSecuritySignals.SSH_BRUTE_FORCE, "SSH brute force from one address", "HIGH"),
            new XpHostSecurity.Rule(HostSecuritySignals.SSH_BRUTE_FORCE_DISTRIBUTED, "SSH brute force from many addresses", "HIGH"),
            new XpHostSecurity.Rule(HostSecuritySignals.SSH_LOGIN_AFTER_FAILURES, "SSH login after repeated failures", "CRITICAL"),
            new XpHostSecurity.Rule(HostSecuritySignals.SSH_ROOT_LOGIN, "SSH login as root", "HIGH"),
            new XpHostSecurity.Rule(HostSecuritySignals.SSH_PASSWORD_LOGIN_INTERNET, "SSH password login from the internet", "MEDIUM"),
            new XpHostSecurity.Rule(HostSecuritySignals.LOCAL_USER_CREATED, "New local user created", "HIGH"),
            new XpHostSecurity.Rule(HostSecuritySignals.ADMIN_GROUP_ADDED, "User added to an admin group", "HIGH"),
            new XpHostSecurity.Rule(HostSecuritySignals.CRONTAB_REPLACED, "Crontab replaced", "MEDIUM"));

    private final XamPulseAccessGuard guard;
    private final HostSecurityAllowListService allowList;
    private final HostSecurityCoverage coverage;
    private final AuditService audit;

    private boolean rulesEnabled;
    private boolean notificationsEnabled;

    public XamPulseHostSecurityController(XamPulseAccessGuard guard, HostSecurityAllowListService allowList, HostSecurityCoverage coverage,
                                          AuditService audit) {
        this.guard = guard;
        this.allowList = allowList;
        this.coverage = coverage;
        this.audit = audit;
    }

    @Value("${xampulse.security.host-rules.enabled:false}")
    void setRulesEnabled(boolean rulesEnabled) {
        this.rulesEnabled = rulesEnabled;
    }

    @Value("${xampulse.security.host-rules.notifications.enabled:false}")
    void setNotificationsEnabled(boolean notificationsEnabled) {
        this.notificationsEnabled = notificationsEnabled;
    }

    @GetMapping
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpHostSecurity get(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long accountId) {
        guard.require(user, accountId);
        if (!rulesEnabled) {
            return XpHostSecurity.disabled();
        }
        return new XpHostSecurity(true, notificationsEnabled, RULES, allowList.list(accountId), coverage.coverageFor(accountId));
    }

    @PutMapping("/allowlist")
    @PreAuthorize(XamPulseRoles.ADMIN)
    public XpHostSecurityAllowList putAllowList(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long accountId,
                                                @RequestBody XpHostSecurityAllowList body, HttpServletRequest http) {
        guard.require(user, accountId);
        if (!rulesEnabled) {
            throw XamPulseException.notFound();
        }
        XpHostSecurityAllowList saved = allowList.replace(accountId, body, user == null ? null : user.getUsername());
        audit.record(user, accountId, "host-security.allowlist.replace", "account:" + accountId, XamPulseControllerSupport.ip(http));
        return saved;
    }
}
