package com.xammer.cloud.dto.autospotting.v2;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/**
 * The Analytics tab's aggregates for {@code [from, to)}: daily running instances and interruptions, the
 * interruption heatmap by instance type and zone, the instance-hour mix, the fallback figures, a per-group
 * summary and the received events. Every figure is read from {@code spot_group_event} (event inbox, activity
 * poll and the reconciler's sweep, deduplicated) and {@code spot_group_transition}. {@code spotShare} is null
 * when no instance-hours are recorded (never 0). {@code successRate} is null when there were no launch
 * outcomes. {@code unclassifiedHours} are instance-hours whose lifecycle no writer recorded (in neither Spot nor
 * On-Demand). {@code buckets} are the running-instance averages per {@code bucketMinutes}. {@code cost} is the range's estimate (savings and daily actual vs On-Demand), NOT_PRICED with a reason
 * when it cannot be priced. {@code successRate} counts every failed launch; {@code launchFailuresCapacity} are
 * failures where AWS had no capacity, {@code launchFailuresSetup} configuration, permission and quota problems and
 * {@code launchFailuresUnknown} failures with no mapped reason; {@code setupSuccessRate} leaves the capacity ones
 * out (null when there were no outcomes). Fallback entries and exits appear in {@code events} as FALLBACK_ENTER / FALLBACK_EXIT.
 */
public record AnalyticsInsightsDto(
        Instant from,
        Instant to,
        boolean hasEvents,
        boolean eventsDelivered,
        boolean truncated,
        Double spotShare,
        double spotHours,
        double onDemandHours,
        double unclassifiedHours,
        Fallback fallback,
        List<Day> days,
        int bucketMinutes,
        List<Bucket> buckets,
        List<HeatCell> heatmap,
        List<MixRow> mix,
        List<GroupRow> groups,
        List<EventRow> events,
        long spotLaunches,
        long launchFailures,
        Double successRate,
        List<GroupSeries> groupSeries,
        CostViewDto.Range cost,
        long launchFailuresCapacity,
        long launchFailuresSetup,
        long launchFailuresUnknown,
        Double setupSuccessRate) {
    /** A result without the failure split (zero counts, no second rate). */
    public AnalyticsInsightsDto(Instant from, Instant to, boolean hasEvents, boolean eventsDelivered,
                                boolean truncated, Double spotShare, double spotHours, double onDemandHours,
                                double unclassifiedHours, Fallback fallback, List<Day> days, int bucketMinutes,
                                List<Bucket> buckets, List<HeatCell> heatmap, List<MixRow> mix,
                                List<GroupRow> groups, List<EventRow> events, long spotLaunches, long launchFailures,
                                Double successRate, List<GroupSeries> groupSeries, CostViewDto.Range cost) {
        this(from, to, hasEvents, eventsDelivered, truncated, spotShare, spotHours, onDemandHours, unclassifiedHours,
                fallback, days, bucketMinutes, buckets, heatmap, mix, groups, events, spotLaunches, launchFailures,
                successRate, groupSeries, cost, 0, 0, 0, null);
    }
    /** Average running instances per day for one group, Spot vs On-Demand, and the same per time bucket. */
    public record GroupSeries(UUID groupId, String groupKey, List<GroupDay> days, List<Bucket> buckets) {
    }

    /**
     * The time-weighted average number of running instances over one bucket starting at {@code at} (the last
     * bucket is averaged over the part already elapsed).
     */
    public record Bucket(Instant at, double spot, double onDemand) {
    }

    public record GroupDay(String day, double spot, double onDemand) {
    }

    /** Entries into FALLBACK within the range and the hours spent in it. */
    public record Fallback(long count, double hours) {
    }
    /**
     * One IST day: average running instances by lifecycle, the interruption and rebalance counts, and the hours the
     * groups spent on the fallback configuration that day (from the state history; the days sum to {@link Fallback#hours}).
     */
    public record Day(String day, double spot, double onDemand, long interruptions, long rebalance, double fallbackHours) {
    }
    /** Interruption warnings and rebalance recommendations for one instance type in one zone. */
    public record HeatCell(String instanceType, String zone, long interruptions, long rebalance,
                           List<HeatEvent> events) {
    }
    /** One interruption or rebalance event behind a heatmap cell (at most 20 per cell, newest first). */
    public record HeatEvent(Instant occurredAt, String eventType, String outcome, String instanceId) {
    }
    /** Instance-hours of one type and lifecycle ({@code spot} or {@code on-demand}); the type is {@code Type not recorded} when no writer filled it. */
    public record MixRow(String instanceType, String lifecycle, double instanceHours) {
    }
    /** Per-group facts for the table ({@code stateView} is the same state object the list and detail carry,
     * {@code fallbacksInRange} the number of times the group entered fallback in the range, the figure the Fallback card sums): types used, current counts (null when unread or the group is no longer swept),
     * the time of that reading, last interruption, state. */
    public record GroupRow(UUID groupId, String groupKey, String state, List<String> instanceTypes, Long spotNow,
                           Long onDemandNow, Instant lastInterruptionAt, boolean inFallback,
                           Instant capacityAsOf, GroupStateView stateView, long fallbacksInRange) {
        public GroupRow(UUID groupId, String groupKey, String state, List<String> instanceTypes, Long spotNow,
                        Long onDemandNow, Instant lastInterruptionAt, boolean inFallback, Instant capacityAsOf) {
            this(groupId, groupKey, state, instanceTypes, spotNow, onDemandNow, lastInterruptionAt, inFallback,
                    capacityAsOf, null, 0L);
        }
    }
    /** A received event; {@code outcome} says what it was ({@code Interruption warning}, {@code Launched}, ...). */
    public record EventRow(long id, Instant occurredAt, UUID groupId, String groupKey, String eventType,
                           String outcome, String instanceId, String instanceType, String zone, String lifecycle,
                           String source, String failureCode) {
        public EventRow(long id, Instant occurredAt, UUID groupId, String groupKey, String eventType,
                        String outcome, String instanceId, String instanceType, String zone, String lifecycle,
                        String source) {
            this(id, occurredAt, groupId, groupKey, eventType, outcome, instanceId, instanceType, zone, lifecycle,
                    source, null);
        }
    }
}
