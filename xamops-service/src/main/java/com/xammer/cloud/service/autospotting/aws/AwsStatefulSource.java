package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.CloudAccount;

/**
 * Where the stateful steps get their per-mode clients (stateful design 8.5, carryover finding 5). The production
 * implementation is {@link AwsAutoSpottingClientFactory}; tests supply a stub, so no test calls AWS. A step
 * reaches this only after {@link AwsProviderGate} is open.
 */
@FunctionalInterface
public interface AwsStatefulSource {
    /**
     * The client for one group: one STS session per mode ({@code STATEFUL_READ}, {@code HOOKS},
     * {@code HANDOFF_ASG}, {@code HANDOFF_VOLUME}, {@code HANDOFF_SSM}), each limited to that group's own Auto
     * Scaling group, instances and slot volumes.
     */
    AwsStatefulClient statefulClient(CloudAccount account, String region, String groupName);
}
