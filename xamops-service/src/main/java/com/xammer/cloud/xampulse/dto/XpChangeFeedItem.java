package com.xammer.cloud.xampulse.dto;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
/**
 * One row of the Overview "What changed" feed: a stored deploy or configuration change (xp_changes) or a change seen
 * on a host (Change Intelligence).
 *
 * @param origin     EXTERNAL for a stored change, HOST for one seen on a host
 * @param kind       the stored change's category (DEPLOY, CONFIG, ...) or the host change's kind (DEPLOY, RESTART, ...)
 * @param instanceId the first host id among a stored change's resources, or the host of a host change; else null
 * @param changeId   the stored change's id; null for host changes
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpChangeFeedItem(Instant ts, Long accountId, String origin, String kind, String title, String instanceId,
                               String service, String version, String status, String source, String actor, String url,
                               String changeId) {
    public static final String EXTERNAL = "EXTERNAL";
    public static final String HOST = "HOST";
}
