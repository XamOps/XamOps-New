package com.xammer.cloud.xampulse.dto;

/**
 * One filesystem of a host, as df reads it: its size (used + available + reserved for root), what is used, what is
 * available to applications, and the share in use (used / (used + available), df's Use%). status: FULL (90% or more:
 * "fully utilized"), HIGH (75% or more), OK, or UNDER (under 20% of a filesystem of 10 GiB or more: paid-for space that
 * sits empty).
 */
public record XpDisk(String mountpoint, String device, String type, long sizeBytes, long usedBytes, long freeBytes,
                     double usedPct, String status) {}
