package com.xammer.cloud.xampulse.service.aws;

import com.xammer.cloud.xampulse.dto.XpEc2Facts;

import java.time.Instant;
import java.util.List;

/**
 * What EC2 says about a host that stopped reporting, read once when its "Host down" incident opens or joins.
 * {@code outcome} is one of {@link #STOPPED}, {@link #GONE}, {@link #SYSTEM_IMPAIRED}, {@link #INSTANCE_IMPAIRED},
 * {@link #CHECKS_OK}, {@link #CHECKS_PENDING}, {@link #STARTING}, {@link #OTHER} or {@link #UNREADABLE} (then
 * {@code error} says why). Worded for people by {@code AlertValueText.ec2Status}.
 */
public record Ec2HostContext(String instanceId, String outcome, String state, String stateReason, String systemStatus,
                             String instanceStatus, Instant impairedSince, List<XpEc2Facts.ScheduledEvent> events,
                             String error, Instant readAt) {

    public static final String STOPPED = "STOPPED";
    public static final String GONE = "GONE";
    public static final String SYSTEM_IMPAIRED = "SYSTEM_IMPAIRED";
    public static final String INSTANCE_IMPAIRED = "INSTANCE_IMPAIRED";
    public static final String CHECKS_OK = "CHECKS_OK";
    public static final String CHECKS_PENDING = "CHECKS_PENDING";
    public static final String STARTING = "STARTING";
    public static final String OTHER = "OTHER";
    public static final String UNREADABLE = "UNREADABLE";

    public Ec2HostContext {
        events = events == null ? List.of() : List.copyOf(events);
    }

    static Ec2HostContext unreadable(String instanceId, String error, Instant at) {
        return new Ec2HostContext(instanceId, UNREADABLE, null, null, null, null, null, List.of(), error, at);
    }
}
