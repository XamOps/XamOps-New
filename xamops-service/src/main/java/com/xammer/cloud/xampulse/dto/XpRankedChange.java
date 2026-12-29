package com.xammer.cloud.xampulse.dto;

import java.time.Instant;

/**
 * One stored change ranked against an incident, for the incident page. {@code minutesBefore} is negative for a change
 * after the first alert. {@code actor} is included because the reader is a user authorised for the account.
 */
public record XpRankedChange(String changeId, Instant ts, String source, String category, String status, String title,
                             String service, String environment, String version, String commitSha, String repo,
                             String actor, String region, String url, long minutesBefore, boolean afterIncidentStarted,
                             boolean overlapping, String scope, double score, String reason) {}
