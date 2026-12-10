package com.xammer.cloud.xampulse.service.alert.channel;

import java.time.Instant;
import java.util.regex.Pattern;

/**
 * What a channel sends. Contains no secrets and no raw log lines.
 *
 * <p>{@code hostName} is the host's EC2 Name tag when known, so every channel can show "Name (instance-id)" like the
 * Hosts page. It is null for a host without one and for a notification that is not about a host.
 */
public record Notification(String kind, String title, String body, String severity, Long accountId,
                           String instanceId, Long incidentId, String deepLink, Instant at, String hostName) {

    /** An EC2 instance id. A custom rule can also group by service or peer, which is not a host. */
    private static final Pattern INSTANCE_ID = Pattern.compile("^i-[0-9a-f]{8,17}$");

    /** A notification without a host name: the instance id alone names the host. */
    public Notification(String kind, String title, String body, String severity, Long accountId,
                        String instanceId, Long incidentId, String deepLink, Instant at) {
        this(kind, title, body, severity, accountId, instanceId, incidentId, deepLink, at, null);
    }

    public static boolean isInstanceId(String id) {
        return id != null && INSTANCE_ID.matcher(id).matches();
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
