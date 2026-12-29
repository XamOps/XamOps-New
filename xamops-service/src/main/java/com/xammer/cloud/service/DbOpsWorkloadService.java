package com.xammer.cloud.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.DbAgentConfig;
import com.xammer.cloud.domain.DbAgentDataCache;
import com.xammer.cloud.domain.DbAgentMetricsHistory;
import com.xammer.cloud.dto.dbops.AgentActiveSessionMinuteDto;
import com.xammer.cloud.dto.dbops.AgentActiveSessionsDto;
import com.xammer.cloud.dto.dbops.AgentQuerySampleDto;
import com.xammer.cloud.dto.dbops.AgentQueryStatDto;
import com.xammer.cloud.dto.dbops.QueryStatCounter;
import com.xammer.cloud.repository.DbAgentConfigRepository;
import com.xammer.cloud.repository.DbAgentDataCacheRepository;
import com.xammer.cloud.repository.DbAgentMetricsHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Workload reads for the DBOps drawer that need the agent's history rather than its latest push:
 * load over time (average active sessions by wait, statement and user), statement totals for a time
 * window, and sample statements.
 *
 * <p>Every read is per agent and per database (dsnAlias), so two databases behind one account are
 * never added together. A read that fails throws; the controller turns that into a 500 so the page
 * can say the data could not be loaded instead of showing an empty chart.
 */
@Service
public class DbOpsWorkloadService {

    private static final Logger logger = LoggerFactory.getLogger(DbOpsWorkloadService.class);

    public static final String ACTIVE_SESSIONS_TYPE = "db-active-sessions";
    public static final String SAMPLES_TYPE = "db-query-samples";
    /** Points per chart; longer ranges are averaged into wider buckets to stay near this. */
    static final int TARGET_POINTS = 360;
    /** Statements and users named per chart; the rest are summed under "(other)". */
    static final int TOP_SERIES = 10;
    private static final DateTimeFormatter ISO_Z = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

    private final DbAgentConfigRepository agentRepository;
    private final DbAgentDataCacheRepository cacheRepository;
    private final DbAgentMetricsHistoryRepository historyRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${xamops.dbops.metrics-history.retention-days:30}")
    private int retentionDays = 30;

    public DbOpsWorkloadService(DbAgentConfigRepository agentRepository,
                                DbAgentDataCacheRepository cacheRepository,
                                DbAgentMetricsHistoryRepository historyRepository) {
        this.agentRepository = agentRepository;
        this.cacheRepository = cacheRepository;
        this.historyRepository = historyRepository;
    }

    int clampHours(int hours) {
        return Math.max(1, Math.min(hours, Math.max(1, retentionDays) * 24));
    }

    static String isoZ(LocalDateTime utc) {
        return utc == null ? null : utc.format(ISO_Z);
    }

    // ── Load over time ──────────────────────────────────────────────────────────

    public List<AgentActiveSessionsDto> getActiveSessions(CloudAccount account, int hours) throws Exception {
        int h = clampHours(hours);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime since = now.minusHours(h);
        int bucket = Math.max(1, (int) Math.ceil(h * 60.0 / TARGET_POINTS));
        List<AgentActiveSessionsDto> out = new ArrayList<>();
        for (DbAgentConfig agent : agentRepository.findByCloudAccountId(account.getId())) {
            List<DbAgentMetricsHistory> rows = historyRepository
                    .findByDbAgentIdAndDataTypeAndCollectedAtAfterOrderByCollectedAtAsc(agent.getId(), ACTIVE_SESSIONS_TYPE, since);
            Map<String, List<AgentActiveSessionMinuteDto>> byDb = new LinkedHashMap<>();
            for (DbAgentMetricsHistory row : rows) {
                List<AgentActiveSessionMinuteDto> minutes = objectMapper.readValue(row.getDataJson(),
                        new TypeReference<List<AgentActiveSessionMinuteDto>>() {});
                for (AgentActiveSessionMinuteDto m : minutes) {
                    if (m.getMinute() == null || m.getSamples() <= 0) continue;
                    LocalDateTime at = parseUtc(m.getMinute());
                    if (at == null || at.isBefore(since)) continue;
                    byDb.computeIfAbsent(m.getDsnAlias() == null ? "" : m.getDsnAlias(), k -> new ArrayList<>()).add(m);
                }
            }
            for (Map.Entry<String, List<AgentActiveSessionMinuteDto>> e : byDb.entrySet()) {
                List<AgentActiveSessionMinuteDto> minutes = e.getValue();
                AgentActiveSessionsDto dto = new AgentActiveSessionsDto();
                dto.setAgentName(agent.getAgentName());
                dto.setDsnAlias(e.getKey());
                dto.setDbEngine(minutes.get(0).getDbEngine());
                dto.setDbHost(minutes.get(0).getDbHost());
                dto.setBucketMinutes(bucket);
                dto.setPoints(downsample(minutes, bucket));
                out.add(dto);
            }
        }
        return out;
    }

