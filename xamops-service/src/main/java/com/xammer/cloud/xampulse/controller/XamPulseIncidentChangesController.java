package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.dto.XpIncidentChanges;
import com.xammer.cloud.xampulse.dto.XpRankedChange;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.change.ChangeRankingService;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * "Changes before this incident" for the incident page. The incident is read through {@link IncidentService#get}, so
 * one outside the user's accounts is a 404, and the changes are always those of the incident's own account.
 */
@RestController("xpIncidentChangesController")
@RequestMapping("/api/xamops/xampulse/alerts/incidents")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseIncidentChangesController {

    static final int LIMIT = 5;

    private final IncidentService incidents;
    private final ChangeRankingService ranking;

    public XamPulseIncidentChangesController(IncidentService incidents, ChangeRankingService ranking) {
        this.incidents = incidents;
        this.ranking = ranking;
    }

    @GetMapping("/{id}/changes")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpIncidentChanges changes(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id) {
        XpIncident incident = incidents.get(user, id);
        List<String> hosts = incident.instanceIds() == null ? List.of() : incident.instanceIds();
        ChangeRankingService.IncidentChanges ranked = ranking.rankForAccount(incident.accountId(), hosts,
                incident.openedAt(), Instant.now(), incident.id(), LIMIT);
        return new XpIncidentChanges(incident.id(), incident.accountId(), ranked.firstAlertAt(), ranked.from(), ranked.to(),
                ranked.considered(), ranked.changes().stream().map(XamPulseIncidentChangesController::dto).toList(),
                ranked.notes());
    }

    private static XpRankedChange dto(RankedChange r) {
        ChangeEvent c = r.change();
        return new XpRankedChange(c.changeId(), c.ts(), c.source(), c.category(), c.status(), c.title(), c.service(),
                c.environment(), c.version(), c.commitSha(), c.repo(), c.actor(), c.region(), c.url(), r.minutesBefore(),
                r.afterIncidentStarted(), r.overlapping(), r.scope(), Math.round(r.score() * 100) / 100.0, r.reason());
    }
}
