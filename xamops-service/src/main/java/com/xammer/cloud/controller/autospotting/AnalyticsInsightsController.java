package com.xammer.cloud.controller.autospotting;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.Day;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.GroupDay;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.GroupSeries;
import com.xammer.cloud.service.autospotting.cost.AutoSpottingCostService;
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
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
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
 * {@code requireAccess}. The range rules are those of {@link AnalyticsController} (whole UTC days, at most 92).
 */
@RestController
@RequestMapping("/api/autospotting/v2")
public class AnalyticsInsightsController {
    static final int EVENT_LIMIT = 200;
    /** Above this many events in the range the tab says only the newest are listed; no count is capped. */
    static final int ROW_LIMIT = 20_000;
    static final int HEAT_EVENT_LIMIT = 20;
    private static final String UNKNOWN = "unknown";
    private static final Set<String> SHOWN_EVENTS = Set.of("INTERRUPTION_WARNING", "PREEMPTION",
            "REBALANCE_RECOMMENDATION", "LAUNCH", "TERMINATE", "LAUNCH_FAILED", "FALLBACK_ENTER", "FALLBACK_EXIT");
    private final CloudAccountAccessService access;
    private final SpotGroupRepository groups;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final AutoSpottingCostService cost;
    @Autowired
    public AnalyticsInsightsController(CloudAccountAccessService access, SpotGroupRepository groups, JdbcTemplate jdbc,
                                       @Qualifier("objectMapper") ObjectMapper mapper, AutoSpottingCostService cost) {
        this(access, groups, jdbc, mapper, Clock.systemUTC(), cost);
    }
    AnalyticsInsightsController(CloudAccountAccessService access, SpotGroupRepository groups, JdbcTemplate jdbc,
                                ObjectMapper mapper, Clock clock, AutoSpottingCostService cost) {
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
        LocalDate end = to != null ? to : LocalDate.now(clock.withZone(ZoneOffset.UTC));
        LocalDate start = from != null ? from : end.minusDays(AnalyticsController.DEFAULT_DAYS - 1L);
        if (start.isAfter(end)) {
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CHECK_FAILED",
                    "The start date must not be after the end date.");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > AnalyticsController.MAX_DAYS) {
            throw new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CHECK_FAILED",
                    "The range can be at most " + AnalyticsController.MAX_DAYS + " days.");
        }
        try (AutoSpottingMdc.Scope ignored = AutoSpottingMdc.builder().cloudAccountId(account.getId()).open()) {
            Instant fromAt = start.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant toAt = end.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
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
            // The newest rows for the event list: the only capped read, one past the cap tells "more exist".
            List<EventRow> events = jdbc.query("SELECT id, group_id, event_type, instance_id, instance_type, zone,"
                            + " lifecycle, failure_class, occurred_at, source FROM spot_group_event WHERE group_id IN " + in
                            + " AND occurred_at >= ? AND occurred_at < ? AND event_type IN " + SHOWN_IN
                            + " ORDER BY occurred_at DESC, id DESC LIMIT " + (EVENT_LIMIT + 1),
                    (rs, i) -> eventRow(rs, byId), append(ids, fromTs, toTs));
            events = withLaunchFacts(events, in, ids);
            EventAgg agg = aggregates(in, ids, fromTs, toTs, byId);
            boolean anyEver = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM spot_group_event"
                    + " WHERE group_id IN " + in + ")", Boolean.class, ids));
            IntervalAcc acc = new IntervalAcc(fromAt, clock.instant().isBefore(toAt) ? clock.instant() : toAt);
            Map<UUID, Set<String>> types = new HashMap<>();
            jdbc.query("SELECT l.group_id, l.instance_type, l.lifecycle, l.occurred_at,"
                            + " min(t.occurred_at) FROM spot_group_event l LEFT JOIN spot_group_event t"
                            + " ON t.group_id = l.group_id AND t.instance_id = l.instance_id"
                            + " AND t.event_type = 'TERMINATE' AND t.occurred_at >= l.occurred_at"
                            + " WHERE l.group_id IN " + in + " AND l.event_type = 'LAUNCH' AND l.instance_id IS NOT NULL"
                            + " AND l.occurred_at < ? GROUP BY l.id, l.group_id, l.instance_type, l.lifecycle, l.occurred_at"
                            + " HAVING min(t.occurred_at) IS NULL OR min(t.occurred_at) >= ?",
                    (RowCallbackHandler) rs -> {
                        Timestamp ended = rs.getTimestamp(5);
                        Interval iv = new Interval(rs.getObject("group_id", UUID.class), rs.getString("instance_type"),
                                rs.getString("lifecycle"), rs.getTimestamp("occurred_at").toInstant(),
                                ended == null ? null : ended.toInstant());
                        acc.add(iv);
                        addType(types, iv);
                    }, append(ids, toTs, fromTs));
            List<Transition> transitions = jdbc.query("SELECT group_id, to_state, effective_at, LEAD(effective_at)"
                            + " OVER (PARTITION BY group_id ORDER BY effective_at, id) FROM spot_group_transition"
                            + " WHERE group_id IN " + in,
                    (rs, i) -> {
                        Timestamp next = rs.getTimestamp(4);
                        return new Transition(rs.getObject("group_id", UUID.class), rs.getString("to_state"), rs.getTimestamp("effective_at").toInstant(),
                                next == null ? null : next.toInstant());
                    }, ids);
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
            return ok.body(withGroups(base, accountGroups, lastIrq, types, cost == null ? null
                    : cost.range(account, fromAt, toAt)));
        }
    }

    private static final String SHOWN_IN = "('INTERRUPTION_WARNING','PREEMPTION','REBALANCE_RECOMMENDATION','LAUNCH',"
            + "'TERMINATE','LAUNCH_FAILED','FALLBACK_ENTER','FALLBACK_EXIT')";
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

    private static EventRow eventRow(java.sql.ResultSet rs, Map<UUID, SpotGroup> byId) throws java.sql.SQLException {
        UUID gid = rs.getObject("group_id", UUID.class);
        String type = rs.getString("event_type");
        return new EventRow(rs.getLong("id"), rs.getTimestamp("occurred_at").toInstant(), gid,
                byId.get(gid).getGroupKey(), type, outcome(type, rs.getString("lifecycle"),
                rs.getString("failure_class")), rs.getString("instance_id"),
                rs.getString("instance_type"), rs.getString("zone"), rs.getString("lifecycle"), rs.getString("source"));
    }

    /**
     * Every count over the whole range by SQL {@code GROUP BY}, with no row cap, so a KPI always equals the table
     * it summarises. Only the per-cell drill-down (newest {@value #HEAT_EVENT_LIMIT} per type|zone) is a capped read.
     */
    private EventAgg aggregates(String in, Object[] ids, Timestamp fromTs, Timestamp toTs, Map<UUID, SpotGroup> byId) {
        Map<String, long[]> counts = new TreeMap<>();
        Map<String, long[]> heat = new TreeMap<>();
        Object[] args = append(ids, fromTs, toTs);
        jdbc.query(String.format(IRQ_CTE, in) + "SELECT to_char(occurred_at AT TIME ZONE 'UTC', 'YYYY-MM-DD') AS day,"
                        + " event_type, itype, izone, count(*) FROM irq GROUP BY 1, 2, 3, 4",
                (RowCallbackHandler) rs -> {
                    String type = rs.getString(2);
                    int slot = "REBALANCE_RECOMMENDATION".equals(type) ? 1 : 0;
                    long n = rs.getLong(5);
                    counts.computeIfAbsent(rs.getString(1), k -> new long[2])[slot] += n;
                    String key = (rs.getString(3) == null ? UNKNOWN : rs.getString(3)) + "|"
                            + (rs.getString(4) == null ? UNKNOWN : rs.getString(4));
                    heat.computeIfAbsent(key, k -> new long[2])[slot] += n;
                }, args);
        Map<String, List<HeatEvent>> heatEvents = new TreeMap<>();
        jdbc.query(String.format(IRQ_CTE, in) + "SELECT event_type, itype, izone, occurred_at, instance_id, lifecycle,"
                        + " failure_class FROM (SELECT irq.*, row_number() OVER (PARTITION BY itype, izone"
                        + " ORDER BY occurred_at DESC, id DESC) AS rn FROM irq) x WHERE rn <= " + HEAT_EVENT_LIMIT
                        + " ORDER BY occurred_at DESC, id DESC",
                (RowCallbackHandler) rs -> {
                    String type = rs.getString(1);
                    String key = (rs.getString(2) == null ? UNKNOWN : rs.getString(2)) + "|"
                            + (rs.getString(3) == null ? UNKNOWN : rs.getString(3));
                    heatEvents.computeIfAbsent(key, k -> new ArrayList<>()).add(new HeatEvent(
                            rs.getTimestamp(4).toInstant(), type, outcome(type, rs.getString(6), rs.getString(7)),
                            rs.getString(5)));
                }, args);
        long[] launch = new long[4]; // spot launches, launch failures, delivered, all rows
        jdbc.query("SELECT count(*) FILTER (WHERE event_type = 'LAUNCH' AND lower(lifecycle) = 'spot'),"
                        + " count(*) FILTER (WHERE event_type = 'LAUNCH_FAILED'),"
                        + " count(*) FILTER (WHERE source = 'EVENT'), count(*) FROM spot_group_event"
                        + " WHERE group_id IN " + in + " AND occurred_at >= ? AND occurred_at < ?",
                (RowCallbackHandler) rs -> {
                    for (int i = 0; i < 4; i++) {
                        launch[i] = rs.getLong(i + 1);
                    }
                }, args);
        return new EventAgg(counts, heat, heatEvents, launch[0], launch[1], launch[2] > 0, launch[3] > ROW_LIMIT);
    }

    /**
     * Interruption and rebalance events from AWS carry only the instance id; take the type and zone from the
     * instance's LAUNCH row so the heatmap does not collapse into unknown|unknown. Read failure keeps the rows as is.
     */
    private List<EventRow> withLaunchFacts(List<EventRow> events, String in, Object[] ids) {
        java.util.Set<String> missing = new java.util.LinkedHashSet<>();
        for (EventRow e : events) {
            if (e.instanceId() != null && (e.instanceType() == null || e.zone() == null)
                    && ("INTERRUPTION_WARNING".equals(e.eventType()) || "REBALANCE_RECOMMENDATION".equals(e.eventType()))) {
                missing.add(e.instanceId());
            }
        }
        if (missing.isEmpty()) {
            return events;
        }
        try {
            String inst = "(" + String.join(",", java.util.Collections.nCopies(missing.size(), "?")) + ")";
            Map<String, String[]> facts = new java.util.HashMap<>();
            jdbc.query("SELECT instance_id, instance_type, zone FROM spot_group_event WHERE group_id IN " + in
                            + " AND event_type = 'LAUNCH' AND instance_id IN " + inst + " ORDER BY occurred_at",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                        String[] f = facts.computeIfAbsent(rs.getString(1), k -> new String[2]);
                        if (rs.getString(2) != null) {
                            f[0] = rs.getString(2);
                        }
                        if (rs.getString(3) != null) {
                            f[1] = rs.getString(3);
                        }
                    }, append(ids, missing.toArray()));
            return enrich(events, facts);
        } catch (Exception e) {
            return events;
        }
    }

    /** The events with a missing type or zone filled from {@code facts} (instance id to {type, zone}). */
    static List<EventRow> enrich(List<EventRow> events, Map<String, String[]> facts) {
        List<EventRow> out = new ArrayList<>(events.size());
        for (EventRow e : events) {
            String[] f = e.instanceId() == null ? null : facts.get(e.instanceId());
            if (f == null || (e.instanceType() != null && e.zone() != null)) {
                out.add(e);
                continue;
            }
            out.add(new EventRow(e.id(), e.occurredAt(), e.groupId(), e.groupKey(), e.eventType(), e.outcome(),
                    e.instanceId(), e.instanceType() == null ? f[0] : e.instanceType(),
                    e.zone() == null ? f[1] : e.zone(), e.lifecycle(), e.source()));
        }
        return out;
    }

    private static Object[] append(Object[] ids, Object... more) {
        Object[] out = java.util.Arrays.copyOf(ids, ids.length + more.length);
        System.arraycopy(more, 0, out, ids.length, more.length);
        return out;
    }
    /** What a received event meant, in words. */
    static String outcome(String type, String lifecycle, String failureClass) {
        return switch (type) {
            case "INTERRUPTION_WARNING" -> "Interruption warning (2 minutes notice)";
            case "PREEMPTION" -> "Preempted";
            case "REBALANCE_RECOMMENDATION" -> "Rebalance recommended";
            case "LAUNCH" -> "spot".equalsIgnoreCase(lifecycle) ? "Spot instance launched"
                    : "on-demand".equalsIgnoreCase(lifecycle) ? "On-Demand instance launched" : "Instance launched";
            case "TERMINATE" -> "Instance terminated";
            case "FALLBACK_ENTER" -> "Fell back to On-Demand";
            case "FALLBACK_EXIT" -> "Back on Spot";
            case "LAUNCH_FAILED" -> "Launch failed" + (failureClass == null ? "" : " (" + failureClass + ")");
            default -> type;
        };
    }
    /** One launched instance and when it ended ({@code null}: still running). */
    record Interval(UUID groupId, String instanceType, String lifecycle, Instant start, Instant end) {
    }
    /** One group state entry and when the next state began ({@code null}: current). */
    record Transition(UUID groupId, String toState, Instant at, Instant next) {
    }
    /** Pure aggregation over what the queries returned; groups are added by {@link #withGroups}. */

    static AnalyticsInsightsDto compute(Instant from, Instant to, Instant now, List<EventRow> events,
                                        List<Interval> intervals, List<Transition> transitions,
                                        List<SpotGroup> accountGroups, boolean anyEver) {
        IntervalAcc acc = new IntervalAcc(from, now.isBefore(to) ? now : to);
        intervals.forEach(acc::add);
        EventAgg agg = aggregate(events);
        return compute(from, to, now, agg.withTruncated(events.size() >= ROW_LIMIT), events, acc, transitions,
                accountGroups, anyEver);
    }

    /** Hours per lifecycle, day, type and group, added one launched instance at a time (no list is held). */
    static final class IntervalAcc {
        final Instant from;
        final Instant limit;
        final Map<String, double[]> perDay = new TreeMap<>(); // day -> spot hours, on-demand hours
        final Map<String, Map<String, Double>> mix = new TreeMap<>();
        final Map<UUID, Map<String, double[]>> perGroupDay = new TreeMap<>();
        double spotHours;
        double odHours;

        IntervalAcc(Instant from, Instant limit) {
            this.from = from;
            this.limit = limit;
        }

        void add(Interval iv) {
            Instant s = iv.start().isAfter(from) ? iv.start() : from;
            Instant e = iv.end() == null || iv.end().isAfter(limit) ? limit : iv.end();
            if (!e.isAfter(s)) {
                return;
            }
            String life = iv.lifecycle() == null || iv.lifecycle().isBlank() ? UNKNOWN : iv.lifecycle().toLowerCase();
            String type = iv.instanceType() == null || iv.instanceType().isBlank() ? UNKNOWN : iv.instanceType();
            double hours = Duration.between(s, e).toMillis() / 3_600_000.0;
            mix.computeIfAbsent(type, k -> new TreeMap<>()).merge(life, hours, Double::sum);
            if ("spot".equals(life)) {
                spotHours += hours;
            } else if ("on-demand".equals(life)) {
                odHours += hours;
            }
            Instant cursor = s;
            while (cursor.isBefore(e)) {
                Instant dayStart = cursor.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
                Instant dayEnd = dayStart.plus(1, ChronoUnit.DAYS);
                Instant segEnd = e.isBefore(dayEnd) ? e : dayEnd;
                double h = Duration.between(cursor, segEnd).toMillis() / 3_600_000.0;
                double[] d = perDay.computeIfAbsent(dayStart.toString().substring(0, 10), k -> new double[2]);
                double[] gd = iv.groupId() == null ? null : perGroupDay.computeIfAbsent(iv.groupId(), k -> new TreeMap<>())
                        .computeIfAbsent(dayStart.toString().substring(0, 10), k -> new double[2]);
                if ("spot".equals(life)) {
                    d[0] += h;
                    if (gd != null) {
                        gd[0] += h;
                    }
                } else if ("on-demand".equals(life)) {
                    d[1] += h;
                    if (gd != null) {
                        gd[1] += h;
                    }
                }
                cursor = segEnd;
            }
        }
    }

    /** Event-derived counts: interruptions and rebalance per day and per type|zone, launch outcomes. */
    record EventAgg(Map<String, long[]> counts, Map<String, long[]> heat, Map<String, List<HeatEvent>> heatEvents,
                    long spotLaunches, long launchFailures, boolean delivered, boolean truncated) {
        EventAgg withTruncated(boolean t) {
            return new EventAgg(counts, heat, heatEvents, spotLaunches, launchFailures, delivered, t);
        }
    }

    /** Counts from a list of events (newest first); the controller gets the same numbers from SQL. */
    static EventAgg aggregate(List<EventRow> events) {
        Map<String, long[]> counts = new TreeMap<>(); // day -> interruptions, rebalance
        Map<String, long[]> heat = new TreeMap<>();   // type|zone -> interruptions, rebalance
        Map<String, List<HeatEvent>> heatEvents = new TreeMap<>();
        long spotLaunches = 0;
        long launchFailures = 0;
        for (EventRow ev : events) {
            if ("LAUNCH".equals(ev.eventType()) && "spot".equalsIgnoreCase(ev.lifecycle())) {
                spotLaunches++;
            } else if ("LAUNCH_FAILED".equals(ev.eventType())) {
                launchFailures++;
            }
            boolean irq = "INTERRUPTION_WARNING".equals(ev.eventType()) || "PREEMPTION".equals(ev.eventType());
            boolean reb = "REBALANCE_RECOMMENDATION".equals(ev.eventType());
            if (!irq && !reb) {
                continue;
            }
            String day = ev.occurredAt().toString().substring(0, 10);
            long[] c = counts.computeIfAbsent(day, k -> new long[2]);
            String key = (ev.instanceType() == null ? UNKNOWN : ev.instanceType()) + "|"
                    + (ev.zone() == null ? UNKNOWN : ev.zone());
            long[] h = heat.computeIfAbsent(key, k -> new long[2]);
            c[irq ? 0 : 1]++;
            h[irq ? 0 : 1]++;
            List<HeatEvent> he = heatEvents.computeIfAbsent(key, k -> new ArrayList<>());
            if (he.size() < HEAT_EVENT_LIMIT) { // events arrive newest first
                he.add(new HeatEvent(ev.occurredAt(), ev.eventType(), ev.outcome(), ev.instanceId()));
            }
        }
        return new EventAgg(counts, heat, heatEvents, spotLaunches, launchFailures,
                events.stream().anyMatch(e -> "EVENT".equals(e.source())), false);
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
        List<Day> days = new ArrayList<>();
        Map<String, Double> coveredByDay = new LinkedHashMap<>();
        for (LocalDate d = from.atZone(ZoneOffset.UTC).toLocalDate(); d.isBefore(to.atZone(ZoneOffset.UTC).toLocalDate());
                d = d.plusDays(1)) {
            String key = d.toString();
            Instant ds = d.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant de = ds.plus(1, ChronoUnit.DAYS);
            double covered = Duration.between(ds, limit.isBefore(de) ? limit : de).toMillis() / 3_600_000.0;
            if (covered <= 0) {
                break;
            }
            double[] v = perDay.getOrDefault(key, new double[2]);
            long[] c = counts.getOrDefault(key, new long[2]);
            days.add(new Day(key, round(v[0] / covered), round(v[1] / covered), c[0], c[1]));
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
            series.add(new GroupSeries(gid, keyById.getOrDefault(gid, gid.toString()), gdays));
        });
        series.sort(Comparator.comparing(GroupSeries::groupKey));
        long spotLaunches = agg.spotLaunches();
        long launchFailures = agg.launchFailures();
        List<EventRow> fallbackEvents = new ArrayList<>();
        long synthetic = 0;
        long entries = 0;
        double fallbackHours = 0;
        for (Transition t : transitions) {
            if (!GroupState.FALLBACK.name().equals(t.toState())) {
                continue;
            }
            String gkey = keyById.getOrDefault(t.groupId(), "");
            if (!t.at().isBefore(from) && t.at().isBefore(to)) {
                entries++;
                fallbackEvents.add(new EventRow(--synthetic, t.at(), t.groupId(), gkey, "FALLBACK_ENTER",
                        outcome("FALLBACK_ENTER", null, null), null, null, null, null, "TRANSITION"));
            }
            if (t.next() != null && !t.next().isBefore(from) && t.next().isBefore(to)) {
                fallbackEvents.add(new EventRow(--synthetic, t.next(), t.groupId(), gkey, "FALLBACK_EXIT",
                        outcome("FALLBACK_EXIT", null, null), null, null, null, null, "TRANSITION"));
            }
            Instant s = t.at().isAfter(from) ? t.at() : from;
            Instant e = t.next() == null || t.next().isAfter(limit) ? limit : t.next();
            if (e.isAfter(s)) {
                fallbackHours += Duration.between(s, e).toMillis() / 3_600_000.0;
            }
        }
        double total = spotHours + odHours;
        boolean delivered = agg.delivered();
        boolean truncated = agg.truncated();
        List<EventRow> shown = java.util.stream.Stream.concat(shownSource.stream(), fallbackEvents.stream())
                .filter(e -> SHOWN_EVENTS.contains(e.eventType()))
                .sorted(Comparator.comparing(EventRow::occurredAt).reversed().thenComparing(EventRow::id,
                        Comparator.reverseOrder()))
                .limit(EVENT_LIMIT).toList();
        long denominator = spotLaunches + launchFailures;
        return new AnalyticsInsightsDto(from, to, anyEver, delivered, truncated,
                total == 0 ? null : Math.round(spotHours * 1000.0 / total) / 10.0, round(spotHours), round(odHours),
                new Fallback(entries, round(fallbackHours)), days, cells, mixRows, List.of(), shown, spotLaunches,
                launchFailures, denominator == 0 ? null : Math.round(spotLaunches * 1000.0 / denominator) / 10.0, series,
                null);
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
        List<GroupRow> rows = new ArrayList<>();
        for (SpotGroup g : accountGroups) {
            Long spot = null;
            Long od = null;
            try {
                if (g.getLastCapacity() != null && !g.getLastCapacity().isBlank()) {
                    JsonNode n = mapper.readTree(g.getLastCapacity());
                    spot = n.hasNonNull("spot") ? n.get("spot").asLong() : null;
                    od = n.hasNonNull("onDemand") ? n.get("onDemand").asLong() : null;
                }
            } catch (Exception e) {
                // an unreadable capacity JSON reads as "not known", never 0
            }
            rows.add(new GroupRow(g.getId(), g.getGroupKey(), g.getState() == null ? null : g.getState().name(),
                    List.copyOf(types.getOrDefault(g.getId(), Set.of())), spot, od, lastIrq.get(g.getId()),
                    g.getState() == GroupState.FALLBACK));
        }
        rows.sort(Comparator.comparing(GroupRow::groupKey));
        return new AnalyticsInsightsDto(base.from(), base.to(), base.hasEvents(), base.eventsDelivered(),
                base.truncated(), base.spotShare(), base.spotHours(), base.onDemandHours(), base.fallback(), base.days(),
                base.heatmap(), base.mix(), rows, base.events(), base.spotLaunches(), base.launchFailures(),
                base.successRate(), base.groupSeries(), range);
    }
    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
