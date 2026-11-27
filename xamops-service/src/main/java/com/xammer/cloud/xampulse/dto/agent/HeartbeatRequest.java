package com.xammer.cloud.xampulse.dto.agent;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * What the agent reports each minute. {@code dnsNames} (agent 1.6.0+) are the answers to DNS lookups made on the host
 * since the last heartbeat: which name an address was looked up as, so the APM map can name calls an eBPF tracer saw
 * only by IP.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HeartbeatRequest(String agentVersion, String collectorVersion, Long uptimeSec, Queue queue,
        List<SourceStatus> sourcesStatus, List<String> errors, List<DnsName> dnsNames) {

    @JsonCreator
    public HeartbeatRequest {
    }

    public HeartbeatRequest(String agentVersion, String collectorVersion, Long uptimeSec, Queue queue,
                            List<SourceStatus> sourcesStatus, List<String> errors) {
        this(agentVersion, collectorVersion, uptimeSec, queue, sourcesStatus, errors, null);
    }

    public record Queue(Long bytes, Long dropped) {}
    public record SourceStatus(String source, String state, String error) {}
    /** One DNS answer: {@code name} resolved to {@code ip}, last at {@code seenAt} (unix seconds). */
    public record DnsName(String ip, String name, Long seenAt) {}
}
