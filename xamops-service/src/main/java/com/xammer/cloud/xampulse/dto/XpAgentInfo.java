package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
/**
 * An agent as Setup lists it. tracing and install come from the install document's last report (null before the first
 * one, or from an installer that predates reports).
 */
public record XpAgentInfo(String version, Instant lastSeenAt, String status, Tracing tracing, Install install) {

    /** state: running, off, unsupported, skipped, failed, unavailable or unknown; reason says why it is not running. */
    public record Tracing(String state, String reason) {}

    /** The last install run: the release, ok or failed, what failed, and when it reported. */
    public record Install(String release, String result, String detail, Instant at) {}

    public XpAgentInfo(String version, Instant lastSeenAt, String status) {
        this(version, lastSeenAt, status, null, null);
    }
}
