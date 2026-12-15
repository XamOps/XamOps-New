package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * The instance's price split over its containers by what each used in the range, the way OpenCost splits a node's
 * price: the hourly price is divided between its vCPUs and its memory at OpenCost's default rates (one vCPU costs as
 * much as about 7.5 GiB), and each container gets its average share of the vCPUs and of the memory. What no container
 * used (host programs, the kernel, idle capacity) is {@code rest}, so the rows add up to the price.
 *
 * @param cpuWeight    the share of the price that pays for CPU (the rest pays for memory); null when the size is unknown
 * @param coverage     the share of the range in which the host reported (0..1); averages are over that time
 * @param containers   the biggest shares first, at most 12; {@code others} adds up the rest ({@code othersCount} of them)
 * @param hourlyUsd    null when no price can be stated: the shares are still shown, in percent
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpContainerCosts(String instanceId, String instanceType, Integer vcpus, Double memoryGiB, Double hourlyUsd, Double monthlyUsd,
                               String priceBasis, Double cpuWeight, Double coverage, List<Row> containers, Row others, int othersCount,
                               Row rest, List<String> notes) {

    /**
     * One container (by name, through its redeploys), the others together, or the rest. cores: its average CPU in vCPUs;
     * memoryBytes: its average memory in use (docker stats' MEM USAGE); cpuPct and memPct: of the instance's vCPUs and
     * memory; sharePct: of the price; monthlyUsd: that share of a month (730 hours) at this price.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Row(String name, Double cores, Double memoryBytes, Double cpuPct, Double memPct, Double sharePct, Double monthlyUsd) {}
}
