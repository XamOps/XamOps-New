package com.xammer.cloud.dto.autospotting.v2;

import java.util.List;

/**
 * One page of the Analytics tab's received events, newest first. {@code total} is the number of events that can be
 * paged (at most 2000); {@code capped} is true when the range holds more, so only the newest 2000 are listed.
 */
public record AnalyticsEventsPageDto(int page, int size, int total, boolean capped,
                                     List<AnalyticsInsightsDto.EventRow> items) {
    public AnalyticsEventsPageDto {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
