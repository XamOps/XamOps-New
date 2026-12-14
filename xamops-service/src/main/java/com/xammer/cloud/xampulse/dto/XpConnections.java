package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * What one host, or one container on it, talks to and what calls it: the TCP connections agents saw in the last 72 hours
 * (xp.net.connections), with the other end named exactly as the Infrastructure page names it (AWS inventory, then the
 * network interface lookup, then the bare address). Both ends' agents may report the same flow; it is listed once.
 *
 * @param reported false when this host's agent has reported no connections in that time (agent before 1.4.0, or it
 *                 cannot read /proc as root): then empty lists mean "not measured", not "no connections"
 * @param talksTo  flows this side opened (it is the client), busiest first
 * @param calledBy flows into a port this side listens on (it is the server), busiest first
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpConnections(String instanceId, String container, boolean reported, Instant asOf, List<Link> talksTo, List<Link> calledBy) {

    /**
     * One flow, seen from this side.
     *
     * @param process       this side's process, when the agent could name it
     * @param container     this side's container (host view only; null for a process on the host itself)
     * @param peerLabel     the other end in words: a host's name, "orders-db", "Load balancer web", "10.0.3.4", "Internet"
     * @param peerKey       its resource key when XamOps knows the resource; null otherwise
     * @param peerType      its resource type (EC2_INSTANCE, RDS_INSTANCE...), or PEER for an address nothing names
     * @param peerResourceId its id (an instance id links to its host page)
     * @param peerAccountId the XamOps account it is in
     * @param peerProcess   the process at the other end, when an agent there (or on this host) saw it
     * @param peerContainer the container at the other end, likewise
     * @param sameHost      both ends are on this host (process to process, or container to container)
     * @param port          the server's port
     * @param count         established connections when last seen
     * @param active        seen in the last 15 minutes
     */
    public record Link(String process, String container, String peerLabel, String peerKey, String peerType, String peerResourceId,
                       Long peerAccountId, String peerProcess, String peerContainer, boolean sameHost, int port, int count,
                       Instant lastSeen, boolean active, String evidence) {}
}
