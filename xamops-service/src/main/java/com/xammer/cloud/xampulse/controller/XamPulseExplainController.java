package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpExplain;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.insight.ExplainService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Locale;

/** Explain this spike (Host 360 CPU and memory charts). */
@RestController("xpExplainController")
@RequestMapping("/api/xamops/xampulse/hosts/{instanceId}")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseExplainController {

    private static final String INSTANCE_ID = "^[A-Za-z0-9._\\-]{1,64}$";

    private final ExplainService explain;

    public XamPulseExplainController(ExplainService explain) {
        this.explain = explain;
    }

    @GetMapping("/explain")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpExplain explain(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId, @RequestParam Long accountId,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                             @RequestParam(defaultValue = "CPU") String signal,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        if (instanceId == null || !instanceId.matches(INSTANCE_ID)) {
            throw XamPulseException.notFound();
        }
        ExplainService.Signal s;
        try {
            s = ExplainService.Signal.valueOf(signal.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw XamPulseException.invalid("Explain works on CPU or MEMORY.");
        }
        return explain.explain(user, accountId, instanceId, from, to, s, at);
    }
}
