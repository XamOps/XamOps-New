package com.xammer.cloud.xampulse.dto;

import java.util.List;
import java.util.Map;

/**
 * Disk space across the hosts that reported it in the live window: their size, used and unused bytes added up, how
 * many hosts are in each status (FULL, HIGH, OK, UNDER), the fullest hosts and those leaving the most space unused.
 */
public record XpDiskFleet(int servers, long sizeBytes, long usedBytes, long unusedBytes, Map<String, Integer> byStatus,
                          List<Host> fullest, List<Host> underUsed) {

    /** A host's disk space: its size and used bytes, its fullest filesystem's share in use, and its status. */
    public record Host(Long accountId, String instanceId, String name, long sizeBytes, long usedBytes, Double fullestPct, String status) {}
}
