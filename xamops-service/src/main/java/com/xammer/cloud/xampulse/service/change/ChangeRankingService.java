package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.insight.TopologyService;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.Placement;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.Rows;
import com.xammer.cloud.xampulse.service.query.TenantScopedQueryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The stored changes around one incident of one account, ranked by {@link WhatChangedService#rankChanges}. This class
 * places each change relative to the incident's hosts (same host, a service running on them, their Auto Scaling
 * group, their region) and counts how often the same kind of change preceded an earlier incident of the account.
 *
 * <p>The account is only ever the argument, taken by the caller from a stored incident or a routed alert; every
 * ClickHouse read is scoped to it through {@link QueryScopeFactory#forStoredIncident}. A lookup that fails only lowers
 * the placement or the history factor: it never fails the ranking.
 *
 * <p>When on-demand change sources are wired ({@link ChangeSourceReader}: AWS CloudTrail), their changes for the same
 * account, window and the hosts' regions are merged with the stored ones (one per change id) before ranking, with the
 * same weights. What they could not read comes back as {@link IncidentChanges#notes()}, never as a failure.
 */
@Service("xpChangeRankingService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeRankingService {

    private static final Logger log = LoggerFactory.getLogger(ChangeRankingService.class);
    /** Most services looked up in the span data per ranking. */
    static final int MAX_SERVICES = 10;
    /** How far back earlier incidents count as history (the query range limit). */
    static final Duration HISTORY = Duration.ofDays(30);
    static final int HISTORY_INCIDENTS = 200;
    private static final String ASG_ARN_PART = "autoScalingGroupName/";
    /** Most regions an on-demand lookup reads (the hosts' regions first). */
    static final int MAX_LOOKUP_REGIONS = 3;

    /**
     * The ranked changes for one incident.
     *
     * @param from       start of the window read (first alert minus the lookback)
     * @param to         end of the window read (first alert plus 5 min, at most now)
     * @param considered changes read in the window before ranking
     * @param notes      changes that could not be read, e.g. "AWS changes could not be read: ..." (empty when none)
     */
    public record IncidentChanges(Instant firstAlertAt, Instant from, Instant to, int considered, List<RankedChange> changes,
                                  List<String> notes) {
        public IncidentChanges {
            notes = notes == null ? List.of() : List.copyOf(notes);
        }
        public IncidentChanges(Instant firstAlertAt, Instant from, Instant to, int considered, List<RankedChange> changes) {
            this(firstAlertAt, from, to, considered, changes, List.of());
        }
    }

    private final ChangeQueryService changes;
    private final WhatChangedService ranker;
    private final QueryScopeFactory scopes;
    private final ClickHouseExecutor executor;
    private final XpAgentRepository agents;
    private final XpIncidentRepository incidents;
    private final Duration lookback;
    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();
    private TopologyService topology;
    private ChangeSourceReader live;

    public ChangeRankingService(ChangeQueryService changes, WhatChangedService ranker, QueryScopeFactory scopes,
                                ClickHouseExecutor executor, XpAgentRepository agents, XpIncidentRepository incidents,
                                @Value("${xampulse.changes.lookback-minutes:120}") long lookbackMinutes) {
        this.changes = changes;
        this.ranker = ranker;
        this.scopes = scopes;
        this.executor = executor;
        this.agents = agents;
        this.incidents = incidents;
        this.lookback = Duration.ofMinutes(Math.max(1, lookbackMinutes));
    }

    @Autowired(required = false)
    public void setTopology(TopologyService topology) {
        this.topology = topology;
    }

    @Autowired(required = false)
    public void setLiveChanges(ChangeSourceReader live) {
        this.live = live;
    }
    public Duration lookback() {
        return lookback;
    }

    /**
     * Ranks the account's changes from {@code firstAlertAt - lookback} to {@code firstAlertAt + 5 min} (at most now).
     * Changes without a host are read too, so account-wide changes can be listed.
     *
     * @param hosts             the incident's instance ids (may be empty)
     * @param excludeIncidentId the incident being explained, never counted as its own history (may be null)
     */
    public IncidentChanges rankForAccount(Long accountId, List<String> hosts, Instant firstAlertAt, Instant now,
                                          Long excludeIncidentId, int limit) {
        return rankForAccount(accountId, hosts, firstAlertAt, now, excludeIncidentId, limit, false);
    }
    /**
     * As {@link #rankForAccount(Long, List, Instant, Instant, Long, int)}; {@code forAlert} (the chat alert, on the
     * alert evaluator thread) never calls or waits for the on-demand sources: it uses only an answer they already
     * cached for the same window, so the alert is sent as fast as without them.
     */
    public IncidentChanges rankForAccount(Long accountId, List<String> hosts, Instant firstAlertAt, Instant now,
                                          Long excludeIncidentId, int limit, boolean forAlert) {
        Instant from = firstAlertAt.minus(lookback);
        Instant to = firstAlertAt.plus(WhatChangedService.AFTER_FIRST_ALERT);
        if (now != null && now.isBefore(to)) {
            to = now;
        }
        if (to.isBefore(from.plusSeconds(60))) {
            to = from.plusSeconds(60);
        }
        QueryScope scope = scopes.forStoredIncident(accountId, from, to, List.of());
        List<ChangeEvent> candidates = changes.changesInScope(scope, ChangeQueryService.MAX_CHANGES);
        Set<String> hostSet = new LinkedHashSet<>();
        if (hosts != null) {
            hosts.stream().filter(h -> h != null && !h.isBlank()).forEach(hostSet::add);
        }
        List<String> notes = List.of();
        if (live != null) {
            try {
                List<String> regions = lookupRegions(accountId, hostSet);
                Instant lookupFrom = lookupStart(from);
                Instant lookupTo = lookupEnd(firstAlertAt, to);
                // A chat alert never waits for CloudTrail: it takes only what a lookup already cached (and what is
                // stored in xp_changes, read above); the incident card's lookup fills the cache.
                ChangeSourceReader.Outcome o = forAlert ? live.peek(accountId, regions, lookupFrom, lookupTo)
                        : live.read(accountId, regions, lookupFrom, lookupTo, false);
                candidates = merge(candidates, o.changes(), accountId, from, to);
                notes = o.notes();
            } catch (RuntimeException e) {
                log.warn("XamPulse on-demand changes skipped: {}", e.getClass().getSimpleName());
            }
        }
        Mapper mapper = new Mapper(accountId, hostSet, scope);
        History history = new History(accountId, firstAlertAt, excludeIncidentId, candidates);
        List<RankedChange> ranked = ranker.rankChanges(firstAlertAt, lookback, candidates, mapper::place, history::factor, limit);
        return new IncidentChanges(firstAlertAt, from, to, candidates.size(), ranked, notes);
    }
    /**
     * The start of the on-demand lookup: the window start rounded down to the minute, so the incident card, XamAI and
     * the chat alert of one incident (whose first alert times differ by seconds) ask the same window.
     */
    static Instant lookupStart(Instant from) {
        return Instant.ofEpochSecond(Math.floorDiv(from.getEpochSecond(), 60) * 60);
    }
    /**
     * The end of the on-demand lookup: the ranking window's end rounded up to the minute, so the same incident asks
     * the same window (and hits the cache) within a minute; once 5 minutes after the first alert (rounded up to the
     * minute) have passed it is fixed.
     */
    static Instant lookupEnd(Instant firstAlertAt, Instant to) {
        Instant cap = ceilMinute(firstAlertAt.plus(WhatChangedService.AFTER_FIRST_ALERT));
        Instant up = ceilMinute(to);
        return up.isAfter(cap) ? cap : up;
    }
    private static Instant ceilMinute(Instant t) {
        long s = t.getEpochSecond();
        return Instant.ofEpochSecond(s % 60 == 0 && t.getNano() == 0 ? s : (Math.floorDiv(s, 60) + 1) * 60);
    }
    /** Stored changes plus on-demand ones of the same account in the window, one per change id, newest first. */
    static List<ChangeEvent> merge(List<ChangeEvent> stored, List<ChangeEvent> found, Long accountId, Instant from, Instant to) {
        if (found == null || found.isEmpty()) {
            return stored;
        }
        Map<String, ChangeEvent> byId = new java.util.LinkedHashMap<>();
        for (ChangeEvent c : stored) {
            byId.putIfAbsent(c.changeId(), c);
        }
        for (ChangeEvent c : found) {
            if (accountId.equals(c.accountId()) && c.ts() != null && !c.ts().isBefore(from) && !c.ts().isAfter(to)) {
                byId.putIfAbsent(c.changeId(), c);
            }
        }
        List<ChangeEvent> out = new ArrayList<>(byId.values());
        out.sort(java.util.Comparator.comparing(ChangeEvent::ts).reversed());
        return out.size() > ChangeQueryService.MAX_CHANGES ? List.copyOf(out.subList(0, ChangeQueryService.MAX_CHANGES)) : out;
    }
    /**
     * The regions to look changes up in: the incident hosts' regions, else the regions the account's agents report
     * (most hosts first), at most {@link #MAX_LOOKUP_REGIONS}. Empty when none is known (the source then uses its
     * default region). A failed lookup gives none.
     */
    private List<String> lookupRegions(Long accountId, Set<String> hosts) {
        try {
            Map<String, Integer> hostRegions = new java.util.LinkedHashMap<>();
            Map<String, Integer> all = new java.util.LinkedHashMap<>();
            for (XpAgent a : agents.findByCloudAccountId(accountId)) {
                if (!accountId.equals(a.getCloudAccountId()) || a.getRegion() == null || a.getRegion().isBlank()) {
                    continue;
                }
                all.merge(a.getRegion(), 1, Integer::sum);
                if (hosts.contains(a.getInstanceId())) {
                    hostRegions.merge(a.getRegion(), 1, Integer::sum);
                }
            }
            Map<String, Integer> pick = hostRegions.isEmpty() ? all : hostRegions;
            return pick.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .limit(MAX_LOOKUP_REGIONS).map(Map.Entry::getKey).toList();
        } catch (RuntimeException e) {
            log.warn("XamPulse change lookup regions failed: {}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    /** Places changes for one ranking; each lookup runs at most once and a failed one counts as no match. */
    private final class Mapper {
        private final Long accountId;
        private final Set<String> hosts;
        private final QueryScope scope;
        private final Map<String, Boolean> serviceOnHosts = new HashMap<>();
        private Set<String> asgNames;
        private Set<String> hostRegions;
        private boolean hostRegionsFailed;

        Mapper(Long accountId, Set<String> hosts, QueryScope scope) {
            this.accountId = accountId;
            this.hosts = hosts;
            this.scope = scope;
        }

        Placement place(ChangeEvent c) {
            if (!hosts.isEmpty()) {
                if (c.resources().stream().anyMatch(hosts::contains)) {
                    return new Placement("HOST", 1.0);
                }
                if (c.service() != null && !c.service().isBlank() && serviceRunsOnHosts(c.service())) {
                    return new Placement("SERVICE", 0.85);
                }
                Set<String> asgs = asgNames();
                if (!asgs.isEmpty() && c.resources().stream().anyMatch(r -> inGroup(r, asgs))) {
                    return new Placement("TIER", 0.7);
                }
            }
            if ("IAM".equals(c.category())) {
                return new Placement("ACCOUNT", 0.2);
            }
            String region = c.region() == null ? "" : c.region();
            if (region.isBlank()) {
                return new Placement("ACCOUNT_REGION", 0.3);
            }
            Set<String> regions = hostRegions();
            if (regions.contains(region)) {
                return new Placement("REGION", 0.3);
            }
            if (regions.isEmpty() && !hostRegionsFailed) {
                // No host region to compare with (no hosts, or none reported one): as placed as a change without a
                // region, so a pipeline that sends its region does not rank lower. A failed lookup still falls to OTHER.
                return new Placement("ACCOUNT_REGION", 0.3);
            }
            return Placement.OTHER;
        }

        private boolean serviceRunsOnHosts(String service) {
            Boolean known = serviceOnHosts.get(service);
            if (known != null) {
                return known;
            }
            if (serviceOnHosts.size() >= MAX_SERVICES) {
                return false;
            }
            boolean on = false;
            try {
                for (Map<String, Object> row : executor.query(builder.apmServicePlaces(scope, service))) {
                    if (hosts.contains(Rows.s(row, "instance_id"))) {
                        on = true;
                        break;
                    }
                }
            } catch (RuntimeException e) {
                log.warn("XamPulse change placement: service lookup failed: {}", e.getClass().getSimpleName());
            }
            serviceOnHosts.put(service, on);
            return on;
        }

        private Set<String> asgNames() {
            if (asgNames == null) {
                asgNames = new HashSet<>();
                if (topology != null) {
                    try {
                        for (Ec2FactsService.PeerKey k : topology.keys(accountId, hosts).values()) {
                            if (k != null && k.autoScalingGroup() != null && !k.autoScalingGroup().isBlank()) {
                                asgNames.add(k.autoScalingGroup());
                            }
                        }
                    } catch (RuntimeException e) {
                        log.warn("XamPulse change placement: Auto Scaling group lookup failed: {}", e.getClass().getSimpleName());
                        asgNames.clear();
                    }
                }
            }
            return asgNames;
        }

        private Set<String> hostRegions() {
            if (hostRegions == null) {
                hostRegions = new HashSet<>();
                if (!hosts.isEmpty()) {
                    try {
                        for (XpAgent a : agents.findByCloudAccountId(accountId)) {
                            if (accountId.equals(a.getCloudAccountId()) && hosts.contains(a.getInstanceId())
                                    && a.getRegion() != null && !a.getRegion().isBlank()) {
                                hostRegions.add(a.getRegion());
                            }
                        }
                    } catch (RuntimeException e) {
                        log.warn("XamPulse change placement: host region lookup failed: {}", e.getClass().getSimpleName());
                        hostRegions.clear();
                        hostRegionsFailed = true;
                    }
                }
            }
            return hostRegions;
        }
    }

    private static boolean inGroup(String resource, Set<String> asgNames) {
        for (String name : asgNames) {
            if (resource.equals(name) || resource.endsWith(ASG_ARN_PART + name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * How often a change like this one (same category, and the same service or a shared resource) was followed within
     * the lookback by an earlier incident of the same account in the last 30 days: {@code min(1, count/3)}. Loaded once
     * per ranking, on first use; any failure gives 0.
     */
    private final class History {
        private final Long accountId;
        private final Instant firstAlertAt;
        private final Long excludeIncidentId;
        private final List<ChangeEvent> candidates;
        private List<Instant> priorOpenedAt;
        private List<ChangeQueryService.HistoryChange> stored;

        History(Long accountId, Instant firstAlertAt, Long excludeIncidentId, List<ChangeEvent> candidates) {
            this.accountId = accountId;
            this.firstAlertAt = firstAlertAt;
            this.excludeIncidentId = excludeIncidentId;
            this.candidates = candidates;
        }

        double factor(ChangeEvent c) {
            try {
                load();
                if (priorOpenedAt.isEmpty() || stored.isEmpty()) {
                    return 0.0;
                }
                int count = 0;
                for (Instant opened : priorOpenedAt) {
                    if (stored.stream().anyMatch(h -> alike(c, h) && !opened.isBefore(h.ts()) && !opened.isAfter(h.ts().plus(lookback)))) {
                        count++;
                    }
                }
                return Math.min(1.0, count / 3.0);
            } catch (RuntimeException e) {
                log.warn("XamPulse change history failed: {}", e.getClass().getSimpleName());
                return 0.0;
            }
        }

        private void load() {
            if (priorOpenedAt != null) {
                return;
            }
            priorOpenedAt = List.of();
            stored = List.of();
            Instant since = firstAlertAt.minus(HISTORY);
            List<Instant> opened = new ArrayList<>();
            for (XpIncident i : incidents.findByCloudAccountIdIn(List.of(accountId),
                    PageRequest.of(0, HISTORY_INCIDENTS, Sort.by(Sort.Direction.DESC, "openedAt"))).getContent()) {
                if (accountId.equals(i.getCloudAccountId()) && !Objects.equals(i.getId(), excludeIncidentId)
                        && i.getOpenedAt() != null && i.getOpenedAt().isAfter(since) && i.getOpenedAt().isBefore(firstAlertAt)) {
                    opened.add(i.getOpenedAt());
                }
            }
            if (opened.isEmpty()) {
                return;
            }
            Set<String> categories = new LinkedHashSet<>();
            candidates.forEach(c -> categories.add(c.category()));
            QueryScope scope = scopes.forStoredIncident(accountId, since, firstAlertAt, List.of());
            List<ChangeQueryService.HistoryChange> rows = changes.history(scope, categories);
            stored = rows;
            priorOpenedAt = List.copyOf(opened);
        }

        private static boolean alike(ChangeEvent c, ChangeQueryService.HistoryChange h) {
            if (h.changeId().equals(c.changeId()) || !h.category().equals(c.category())) {
                return false;
            }
            if (c.service() != null && !c.service().isBlank() && c.service().equals(h.service())) {
                return true;
            }
            return !c.resources().isEmpty() && h.resources().stream().anyMatch(c.resources()::contains);
        }
    }
}
