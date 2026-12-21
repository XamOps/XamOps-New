package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpAzurePlanRequest;
import com.xammer.cloud.xampulse.dto.XpAzureSetup;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import com.xammer.cloud.xampulse.service.setup.AzureSetupService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Setup for Azure connections: the subscription's VMs, the plan, and the install commands. Exists only while
 * {@code xampulse.azure.enabled} is on. Any account that is not the caller's, or not an Azure connection, is the same
 * 404.
 */
@RestController("xpAzureSetupController")
@RequestMapping("/api/xamops/xampulse/accounts/{accountId}/azure")
@ConditionalOnProperty(name = {"xampulse.enabled", "xampulse.azure.enabled"}, havingValue = "true")
public class XamPulseAzureSetupController {

    private final XamPulseAccessGuard guard;
    private final AzureSetupService setup;

    public XamPulseAzureSetupController(XamPulseAccessGuard guard, AzureSetupService setup) {
        this.guard = guard;
        this.setup = setup;
    }

    private CloudAccount azure(ClientUserDetails user, Long accountId) {
        CloudAccount a = guard.require(user, accountId);
        if (!XpClouds.isAzure(a)) {
            throw XamPulseException.notFound();
        }
        return a;
    }

    @GetMapping("/setup")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpAzureSetup setup(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long accountId) {
        return setup.setup(azure(user, accountId));
    }

    @PutMapping("/plan")
    @PreAuthorize(XamPulseRoles.ADMIN)
    public XpAzureSetup plan(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long accountId,
                             @RequestBody XpAzurePlanRequest body, HttpServletRequest request) {
        return setup.plan(azure(user, accountId), body, user, XamPulseControllerSupport.ip(request));
    }
}
