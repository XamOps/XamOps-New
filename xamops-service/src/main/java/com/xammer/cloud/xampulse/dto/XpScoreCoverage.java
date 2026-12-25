package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What the Overview health score is built from. The score averages only hosts that report a score; this says how many
 * that is and what it leaves out, so a 100 from one host of ten reads as a partial view.
 *
 * @param hostsScored           hosts whose score is in the average
 * @param hostsTotal            hosts in the selection
 * @param hostsNoData           hosts with no score (no data): unknown, not healthy
 * @param partial               true when some hosts are not in the score
 * @param openCriticalIncidents unresolved CRITICAL incidents, which the score does not include
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpScoreCoverage(int hostsScored, int hostsTotal, int hostsNoData, boolean partial, int openCriticalIncidents) {}
