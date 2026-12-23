package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * APM: services, their operations and traces, from the spans apps send through the XamPulse agent on their host.
 * Durations are milliseconds. A latency that could not be measured (no calls) is null, never 0.
 */
public final class XpApm {

    private XpApm() {}

    /**
     * One service in one account: its requests and jobs (entry spans) in the range. system: a host daemon or agent
     * (dockerd, the SSM agent...) that an eBPF tracer such as Beyla traces along with the apps; sdk and language say what
     * traced it (telemetry.sdk.*), when known.
     */
    public record Service(long accountId, String service, long calls, long errors, double errorPct, double perMinute,
                          Double p50Ms, Double p95Ms, Double p99Ms, Double maxMs, int hosts, Instant lastSeen,
                          boolean system, String sdk, String language) {
        public Service(long accountId, String service, long calls, long errors, double errorPct, double perMinute,
                       Double p50Ms, Double p95Ms, Double p99Ms, Double maxMs, int hosts, Instant lastSeen) {
            this(accountId, service, calls, errors, errorPct, perMinute, p50Ms, p95Ms, p99Ms, maxMs, hosts, lastSeen, false, null, null);
        }
    }

    /** One of the endpoints a grouped map node stands for (an AWS API, a remote host), with the calls to it. */
    public record Member(String label, long calls, long errors, Double p95Ms) {}

    /**
     * A node of the service map: a service that sends spans, a database, queue or remote host it calls, or (kind ENTRY)
     * something untraced that sent services their requests. A grouped node (all AWS APIs, the long tail of remote hosts
     * or callers) lists what it stands for in members. note: what the node is when its label alone does not say (a
     * server of the account named from its private address), else null. place, for a remote host: SAME_HOST (loopback),
     * NETWORK (the account's network), INTERNET or AWS; for an entry point: LOAD_BALANCER, NETWORK, INTERNET, QUEUE, JOB
     * (work no request started) or UNRECORDED (the tracer did not record the caller); else null.
     */
    public record MapNode(String id, String label, String kind, Long accountId, String service, Long calls, Long errors, Double p95Ms,
                          boolean system, List<Member> members, String note, String place) {
        public MapNode(String id, String label, String kind, Long accountId, String service, Long calls, Long errors, Double p95Ms,
                       boolean system, List<Member> members, String note) {
            this(id, label, kind, accountId, service, calls, errors, p95Ms, system, members, note, null);
        }

        /** The same node at a place. */
        public MapNode at(String where) {
            return new MapNode(id, label, kind, accountId, service, calls, errors, p95Ms, system, members, note, where);
        }

        public MapNode(String id, String label, String kind, Long accountId, String service, Long calls, Long errors, Double p95Ms,
                       boolean system, List<Member> members) {
            this(id, label, kind, accountId, service, calls, errors, p95Ms, system, members, null);
        }

        public MapNode(String id, String label, String kind, Long accountId, String service, Long calls, Long errors, Double p95Ms) {
            this(id, label, kind, accountId, service, calls, errors, p95Ms, false, List.of(), null);
        }
    }

    /** Calls from one node to another in the range (approximate when sampled). */
    public record MapEdge(String from, String to, long calls, long errors, Double p95Ms, boolean measured) {}

    /**
     * One request a caller made to a remote address: calls, failed (an error status, a refused connection, a timeout),
     * no response seen (the tracer saw the request but could not read the answer, so the outcome is unknown), the HTTP
     * statuses seen, latency, when last, and an example trace (a failed one when there is one). peer: the endpoint,
     * when the calls are listed address by address (an AWS service region by region); errorMessage: the latest
     * failure's message, when the tracer saw one.
     */
    public record PeerCall(String caller, String request, long calls, long failed, long noResponse, List<Integer> statusCodes,
                           Double p50Ms, Double p95Ms, Instant lastSeen, String exampleTraceId, Instant exampleAt, boolean exampleFailed,
                           String peer, String errorMessage) {
        public PeerCall(String caller, String request, long calls, long failed, long noResponse, List<Integer> statusCodes,
                        Double p50Ms, Double p95Ms, Instant lastSeen, String exampleTraceId, Instant exampleAt, boolean exampleFailed) {
            this(caller, request, calls, failed, noResponse, statusCodes, p50Ms, p95Ms, lastSeen, exampleTraceId, exampleAt, exampleFailed, null, null);
        }
    }

