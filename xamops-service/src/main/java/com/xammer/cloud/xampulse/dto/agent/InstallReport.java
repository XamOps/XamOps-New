package com.xammer.cloud.xampulse.dto.agent;

/**
 * What the install document reports after each run, with the agent's own access token: the release it installed or
 * checked, whether that worked (ok, failed) and why not, and the application tracer's state and why.
 */
public record InstallReport(String release, String result, String detail, String tracer, String tracerReason) {}
