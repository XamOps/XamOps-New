package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
/** One log line. {@code container} is the Docker container's name (from the container metrics) when known. */
public record XpLogRow(String id, Instant ts, Long accountId, String region, String instanceId, String service, String source, XpSeverity severity, String body, Map<String,String> attrs, String traceId, String containerId, String container) {
    /** Without the container's name. */
    public XpLogRow(String id, Instant ts, Long accountId, String region, String instanceId, String service, String source, XpSeverity severity, String body, Map<String,String> attrs, String traceId, String containerId) {
        this(id, ts, accountId, region, instanceId, service, source, severity, body, attrs, traceId, containerId, null);
    }
}
