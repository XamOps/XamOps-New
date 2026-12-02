package com.xammer.cloud.xampulse.dto;

/**
 * Application tracing for an account: when on, the install document also runs the eBPF tracer (Grafana Beyla) on each
 * covered Linux server, which sends request traces to the agent on the same host. Request and response bodies are
 * never read.
 */
public record XpAppTracing(Boolean enabled) {}
