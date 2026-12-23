package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpApm;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.query.ApmQueryService;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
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
import java.util.Locale;

/** APM: services, the map between them, one service's page, trace lists and whole traces. */
@RestController("xpApmController")
@RequestMapping("/api/xamops/xampulse/apm")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseApmController {

    private static final String INSTANCE_ID = "^[A-Za-z0-9._\\-]{1,64}$";
    /** The most hosts one view can be narrowed to; a view of more is a view of every host. */
    static final int MAX_HOSTS = 100;

    private final ApmQueryService apm;

    public XamPulseApmController(ApmQueryService apm) {
        this.apm = apm;
    }

    @GetMapping("/services")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpApm.Overview services(@AuthenticationPrincipal ClientUserDetails user, @RequestParam List<Long> accountIds,
                                   @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                   @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                   @RequestParam(required = false) List<String> instanceIds) {
        return apm.overview(user, accountIds, from, to, hosts(null, instanceIds));
    }

    /** The hosts that sent spans in the range, busiest first: what the page's host filter offers. */
    @GetMapping("/hosts")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public List<XpApm.TracedHost> hosts(@AuthenticationPrincipal ClientUserDetails user, @RequestParam List<Long> accountIds,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return apm.tracedHosts(user, accountIds, from, to);
    }

    @GetMapping("/services/{service}")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpApm.ServiceDetail service(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String service, @RequestParam Long accountId,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                       @RequestParam(required = false) String instanceId,
                                       @RequestParam(required = false) List<String> instanceIds) {
        return apm.service(user, accountId, name(service, "service"), from, to, hosts(instanceId, instanceIds));
    }

    /** What changed where the service runs, in the range: the markers on its charts. */
    @GetMapping("/services/{service}/changes")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public List<com.xammer.cloud.xampulse.dto.XpChange> serviceChanges(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String service,
                                                                     @RequestParam Long accountId,
                                                                     @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                                                     @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                                                     @RequestParam(required = false) String instanceId,
                                                                     @RequestParam(required = false) List<String> instanceIds) {
        return apm.serviceChanges(user, accountId, name(service, "service"), from, to, hosts(instanceId, instanceIds));
    }

    /**
     * One endpoint or job of a service, or one of its calls out: its numbers and series, its failures grouped, where it
     * ran and examples. A call out (kind CLIENT or PRODUCER) is also named by its dbSystem and peer as recorded (either
     * may be absent), and says what it sent and which endpoints made it.
     */
    @GetMapping("/services/{service}/operation")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpApm.OperationDetail operation(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String service, @RequestParam Long accountId,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                           @RequestParam String kind, @RequestParam String name, @RequestParam(defaultValue = "0") int held,
                                           @RequestParam(required = false) String dbSystem, @RequestParam(required = false) String peer,
                                           @RequestParam(required = false) String instanceId,
                                           @RequestParam(required = false) List<String> instanceIds) {
        return apm.operation(user, accountId, name(service, "service"),
                new TenantScopedQueryBuilder.OperationKey(kind == null ? null : kind.toUpperCase(Locale.ROOT), name(name, "operation"), held, dbSystem, peer),
                from, to, hosts(instanceId, instanceIds));
    }

    @GetMapping("/peer-calls")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpApm.PeerCalls peerCalls(@AuthenticationPrincipal ClientUserDetails user, @RequestParam Long accountId,
                                     @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                     @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                     @RequestParam List<String> peer, @RequestParam(required = false) String caller,
                                     @RequestParam(required = false) List<String> instanceIds) {
        if (peer == null || peer.isEmpty() || peer.size() > 50) {
            throw XamPulseException.invalid("Name between 1 and 50 addresses.");
        }
        return apm.peerCalls(user, accountId, from, to, peer.stream().map(p -> name(p, "address")).toList(),
                caller == null ? null : name(caller, "caller"), hosts(null, instanceIds));
    }

    /** What was asked of one AWS service (as the map groups AWS APIs), endpoint by endpoint, by one caller or all. */
    @GetMapping("/aws-calls")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpApm.PeerCalls awsCalls(@AuthenticationPrincipal ClientUserDetails user, @RequestParam Long accountId,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                    @RequestParam String service, @RequestParam(required = false) String caller,
                                    @RequestParam(required = false) List<String> instanceIds) {
        if (!service.matches("^[A-Za-z0-9 ._-]{1,64}$")) {
            throw XamPulseException.invalid("Invalid AWS service.");
        }
        return apm.awsCalls(user, accountId, from, to, service, caller == null ? null : name(caller, "caller"), hosts(null, instanceIds));
    }

    @GetMapping("/service-calls")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpApm.ServiceCalls serviceCalls(@AuthenticationPrincipal ClientUserDetails user, @RequestParam Long accountId,
                                           @RequestParam String caller, @RequestParam String callee,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                           @RequestParam(required = false) List<String> instanceIds) {
        return apm.serviceCalls(user, accountId, name(caller, "caller"), name(callee, "callee"), from, to, hosts(null, instanceIds));
    }

    @GetMapping("/traces")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public List<XpApm.TraceRow> traces(@AuthenticationPrincipal ClientUserDetails user, @RequestParam Long accountId,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                       @RequestParam(required = false) String service, @RequestParam(required = false) String operation,
                                       @RequestParam(defaultValue = "false") boolean errors, @RequestParam(required = false) Long minMs,
                                       @RequestParam(required = false) String instanceId, @RequestParam(required = false) List<String> instanceIds,
                                       @RequestParam(defaultValue = "SLOWEST") String sort, @RequestParam(defaultValue = "50") int limit) {
        TenantScopedQueryBuilder.TraceSort s;
        try {
            s = TenantScopedQueryBuilder.TraceSort.valueOf(sort.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw XamPulseException.invalid("Sort traces by SLOWEST or RECENT.");
        }
        if (minMs != null && (minMs < 0 || minMs > 86_400_000L)) {
            throw XamPulseException.invalid("minMs must be between 0 and 86400000.");
        }
        // The hosts narrow the scope, as on every other read; the filter's own one host is left for other callers.
        return apm.traces(user, accountId, from, to, new TenantScopedQueryBuilder.TraceFilter(
                service == null ? null : name(service, "service"), operation == null ? null : name(operation, "operation"),
                errors, minMs, null), s, limit, hosts(instanceId, instanceIds));
    }

    @GetMapping("/traces/{traceId}")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public XpApm.Trace trace(@AuthenticationPrincipal ClientUserDetails user, @PathVariable String traceId, @RequestParam Long accountId,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        String id = traceId == null ? "" : traceId.toLowerCase(Locale.ROOT);
        if (!TenantScopedQueryBuilder.isTraceId(id)) {
            throw XamPulseException.notFound();
        }
        return apm.trace(user, accountId, id, at);
    }

    private static String name(String v, String what) {
        if (v == null || v.isBlank() || v.length() > 256 || v.chars().anyMatch(Character::isISOControl)) {
            throw XamPulseException.invalid("Invalid " + what + ".");
        }
        return v;
    }

    /**
     * The hosts a read is narrowed to, from the one-host parameter older links send and the list the page sends: each
     * checked, in order, once. Empty means every host.
     */
    static List<String> hosts(String instanceId, List<String> instanceIds) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (instanceId != null && !instanceId.isBlank()) {
            out.add(instance(instanceId));
        }
        if (instanceIds != null) {
            for (String v : instanceIds) {
                if (v != null && !v.isBlank()) {
                    out.add(instance(v.trim()));
                }
            }
        }
        if (out.size() > MAX_HOSTS) {
            throw XamPulseException.invalid("Pick at most " + MAX_HOSTS + " hosts.");
        }
        return List.copyOf(out);
    }

    private static String instance(String v) {
        if (!v.matches(INSTANCE_ID)) {
            throw XamPulseException.invalid("Invalid instance.");
        }
        return v;
    }
}