    /**
     * Averages minutes into buckets of {@code bucket} minutes, weighting each minute by its number of
     * reads, then keeps the top statements and users across the whole range and folds the rest into
     * "(other)" in every point, so a chart has at most {@link #TOP_SERIES} + 1 series per slice.
     */
    static List<AgentActiveSessionMinuteDto> downsample(List<AgentActiveSessionMinuteDto> minutes, int bucket) {
        TreeMap<Long, List<AgentActiveSessionMinuteDto>> buckets = new TreeMap<>();
        for (AgentActiveSessionMinuteDto m : minutes) {
            LocalDateTime at = parseUtc(m.getMinute());
            if (at == null) continue;
            long minuteOfEpoch = at.toEpochSecond(ZoneOffset.UTC) / 60;
            long start = Math.floorDiv(minuteOfEpoch, bucket) * bucket;
            buckets.computeIfAbsent(start, k -> new ArrayList<>()).add(m);
        }
        List<AgentActiveSessionMinuteDto> points = new ArrayList<>();
        for (Map.Entry<Long, List<AgentActiveSessionMinuteDto>> b : buckets.entrySet()) {
            AgentActiveSessionMinuteDto first = b.getValue().get(0);
            AgentActiveSessionMinuteDto p = new AgentActiveSessionMinuteDto();
            p.setDsnAlias(first.getDsnAlias());
            p.setDbEngine(first.getDbEngine());
            p.setDbHost(first.getDbHost());
            p.setMinute(isoZ(LocalDateTime.ofEpochSecond(b.getKey() * 60, 0, ZoneOffset.UTC)));
            int samples = 0;
            double total = 0;
            Map<String, Double> wait = new HashMap<>(), event = new HashMap<>(), query = new HashMap<>(), user = new HashMap<>();
            for (AgentActiveSessionMinuteDto m : b.getValue()) {
                int n = m.getSamples();
                samples += n;
                total += m.getTotal() * n;
                addWeighted(wait, m.getByWait(), n);
                addWeighted(event, m.getByEvent(), n);
                addWeighted(query, m.getByQuery(), n);
                addWeighted(user, m.getByUser(), n);
            }
            p.setSamples(samples);
            p.setTotal(round3(total / samples));
            p.setByWait(divide(wait, samples));
            p.setByEvent(divide(event, samples));
            p.setByQuery(divide(query, samples));
            p.setByUser(divide(user, samples));
            points.add(p);
        }
        foldToTop(points, AgentActiveSessionMinuteDto::getByQuery, AgentActiveSessionMinuteDto::setByQuery, "(other)");
        foldToTop(points, AgentActiveSessionMinuteDto::getByUser, AgentActiveSessionMinuteDto::setByUser, "(other)");
        foldToTop(points, AgentActiveSessionMinuteDto::getByEvent, AgentActiveSessionMinuteDto::setByEvent, "Other");
        return points;
    }

    private static void addWeighted(Map<String, Double> into, Map<String, Double> from, int weight) {
        if (from == null) return;
        from.forEach((k, v) -> into.merge(k, (v == null ? 0 : v) * weight, Double::sum));
    }

    private static Map<String, Double> divide(Map<String, Double> sums, int n) {
        Map<String, Double> out = new LinkedHashMap<>();
        sums.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .forEach(e -> out.put(e.getKey(), round3(e.getValue() / n)));
        return out;
    }

