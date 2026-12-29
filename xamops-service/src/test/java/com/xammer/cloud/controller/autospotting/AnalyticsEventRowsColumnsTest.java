package com.xammer.cloud.controller.autospotting;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
class AnalyticsEventRowsColumnsTest {
    /** The row mapper reads failure_code, so the events query must select it (it returned 500 without it). */
    @Test
    void theEventsQuerySelectsFailureCodeWhichTheRowMapperReads() {
        assertThat(AnalyticsEventRows.COLUMNS).contains("failure_code");
    }
}
