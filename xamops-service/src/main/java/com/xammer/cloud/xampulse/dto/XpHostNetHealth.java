package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Whether one host's network is healthy, beyond how many bytes it moves: TCP segments sent again (loss or delay to its
 * peers), connections refused because a listen queue was full, packets the instance's own interfaces dropped or got wrong,
 * and how full the kernel's connection-tracking table is. Counts are measured increases over the range, worked out like
 * Throttle Radar's, and judged with its thresholds, so the two never disagree. A part the host does not report is null,
 * never 0. Levels are OK, WARNING or CRITICAL; null when not measured.
 *
 * <p>series, [epoch ms, value] per step: retrans_pct (steps with too little traffic to judge are left out),
 * listen_drops and listen_overflows (per second), nic_errors_in, nic_errors_out, nic_dropped_in, nic_dropped_out (packets
 * per second), conntrack_pct and conntrack_count.
 */
public record XpHostNetHealth(String instanceId, Instant from, Instant to, int stepSec, Tcp tcp, Nic nic, Conntrack conntrack,
                              Map<String, List<double[]>> series) {

    /**
     * TCP on the whole host (agent 1.3.0 and later); null when the host does not report it.
     *
     * @param segmentsOut     segments sent in the range (/proc/net/snmp OutSegs); null when not reported
     * @param retransmitted   segments sent again (RetransSegs)
     * @param retransPct      retransmitted over sent, in percent; null with too little traffic to judge (enoughTraffic false)
     * @param listenDrops     incoming connections a listening socket dropped, for any reason (ListenDrops)
     * @param listenOverflows of those, the ones dropped because its accept queue was full (ListenOverflows). Part of
     *                        listenDrops, never added to it
     */
    public record Tcp(Double segmentsOut, Double retransmitted, Double retransPct, boolean enoughTraffic, String retransLevel,
                      Double listenDrops, Double listenOverflows, String listenLevel) {}

    /** The instance's own interfaces (ENA eth/ens/enp...): receive and transmit errors and drops in the range. */
    public record Nic(Double errorsIn, Double errorsOut, Double droppedIn, Double droppedOut) {}

    /** Connection-tracking table: entries now, its size, and the fullest it got in the range (percent). */
    public record Conntrack(Double count, Double max, Double peakPct, String level) {}
}