    private static void foldToTop(List<AgentActiveSessionMinuteDto> points,
                                  java.util.function.Function<AgentActiveSessionMinuteDto, Map<String, Double>> get,
                                  java.util.function.BiConsumer<AgentActiveSessionMinuteDto, Map<String, Double>> set,
                                  String rest) {
        Map<String, Double> overall = new HashMap<>();
        for (AgentActiveSessionMinuteDto p : points) get.apply(p).forEach((k, v) -> overall.merge(k, v, Double::sum));
        Set<String> keep = new HashSet<>();
        overall.entrySet().stream()
                .filter(e -> !rest.equals(e.getKey()))
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(TOP_SERIES)
                .forEach(e -> keep.add(e.getKey()));
        for (AgentActiveSessionMinuteDto p : points) {
            Map<String, Double> folded = new LinkedHashMap<>();
            double other = 0;
            for (Map.Entry<String, Double> e : get.apply(p).entrySet()) {
                if (keep.contains(e.getKey())) folded.put(e.getKey(), e.getValue());
                else other += e.getValue();
            }
            if (other > 0) folded.put(rest, round3(other));
            set.accept(p, folded);
        }
    }

    // ── Statement totals for a time window ──────────────────────────────────────

    /**
     * The statements of the latest push with their counters turned into the change since the start
     * of the window. The baseline is the newest history row at or before the window start; without
     * one the earliest row inside the window is used and the result is marked partial. A statement
     * missing from the baseline is taken from its first sighting inside the window, or from zero
     * when the baseline held fewer statements than the top-list limit (so it really was absent).
     * Statements with no calls in the window are left out.
     */
    public List<AgentQueryStatDto> getQueryStatsWindow(CloudAccount account, int hours) throws Exception {
        int h = clampHours(hours);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime since = now.minusHours(h);
        List<AgentQueryStatDto> out = new ArrayList<>();
        for (DbAgentConfig agent : agentRepository.findByCloudAccountId(account.getId())) {
            Optional<DbAgentDataCache> latestOpt = cacheRepository.findByDbAgentIdAndDataType(agent.getId(), "db-query-stats");
            if (latestOpt.isEmpty()) continue;
            DbAgentDataCache latest = latestOpt.get();
            List<AgentQueryStatDto> stats = objectMapper.readValue(latest.getDataJson(), new TypeReference<List<AgentQueryStatDto>>() {});
            if (stats.isEmpty()) continue;
            String end = isoZ(latest.getCollectedAt());
            if (latest.getCollectedAt() != null && latest.getCollectedAt().isBefore(since)) {
                continue; // nothing collected inside the window
            }

            Optional<DbAgentMetricsHistory> baselineRow = historyRepository
                    .findFirstByDbAgentIdAndDataTypeAndCollectedAtLessThanEqualOrderByCollectedAtDesc(agent.getId(), QueryStatCounter.HISTORY_TYPE, since);
            List<DbAgentMetricsHistory> inWindow = null;
            boolean historyShort = baselineRow.isEmpty();
            DbAgentMetricsHistory base = baselineRow.orElse(null);
            if (base == null) {
                inWindow = historyRepository.findByDbAgentIdAndDataTypeAndCollectedAtAfterOrderByCollectedAtAsc(agent.getId(), QueryStatCounter.HISTORY_TYPE, since);
                if (!inWindow.isEmpty()) base = inWindow.get(0);
            }
            Map<String, QueryStatCounter> baseline = base == null ? Map.of() : counters(base);
            String start = base == null ? null : isoZ(base.getCollectedAt());
            int baselineSize = baseline.size();
            int limitSeen = stats.size();

            Map<String, QueryStatCounter> firstSighting = null;
            for (AgentQueryStatDto s : stats) {
                String key = QueryStatCounter.key(s);
                QueryStatCounter b = baseline.get(key);
                boolean partial = historyShort;
                if (b == null && base != null && baselineSize >= limitSeen) {
                    // The baseline list was full, so this statement may only have been below the cut.
                    if (firstSighting == null) {
                        if (inWindow == null) {
                            inWindow = historyRepository.findByDbAgentIdAndDataTypeAndCollectedAtAfterOrderByCollectedAtAsc(agent.getId(), QueryStatCounter.HISTORY_TYPE, since);
                        }
                        firstSighting = firstSightings(inWindow, latest.getCollectedAt());
                    }
                    b = firstSighting.get(key);
                    partial = true;
                }
                AgentQueryStatDto w = windowed(s, b);
                w.setWindowStart(start);
                w.setWindowEnd(end);
                w.setWindowPartial(partial || w.isWindowPartial());
                w.setCollectedAt(end);
                if (w.getCallCount() > 0) out.add(w);
            }
        }
        out.sort(Comparator.comparingDouble(AgentQueryStatDto::getTotalTimeSeconds).reversed());
        return out;
    }