    /** What was called on one or more remote addresses, and the API recognised there (when it is a bare IP). */
    public record PeerCalls(List<String> peers, String recognized, List<PeerCall> calls) {}

    /** One endpoint or operation observed on a parent-linked call between two traced services. */
    public record ServiceCall(String request, long calls, long errors, List<Integer> statusCodes,
                              Double p50Ms, Double p95Ms, Instant lastSeen, String exampleTraceId,
                              Instant exampleAt, boolean exampleFailed) {}

    /** The endpoints and operations observed specifically between one caller and one callee. */
    public record ServiceCalls(long accountId, String caller, String callee, List<ServiceCall> calls) {}

    /** Services, the map between them, and what was seen. */
    public record Overview(List<Service> services, List<MapNode> nodes, List<MapEdge> edges, boolean mapSampled, List<String> notes) {}

    /** A host that sent spans in the range: the APM page's host filter lists these. services leaves out system processes. */
    public record TracedHost(long accountId, String instanceId, int services, long calls) {}

    /**
     * An operation of a service: an endpoint or job (entry), a call out (client/producer) or inner work. held: listed,
     * but not part of the service's requests and response times, because it is held open by design (SockJS polling,
     * WebSocket upgrades) or, with fromItself, because the service called itself over loopback (its own health check).
     * folded &gt; 0: not one operation but that many of the least busy, beyond what a page lists one by one; their calls,
     * errors and time are exact and their percentiles are over all of them. address: the peer as the tracer recorded it,
     * when peer shows the name it was looked up as instead ("api.upwind.io (3.213.224.246)"); else null.
     */
    public record Operation(String name, String kind, boolean entry, String dbSystem, String peer, long calls, long errors,
                            double errorPct, double timeMs, double timeSharePct, Double p50Ms, Double p95Ms, Double p99Ms, Double maxMs,
                            boolean held, boolean fromItself, int folded, String address) {
        public Operation(String name, String kind, boolean entry, String dbSystem, String peer, long calls, long errors,
                         double errorPct, double timeMs, double timeSharePct, Double p50Ms, Double p95Ms, Double p99Ms, Double maxMs,
                         boolean held, boolean fromItself, int folded) {
            this(name, kind, entry, dbSystem, peer, calls, errors, errorPct, timeMs, timeSharePct, p50Ms, p95Ms, p99Ms, maxMs, held, fromItself, folded, null);
        }

        public Operation(String name, String kind, boolean entry, String dbSystem, String peer, long calls, long errors,
                         double errorPct, double timeMs, double timeSharePct, Double p50Ms, Double p95Ms, Double p99Ms, Double maxMs,
                         boolean held, boolean fromItself) {
            this(name, kind, entry, dbSystem, peer, calls, errors, errorPct, timeMs, timeSharePct, p50Ms, p95Ms, p99Ms, maxMs, held, fromItself, 0);
        }

        public Operation(String name, String kind, boolean entry, String dbSystem, String peer, long calls, long errors,
                         double errorPct, double timeMs, double timeSharePct, Double p50Ms, Double p95Ms, Double p99Ms, Double maxMs) {
            this(name, kind, entry, dbSystem, peer, calls, errors, errorPct, timeMs, timeSharePct, p50Ms, p95Ms, p99Ms, maxMs, false, false, 0);
        }
    }

    /** A point of a service's requests (per minute), errors (per minute) and latency, at the start of its step. */
    public record Point(long t, double perMinute, double errorsPerMinute, Double p50Ms, Double p95Ms, Double p99Ms) {}

    /** The hosts a service ran on. */
    public record Host(String instanceId, long calls, long errors) {}

    /**
     * The same window an offset earlier, to compare with: "yesterday" (one day) or "last week" (seven days), only when
     * the range is no longer than the offset. The service's summary then (null with no requests) and its endpoints and
     * jobs then.
     */
    public record Comparison(String label, long offsetSec, Instant from, Instant to, Service summary, List<Operation> endpoints) {}

