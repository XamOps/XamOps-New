package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Inside one container, at the end of the range: the processes running in it and where its memory goes. Values the
 * agent does not report are null, never 0.
 */
public final class XpContainerInside {

    private XpContainerInside() {}

    /**
     * The container's processes in the host's latest process scrape at or before the end of the range (agent 1.4.3 and
     * later name the container of a process). The agent reports a process's CPU only from 0.5% of the host and its memory
     * only from 1% (collection level T1), so a value under that is null, not 0.
     *
     * @param reported false when the host sent no process data at that time: an empty list then means "not measured"
     * @param at       the scrape shown
     * @param hostMemoryBytes the host's RAM, which memory percentages are of (null when unknown)
     * @param hostCpus  the host's vCPUs, which CPU percentages are of (null when unknown): cpuPct x hostCpus is percent
     *                  of one core, as the container's own CPU is shown (docker stats)
     * @param processes each with cpuPct and memPct as percent of the whole host, and memBytes (resident memory, which
     *                  counts libraries shared with other processes too) worked out from memPct and the host's RAM
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Processes(String instanceId, String container, boolean reported, Instant at, Double hostMemoryBytes, Integer hostCpus,
                            List<Process> processes) {}

    /** One process. cpuPct and memPct are null below the agent's reporting threshold. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Process(long pid, String name, String user, Double cpuPct, Double memPct, Double memBytes) {}

    /**
     * Where the container's memory goes at the end of the range, and over it.
     *
     * @param usedBytes      what Docker counts as its memory use (docker stats' MEM USAGE): everything charged to it except
     *                       file cache the kernel has not touched lately. This is what its limit applies to
     * @param limitBytes     its memory limit; when noLimit, Docker reported the whole host's memory (no limit is set)
     * @param appBytes       its processes' own memory (heaps, stacks; RssAnon), counted by the agent (agent 1.8.0 and later,
     *                       for the 15 biggest memory owners on the host); part of usedBytes
     * @param otherBytes     usedBytes minus appBytes: file cache in active use and kernel memory charged to it (sockets,
     *                       page tables). Null unless both are known; never below 0
     * @param swapBytes      its processes' memory in swap (agent 1.8.0 and later)
     * @param fileCacheBytes all file cache charged to it (cgroup v2 "file", v1 "cache"), active or not. It overlaps
     *                       usedBytes, so it is shown beside it, never added to it: the kernel can reclaim the inactive part
     * @param jvms           its Java processes' heap and metaspace (JVM counters; committed heap may not all be in RAM)
     * @param findings       what the numbers say, worst first
     * @param series         per step: used, app, file_cache ([epoch ms, bytes])
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Memory(String instanceId, String container, Instant at, Double usedBytes, Double limitBytes, boolean noLimit,
                         Double appBytes, Double otherBytes, Double swapBytes, Double fileCacheBytes, List<Jvm> jvms,
                         List<XpHostLimits.Finding> findings, int stepSec, Map<String, List<double[]>> series) {}

    /** A JVM in the container: heap in use, reserved and its maximum (-Xmx), and metaspace (class metadata, off-heap). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Jvm(String name, Double heapUsedBytes, Double heapCommittedBytes, Double heapMaxBytes, Double metaspaceBytes) {}
}
