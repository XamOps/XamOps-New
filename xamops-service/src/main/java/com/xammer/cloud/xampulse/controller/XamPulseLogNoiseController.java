package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpLogNoise;
import com.xammer.cloud.xampulse.service.query.LogNoiseService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Loops and noise in the logs (the Logs page's Noise view). */
@RestController("xpLogNoiseController")
@RequestMapping("/api/xamops/xampulse/logs")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseLogNoiseController {

    private final LogNoiseService noise;

    public XamPulseLogNoiseController(LogNoiseService noise) {
        this.noise = noise;
    }

    @PostMapping("/noise")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpLogNoise noise(@AuthenticationPrincipal ClientUserDetails user, @Valid @RequestBody XpLogNoise.Request req) {
        return noise.noise(user, req);
    }
}
