package com.xammer.cloud.xampulse.service.alert.channel;

import com.xammer.cloud.xampulse.service.platform.HostIds;

import java.time.Instant;

/**
 * What a channel sends. Contains no secrets and no raw log lines.
 *
 * <p>{@code hostName} is the host's EC2 Name tag when known, so every channel can show "Name (instance-id)" like the
 * Hosts page. It is null for a host without one and for a notification that is not about a host.
 */
public record Notification(String kind, String title, String body, String severity, Long accountId,
                           String instanceId, Long incidentId, String deepLink, Instant at, String hostName) {


    /** A notification without a host name: the instance id alone names the host. */
    public Notification(String kind, String title, String body, String severity, Long accountId,
                        String instanceId, Long incidentId, String deepLink, Instant at) {
        this(kind, title, body, severity, accountId, instanceId, incidentId, deepLink, at, null);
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
