package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Infrastructure Visibility and Monitoring Coverage: every resource XamPulse knows about in the selected accounts,
 * how it knows (its visibility), and the relationships the evidence supports. Health and visibility are separate:
 * a monitored host can be unhealthy; a discovered resource has no health at all (null), never "healthy".
 *
 * @param inventoryAsOf per account, when the AWS inventory was last fully read (null: never)
 * @param coverage      one row per resource category; denominators are never mixed across categories
 * @param agents        XamPulse agents by state (reporting, stale, pending, removed)
 * @param processes     process groups on monitored hosts, from the agent's latest process scrape
 * @param problems      open incidents, on the resources they fire on
 * @param connections   TCP connections agents saw in the last 72 hours, client to server
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpInfrastructure(Instant asOf, Map<Long, Instant> inventoryAsOf, List<Category> coverage, Agents agents,
                               List<Resource> resources, List<Relation> relations, Observation observation,
                               List<Process> processes, List<Problem> problems, List<Connection> connections) {

    /** Without processes, problems and connections. */
    public XpInfrastructure(Instant asOf, Map<Long, Instant> inventoryAsOf, List<Category> coverage, Agents agents,
                            List<Resource> resources, List<Relation> relations, Observation observation) {
        this(asOf, inventoryAsOf, coverage, agents, resources, relations, observation, List.of(), List.of(), List.of());
    }

    /** MONITORED, OBSERVED, DISCOVERED, STALE, OFFLINE, UNKNOWN. */
    public enum Visibility { MONITORED, OBSERVED, DISCOVERED, STALE, OFFLINE, UNKNOWN }

    /** Distinct kinds of thing, never counted together: infrastructure, containers, services, dependencies. */
    public enum Entity { INFRASTRUCTURE, CONTAINER, SERVICE, DEPENDENCY }

    /**
     * One resource.
     *
     * @param key           stable unique key ({@code accountId:type:resourceId}), used by relations
     * @param resourceType  EC2_INSTANCE, EBS_VOLUME, RDS_INSTANCE, LOAD_BALANCER, TARGET_GROUP, VPC, SUBNET,
     *                      LAMBDA_FUNCTION, ELASTICACHE, CONTAINER, SERVICE
     * @param awsState      what AWS reports (running, stopped, available...), null when not reported
     * @param agentStatus   EC2 only: CONNECTED, STALE, PENDING, REMOVED or NOT_INSTALLED
     * @param health        only for MONITORED resources, from measured telemetry; null otherwise
     * @param telemetry     signals XamPulse has for it ("Host metrics", "Logs", ...)
     * @param missing       signals it does not have, said in words
     * @param why           one sentence: why it has this visibility
     * @param ssmOnline     EC2 only: Systems Manager reports the instance online, so deep monitoring can be enabled
     * @param source        where it is known from: AWS_INVENTORY, AGENT, or both
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Resource(String key, Long accountId, String awsAccountId, String resourceId, String name, String resourceType,
                           Entity entity, String region, String availabilityZone, String awsState, Visibility visibility,
                           String agentStatus, XpHealth health, Double cpuPct, Double memPct, Instant lastSeen,
                           boolean telemetryAvailable, List<String> telemetry, List<String> missing, String why,
                           Instant discoveredAt, String parentKey, String instanceType, String vpcId,
                           Map<String, String> tags, Map<String, String> details, Boolean ssmOnline, String source) {}

    /**
     * A relationship the evidence supports. Never inferred: AWS_METADATA (the inventory says so), AGENT (the agent
     * reported it on the host), OBSERVED_TRAFFIC (connections seen by an agent).
     */
    public record Relation(String from, String to, String kind, String source, String evidence) {}

    /**
     * One coverage row. coveragePct is monitored / total of this category only, null where XamPulse cannot monitor
     * the category yet (then {@code note} says so).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Category(String category, String label, int total, int monitored, int observed, int discovered, int stale,
                           int offline, int unknown, Double coveragePct, Integer running, Double runningCoveragePct, String note) {}

    public record Agents(int reporting, int stale, int pending, int removed) {}

    /**
     * Whether observed dependencies (traffic between resources) can be shown: they need agents that report their
     * connections. {@code available=false} with a reason, never an empty list read as "no dependencies".
     */
    public record Observation(boolean available, String note) {}

    /**
     * The processes of one name on one monitored host, as one entry (eight php-fpm workers are one process group),
     * from the agent's latest process scrape. Only hosts whose collection level includes processes have any, and at
     * T1 a process using under about 1% of CPU and memory is not sent: these are the processes that matter, not all.
     *
     * @param key     {@code accountId:PROCESS:instanceId/name}
     * @param hostKey the EC2 resource it runs on
     * @param count   processes of this name at the last scrape
     * @param cpuPct  their CPU together, percent of the whole host; null when not reported
     * @param memPct  their memory together, percent of the host's memory; null when not reported
     * @param container the Docker container they run in (agent 1.4.3 and later), else null
     * @param unit    the systemd service of processes on the host (agent 1.4.3 and later), else null
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Process(String key, String hostKey, Long accountId, String instanceId, String name, String user, int count,
                          Double cpuPct, Double memPct, Instant lastSeen, String container, String unit) {
        /** Without its place (agents before 1.4.3 send no cgroup). */
        public Process(String key, String hostKey, Long accountId, String instanceId, String name, String user, int count,
                       Double cpuPct, Double memPct, Instant lastSeen) {
            this(key, hostKey, accountId, instanceId, name, user, count, cpuPct, memPct, lastSeen, null, null);
        }
    }

    /**
     * TCP connections an agent saw (xp.net.connections), client to server whichever side reported them, so a
     * connection between two monitored hosts is one entry. Only what was seen: nothing is inferred from rules.
     *
     * @param clientKey     the resource that opened the connection, when known (a host, a load balancer...)
     * @param clientProcess the process that opened it, when the reporting agent could read it
     * @param clientContainer the Docker container that opened it, when it runs in one on a monitored host
     * @param clientLabel   what the client is, in words ("web-01", "10.0.3.4", "Internet")
     * @param serverKey     the resource it connects to, when known; the same host for a process on that host
     * @param port          the server's port
     * @param count         connections at the last sample
     * @param active        seen in the last 15 minutes; otherwise idle (seen in the last 72 hours)
     * @param evidence      what was seen, by which agent
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Connection(String clientKey, String clientProcess, String clientContainer, String clientLabel, String serverKey,
                             String serverProcess, String serverContainer, String serverLabel, int port, int count, Instant lastSeen,
                             boolean active, String evidence) {}

    /** An open, acknowledged or snoozed incident on the resource it fires on (incidents name their instances). */
    public record Problem(String resourceKey, long incidentId, String title, String severity, String state, Instant openedAt) {}
}
