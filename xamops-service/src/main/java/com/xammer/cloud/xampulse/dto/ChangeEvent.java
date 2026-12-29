package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * One deploy or configuration change, as stored in xp_changes. Cloud-neutral: a CI/CD webhook, GitHub, CodePipeline,
 * Kubernetes, the agent or CloudTrail all map to this shape. {@code accountId} is the tenant and always comes from the
 * caller's credential (a change token, or the account a system job reads), never from posted data.
 *
 * @param detail a sanitized JSON object as text, or "" (see ChangeSanitizer)
 */
public record ChangeEvent(String changeId, Long accountId, Instant ts, String source, String category, String status,
                          String title, String service, String environment, String version, String commitSha, String repo,
                          String actor, String region, List<String> resources, String url, String detail) {

    public static final Set<String> CATEGORIES = Set.of("DEPLOY", "CONFIG", "SCALING", "NETWORK", "IAM", "DATABASE", "FEATURE_FLAG", "INFRA");
    public static final Set<String> STATUSES = Set.of("SUCCEEDED", "FAILED", "STARTED", "ROLLED_BACK");
    public static final Set<String> SOURCES = Set.of("CLOUDTRAIL", "DEPLOY_API", "GITHUB", "CODEPIPELINE", "K8S", "AGENT");

    public ChangeEvent {
        resources = resources == null ? List.of() : List.copyOf(resources);
    }
}
