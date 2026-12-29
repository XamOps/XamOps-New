package com.xammer.cloud.xampulse.service.activity;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Cloud-neutral read of a stored account's control-plane activity ("who did what, from where"): AWS CloudTrail
 * management events today. Callers never see provider SDK types.
 *
 * <p>Rules every implementation keeps:
 * <ul>
 *   <li><b>Window:</b> events in {@code [from, to]} of {@link ActivityQuery}, newest first. {@code to} must be after
 *       {@code from}.</li>
 *   <li><b>Filter:</b> at most one {@link Filter}; {@code null} means every management event of the account.
 *       {@code writesOnly} drops read-only events after they are read.</li>
 *   <li><b>Size:</b> at most {@code maxEvents} events, never more than {@link #HARD_CAP} (200); provider pages are capped
 *       per region, and {@link ActivityPage#truncated()} says when more existed.</li>
 *   <li><b>Cache:</b> a non-null {@code cacheScope} (e.g. {@code "incident:123"}) lets a repeated identical query be
 *       served from a short-lived cache keyed by the account first; {@code null} never caches.</li>
 *   <li><b>Errors are data:</b> provider errors never throw. They come back as {@link Status#THROTTLED},
 *       {@link Status#ACCESS_DENIED}, {@link Status#ERROR}, {@link Status#NOT_SUPPORTED} (not an account of this
 *       provider) or {@link Status#PARTIAL} (some events were read before the error), with a fixed sentence in
 *       {@link ActivityPage#note()} and never the provider's error text.</li>
 *   <li><b>Secrets:</b> request parameters are deny by default: only a short allowlist of identifying keys
 *       (group, instance, bucket, user, role, policy, function, database, trail, detector and key ids, CIDRs, ports,
 *       protocol) survives, flattened to strings; response elements and every other key are dropped.</li>
 * </ul>
 *
 * <p>Reuse for "what changed before this incident": {@code filter = null, writesOnly = true}, window
 * {@code opened - 2h .. opened}.
 */
public interface CloudActivityLookup {

    /** No query returns more events than this, whatever {@code maxEvents} says. */
    int HARD_CAP = 200;

    /** Management events for one stored account in [from, to], newest first, at most query.maxEvents() (hard cap 200). Never throws for provider errors. */
    ActivityPage lookup(ActivityQuery query);

    /** READ_ONLY takes "true" or "false": {@code READ_ONLY=false} asks the provider for write (mutating) events only. */
    enum FilterKind { PRINCIPAL, ACCESS_KEY_ID, RESOURCE_NAME, EVENT_NAME, EVENT_SOURCE, READ_ONLY }

    record Filter(FilterKind kind, String value) {}

    /** filter may be null (all management events); writesOnly drops read-only events client-side; cacheScope e.g. "incident:123" or null for no cache. */
    record ActivityQuery(Long cloudAccountId, List<String> regions, Instant from, Instant to, Filter filter,
                         boolean writesOnly, int maxEvents, String cacheScope) {}

    record ActivityEvent(Instant time, String region, String eventId, String eventName, String eventSource,
                         String principal, String principalType, String sourceIp, String userAgent, String errorCode,
                         boolean readOnly, List<String> resources, Map<String, String> requestParameters) {}

    enum Status { OK, PARTIAL, THROTTLED, ACCESS_DENIED, NOT_SUPPORTED, ERROR }

    record ActivityPage(Status status, List<ActivityEvent> events, boolean truncated, String note) {}
}
