package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.service.autospotting.core.AsDayZone;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsEventsPageDto;
import com.xammer.cloud.dto.autospotting.v2.AnalyticsInsightsDto.EventRow;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.cost.ManagedSinceReader;
import com.xammer.cloud.service.autospotting.obs.AutoSpottingMdc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code GET /api/autospotting/v2/accounts/{accountId}/analytics/events?from&to&page&size}: the received events of the
 * Analytics tab, one page at a time, newest first. Same tenancy ({@code requireAccess}), range rules and no-store as
 * the insights endpoint. At most the newest {@value #MAX_EVENTS} events of the range can be paged; {@code capped}
 * says the range holds more. Read only, no cloud call.
 */
@RestController
@RequestMapping("/api/autospotting/v2")
public class AnalyticsEventsController {
    static final int MAX_EVENTS = 2000;
    static final int DEFAULT_SIZE = 25;
    static final int MAX_SIZE = 100;
    private final CloudAccountAccessService access;
    private final SpotGroupRepository groups;
    private final JdbcTemplate jdbc;
    private final ManagedSinceReader managed;
    private final Clock clock;

    @Autowired
    public AnalyticsEventsController(CloudAccountAccessService access, SpotGroupRepository groups, JdbcTemplate jdbc,
                                     ManagedSinceReader managed) {
        this(access, groups, jdbc, managed, Clock.systemUTC());
    }

    AnalyticsEventsController(CloudAccountAccessService access, SpotGroupRepository groups, JdbcTemplate jdbc,
                              ManagedSinceReader managed, Clock clock) {
        this.access = access;
        this.groups = groups;
        this.jdbc = jdbc;
        this.managed = managed;
        this.clock = clock;
    }

    @GetMapping("/accounts/{accountId}/analytics/events")
    public ResponseEntity<AnalyticsEventsPageDto> events(
            @PathVariable Long accountId,
            @RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "" + DEFAULT_SIZE) int size,
            @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = access.requireAccess(user, accountId);
        LocalDate[] range = AnalyticsEventRows.range(from, to, clock);
        int pageSize = Math.max(1, Math.min(MAX_SIZE, size));
        int pageNo = Math.max(0, page);
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        try (AutoSpottingMdc.Scope ignored = AutoSpottingMdc.builder().cloudAccountId(account.getId()).open()) {
            Instant fromAt = range[0].atStartOfDay(AsDayZone.IST).toInstant();
            Instant toAt = range[1].plusDays(1).atStartOfDay(AsDayZone.IST).toInstant();
            List<SpotGroup> accountGroups = groups.findByCloudAccountId(account.getId());
            if (accountGroups.isEmpty()) {
                return ok.body(new AnalyticsEventsPageDto(pageNo, pageSize, 0, false, List.of()));
            }
            Map<UUID, SpotGroup> byId = new LinkedHashMap<>();
            accountGroups.forEach(g -> byId.put(g.getId(), g));
            String in = AnalyticsEventRows.inList(byId.size());
            Object[] ids = byId.keySet().toArray();
            Map<UUID, Instant> since = managed.forGroups(byId.keySet());
            List<EventRow> rows = jdbc.query(AnalyticsEventRows.COLUMNS + " WHERE group_id IN " + in
                            + " AND occurred_at >= ? AND occurred_at < ? AND event_type IN " + AnalyticsEventRows.SHOWN_IN
                            + " ORDER BY occurred_at DESC, id DESC LIMIT " + (MAX_EVENTS + 1),
                    (rs, i) -> AnalyticsEventRows.row(rs, byId, since),
                    AnalyticsEventRows.append(ids, Timestamp.from(fromAt), Timestamp.from(toAt)));
            rows = AnalyticsEventRows.withLaunchFacts(jdbc, rows, in, ids);
            Map<UUID, String> keyById = new LinkedHashMap<>();
            accountGroups.forEach(g -> keyById.put(g.getId(), g.getGroupKey()));
            List<EventRow> merged = new ArrayList<>(rows);
            merged.addAll(AnalyticsEventRows.fallbackRows(AnalyticsEventRows.transitions(jdbc, in, ids), keyById,
                    fromAt, toAt));
            merged.sort(Comparator.comparing(EventRow::occurredAt).reversed().thenComparing(EventRow::id,
                    Comparator.reverseOrder()));
            boolean capped = merged.size() > MAX_EVENTS;
            List<EventRow> all = capped ? merged.subList(0, MAX_EVENTS) : merged;
            int start = (int) Math.min((long) pageNo * pageSize, all.size());
            int end = Math.min(all.size(), start + pageSize);
            return ok.body(new AnalyticsEventsPageDto(pageNo, pageSize, all.size(), capped,
                    new ArrayList<>(all.subList(start, end))));
        }
    }
}
