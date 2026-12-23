package com.xammer.cloud.service.autospotting.aws.stateful;

import java.util.Set;

/**
 * Donor states (design.md 4.3), defined from EC2 and a delivered {@code probe} command. {@code PingStatus} is
 * never an input: it is a periodic ping that can be stale for minutes.
 */
public enum DonorState {
    /** EC2 says shutting-down, terminated, stopping or stopped, or every slot volume is already available. */
    GONE,
    ALIVE_REACHABLE,
    ALIVE_UNREACHABLE;

    private static final Set<String> GONE_STATES = Set.of("shutting-down", "terminated", "stopping", "stopped");

    /**
     * @param ec2State        the EC2 instance state name
     * @param allVolumesAvailable every slot volume reports {@code available}
     * @param probeSucceeded  the {@code probe} was delivered and returned Success within its budget
     */
    public static DonorState classify(String ec2State, boolean allVolumesAvailable, boolean probeSucceeded) {
        if (allVolumesAvailable || (ec2State != null && GONE_STATES.contains(ec2State))) {
            return GONE;
        }
        return probeSucceeded ? ALIVE_REACHABLE : ALIVE_UNREACHABLE;
    }
}
