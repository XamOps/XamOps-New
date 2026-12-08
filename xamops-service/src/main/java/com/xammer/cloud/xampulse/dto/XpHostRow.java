package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
/**
 * A host in the list. diskPct: its fullest filesystem's share in use; diskSizeBytes and diskUsedBytes: its filesystems
 * added up (each device once); diskStatus: FULL, HIGH, OK or UNDER (see DiskSpace). Disk fields are absent (null) when
 * the host sent no filesystem sizes.
 */
public record XpHostRow(Long accountId, String instanceId, String name, String region, String platform, String instanceType, String state, XpHealth health, Integer score, String reason, Double cpuPct, Double memPct, Double diskPct, Double netInBps, Double netOutBps, Double load1, List<Double> cpuSpark, Instant lastSeenAt, String agentStatus, String collectionLevel, Map<String,String> tags,
                        Long diskSizeBytes, Long diskUsedBytes, String diskStatus) {
    public XpHostRow(Long accountId, String instanceId, String name, String region, String platform, String instanceType, String state, XpHealth health, Integer score, String reason, Double cpuPct, Double memPct, Double diskPct, Double netInBps, Double netOutBps, Double load1, List<Double> cpuSpark, Instant lastSeenAt, String agentStatus, String collectionLevel, Map<String,String> tags) {
        this(accountId, instanceId, name, region, platform, instanceType, state, health, score, reason, cpuPct, memPct, diskPct, netInBps, netOutBps, load1, cpuSpark, lastSeenAt, agentStatus, collectionLevel, tags, null, null, null);
    }
}
