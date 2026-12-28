package com.xammer.cloud.xamai.knowledge;

import java.time.Instant;

/**
 * What XamAI drafts from: one resolved incident or closed ticket, read from its own row and children only. Client and
 * account come from the source row, never from a request.
 *
 * @param text       the redacted, capped document sent to the model
 * @param skipReason set when the source must not be drafted (no model call); the row is created SKIPPED with it
 */
public record KnowledgeSourceDocument(String sourceType, Long sourceId, Long clientId, Long cloudAccountId,
                                      String sourceTitle, String alertKeys, String hosts, String resourceKeys,
                                      String titleNorm, String category, String service, Instant startedAt,
                                      Instant resolvedAt, Integer minutesToResolve, String text, String skipReason) {

    static Integer minutesBetween(Instant from, Instant to) {
        if (from == null || to == null || to.isBefore(from)) return null;
        return (int) java.time.Duration.between(from, to).toMinutes();
    }
}
