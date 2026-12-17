package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpConnections;
import com.xammer.cloud.xampulse.dto.XpContainerInside;
import com.xammer.cloud.xampulse.dto.XpHostDiskPerf;
import com.xammer.cloud.xampulse.dto.XpHostNetHealth;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.query.ContainerDepthService;
import com.xammer.cloud.xampulse.service.query.ContainerDetailService;
import com.xammer.cloud.xampulse.service.query.HostDepthService;
import com.xammer.cloud.xampulse.service.query.InfrastructureService;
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

/**
 * The deeper sections of the host and container pages, each its own read so one that fails never blanks the page: a
 * host's disk latency and saturation, its network health, and what it talks to; a container's processes, where its
 * memory goes, what it keeps on disk, the requests it served and what it talks to. All read data the agent already
 * sends; nothing calls AWS.
 */
@RestController("xpDepthController")
@RequestMapping("/api/xamops/xampulse")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseDepthController {

    private static final String INSTANCE_ID = "^[A-Za-z0-9._\\-]{1,64}$";

    private final HostDepthService hosts;
    private final ContainerDepthService containers;
    private final InfrastructureService infrastructure;

    public XamPulseDepthController(HostDepthService hosts, ContainerDepthService containers, InfrastructureService infrastructure) {
        this.hosts = hosts;
        this.containers = containers;
        this.infrastructure = infrastructure;
    }

    private static void requireHost(String instanceId) {
        if (!instanceId.matches(INSTANCE_ID)) {
            throw XamPulseException.notFound();
        }
    }

    private static void requireContainer(String instanceId, String name) {
        requireHost(instanceId);
        if (!ContainerDetailService.NAME.matcher(name).matches()) {
            throw XamPulseException.notFound();
        }
    }

    /** How fast each whole disk answered (time per read and write), how many operations, how busy, how deep its queue. */
    @GetMapping("/hosts/{instanceId}/disk-performance")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpHostDiskPerf diskPerformance(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                          @RequestParam Long accountId,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        requireHost(instanceId);
        return hosts.diskPerf(user, accountId, instanceId, from, to);
    }

    /** TCP retransmissions, listen-queue drops, interface errors and drops, and the connection-tracking table. */
    @GetMapping("/hosts/{instanceId}/network-health")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpHostNetHealth networkHealth(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                         @RequestParam Long accountId,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        requireHost(instanceId);
        return hosts.netHealth(user, accountId, instanceId, from, to);
    }

    /** What the host talks to and what calls it (connections agents saw in the last 72 hours). */
    @GetMapping("/hosts/{instanceId}/connections")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpConnections hostConnections(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                         @RequestParam Long accountId) {
        requireHost(instanceId);
        return infrastructure.connections(user, accountId, instanceId, null);
    }

    /** What the container talks to and what calls it (connections agents saw in the last 72 hours). */
    @GetMapping("/containers/{instanceId}/{name}/connections")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpConnections containerConnections(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                              @PathVariable String name, @RequestParam Long accountId) {
        requireContainer(instanceId, name);
        return infrastructure.connections(user, accountId, instanceId, name);
    }

    /** The processes running in the container at the end of the range. */
    @GetMapping("/containers/{instanceId}/{name}/processes")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpContainerInside.Processes containerProcesses(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                                          @PathVariable String name, @RequestParam Long accountId,
                                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        requireContainer(instanceId, name);
        return containers.processes(user, accountId, instanceId, name, from, to);
    }

    /** Where the container's memory goes: its own memory, the rest of its usage, file cache, swap and Java heap. */
    @GetMapping("/containers/{instanceId}/{name}/memory")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpContainerInside.Memory containerMemory(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                                    @PathVariable String name, @RequestParam Long accountId,
                                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        requireContainer(instanceId, name);
        return containers.memory(user, accountId, instanceId, name, from, to);
    }

    /** What the container keeps on the host's disk: its writable layer and its log folder, and how they grew. */
    @GetMapping("/containers/{instanceId}/{name}/disk")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpContainerInside.Disk containerDisk(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                                @PathVariable String name, @RequestParam Long accountId,
                                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        requireContainer(instanceId, name);
        return containers.disk(user, accountId, instanceId, name, from, to);
    }

    /** The requests and jobs that started in the container: rate, errors, latency, by service and operation. */
    @GetMapping("/containers/{instanceId}/{name}/requests")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpContainerInside.Requests containerRequests(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String instanceId,
                                                        @PathVariable String name, @RequestParam Long accountId,
                                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        requireContainer(instanceId, name);
        return containers.requests(user, accountId, instanceId, name, from, to);
    }
}
