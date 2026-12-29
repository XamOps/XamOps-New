package com.xammer.cloud.xampulse.service.alert.channel;

import com.xammer.cloud.xampulse.service.platform.HostIds;

import java.time.Instant;

/**
 * What a channel sends. Contains no secrets and no raw log lines.
 *
 * <p>{@code hostName} is the host's EC2 Name tag when known, so every channel can show "Name (instance-id)" like the
 * Hosts page. It is null for a host without one and for a notification that is not about a host.
 *
 * <p>{@code recentChange} is the "Recent change: ..." line the router adds to a FIRED alert when a stored change of
 * the same account ranks high enough before it; null otherwise. Only the chat cards (Slack, Teams, Google Chat) show it.
 */
public record Notification(String kind, String title, String body, String severity, Long accountId,
                           String instanceId, Long incidentId, String deepLink, Instant at, String hostName,
                           String recentChange) {

    /** A notification without a recent change line. */
    public Notification(String kind, String title, String body, String severity, Long accountId,
                        String instanceId, Long incidentId, String deepLink, Instant at, String hostName) {
        this(kind, title, body, severity, accountId, instanceId, incidentId, deepLink, at, hostName, null);
    }

    /** A notification without a host name: the instance id alone names the host. */
    public Notification(String kind, String title, String body, String severity, Long accountId,
                        String instanceId, Long incidentId, String deepLink, Instant at) {
        this(kind, title, body, severity, accountId, instanceId, incidentId, deepLink, at, null, null);
    }

    /** This notification with the given recent change line (null for none). */
    public Notification withRecentChange(String line) {
        return new Notification(kind, title, body, severity, accountId, instanceId, incidentId, deepLink, at, hostName, line);
    }

    /** A host id of either cloud (EC2 or Azure). A custom rule can also group by service or peer, which is not a host. */
    public static boolean isInstanceId(String id) {
        return HostIds.isHost(id);
    }

    /** "Name (instance-id)", or the instance id alone without a name. */
    public static String hostLabel(String instanceId, String hostName) {
        return hostName == null || hostName.isBlank() ? instanceId : hostName + " (" + instanceId + ")";
    }

    /** How channels name the host: "Name (instance-id)", the instance id alone, or null when this is not about a host. */
    public String hostLabel() {
        if (instanceId == null) {
            return null;
        }
        if (hostName != null && !hostName.isBlank()) {
            return hostLabel(instanceId, hostName);
        }
        return isInstanceId(instanceId) ? instanceId : null;
    }
}
