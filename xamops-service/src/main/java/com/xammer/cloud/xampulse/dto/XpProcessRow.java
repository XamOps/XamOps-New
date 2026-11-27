package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One process row for the Resource 360 "Top processes" table. Mirrors the TypeScript {@code XpProcessRow}
 * (frontend-app/src/types/xampulse.ts). Only available when the host's collection level is T2; otherwise the
 * list is empty. {@code user}, {@code memBytes} and {@code threads} are optional and omitted when unknown
 * (the record is NON_NULL).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpProcessRow(long pid, String name, String user, double cpuPct, double memPct,
                           Long memBytes, Integer threads, String container, String unit, Double usualCpuPct, Double usualMemPct) {

    /**
     * @param container   the Docker container it runs in (agent 1.4.3 and later), else null
     * @param unit        the systemd service of a process on the host, else null
     * @param usualCpuPct median over the hour before, of all processes of this name in the same place (container or
     *                    service), percent of the host; null when that hour has no process data
     */
    public XpProcessRow(long pid, String name, String user, double cpuPct, double memPct, Long memBytes, Integer threads) {
        this(pid, name, user, cpuPct, memPct, memBytes, threads, null, null, null, null);
    }
}
