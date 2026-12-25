package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpOverview(boolean demo, XpAccountState state, Instant lastDataAt, Integer healthScore, XpKpis kpis, List<String> narrative, List<XpAttentionItem> attention, List<XpHeatTile> tiles,
                         XpScoreCoverage scoreCoverage, List<String> scoreReasons) {

    /** Without the score coverage and reasons (added fields; {@code healthScore} keeps its meaning). */
    public XpOverview(boolean demo, XpAccountState state, Instant lastDataAt, Integer healthScore, XpKpis kpis, List<String> narrative,
                      List<XpAttentionItem> attention, List<XpHeatTile> tiles) {
        this(demo, state, lastDataAt, healthScore, kpis, narrative, attention, tiles, null, null);
    }
}
