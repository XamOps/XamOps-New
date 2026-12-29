package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;

/**
 * The changes ranked around one incident: the window read ({@code from} to {@code to}), how many changes it held
 * ({@code considered}), the top ones, best first, and what could not be read ({@code notes}, e.g. "AWS changes could
 * not be read: ..."; empty when nothing is missing).
 */
public record XpIncidentChanges(Long incidentId, Long accountId, Instant firstAlertAt, Instant from, Instant to,
                                int considered, List<XpRankedChange> changes, List<String> notes) {}
