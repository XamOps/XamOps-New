package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpInfrastructure;
import com.xammer.cloud.xampulse.service.query.InfrastructureService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Infrastructure Visibility and Monitoring Coverage: every resource in the selected accounts with how XamPulse knows
 * it (monitored, discovered, stale, offline...), coverage per category, and the relationships the evidence supports.
 * Reads the stored AWS inventory, the agent registry and recent telemetry; makes no AWS call.
 */
@RestController("xpInfrastructureController")
@RequestMapping("/api/xamops/xampulse")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseInfrastructureController {

    private final InfrastructureService infrastructure;

    public XamPulseInfrastructureController(InfrastructureService infrastructure) {
        this.infrastructure = infrastructure;
    }

    @GetMapping("/infrastructure")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpInfrastructure infrastructure(@AuthenticationPrincipal ClientUserDetails user, @RequestParam List<Long> accountIds) {
        return infrastructure.infrastructure(user, accountIds);
    }
}
