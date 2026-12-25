package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpHealth;
import com.xammer.cloud.xampulse.dto.XpHostRow;
import com.xammer.cloud.xampulse.dto.XpScoreCoverage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverviewScoreCoverageTest {

    private static XpHostRow host(String id, String name, XpHealth health, Integer score, String reason) {
        return new XpHostRow(1L, id, name, "us-east-1", "LINUX", "t3.large", "running", health, score, reason,
                null, null, null, null, null, null, List.of(), score == null ? null : Instant.now(), "ACTIVE", "T1", Map.of());
    }

    @Test
    void noDataHostsAreUnknownAndMakeThePartialView() {
        List<XpHostRow> rows = List.of(host("i-1", "web-1", XpHealth.OK, 100, null),
                host("i-2", "i-2", XpHealth.NO_DATA, null, null), host("i-3", "db-1", XpHealth.NO_DATA, null, null));
        XpScoreCoverage c = OverviewService.coverage(rows, 1, 2);
        assertEquals(new XpScoreCoverage(1, 3, 2, true, 2), c);
        assertEquals(List.of("Score covers 1 of 3 hosts; 2 with no data are unknown and not counted.",
                "2 open critical incidents are not counted in the score."), OverviewService.scoreReasons(rows, 1, 2));
    }

    @Test
    void fullCoverageNamesTheWorstHostsFirst() {
        List<XpHostRow> rows = List.of(host("i-1", "web-1", XpHealth.WARN, 70, "CPU 88%"),
                host("i-2", "i-2", XpHealth.CRIT, 40, "Disk 97% full"), host("i-3", "db-1", XpHealth.OK, 95, null));
        XpScoreCoverage c = OverviewService.coverage(rows, 3, 0);
        assertFalse(c.partial());
        assertEquals(0, c.hostsNoData());
        assertEquals(List.of("Score covers all 3 hosts.", "i-2: Disk 97% full", "web-1 (i-1): CPU 88%"),
                OverviewService.scoreReasons(rows, 3, 0));
    }

    @Test
    void noHostsOrNoScore() {
        assertEquals(List.of("No hosts in this selection yet."), OverviewService.scoreReasons(List.of(), 0, 0));
        List<XpHostRow> silent = List.of(host("i-1", "web-1", XpHealth.NO_DATA, null, null));
        assertTrue(OverviewService.coverage(silent, 0, 1).partial());
        assertEquals(List.of("None of the 1 host reports data, so there is no score.", "1 open critical incident is not counted in the score."),
                OverviewService.scoreReasons(silent, 0, 1));
    }
}
