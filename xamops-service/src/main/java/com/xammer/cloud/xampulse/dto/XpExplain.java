package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * "Explain this spike" for one host: the worst minute of a signal (CPU or memory) in a range, what it usually is, and
 * what grew in the minutes around it compared with the hour before: processes and containers ranked by how much more
 * they used, then the other explanations Investigate supports in the same minutes. Every number was measured.
 *
 * @param signal       CPU or MEMORY
 * @param peakValue    the signal at its worst minute, percent of the host
 * @param normalValue  its median over the hour before; null when that hour had no data
 * @param verdict      one plain sentence naming the largest change (or saying none was found)
 * @param alsoSeen     Investigate's supported explanations for the spike minutes (changes, limits, errors...)
 * @param notes        what could not be measured, said plainly (no process data, a collection gap...)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpExplain(String instanceId, String signal, Instant peakAt, Double peakValue, Double normalValue,
                        Instant spikeFrom, Instant spikeTo, Instant normalFrom, Instant normalTo, String verdict,
                        List<Contributor> contributors, List<XpInvestigation.Hypothesis> alsoSeen, List<String> notes) {

    /**
     * One process (all its processes of that name in one place) or one container, at its highest in the spike minutes
     * against its median over the hour before.
     *
     * @param kind   PROCESS or CONTAINER
     * @param where  for a process: its container, or its systemd service, or null on the host
     * @param unit   "% of host" (process CPU and memory), "% of one CPU" (container CPU), "MB" (container memory)
     * @param link   where to look next: a container's page, or a Logs query
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Contributor(String kind, String name, String where, Double usual, Double during, Double change, String unit,
                              int processes, String link) {}
}
