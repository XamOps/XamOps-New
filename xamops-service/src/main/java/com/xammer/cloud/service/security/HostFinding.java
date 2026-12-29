package com.xammer.cloud.service.security;

import java.time.Instant;

/**
 * One hit of a XamPulse host security rule, ready for {@link SecurityFindingIngestService#ingestHostFinding}.
 *
 * <p>
 * {@code ruleKey} plus {@code instanceId} and {@code subjectKey} (the IP, user or {@code *}) make the finding id, so a
 * repeat of the same hit updates one row. Title, description and remediation are fixed templates filled only with
 * validated values; no log line is carried here. {@code evidenceAt} is the time of the newest log line behind the hit.
 */
public record HostFinding(String ruleKey, String subjectKey, String severity, String title, String description,
                          String remediation, String instanceId, String region, String principal, String sourceIp,
                          Instant evidenceAt) {
}