    private Map<String, QueryStatCounter> counters(DbAgentMetricsHistory row) throws Exception {
        List<QueryStatCounter> list = objectMapper.readValue(row.getDataJson(), new TypeReference<List<QueryStatCounter>>() {});
        Map<String, QueryStatCounter> out = new HashMap<>();
        for (QueryStatCounter c : list) if (c.k != null) out.putIfAbsent(c.k, c);
        return out;
    }

    /** First counters seen for each statement in rows before {@code before} (the latest push itself excluded). */
    private Map<String, QueryStatCounter> firstSightings(List<DbAgentMetricsHistory> rows, LocalDateTime before) throws Exception {
        Map<String, QueryStatCounter> out = new HashMap<>();
        for (DbAgentMetricsHistory r : rows) {
            if (before != null && !r.getCollectedAt().isBefore(before)) break;
            for (Map.Entry<String, QueryStatCounter> e : counters(r).entrySet()) out.putIfAbsent(e.getKey(), e.getValue());
        }
        return out;
    }

    /** Copy of {@code s} with cumulative counters replaced by the change since {@code b} (null = since zero). */
    static AgentQueryStatDto windowed(AgentQueryStatDto s, QueryStatCounter b) {
        AgentQueryStatDto w = new AgentQueryStatDto();
        w.setDsnAlias(s.getDsnAlias());
        w.setDbEngine(s.getDbEngine());
        w.setDbHost(s.getDbHost());
        w.setQueryDigest(s.getQueryDigest());
        w.setQueryId(s.getQueryId());
        w.setNoIndexUsed(s.isNoIndexUsed());
        w.setMaxTimeSeconds(s.getMaxTimeSeconds()); // a maximum cannot be differenced; it is since the reset
        boolean reset = b != null && s.getCallCount() < b.c;
        if (b == null || reset) {
            w.setCallCount(s.getCallCount());
            w.setTotalTimeSeconds(s.getTotalTimeSeconds());
            w.setRowsSent(s.getRowsSent());
            w.setRowsExamined(s.getRowsExamined());
            w.setSharedBlksHit(s.getSharedBlksHit());
            w.setSharedBlksRead(s.getSharedBlksRead());
            w.setLockTimeSeconds(s.getLockTimeSeconds());
            w.setCounterReset(reset);
            w.setWindowPartial(reset);
        } else {
            w.setCallCount(s.getCallCount() - b.c);
            w.setTotalTimeSeconds(Math.max(0, s.getTotalTimeSeconds() - b.t));
            w.setRowsSent(Math.max(0, s.getRowsSent() - b.r));
            w.setRowsExamined(Math.max(0, s.getRowsExamined() - b.x));
            w.setSharedBlksHit(Math.max(0, s.getSharedBlksHit() - b.h));
            w.setSharedBlksRead(Math.max(0, s.getSharedBlksRead() - b.b));
            w.setLockTimeSeconds(Math.max(0, s.getLockTimeSeconds() - b.l));
        }
        w.setAvgTimeSeconds(w.getCallCount() > 0 ? w.getTotalTimeSeconds() / w.getCallCount() : 0);
        return w;
    }

    // ── Sample statements ───────────────────────────────────────────────────────

    public List<AgentQuerySampleDto> getQuerySamples(CloudAccount account) throws Exception {
        List<AgentQuerySampleDto> out = new ArrayList<>();
        for (DbAgentConfig agent : agentRepository.findByCloudAccountId(account.getId())) {
            Optional<DbAgentDataCache> row = cacheRepository.findByDbAgentIdAndDataType(agent.getId(), SAMPLES_TYPE);
            if (row.isEmpty()) continue;
            out.addAll(objectMapper.readValue(row.get().getDataJson(), new TypeReference<List<AgentQuerySampleDto>>() {}));
        }
        out.sort(Comparator.comparing((AgentQuerySampleDto s) -> s.getSeenAt() == null ? "" : s.getSeenAt()).reversed());
        return out;
    }

    // ── helpers ─────────────────────────────────────────────────────────────────

    static LocalDateTime parseUtc(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try {
            return OffsetDateTime.parse(iso).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime().truncatedTo(ChronoUnit.SECONDS);
        } catch (Exception e) {
            try {
                return LocalDateTime.parse(iso).truncatedTo(ChronoUnit.SECONDS);
            } catch (Exception e2) {
                logger.debug("unparseable time {}", iso);
                return null;
            }
        }
    }

    static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
