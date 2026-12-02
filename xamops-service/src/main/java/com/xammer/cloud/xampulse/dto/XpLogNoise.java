package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/**
 * Loops and noise in the logs of a range: message patterns that repeat without pause (a stuck retry loop), failures
 * logged at INFO or lower (so severity filters and error counts miss them), and patterns that are a large share of
 * all lines. Every number is counted from the lines in the range; per-day figures scale the range to 24 hours.
 *
 * @param noisyPct        share of all lines in loops or heavy patterns
 * @param noisyBytesPerDay their bytes, scaled to a day
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpLogNoise(Instant from, Instant to, long totalLines, long totalBytes, double noisyPct, long noisyBytesPerDay,
                         List<Finding> findings) {

    public record Request(@NotNull @Valid XpScope scope, @Size(max = 2000) String query) {}

    /**
     * One pattern and why it is listed.
     *
     * @param kinds        LOOP (repeats without pause), HIDDEN_FAILURE (a failure logged at INFO or lower), HEAVY (5% or more of lines)
     * @param everySec     LOOP: about how often it repeats on each host
     * @param spanMinutes  from its first to its last line in the range
     * @param stillGoing   seen in the last 10 minutes of the range
     * @param service      where most of its lines come from: service, container and host
     * @param sampleId     one of its lines, for the surrounding lines
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Finding(String tpl, String template, List<String> kinds, long lines, long bytes, double sharePct, long linesPerDay,
                          long bytesPerDay, Long everySec, long spanMinutes, Instant firstSeen, Instant lastSeen, boolean stillGoing,
                          XpSeverity severity, String service, String container, String instance, long hosts, String sampleId,
                          Long sampleAccountId) {}
}