    /** One service's page: summary, series, endpoints, calls out, hosts, slow and failed requests, and what to compare with. */
    public record ServiceDetail(long accountId, String service, Instant from, Instant to, int stepSec, Service summary,
                                List<Point> series, List<Operation> endpoints, List<Operation> callsOut, List<Host> hosts,
                                List<TraceRow> slowest, List<TraceRow> failed, List<Comparison> comparisons) {
        public ServiceDetail(long accountId, String service, Instant from, Instant to, int stepSec, Service summary,
                             List<Point> series, List<Operation> endpoints, List<Operation> callsOut, List<Host> hosts,
                             List<TraceRow> slowest, List<TraceRow> failed) {
            this(accountId, service, from, to, stepSec, summary, series, endpoints, callsOut, hosts, slowest, failed, List.of());
        }
    }

    /**
     * Failures of one endpoint or job that read alike: the same exception type, message (numbers and ids as '#') and
     * HTTP status. sample is the latest one's message as written; instanceId and containerName are where most of them
     * happened; exampleTraceId and exampleAt are the latest one's trace.
     */
    public record ErrorGroup(String exceptionType, String message, String sample, Integer httpStatus, long count, int hosts,
                             String instanceId, String containerName, Instant firstSeen, Instant lastSeen, String exampleTraceId,
                             Instant exampleAt) {}

    /** A host (and container, when it ran in one) where an endpoint or job ran, with its calls, errors and p95. */
    public record Place(String instanceId, String containerId, String containerName, long calls, long errors, Double p95Ms) {}

    /**
     * An endpoint or job of the service that a call out was made in, with the calls it made: kind and name are empty
     * for calls made with no request or job around them (background work an eBPF tracer sees on its own). held as in
     * {@link OperationDetail}. p95Ms is the call's own latency there.
     */
    public record Caller(String kind, String name, int held, long calls, long errors, Double p95Ms) {}

    /**
     * What a call out sent, from its latest span: the SQL (as the tracer recorded it), the request path (no query
     * string), the database and the messaging system. noResponse: calls that went out but whose answer the tracer could
     * not read (an eBPF tracer and HTTP/2 over TLS), so their outcome is unknown and they are not counted as failed.
     */
    public record CallFacts(long noResponse, String statement, String path, String dbName, String messagingSystem) {}

    /**
     * One endpoint or job, or one call out, of a service in the range: its numbers (summary has no time share), its
     * calls, errors and latency per step, its failures grouped, where it ran, and its slowest and latest failed requests
     * (for a call out, its slowest and latest failed calls). held as in {@link Operation}: 1 held open by design, 2 a call
     * the service made to itself, else 0. A call out also has its destination (dbSystem and peer, as recorded), what it
     * sent (call), and the endpoints and jobs it was made in (callers); callersSample &gt; 1 means those were counted from
     * one trace in that many and scaled back up, as the service map does on long ranges.
     */
    public record OperationDetail(long accountId, String service, String kind, String name, int held, Instant from, Instant to,
                                  int stepSec, Operation summary, List<Point> series, List<ErrorGroup> errors, List<Place> places,
                                  List<TraceRow> slowest, List<TraceRow> failed, String dbSystem, String peer, CallFacts call,
                                  List<Caller> callers, int callersSample) {
        public OperationDetail(long accountId, String service, String kind, String name, int held, Instant from, Instant to,
                               int stepSec, Operation summary, List<Point> series, List<ErrorGroup> errors, List<Place> places,
                               List<TraceRow> slowest, List<TraceRow> failed) {
            this(accountId, service, kind, name, held, from, to, stepSec, summary, series, errors, places, slowest, failed, null, null, null, List.of(), 1);
        }
    }

    /** A request or job in a trace list: its entry span, and how big its trace is. */
    public record TraceRow(long accountId, String traceId, String spanId, Instant ts, String service, String name, double durationMs,
                           String status, Integer httpStatus, String instanceId, String containerName, String exceptionType,
                           Integer spans, Integer services) {}

    /** One span of a trace. startMs is from the trace's first span. */
    public record Span(String spanId, String parentSpanId, String service, String name, String kind, Instant ts, double startMs,
                       double durationMs, String status, String statusMessage, String instanceId, String containerId, String containerName,
                       String httpMethod, String httpRoute, Integer httpStatus, String urlPath, String peer, String dbSystem, String dbName,
                       String dbStatement, String messagingSystem, String exceptionType, String exceptionMessage, String exceptionStack,
                       Map<String, String> attributes, Map<String, String> resource) {}

    /** A whole trace (truncated when it has more spans than XamPulse reads at once). */
    public record Trace(long accountId, String traceId, Instant start, double durationMs, int services, int errors,
                        List<Span> spans, boolean truncated, List<String> notes) {}
}
