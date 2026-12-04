package com.xammer.cloud.xampulse.dto;

/** Connected traces: whether the tracer adds a trace header to outgoing HTTP requests (PUT /setup/trace-headers). */
public record XpTraceHeaders(Boolean enabled) {}
