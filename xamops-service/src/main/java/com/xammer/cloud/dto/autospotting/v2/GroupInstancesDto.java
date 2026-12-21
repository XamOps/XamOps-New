package com.xammer.cloud.dto.autospotting.v2;

import java.time.Instant;
import java.util.List;

/**
 * The instances of one AWS Auto Scaling group, read live ({@code GET /accounts/{id}/groups/instances?groupKey=}).
 * {@code lifecycle} is {@code SPOT}, {@code ON_DEMAND}, or {@code UNKNOWN} when EC2 did not return the instance.
 */
public record GroupInstancesDto(String groupKey, Instant asOf, Summary summary, List<Item> items) {

    public GroupInstancesDto {
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** Counts by purchase option. */
    public record Summary(int total, int onDemand, int spot, int unknown) {
    }

    /** One instance as Auto Scaling and EC2 report it. */
    public record Item(String instanceId, String instanceType, String lifecycle, String availabilityZone,
                       String lifecycleState, String healthStatus, Instant launchTime, Boolean protectedFromScaleIn) {
    }
}
