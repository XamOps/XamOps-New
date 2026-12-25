package com.xammer.cloud.controller.autospotting;
import com.xammer.cloud.service.autospotting.core.AsDayZone;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.Day;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.GroupDay;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.GroupSeries;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.Bucket;
import com.xammer.cloud.service.autospotting.cost.AutoSpottingCostService;
import com.xammer.cloud.service.autospotting.cost.InstanceIntervalReader;
import com.xammer.cloud.service.autospotting.cost.ManagedSinceReader;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.EventRow;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.Fallback;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.GroupRow;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.HeatCell;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.HeatEvent;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.MixRow;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.obs.AutoSpottingMdc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.xammer.cloud.service.autospotting.spi.LaunchFailureReasons;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
/**
 * {@code GET /api/autospotting/v2/accounts/{accountId}/analytics/insights?from&to}: the aggregates behind the
 * Analytics tab's charts, heatmap and event list. Read only, no cloud call, tenancy by
 * {@code requireAccess}. The range rules are those of {@link AnalyticsController} (whole IST days, at most 92; decision D8).
 */
@RestController
@RequestMapping("/api/autospotting/v2")
public class AnalyticsInsightsController {
    static final int EVENT_LIMIT = 200;
    /** Above this many events in the range the tab says only the newest are listed; no count is capped. */
    static final int ROW_LIMIT = 20_000;
    static final int HEAT_EVENT_LIMIT = 20;
    private static final String TYPE_NOT_RECORDED = AnalyticsEventRows.TYPE_NOT_RECORDED;
    private static final String ZONE_NOT_RECORDED = AnalyticsEventRows.ZONE_NOT_RECORDED;
    /** States the reconciler sweep reads ({@code ReconcilerStore.SWEEP_ORDER}); only these have a current count. */
    private static final Set<GroupState> SWEPT = java.util.EnumSet.of(GroupState.PLANNED, GroupState.APPLYING,
            GroupState.ACTIVE, GroupState.DEGRADED, GroupState.FALLBACK, GroupState.PAUSED, GroupState.REVERTING);
    private static final Set<String> SHOWN_EVENTS = Set.of("INTERRUPTION_WARNING", "PREEMPTION",
            "REBALANCE_RECOMMENDATION", "LAUNCH", "TERMINATE", "LAUNCH_FAILED", "FALLBACK_ENTER", "FALLBACK_EXIT");
    private final CloudAccountAccessService access;
    private final SpotGroupRepository groups;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final AutoSpottingCostService cost;
    private final InstanceIntervalReader intervals;
    private final ManagedSinceReader managed;
    @Autowired
    public AnalyticsInsightsController(CloudAccountAccessService access, SpotGroupRepository groups, JdbcTemplate jdbc,
                                       @Qualifier("objectMapper") ObjectMapper mapper, AutoSpottingCostService cost,
                                       InstanceIntervalReader intervals, ManagedSinceReader managed) {
        this(access, groups, jdbc, mapper, Clock.systemUTC(), cost, intervals, managed);
    }
    AnalyticsInsightsController(CloudAccountAccessService access, SpotGroupRepository groups, JdbcTemplate jdbc,
                                ObjectMapper mapper, Clock clock, AutoSpottingCostService cost) {
        this(access, groups, jdbc, mapper, clock, cost, new InstanceIntervalReader(jdbc), new ManagedSinceReader(jdbc));
    }
    AnalyticsInsightsController(CloudAccountAccessService access, SpotGroupRepository groups, JdbcTemplate jdbc,
                                ObjectMapper mapper, Clock clock, AutoSpottingCostService cost,
                                InstanceIntervalReader intervals, ManagedSinceReader managed) {
        this.intervals = intervals;
        this.managed = managed;
        this.cost = cost;
        this.access = access;
        this.groups = groups;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.clock = clock;
    }
    @GetMapping("/accounts/{accountId}/analytics/insights")
    public ResponseEntity<AnalyticsInsightsDto> insights(
            @PathVariable Long accountId,
            @RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = access.requireAccess(user, accountId);
        LocalDate[] range = AnalyticsEventRows.range(from, to, clock);
        LocalDate start = range[0];
        LocalDate end = range[1];
        try (AutoSpottingMdc.Scope ignored = AutoSpottingMdc.builder().cloudAccountId(account.getId()).open()) {
            Instant fromAt = start.atStartOfDay(AsDayZone.IST).toInstant();
            Instant toAt = end.plusDays(1).atStartOfDay(AsDayZone.IST).toInstant();
            List<SpotGroup> accountGroups = groups.findByCloudAccountId(account.getId());
            ResponseEntity.BodyBuilder ok = ResponseEntity.ok().cacheControl(CacheControl.noStore());
            if (accountGroups.isEmpty()) {
                return ok.body(compute(fromAt, toAt, clock.instant(), List.of(), List.of(), List.of(), List.of(), false));
            }
            Map<UUID, SpotGroup> byId = new LinkedHashMap<>();
            accountGroups.forEach(g -> byId.put(g.getId(), g));
            String in = "(" + String.join(",", java.util.Collections.nCopies(byId.size(), "?")) + ")";
            Object[] ids = byId.keySet().toArray();
            Timestamp fromTs = Timestamp.from(fromAt);
            Timestamp toTs = Timestamp.from(toAt);
            Map<UUID, Instant> since = managed.forGroups(byId.keySet());
            // The newest rows for the event list: the only capped read, one past the cap tells "more exist".
            List<EventRow> events = jdbc.query("SELECT id, group_id, event_type, instance_id, instance_type, zone,"
                            + " lifecycle, failure_class, failure_code, occurred_at, source FROM spot_group_event WHERE group_id IN " + in
                            + " AND occurred_at >= ? AND occurred_at < ? AND event_type IN " + AnalyticsEventRows.SHOWN_IN
                            + " ORDER BY occurred_at DESC, id DESC LIMIT " + (EVENT_LIMIT + 1),
                    (rs, i) -> AnalyticsEventRows.row(rs, byId, since), append(ids, fromTs, toTs));
            events = AnalyticsEventRows.withLaunchFacts(jdbc, events, in, ids);
            EventAgg agg = aggregates(in, ids, fromTs, toTs, byId);
            boolean anyEver = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM spot_group_event"
                    + " WHERE group_id IN " + in + ")", Boolean.class, ids));
            IntervalAcc acc = new IntervalAcc(fromAt, clock.instant().isBefore(toAt) ? clock.instant() : toAt, toAt);
            Map<UUID, Set<String>> types = new HashMap<>();
            // One interval source for cost and analytics: clipped to the managed period, capped for groups that left it.
            for (InstanceIntervalReader.Interval r : intervals.read(account.getId(), fromAt, toAt)) {
                Interval iv = new Interval(r.groupId(), r.type(), r.lifecycle(), r.start(), r.end());
                acc.add(iv);
                addType(types, iv);
            }
            List<Transition> transitions = AnalyticsEventRows.transitions(jdbc, in, ids);
            boolean capped = events.size() > EVENT_LIMIT;
            List<EventRow> listed = capped ? events.subList(0, EVENT_LIMIT) : events;
            AnalyticsInsightsDto base = compute(fromAt, toAt, clock.instant(), agg, listed, acc, transitions,
                    List.copyOf(accountGroups), anyEver);
            Map<UUID, Instant> lastIrq = new HashMap<>();
            jdbc.query("SELECT group_id, max(occurred_at) FROM spot_group_event WHERE group_id IN " + in
                            + " AND occurred_at >= ? AND occurred_at < ? AND event_type IN"
                            + " ('INTERRUPTION_WARNING','PREEMPTION') GROUP BY group_id",
                    (RowCallbackHandler) rs -> lastIrq.put(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant()),
                    append(ids, fromTs, toTs));
            jdbc.query("SELECT DISTINCT group_id, instance_type FROM spot_group_event WHERE group_id IN " + in
                            + " AND occurred_at >= ? AND occurred_at < ? AND event_type = 'LAUNCH'"
                            + " AND instance_type IS NOT NULL",
                    (RowCallbackHandler) rs -> types.computeIfAbsent(rs.getObject(1, UUID.class), k -> new TreeSet<>())
                            .add(rs.getString(2)), append(ids, fromTs, toTs));
            Map<UUID, Long> fallbacks = new HashMap<>();
            for (Transition t : transitions) {
                if (GroupState.FALLBACK.name().equals(t.toState()) && !t.at().isBefore(fromAt) && t.at().isBefore(toAt)) {
                    fallbacks.merge(t.groupId(), 1L, Long::sum);
                }
            }
            return ok.body(withGroups(base, accountGroups, lastIrq, types, cost == null ? null
                    : cost.range(account, fromAt, toAt), fallbacks));
        }
    }

    /**
     * Interruption and rebalance rows with the type and zone of the instance's LAUNCH row filled in when the event
     * carries only the instance id (the heatmap would otherwise collapse into unknown|unknown).
     */
    private static final String IRQ_CTE = "WITH irq AS (SELECT e.id, e.group_id, e.event_type, e.instance_id,"
            + " COALESCE(e.instance_type, (SELECT l.instance_type FROM spot_group_event l WHERE l.group_id = e.group_id"
            + " AND l.event_type = 'LAUNCH' AND l.instance_id = e.instance_id AND l.instance_type IS NOT NULL"
            + " ORDER BY l.occurred_at DESC LIMIT 1)) AS itype,"
            + " COALESCE(e.zone, (SELECT l.zone FROM spot_group_event l WHERE l.group_id = e.group_id"
            + " AND l.event_type = 'LAUNCH' AND l.instance_id = e.instance_id AND l.zone IS NOT NULL"
            + " ORDER BY l.occurred_at DESC LIMIT 1)) AS izone,"
            + " e.lifecycle, e.failure_class, e.occurred_at, e.source FROM spot_group_event e WHERE e.group_id IN %s"
            + " AND e.occurred_at >= ? AND e.occurred_at < ? AND e.event_type IN"
            + " ('INTERRUPTION_WARNING','PREEMPTION','REBALANCE_RECOMMENDATION')) ";

    /**
     * Every count over the whole range by SQL {@code GROUP BY}, with no row cap, so a KPI always equals the table
     * it summarises. Only the per-cell drill-down (newest {@value #HEAT_EVENT_LIMIT} per type|zone) is a capped read.
     */
    private EventAgg aggregates(String in, Object[] ids, Timestamp fromTs, Timestamp toTs, Map<UUID, SpotGroup> byId) {
        Map<String, long[]> counts = new TreeMap<>();
        Map<String, long[]> heat = new TreeMap<>();
        Object[] args = append(ids, fromTs, toTs);
        jdbc.query(String.format(IRQ_CTE, in) + "SELECT to_char(occurred_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD') AS day,"
                        + " event_type, itype, izone, count(*) FROM irq GROUP BY 1, 2, 3, 4",
                (RowCallbackHandler) rs -> {
                    String type = rs.getString(2);
                    int slot = "REBALANCE_RECOMMENDATION".equals(type) ? 1 : 0;
                    long n = rs.getLong(5);
                    counts.computeIfAbsent(rs.getString(1), k -> new long[2])[slot] += n;
                    String key = (rs.getString(3) == null ? TYPE_NOT_RECORDED : rs.getString(3)) + "|"
                            + (rs.getString(4) == null ? ZONE_NOT_RECORDED : rs.getString(4));
                    heat.computeIfAbsent(key, k -> new long[2])[slot] += n;
                }, args);
        Map<String, List<HeatEvent>> heatEvents = new TreeMap<>();
        jdbc.query(String.format(IRQ_CTE, in) + "SELECT event_type, itype, izone, occurred_at, instance_id, lifecycle,"
                        + " failure_class FROM (SELECT irq.*, row_number() OVER (PARTITION BY itype, izone"
                        + " ORDER BY occurred_at DESC, id DESC) AS rn FROM irq) x WHERE rn <= " + HEAT_EVENT_LIMIT
                        + " ORDER BY occurred_at DESC, id DESC",
                (RowCallbackHandler) rs -> {
                    String type = rs.getString(1);
                    String key = (rs.getString(2) == null ? TYPE_NOT_RECORDED : rs.getString(2)) + "|"
                            + (rs.getString(3) == null ? ZONE_NOT_RECORDED : rs.getString(3));
                    heatEvents.computeIfAbsent(key, k -> new ArrayList<>()).add(new HeatEvent(
                            rs.getTimestamp(4).toInstant(), type, outcome(type, rs.getString(6), rs.getString(7)),
                            rs.getString(5)));
                }, args);
        long[] launch = new long[7]; // spot launches, launch failures, delivered, all rows, capacity, setup, unknown
        // Launches and failures before XamOps managed the group are not counted (PD-21): a never-managed group counts none.
        String since = ManagedSinceReader.subselect("spot_group_event.group_id");
        jdbc.query("SELECT count(*) FILTER (WHERE event_type = 'LAUNCH' AND lower(lifecycle) = 'spot'"
                        + " AND occurred_at >= " + since + "),"
                        + " count(*) FILTER (WHERE event_type = 'LAUNCH_FAILED' AND occurred_at >= " + since + "),"
                        + " count(*) FILTER (WHERE source = 'EVENT'), count(*),"
                        + " count(*) FILTER (WHERE event_type = 'LAUNCH_FAILED' AND occurred_at >= " + since
                        + "   AND failure_code IN " + codeList(LaunchFailureReasons.Bucket.AWS_CAPACITY) + "),"
                        + " count(*) FILTER (WHERE event_type = 'LAUNCH_FAILED' AND occurred_at >= " + since
                        + "   AND failure_code IN " + codeList(LaunchFailureReasons.Bucket.SETUP) + ")"
                        + " FROM spot_group_event"
                        + " WHERE group_id IN " + in + " AND occurred_at >= ? AND occurred_at < ?",
                (RowCallbackHandler) rs -> {
                    for (int i = 0; i < 4; i++) {
                        launch[i] = rs.getLong(i + 1);
                    }
                    launch[4] = rs.getLong(5);
                    launch[5] = rs.getLong(6);
                }, args);
        // Every counted failure with no mapped reason (old rows, unknown messages) is "unknown".
        long unknown = Math.max(0, launch[1] - launch[4] - launch[5]);
        return new EventAgg(counts, heat, heatEvents, launch[0], launch[1], launch[2] > 0, launch[3] > ROW_LIMIT,
                launch[4], launch[5], unknown);
    }

    private static String codeList(LaunchFailureReasons.Bucket bucket) {
        return "(" + LaunchFailureReasons.codesIn(bucket).stream().map(c -> "'" + c + "'")
                .collect(java.util.stream.Collectors.joining(",")) + ")";
    }
    /** The events with a missing type or zone filled from {@code facts} (instance id to {type, zone}). */
    static List<EventRow> enrich(List<EventRow> events, Map<String, String[]> facts) {
        return AnalyticsEventRows.enrich(events, facts);
    }

    private static Object[] append(Object[] ids, Object... more) {
        return AnalyticsEventRows.append(ids, more);
    }

    /** What a received event meant, in words. */
    static String outcome(String type, String lifecycle, String failureClass) {
        return AnalyticsEventRows.outcome(type, lifecycle, failureClass);
    }
    /** One launched instance and when it ended ({@code null}: still running). */
    record Interval(UUID groupId, String instanceType, String lifecycle, Instant start, Instant end) {
    }
    /**
     * One group state entry and when the next state began ({@code null}: current). {@code fromState} is the state the
     * group left; it tells a pause from fallback ({@code PAUSED} from {@code FALLBACK}), which still runs the fallback
     * configuration, from a pause from Spot.
     */
    record Transition(UUID groupId, String toState, Instant at, Instant next, String fromState) {
        Transition(UUID groupId, String toState, Instant at, Instant next) {
            this(groupId, toState, at, next, null);
        }

        /** True while the group runs the On-Demand fallback configuration: FALLBACK, or PAUSED from FALLBACK. */
        boolean onFallback() {
            return GroupState.FALLBACK.name().equals(toState)
                    || (GroupState.PAUSED.name().equals(toState) && GroupState.FALLBACK.name().equals(fromState));
        }
    }

    /**
     * Hours per IST day the groups spent on the fallback configuration, from the state history (intervals in FALLBACK
     * and in PAUSED from FALLBACK), clipped to {@code [from, limit)} and cut at IST midnight. The Fallback card is the
     * sum of these, so a day's shading and the card never disagree.
     */
    static Map<String, Double> fallbackHoursByDay(List<Transition> transitions, Instant from, Instant limit) {
        Map<String, Double> perDay = new TreeMap<>();
        for (Transition t : transitions) {
            if (!t.onFallback()) {
                continue;
            }
            Instant s = t.at().isAfter(from) ? t.at() : from;
            Instant e = t.next() == null || t.next().isAfter(limit) ? limit : t.next();
            Instant cursor = s;
            while (cursor.isBefore(e)) {
                LocalDate day = cursor.atZone(AsDayZone.IST).toLocalDate();
                Instant dayEnd = day.plusDays(1).atStartOfDay(AsDayZone.IST).toInstant();
                Instant segEnd = e.isBefore(dayEnd) ? e : dayEnd;
                perDay.merge(day.toString(), Duration.between(cursor, segEnd).toMillis() / 3_600_000.0, Double::sum);
                cursor = segEnd;
            }
        }
        return perDay;
    }
    /** Pure aggregation over what the queries returned; groups are added by {@link #withGroups}. */

    static AnalyticsInsightsDto compute(Instant from, Instant to, Instant now, List<EventRow> events,
                                        List<Interval> intervals, List<Transition> transitions,
                                        List<SpotGroup> accountGroups, boolean anyEver) {
        IntervalAcc acc = new IntervalAcc(from, now.isBefore(to) ? now : to, to);
        intervals.forEach(acc::add);
        EventAgg agg = aggregate(events);
        return compute(from, to, now, agg.withTruncated(events.size() >= ROW_LIMIT), events, acc, transitions,
                accountGroups, anyEver);
    }

    /** The bucket size for a range of whole IST days: 15 minutes up to 2 days, then 1 hour, 6 hours and 1 day. */
    static int bucketMinutesFor(Instant from, Instant to) {
        long days = Math.max(1, ChronoUnit.DAYS.between(from, to));
        return days <= 2 ? 15 : days <= 7 ? 60 : days <= 31 ? 360 : 1440;
    }

    /**
     * Hours per lifecycle, day, time bucket, type and group, added one launched instance at a time (no list is held).
     * An interval with no recorded lifecycle adds to {@code unclassifiedHours} only, never to Spot or On-Demand.
     */
    static final class IntervalAcc {
        final Instant from;
        final Instant limit;
        final int bucketMinutes;
        final int bucketCount;
        final Map<String, double[]> perDay = new TreeMap<>(); // day -> spot hours, on-demand hours
        final Map<String, Map<String, Double>> mix = new TreeMap<>();
        final Map<UUID, Map<String, double[]>> perGroupDay = new TreeMap<>();
        final double[][] perBucket; // bucket -> spot hours, on-demand hours
        final Map<UUID, double[][]> perGroupBucket = new TreeMap<>();
        double spotHours;
        double odHours;
        double unclassifiedHours;

        /** Buckets cover the whole IST days up to the end of the day of {@code limit}. */
        IntervalAcc(Instant from, Instant limit) {
            this(from, limit, endOfDay(from, limit));
        }

        IntervalAcc(Instant from, Instant limit, Instant to) {
            this.from = from;
            this.limit = limit;
            this.bucketMinutes = bucketMinutesFor(from, to);
            long sizeMs = bucketMinutes * 60_000L;
            this.bucketCount = (int) Math.max(1, (Duration.between(from, to).toMillis() + sizeMs - 1) / sizeMs);
            this.perBucket = new double[bucketCount][2];
        }

        private static Instant endOfDay(Instant from, Instant limit) {
            Instant end = limit.atZone(AsDayZone.IST).toLocalDate().plusDays(1).atStartOfDay(AsDayZone.IST).toInstant();
            Instant min = from.plus(1, ChronoUnit.DAYS);
            return end.isBefore(min) ? min : end;
        }

        void add(Interval iv) {
            Instant s = iv.start().isAfter(from) ? iv.start() : from;
            Instant e = iv.end() == null || iv.end().isAfter(limit) ? limit : iv.end();
            if (!e.isAfter(s)) {
                return;
            }
            String life = iv.lifecycle() == null || iv.lifecycle().isBlank() ? null : iv.lifecycle().toLowerCase();
            String type = iv.instanceType() == null || iv.instanceType().isBlank() ? TYPE_NOT_RECORDED : iv.instanceType();
            double hours = Duration.between(s, e).toMillis() / 3_600_000.0;
            int slot = "spot".equals(life) ? 0 : "on-demand".equals(life) ? 1 : -1;
            if (slot < 0) {
                unclassifiedHours += hours;
                return;
            }
            mix.computeIfAbsent(type, k -> new TreeMap<>()).merge(life, hours, Double::sum);
            if (slot == 0) {
                spotHours += hours;
            } else {
                odHours += hours;
            }
            Instant cursor = s;
            while (cursor.isBefore(e)) {
                LocalDate day = cursor.atZone(AsDayZone.IST).toLocalDate();
                Instant dayEnd = day.plusDays(1).atStartOfDay(AsDayZone.IST).toInstant();
                Instant segEnd = e.isBefore(dayEnd) ? e : dayEnd;
                double h = Duration.between(cursor, segEnd).toMillis() / 3_600_000.0;
                perDay.computeIfAbsent(day.toString(), k -> new double[2])[slot] += h;
                if (iv.groupId() != null) {
                    perGroupDay.computeIfAbsent(iv.groupId(), k -> new TreeMap<>())
                            .computeIfAbsent(day.toString(), k -> new double[2])[slot] += h;
                }
                cursor = segEnd;
            }
            long sizeMs = bucketMinutes * 60_000L;
            int first = (int) (Duration.between(from, s).toMillis() / sizeMs);
            int last = (int) ((Duration.between(from, e).toMillis() - 1) / sizeMs);
            double[][] group = iv.groupId() == null ? null
                    : perGroupBucket.computeIfAbsent(iv.groupId(), k -> new double[bucketCount][2]);
            for (int b = Math.max(0, first); b <= Math.min(last, bucketCount - 1); b++) {
                Instant bs = from.plusMillis(b * sizeMs);
                Instant be = bs.plusMillis(sizeMs);
                Instant os = s.isAfter(bs) ? s : bs;
                Instant oe = e.isBefore(be) ? e : be;
                if (!oe.isAfter(os)) {
                    continue;
                }
                double h = Duration.between(os, oe).toMillis() / 3_600_000.0;
                perBucket[b][slot] += h;
                if (group != null) {
                    group[b][slot] += h;
                }
            }
        }

        /** The average running instances per bucket; the last bucket is averaged over the part already elapsed. */
        List<Bucket> buckets(double[][] hours) {
            List<Bucket> out = new ArrayList<>();
            long sizeMs = bucketMinutes * 60_000L;
            for (int b = 0; b < bucketCount; b++) {
                Instant bs = from.plusMillis(b * sizeMs);
                Instant be = bs.plusMillis(sizeMs);
                double covered = Duration.between(bs, limit.isBefore(be) ? limit : be).toMillis() / 3_600_000.0;
                if (covered <= 0) {
                    break;
                }
                out.add(new Bucket(bs, round3(hours[b][0] / covered), round3(hours[b][1] / covered)));
            }
            return out;
        }
    }

    /** Event-derived counts: interruptions and rebalance per day and per type|zone, launch outcomes. */
    record EventAgg(Map<String, long[]> counts, Map<String, long[]> heat, Map<String, List<HeatEvent>> heatEvents,
                    long spotLaunches, long launchFailures, boolean delivered, boolean truncated,
                    long failuresCapacity, long failuresSetup, long failuresUnknown) {
        EventAgg(Map<String, long[]> counts, Map<String, long[]> heat, Map<String, List<HeatEvent>> heatEvents,
                 long spotLaunches, long launchFailures, boolean delivered, boolean truncated) {
            this(counts, heat, heatEvents, spotLaunches, launchFailures, delivered, truncated, 0, 0, launchFailures);
        }
        EventAgg withTruncated(boolean t) {
            return new EventAgg(counts, heat, heatEvents, spotLaunches, launchFailures, delivered, t,
                    failuresCapacity, failuresSetup, failuresUnknown);
        }
    }

    /** Counts from a list of events (newest first); the controller gets the same numbers from SQL. */
    static EventAgg aggregate(List<EventRow> events) {
        Map<String, long[]> counts = new TreeMap<>(); // day -> interruptions, rebalance
        Map<String, long[]> heat = new TreeMap<>();   // type|zone -> interruptions, rebalance
        Map<String, List<HeatEvent>> heatEvents = new TreeMap<>();
        long spotLaunches = 0;
        long launchFailures = 0;
        long[] byBucket = new long[3]; // capacity, setup, unknown
        for (EventRow ev : events) {
            if ("LAUNCH".equals(ev.eventType()) && "spot".equalsIgnoreCase(ev.lifecycle())) {
                spotLaunches++;
            } else if ("LAUNCH_FAILED".equals(ev.eventType())) {
                launchFailures++;
                byBucket[LaunchFailureReasons.bucketOf(ev.failureCode()).ordinal()]++;
            }
            boolean irq = "INTERRUPTION_WARNING".equals(ev.eventType()) || "PREEMPTION".equals(ev.eventType());
            boolean reb = "REBALANCE_RECOMMENDATION".equals(ev.eventType());
            if (!irq && !reb) {
                continue;
            }
            String day = ev.occurredAt().atZone(AsDayZone.IST).toLocalDate().toString();
            long[] c = counts.computeIfAbsent(day, k -> new long[2]);
            String key = (ev.instanceType() == null ? TYPE_NOT_RECORDED : ev.instanceType()) + "|"
                    + (ev.zone() == null ? ZONE_NOT_RECORDED : ev.zone());
            long[] h = heat.computeIfAbsent(key, k -> new long[2]);
            c[irq ? 0 : 1]++;
            h[irq ? 0 : 1]++;
            List<HeatEvent> he = heatEvents.computeIfAbsent(key, k -> new ArrayList<>());
            if (he.size() < HEAT_EVENT_LIMIT) { // events arrive newest first
                he.add(new HeatEvent(ev.occurredAt(), ev.eventType(), ev.outcome(), ev.instanceId()));
            }
        }
        return new EventAgg(counts, heat, heatEvents, spotLaunches, launchFailures,
                events.stream().anyMatch(e -> "EVENT".equals(e.source())), false, byBucket[0], byBucket[1], byBucket[2]);
    }

    /** {@code shownSource} holds the newest rows that may be listed; every count comes from {@code agg} and {@code acc}. */
    static AnalyticsInsightsDto compute(Instant from, Instant to, Instant now, EventAgg agg,
                                        List<EventRow> shownSource, IntervalAcc acc, List<Transition> transitions,
                                        List<SpotGroup> accountGroups, boolean anyEver) {
        Instant limit = now.isBefore(to) ? now : to;
        Map<String, double[]> perDay = acc.perDay;
        Map<String, Map<String, Double>> mix = acc.mix;
        Map<UUID, Map<String, double[]>> perGroupDay = acc.perGroupDay;
        double spotHours = acc.spotHours;
        double odHours = acc.odHours;
        Map<String, long[]> counts = agg.counts();
        Map<String, long[]> heat = agg.heat();
        Map<String, List<HeatEvent>> heatEvents = agg.heatEvents();
        Map<String, Double> fallbackByDay = fallbackHoursByDay(transitions, from, limit);
        List<Day> days = new ArrayList<>();
        Map<String, Double> coveredByDay = new LinkedHashMap<>();
        for (LocalDate d = from.atZone(AsDayZone.IST).toLocalDate(); d.isBefore(to.atZone(AsDayZone.IST).toLocalDate());
                d = d.plusDays(1)) {
            String key = d.toString();
            Instant ds = d.atStartOfDay(AsDayZone.IST).toInstant();
            Instant de = d.plusDays(1).atStartOfDay(AsDayZone.IST).toInstant();
            double covered = Duration.between(ds, limit.isBefore(de) ? limit : de).toMillis() / 3_600_000.0;
            if (covered <= 0) {
                break;
            }
            double[] v = perDay.getOrDefault(key, new double[2]);
            long[] c = counts.getOrDefault(key, new long[2]);
            days.add(new Day(key, round(v[0] / covered), round(v[1] / covered), c[0], c[1],
                    round(fallbackByDay.getOrDefault(key, 0.0))));
            coveredByDay.put(key, covered);
        }
        List<HeatCell> cells = new ArrayList<>();
        heat.forEach((k, v) -> {
            int bar = k.indexOf('|');
            cells.add(new HeatCell(k.substring(0, bar), k.substring(bar + 1), v[0], v[1],
                    List.copyOf(heatEvents.getOrDefault(k, List.of()))));
        });
        List<MixRow> mixRows = new ArrayList<>();
        mix.forEach((type, byLife) -> byLife.forEach((life, h) -> mixRows.add(new MixRow(type, life, round(h)))));
        mixRows.sort(Comparator.comparingDouble(MixRow::instanceHours).reversed());
        Map<UUID, String> keyById = new HashMap<>();
        accountGroups.forEach(g -> keyById.put(g.getId(), g.getGroupKey()));
        List<GroupSeries> series = new ArrayList<>();
        perGroupDay.forEach((gid, byDay) -> {
            List<GroupDay> gdays = new ArrayList<>();
            coveredByDay.forEach((day, covered) -> {
                double[] v = byDay.getOrDefault(day, new double[2]);
                gdays.add(new GroupDay(day, round(v[0] / covered), round(v[1] / covered)));
            });
            double[][] gb = acc.perGroupBucket.get(gid);
            series.add(new GroupSeries(gid, keyById.getOrDefault(gid, gid.toString()), gdays,
                    gb == null ? List.of() : acc.buckets(gb)));
        });
        series.sort(Comparator.comparing(GroupSeries::groupKey));
        long spotLaunches = agg.spotLaunches();
        long launchFailures = agg.launchFailures();
        List<EventRow> fallbackEvents = AnalyticsEventRows.fallbackRows(transitions, keyById, from, to);
        long entries = fallbackEvents.stream().filter(e -> "FALLBACK_ENTER".equals(e.eventType())).count();
        double fallbackHours = fallbackByDay.values().stream().mapToDouble(Double::doubleValue).sum();
        double total = spotHours + odHours;
        boolean delivered = agg.delivered();
        boolean truncated = agg.truncated();
        List<EventRow> shown = java.util.stream.Stream.concat(shownSource.stream(), fallbackEvents.stream())
                .filter(e -> SHOWN_EVENTS.contains(e.eventType()))
                .sorted(Comparator.comparing(EventRow::occurredAt).reversed().thenComparing(EventRow::id,
                        Comparator.reverseOrder()))
                .limit(EVENT_LIMIT).toList();
        long denominator = spotLaunches + launchFailures;
        long setupDenominator = spotLaunches + agg.failuresSetup() + agg.failuresUnknown();
        return new AnalyticsInsightsDto(from, to, anyEver, delivered, truncated,
                total == 0 ? null : Math.round(spotHours * 1000.0 / total) / 10.0, round(spotHours), round(odHours),
                round(acc.unclassifiedHours), new Fallback(entries, round(fallbackHours)), days, acc.bucketMinutes,
                acc.buckets(acc.perBucket), cells, mixRows, List.of(), shown, spotLaunches,
                launchFailures, denominator == 0 ? null : Math.round(spotLaunches * 1000.0 / denominator) / 10.0, series,
                null, agg.failuresCapacity(), agg.failuresSetup(), agg.failuresUnknown(),
                setupDenominator == 0 ? null : Math.round(spotLaunches * 1000.0 / setupDenominator) / 10.0);
    }
    AnalyticsInsightsDto withGroups(AnalyticsInsightsDto base, List<SpotGroup> accountGroups,
                                            List<EventRow> events, List<Interval> intervals,
                                            com.xammer.cloud.dto.autospotting.v2.CostViewDto.Range range) {
        Map<UUID, Instant> lastIrq = new HashMap<>();
        Map<UUID, Set<String>> types = new HashMap<>();
        for (EventRow ev : events) { // newest first
            if ("INTERRUPTION_WARNING".equals(ev.eventType()) || "PREEMPTION".equals(ev.eventType())) {
                lastIrq.putIfAbsent(ev.groupId(), ev.occurredAt());
            }
            if (ev.instanceType() != null && "LAUNCH".equals(ev.eventType())) {
                types.computeIfAbsent(ev.groupId(), k -> new TreeSet<>()).add(ev.instanceType());
            }
        }
        for (Interval iv : intervals) { // includes instances launched before the range that kept running in it
            addType(types, iv);
        }
        return withGroups(base, accountGroups, lastIrq, types, range);
    }

    private static void addType(Map<UUID, Set<String>> types, Interval iv) {
        if (iv.groupId() != null && iv.instanceType() != null && !iv.instanceType().isBlank()) {
            types.computeIfAbsent(iv.groupId(), k -> new TreeSet<>()).add(iv.instanceType());
        }
    }

    AnalyticsInsightsDto withGroups(AnalyticsInsightsDto base, List<SpotGroup> accountGroups,
                                            Map<UUID, Instant> lastIrq, Map<UUID, Set<String>> types,
                                            com.xammer.cloud.dto.autospotting.v2.CostViewDto.Range range) {
        return withGroups(base, accountGroups, lastIrq, types, range, Map.of());
    }
    AnalyticsInsightsDto withGroups(AnalyticsInsightsDto base, List<SpotGroup> accountGroups,
                                            Map<UUID, Instant> lastIrq, Map<UUID, Set<String>> types,
                                            com.xammer.cloud.dto.autospotting.v2.CostViewDto.Range range,
                                            Map<UUID, Long> fallbacks) {
        List<GroupRow> rows = new ArrayList<>();
        for (SpotGroup g : accountGroups) {
            Long spot = null;
            Long od = null;
            // Only a group the sweep still reads has a current count; a GONE, REVERTED or FAILED group keeps its last
            // stored counts forever, so they are not shown (null reads as "not tracked", never 0).
            try {
                if (g.getState() != null && SWEPT.contains(g.getState()) && g.getLastCapacity() != null && !g.getLastCapacity().isBlank()) {
                    JsonNode n = mapper.readTree(g.getLastCapacity());
                    spot = n.hasNonNull("spot") ? n.get("spot").asLong() : null;
                    od = n.hasNonNull("onDemand") ? n.get("onDemand").asLong() : null;
                }
            } catch (Exception e) {
                // an unreadable capacity JSON reads as "not known", never 0
            }
            rows.add(new GroupRow(g.getId(), g.getGroupKey(), g.getState() == null ? null : g.getState().name(),
                    List.copyOf(types.getOrDefault(g.getId(), Set.of())), spot, od, lastIrq.get(g.getId()),
                    com.xammer.cloud.dto.autospotting.v2.GroupStateView.of(g).inFallback(), g.getLastReconciledAt(),
                    com.xammer.cloud.dto.autospotting.v2.GroupStateView.of(g), fallbacks.getOrDefault(g.getId(), 0L)));
        }
        rows.sort(Comparator.comparing(GroupRow::groupKey));
        return new AnalyticsInsightsDto(base.from(), base.to(), base.hasEvents(), base.eventsDelivered(),
                base.truncated(), base.spotShare(), base.spotHours(), base.onDemandHours(), base.unclassifiedHours(),
                base.fallback(), base.days(), base.bucketMinutes(), base.buckets(), base.heatmap(), base.mix(), rows, base.events(), base.spotLaunches(), base.launchFailures(),
                base.successRate(), base.groupSeries(), range, base.launchFailuresCapacity(), base.launchFailuresSetup(),
                base.launchFailuresUnknown(), base.setupSuccessRate());
    }
    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
