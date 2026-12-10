package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpChange;
import com.xammer.cloud.xampulse.dto.XpHostDisk;
import com.xammer.cloud.xampulse.dto.XpHostJvms;
import com.xammer.cloud.xampulse.dto.XpHostMemory;
import com.xammer.cloud.xampulse.dto.XpHostRow;
import com.xammer.cloud.xampulse.dto.XpHostSummary;
import com.xammer.cloud.xampulse.dto.XpPage;
import com.xammer.cloud.xampulse.dto.XpProcessRow;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.query.HostQueryService;
import com.xammer.cloud.xampulse.service.query.HostUsageQueryService;
import com.xammer.cloud.xampulse.service.query.JvmQueryService;
import com.xammer.cloud.xampulse.service.query.ProcessQueryService;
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
import java.util.List;

@RestController("xpHostsController")
@RequestMapping("/api/xamops/xampulse")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseHostsController {

    private static final String INSTANCE_ID = "^[A-Za-z0-9._\\-]{1,64}$";

    private final HostQueryService hosts;
    private final ProcessQueryService processes;
    private final ChangeIntelligenceService changes;
    private final JvmQueryService jvms;
    private final HostUsageQueryService usage;

    public XamPulseHostsController(HostQueryService hosts, ProcessQueryService processes, ChangeIntelligenceService changes,
                                   JvmQueryService jvms, HostUsageQueryService usage) {
        this.hosts = hosts;
        this.processes = processes;
        this.changes = changes;
        this.jvms = jvms;
        this.usage = usage;
    }

    @GetMapping("/hosts")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpPage<XpHostRow> hosts(@AuthenticationPrincipal ClientUserDetails user,
                                   @RequestParam List<Long> accountIds,
                                   @RequestParam(required = false) String q,
                                   @RequestParam(required = false) String state,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "50") int size,
                                   @RequestParam(required = false) String sort) {
        return hosts.list(user, accountIds, q, state, page, size, sort);
    }

    /** Disk space across every host of the accounts: sizes, used and unused, hosts per status, fullest and least used. */
    @GetMapping("/hosts/disk-space")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public com.xammer.cloud.xampulse.dto.XpDiskFleet diskSpace(@AuthenticationPrincipal ClientUserDetails user,
                                                              @RequestParam List<Long> accountIds) {
        return hosts.diskSpace(user, accountIds);
    }

    @GetMapping("/hosts/{instanceId}/summary")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpHostSummary summary(@AuthenticationPrincipal ClientUserDetails user,
                                 @PathVariable String instanceId,
                                 @RequestParam Long accountId,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                 @RequestParam(required = false) Long compareOffsetSec) {
        if (!instanceId.matches(INSTANCE_ID)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.notFound();
        }
        // Yesterday, last week or the previous period: a minute to five weeks back (the 1-hour rollup keeps 400 days,
        // but older comparisons are not what Host 360 is for).
        if (compareOffsetSec != null && (compareOffsetSec < 60 || compareOffsetSec > MAX_COMPARE_OFFSET_SEC)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.invalid("Compare with a time between a minute and five weeks earlier.");
        }
        return hosts.summary(user, accountId, instanceId, from, to, compareOffsetSec);
    }

    static final long MAX_COMPARE_OFFSET_SEC = 35L * 86_400L;

    @GetMapping("/hosts/{instanceId}/processes")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public List<XpProcessRow> processes(@AuthenticationPrincipal ClientUserDetails user,
                                        @PathVariable String instanceId,
                                        @RequestParam Long accountId,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        if (!instanceId.matches(INSTANCE_ID)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.notFound();
        }
        return processes.topProcesses(user, accountId, instanceId, at);
    }

    /** The host's Java processes: heap, garbage collection and threads of each JVM, from its own performance counters. */
    @GetMapping("/hosts/{instanceId}/jvm")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpHostJvms jvms(@AuthenticationPrincipal ClientUserDetails user,
                           @PathVariable String instanceId,
                           @RequestParam Long accountId,
                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        if (!instanceId.matches(INSTANCE_ID)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.notFound();
        }
        return jvms.jvms(user, accountId, instanceId, from, to);
    }

    /** Where the host's memory goes: the RAM split, and the containers and programs holding it in RAM and in swap. */
    @GetMapping("/hosts/{instanceId}/memory-breakdown")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpHostMemory memoryBreakdown(@AuthenticationPrincipal ClientUserDetails user,
                                        @PathVariable String instanceId,
                                        @RequestParam Long accountId,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        if (!instanceId.matches(INSTANCE_ID)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.notFound();
        }
        return usage.memory(user, accountId, instanceId, from, to);
    }

    /** What fills the host's disks: the biggest folders and files per filesystem, and Docker's own disk use. */
    @GetMapping("/hosts/{instanceId}/disk-usage")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpHostDisk diskUsage(@AuthenticationPrincipal ClientUserDetails user,
                                @PathVariable String instanceId,
                                @RequestParam Long accountId,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        if (!instanceId.matches(INSTANCE_ID)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.notFound();
        }
        return usage.disk(user, accountId, instanceId, from, to);
    }

    /** Change Intelligence for one host: what changed, newest first, each with what the measurements did after it. */
    @GetMapping("/hosts/{instanceId}/changes")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public List<XpChange> hostChanges(@AuthenticationPrincipal ClientUserDetails user,
                                      @PathVariable String instanceId,
                                      @RequestParam Long accountId,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        if (!instanceId.matches(INSTANCE_ID)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.notFound();
        }
        return changes.changes(user, accountId, instanceId, from, to);
    }

    /** Change Intelligence across an account's hosts (no effects: they are worked out on each host's page). */
    @GetMapping("/changes")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public List<XpChange> fleetChanges(@AuthenticationPrincipal ClientUserDetails user,
                                       @RequestParam Long accountId,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return changes.changes(user, accountId, null, from, to);
    }
}
