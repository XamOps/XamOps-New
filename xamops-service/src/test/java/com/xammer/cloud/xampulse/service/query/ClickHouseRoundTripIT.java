package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.config.ClickHouseConnections;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.service.alert.PredefinedHostSignalsAccess;
import com.xammer.cloud.xampulse.service.insight.EventWriter;
import com.xammer.cloud.xampulse.service.platform.JdbcClickHouseMutations;
import com.xammer.cloud.xampulse.service.platform.JdbcClickHouseWrites;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Round trip against a REAL ClickHouse (deploy/xampulse/docker-compose.yml after scripts/apply-schema.sh).
 * Skips cleanly when nothing is listening or credentials are not available.
 *
 * <p>Run: {@code mvn -pl xamops-service test -Dtest=ClickHouseRoundTripIT -Dgroups=containers -Dsurefire.excludedGroups=}
 * Environment: {@code XAMPULSE_IT_CLICKHOUSE_URL} (default jdbc:clickhouse://127.0.0.1:8123/xampulse),
 * {@code XP_CH_READER_PASSWORD}, {@code XP_CH_WRITER_PASSWORD} (or deploy/xampulse/.env).
 */
@Tag("containers")
class ClickHouseRoundTripIT {

    private static final long T1 = 9_000_001L;
    private static final long T2 = 9_000_002L;
    /** Backtest data has its own tenant: its counters must not add to other tests' unfiltered reads. */
    private static final long T3 = 9_000_003L;
    /** The two-host APM data has its own tenant too: its call between hosts must not add to other tests' unfiltered maps. */
    private static final long T4 = 9_000_004L;

    private static ClickHouseConnections connections;
    private static ClickHouseExecutor executor;
    private static JdbcClickHouseMutations mutations;
    private static String url;
    private static String readerUser;
    private static String readerPassword;

    private final TenantScopedQueryBuilder builder = new TenantScopedQueryBuilder();

    @BeforeAll
    static void connect() {
        url = System.getenv().getOrDefault("XAMPULSE_IT_CLICKHOUSE_URL", "jdbc:clickhouse://127.0.0.1:8123/xampulse");
        Map<String, String> env = new HashMap<>(readDotEnv());
        env.putAll(System.getenv());
        readerUser = env.getOrDefault("XP_CH_READER_USER", "xp_reader");
        readerPassword = env.get("XP_CH_READER_PASSWORD");
        String writerUser = env.getOrDefault("XP_CH_WRITER_USER", "xp_writer");
        String writerPassword = env.get("XP_CH_WRITER_PASSWORD");
        assumeTrue(readerPassword != null && writerPassword != null, "ClickHouse credentials not provided: skipping");
        assumeTrue(reachable(url), "ClickHouse not reachable at the IT url: skipping");

        XamPulseProperties props = new XamPulseProperties();
        props.getClickhouse().setUrl(url);
        props.getClickhouse().setReaderUser(readerUser);
        props.getClickhouse().setReaderPassword(readerPassword);
        props.getClickhouse().setWriterUser(writerUser);
        props.getClickhouse().setWriterPassword(writerPassword);
        connections = new ClickHouseConnections(props.getClickhouse());
        executor = new ClickHouseExecutor(new JdbcClickHouseGateway(connections), props);
        mutations = new JdbcClickHouseMutations(connections);
    }

    @AfterAll
    static void cleanup() throws Exception {
        if (connections != null) {
            try {
                mutations.execute("ALTER TABLE xp_events DELETE WHERE tenant_id IN (?, ?, ?, ?)", List.of(T1, T2, T3, T4));
                for (String t : List.of("xp_metric_points", "xp_metrics_1m", "xp_metrics_5m", "xp_metrics_1h", "xp_spans", "xp_span_stats_1m", "xp_span_callers_1m", "xp_logs", "xp_dns_names", "xp_changes")) {
                    mutations.execute("ALTER TABLE " + t + " DELETE WHERE tenant_id IN (?, ?, ?, ?)", List.of(T1, T2, T3, T4));
                }
                for (String t : List.of("xp_land_metrics_sum", "xp_land_metrics_gauge", "xp_land_traces", "xp_land_logs")) {
                    mutations.execute("ALTER TABLE " + t + " DELETE WHERE ResourceAttributes['xp.tenant_id'] IN (?, ?, ?, ?)",
                            List.of(String.valueOf(T1), String.valueOf(T2), String.valueOf(T3), String.valueOf(T4)));
                }
            } finally {
                connections.close();
            }
        }
    }

    /**
     * Counters the way hostmetrics sends them: cumulative, per device, scraped every 30 s. ens5 receives exactly
     * 1,000 B/s on top of a large lifetime total and restarts from zero between samples 11 and 12 (a reboot); an idle
     * bridge holds a big constant total and lo stays at zero. The old {@code (max - min) / step} read the bridge's
     * total minus lo's zero (about 3.3 GB/s here); the rate must be exactly 1,000 B/s, the restart minute (whose
     * increase is unknown) must be absent rather than a spike, a dip or a negative value, and adding all devices must
     * still give 1,000 B/s.
     */
    @Test
    void counterRateIsWorkedOutPerSeriesAndSurvivesARestart() throws Exception {
        long base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(30 * 60).getEpochSecond();
        String insert = "INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, "
                + "AggregationTemporality, IsMonotonic) SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-rate'), "
                + "'system.network.io', map('device', ?, 'direction', 'receive'), toDateTime64(? + number * 30, 9, 'UTC'), "
                + "%s, 2, true FROM numbers(21)";
        String tenant = String.valueOf(T1);
        mutations.execute(insert.formatted("if(number < 12, toFloat64(500000000000 + number * 30000), toFloat64(15000) + (toFloat64(number) - 12) * 30000)"),
                List.of(tenant, "ens5", base));
        mutations.execute(insert.formatted("toFloat64(200000000000)"), List.of(tenant, "br-idle", base));
        mutations.execute(insert.formatted("toFloat64(0)"), List.of(tenant, "lo", base));

        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(base + 60), Instant.ofEpochSecond(base + 600));
        TenantScopedQueryBuilder.MetricPlan plan = TenantScopedQueryBuilder.planMetric(scope, null);
        assertEquals(60, plan.stepSec());
        MetricSpec ens5 = new MetricSpec("system.network.io", "rate", List.of("direction"),
                List.of(new MetricSpec.LabelFilter("direction", "=", "receive"), new MetricSpec.LabelFilter("device", "=~", "ens[0-9]+")));
        Map<Long, Double> perMinute = awaitSeries(scope, ens5, plan, 8);
        assertEquals(8, perMinute.size(), "minutes 1..9 except the restart minute 6: " + perMinute);
        assertFalse(perMinute.containsKey(base + 6 * 60), "the restart minute has no measurable increase");
        perMinute.forEach((t, v) -> assertEquals(1000.0, v, 1e-6, "minute " + (t - base) / 60));

        MetricSpec allDevices = new MetricSpec("system.network.io", "rate", List.of(),
                List.of(new MetricSpec.LabelFilter("direction", "=", "receive")));
        Map<Long, Double> summed = awaitSeries(scope, allDevices, plan, 8);
        assertEquals(8, summed.size(), "the group's restart minute is left out too: " + summed);
        summed.forEach((t, v) -> assertEquals(1000.0, v, 1e-6, "idle bridge and lo add nothing, minute " + (t - base) / 60));

        QueryScope window = QueryScope.of(List.of(T1), Instant.ofEpochSecond(base + 60), Instant.ofEpochSecond(base + 300));
        List<Map<String, Object>> alert = executor.query(builder.alertMetric(window, ens5));
        assertEquals(1, alert.size(), String.valueOf(alert));
        assertEquals(1000.0, ((Number) alert.get(0).get("v")).doubleValue(), 1e-6);
    }

    /**
     * Baselines must learn what the pages show. hostmetrics sends CPU as one series per state and memory as one per
     * state, so the old "average of the metric" learned 1/8 for CPU (12.5% on a host that is 80% busy) and about 1/3
     * for memory here. CPU must be 1 - idle, memory the used state, disk the fullest mount.
     */
    @Test
    void baselinesLearnTheHostLevelValueNotTheAverageOfTheStates() throws Exception {
        long hour = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(3, ChronoUnit.HOURS).getEpochSecond();
        String tenant = String.valueOf(T1);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-base'), ?, map(?, ?), toDateTime64(? + number * 600, 9, 'UTC'), toFloat64(?) "
                + "FROM numbers(6)";
        Object[][] points = {
                {"system.cpu.utilization", "state", "idle", 0.20}, {"system.cpu.utilization", "state", "user", 0.60},
                {"system.cpu.utilization", "state", "system", 0.10}, {"system.cpu.utilization", "state", "wait", 0.05},
                {"system.cpu.utilization", "state", "steal", 0.05},
                {"system.memory.utilization", "state", "used", 0.70}, {"system.memory.utilization", "state", "free", 0.20},
                {"system.memory.utilization", "state", "cached", 0.10},
                {"system.filesystem.utilization", "mountpoint", "/", 0.40}, {"system.filesystem.utilization", "mountpoint", "/var", 0.90},
        };
        for (Object[] p : points) {
            mutations.execute(gauge, List.of(tenant, p[0], p[1], p[2], hour, p[3]));
        }
        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(hour - 3600), Instant.now());
        Map<String, Double> expected = Map.of("system.cpu.utilization", 0.80, "system.memory.utilization", 0.70,
                "system.filesystem.utilization", 0.90);
        for (Map.Entry<String, Double> e : expected.entrySet()) {
            List<Map<String, Object>> rows = List.of();
            for (int i = 0; i < 20; i++) {
                rows = executor.query(builder.baselineSamples(scope, e.getKey(), 7)).stream()
                        .filter(r -> "i-it-base".equals(String.valueOf(r.get("instance_id")))).toList();
                if (!rows.isEmpty()) {
                    break;
                }
                Thread.sleep(300);
            }
            assertEquals(1, rows.size(), e.getKey() + ": one hourly sample " + rows);
            assertEquals(e.getValue(), ((Number) rows.get(0).get("v")).doubleValue(), 1e-9, e.getKey());
        }
    }

    /**
     * Processes and containers the way the collector sends them: identity on the RESOURCE (V011 copies it into the
     * labels), process CPU as one series per state. Top processes must add the states of the latest scrape (not show
     * one state, not an older scrape), and every container must stay its own series through the minute rollup.
     */
    @Test
    void processAndContainerIdentityArriveFromResourceAttributes() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(20 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-ident'%s), ?, map(%s), toDateTime64(?, 9, 'UTC'), toFloat64(?)";
        String java = ", 'process.pid', '4121', 'process.executable.name', 'java', 'process.owner', 'app', 'process.command_line', 'java -Dpw=x'";
        // An older scrape that must not win, then the latest one split by state: 0.30 + 0.10 + 0.02 = 0.42.
        mutations.execute(gauge.formatted(java, "'state', 'user'"), List.of(tenant, "process.cpu.utilization", t - 30, 0.90));
        for (Object[] s : new Object[][] {{"user", 0.30}, {"system", 0.10}, {"wait", 0.02}}) {
            mutations.execute(gauge.formatted(java, "'state', '" + s[0] + "'"), List.of(tenant, "process.cpu.utilization", t, s[1]));
        }
        mutations.execute(gauge.formatted(java, ""), List.of(tenant, "process.memory.utilization", t, 0.25));
        for (String[] c : new String[][] {{"aaa111", "api", "35.5"}, {"bbb222", "db", "120"}}) {
            mutations.execute(gauge.formatted(", 'container.id', '" + c[0] + "', 'container.name', '" + c[1] + "', 'container.image.name', 'img:1'", ""),
                    List.of(tenant, "container.cpu.utilization", t, Double.parseDouble(c[2])));
        }

        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(t - 600), Instant.ofEpochSecond(t + 600));
        Map<String, Double> byMetric = new HashMap<>();
        for (int i = 0; i < 10 && byMetric.size() < 2; i++) {
            for (Map<String, Object> r : executor.query(builder.processLatest(scope, "i-it-ident", t + 1))) {
                assertEquals("4121", String.valueOf(r.get("pid")));
                assertEquals("java", String.valueOf(r.get("name")));
                assertEquals("app", String.valueOf(r.get("user")));
                byMetric.put(String.valueOf(r.get("metric")), ((Number) r.get("v")).doubleValue());
            }
            if (byMetric.size() < 2) {
                Thread.sleep(300);
            }
        }
        assertEquals(0.42, byMetric.get("process.cpu.utilization"), 1e-9, "states of the latest scrape are added up");
        assertEquals(0.25, byMetric.get("process.memory.utilization"), 1e-9);

        List<Map<String, Object>> containers = executor.query(builder.latestMetrics(
                QueryScope.of(List.of(T1), Instant.ofEpochSecond(t - 600), Instant.ofEpochSecond(t + 600)), t - 600, List.of("container.cpu.utilization")));
        assertEquals(2, containers.size(), "one series per container: " + containers);
        for (Map<String, Object> r : containers) {
            String key = String.valueOf(r.get("labels_key"));
            assertTrue(key.contains("container.id=aaa111") || key.contains("container.id=bbb222"), key);
            assertFalse(key.contains("command_line"), key);
        }
    }

    /**
     * Agent 1.4.3: each process's cgroup arrives as a label (V012) and says which container it runs in; container CPU
     * is the rate of Docker's cumulative usage counter (the utilization gauge Docker sends stays at its first value).
     * The container uses exactly half a CPU: 15 s of CPU time per 30 s scrape.
     */
    @Test
    void processCgroupAndContainerCpuCounterArriveAndRead() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(25 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String id = "c0ffee".repeat(10) + "c0ff";
        String cgroup = "0::/system.slice/docker-" + id + ".scope";
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-cg', 'process.pid', '311', 'process.executable.name', 'java', "
                + "'process.owner', 'app', 'process.cgroup', ?), 'process.cpu.utilization', map('state', 'user'), "
                + "toDateTime64(? + number * 30, 9, 'UTC'), toFloat64(0.25) FROM numbers(10)";
        mutations.execute(gauge, List.of(tenant, cgroup, t));
        String counter = "INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, AggregationTemporality, IsMonotonic) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-cg', 'container.id', ?, 'container.name', 'svc-it', 'container.image.name', 'img:1'), "
                + "'container.cpu.usage.total', map(), toDateTime64(? + number * 30, 9, 'UTC'), toFloat64(9000000000000 + number * 15000000000), 2, true FROM numbers(21)";
        mutations.execute(counter, List.of(tenant, id, t));

        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(t - 60), Instant.ofEpochSecond(t + 700));
        List<Map<String, Object>> latest = List.of();
        for (int i = 0; i < 10 && latest.isEmpty(); i++) {
            latest = executor.query(builder.processLatest(scope, "i-it-cg", t + 300));
            if (latest.isEmpty()) {
                Thread.sleep(300);
            }
        }
        assertEquals(1, latest.size(), String.valueOf(latest));
        assertEquals(cgroup, String.valueOf(latest.get(0).get("cgroup")), "the cgroup survives landing");
        assertEquals(id, Cgroups.parse(String.valueOf(latest.get(0).get("cgroup"))).containerId());

        List<Map<String, Object>> minutes = executor.query(builder.processMinutes(scope, "i-it-cg", "process.cpu.utilization", t - 60, t + 700));
        assertEquals(5, minutes.size(), "ten 30 s scrapes are five minutes: " + minutes);
        for (Map<String, Object> m : minutes) {
            assertEquals("java", String.valueOf(m.get("name")));
            assertEquals(cgroup, String.valueOf(m.get("cgroup")));
            assertEquals(0.25, ((Number) m.get("v")).doubleValue(), 1e-9);
            assertEquals(1, ((Number) m.get("pids")).intValue());
        }

        List<Map<String, Object>> counters = executor.query(builder.containerCpuCounters(scope, t - 60));
        Map<String, Object> c = counters.stream().filter(r -> id.equals(String.valueOf(r.get("cid")))).findFirst().orElseThrow(() -> new AssertionError(String.valueOf(counters)));
        assertEquals("svc-it", String.valueOf(c.get("cname")));
        assertEquals(50.0, ContainerCpu.pctOfOneCpu(((Number) c.get("first_v")).doubleValue(), ((Number) c.get("last_v")).doubleValue(),
                ((Number) c.get("span_ms")).longValue()), 1e-6, "half a CPU");

        QueryScope inner = QueryScope.of(List.of(T1), Instant.ofEpochSecond(t + 60), Instant.ofEpochSecond(t + 540));
        MetricSpec rate = new MetricSpec(ContainerCpu.COUNTER, "rate", List.of("container.name"), List.of(new MetricSpec.LabelFilter("container.name", "=", "svc-it")));
        Map<Long, Double> perMinute = awaitSeries(inner, rate, TenantScopedQueryBuilder.planMetric(inner, null), 6);
        assertTrue(perMinute.size() >= 6, String.valueOf(perMinute));
        perMinute.forEach((m, v) -> assertEquals(50.0, ContainerCpu.fromRate(v), 1e-6, "minute " + (m - t) / 60));
    }

    /**
     * APM end to end (V013): spans as the gateway's exporter writes them (Server/Client kinds, Error status, an exception
     * event, the newer and the older HTTP attribute names) become xp_spans rows and per-minute stats; every APM read
     * runs against the live reader and its row policy. Also: a log line that prints its trace id is joined to the trace.
     */
    @Test
    @SuppressWarnings("unchecked")
    void tracesLandAsSpansAndStatsAndEveryApmReadWorks() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(15 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String trace = "4bf92f3577b34da6a3ce929d0e0e4736";
        String insert = "INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) "
                + "SELECT toDateTime64(? + ?, 9, 'UTC'), ?, ?, ?, '', ?, ?, ?, "
                + "map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-apm', 'xp.retain_days', '3', 'container.id', ?, 'process.command_args', '[\"java\",\"-Dpw=x\"]'), "
                + "'it', '1', map(%s), ?, ?, ?, %s, [], [], [], []";
        String noEvents = "[], [], []";
        String exception = "[toDateTime64(? + 0.3, 9, 'UTC')], ['exception'], [map('exception.type', 'java.lang.IllegalStateException', 'exception.message', 'no rows')]";
        Object[][] spans = {
                // offset s, span, parent, name, kind, service, attrs, duration ns, status, message, events
                {0.0, "a1a1a1a1a1a1a1a1", "", "GET /checkout", "Server", "it-web", Map.of("http.request.method", "GET", "http.route", "/checkout", "http.response.status_code", "502"), 400_000_000L, "Error", "", noEvents},
                {0.01, "b2b2b2b2b2b2b2b2", "a1a1a1a1a1a1a1a1", "GET", "Client", "it-web", Map.of("http.method", "GET", "server.address", "it-api", "http.status_code", "500"), 350_000_000L, "Error", "", noEvents},
                {0.02, "c3c3c3c3c3c3c3c3", "b2b2b2b2b2b2b2b2", "GET /price", "Server", "it-api", Map.of("http.request.method", "GET", "http.route", "/price", "http.response.status_code", "500"), 320_000_000L, "Error", "boom", exception},
                {0.03, "d4d4d4d4d4d4d4d4", "c3c3c3c3c3c3c3c3", "SELECT shop.prices", "Client", "it-api", Map.of("db.system", "postgresql", "db.name", "shop", "db.statement", "SELECT price FROM prices WHERE id = ?", "server.address", "pg"), 30_000_000L, "Unset", "", noEvents},
        };
        for (Object[] sp : spans) {
            Map<String, String> attrs = new java.util.TreeMap<>((Map<String, String>) sp[6]);
            List<Object> params = new ArrayList<>(List.of(t, sp[0], trace, sp[1], sp[2], sp[3], sp[4], sp[5], tenant, "ab".repeat(32)));
            attrs.forEach((k, v) -> { params.add(k); params.add(v); });
            params.addAll(List.of(sp[7], sp[8], sp[9]));
            if (sp[10] == exception) {
                params.add(t);
            }
            mutations.execute(insert.formatted(String.join(", ", java.util.Collections.nCopies(attrs.size() * 2, "?")), sp[10]), params);
        }
        mutations.execute("INSERT INTO xp_land_logs (Timestamp, TraceId, SpanId, TraceFlags, SeverityText, SeverityNumber, ServiceName, Body, ResourceSchemaUrl, "
                + "ResourceAttributes, ScopeSchemaUrl, ScopeName, ScopeVersion, ScopeAttributes, LogAttributes) SELECT toDateTime64(?, 9, 'UTC'), '', '', 0, 'ERROR', 17, "
                + "'it-api', ?, '', map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-apm'), '', '', '', map(), map()",
                List.of(t, "ERROR c.x.Price - trace_id=" + trace.toUpperCase() + " span_id=c3c3c3c3c3c3c3c3 no rows", tenant));

        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(t - 60), Instant.ofEpochSecond(t + 300));
        List<Map<String, Object>> rows = List.of();
        for (int i = 0; i < 10 && rows.size() < 4; i++) {
            rows = executor.query(builder.trace(scope, trace));
            if (rows.size() < 4) {
                Thread.sleep(300);
            }
        }
        assertEquals(4, rows.size(), String.valueOf(rows));
        Map<String, Map<String, Object>> byId = new HashMap<>();
        rows.forEach(r -> byId.put(String.valueOf(r.get("span_id")), r));
        Map<String, Object> web = byId.get("a1a1a1a1a1a1a1a1");
        assertEquals("SERVER", web.get("kind"));
        assertEquals("ERROR", web.get("status"));
        assertEquals(502, ((Number) web.get("http_status")).intValue(), "the newer attribute name");
        assertEquals("/checkout", web.get("http_route"));
        assertEquals("i-it-apm", web.get("instance_id"));
        Map<String, Object> client = byId.get("b2b2b2b2b2b2b2b2");
        assertEquals(500, ((Number) client.get("http_status")).intValue(), "the older attribute name");
        assertEquals("it-api", client.get("peer"));
        Map<String, Object> api = byId.get("c3c3c3c3c3c3c3c3");
        assertEquals("java.lang.IllegalStateException", api.get("exception_type"));
        assertEquals("no rows", api.get("exception_message"));
        assertEquals("boom", api.get("status_message"));
        Map<String, Object> db = byId.get("d4d4d4d4d4d4d4d4");
        assertEquals("postgresql", db.get("db_system"));
        assertEquals("SELECT price FROM prices WHERE id = ?", db.get("db_statement"));
        assertEquals("UNSET", db.get("status"));
        Map<String, String> resource = Rows.stringMap(web.get("resource"));
        assertFalse(resource.containsKey("process.command_args"), "a command line is never kept: " + resource);
        assertFalse(resource.keySet().stream().anyMatch(k -> k.startsWith("xp.")), String.valueOf(resource));

        Map<String, Long> calls = new HashMap<>();
        for (int i = 0; i < 10 && calls.size() < 2; i++) {
            calls.clear();
            executor.query(builder.apmServices(scope)).stream().filter(r -> String.valueOf(r.get("service")).matches("it-(web|api)")) // other tests share T1
                    .forEach(r -> calls.put(String.valueOf(r.get("service")), ((Number) r.get("n_calls")).longValue()));
            if (calls.size() < 2) {
                Thread.sleep(300);
            }
        }
        assertEquals(Map.of("it-web", 1L, "it-api", 1L), calls, "one entry span each");
        List<Map<String, Object>> edges = executor.query(builder.apmEdges(scope, 1));
        assertEquals(1, edges.size(), String.valueOf(edges));
        assertEquals("it-web", edges.get(0).get("caller"));
        assertEquals("it-api", edges.get(0).get("callee"));
        assertEquals("it-api", edges.get(0).get("via"));
        assertEquals(1L, ((Number) edges.get(0).get("n_errors")).longValue());
        assertTrue(executor.query(builder.apmCallsOut(scope)).stream().anyMatch(r -> "postgresql".equals(r.get("db_system")) && "it-api".equals(r.get("service"))));
        List<Map<String, Object>> failed = executor.query(builder.traceSearch(scope,
                new TenantScopedQueryBuilder.TraceFilter("it-api", null, true, 100L, null), TenantScopedQueryBuilder.TraceSort.SLOWEST, 10));
        assertEquals(1, failed.size());
        assertEquals("GET /price", failed.get(0).get("name"));
        List<Map<String, Object>> size = executor.query(builder.traceSummaries(scope, List.of(trace)));
        assertEquals(4L, ((Number) size.get(0).get("n_spans")).longValue());
        assertEquals(2L, ((Number) size.get(0).get("n_services")).longValue());
        assertEquals(1, executor.query(builder.apmHostOperations(scope, "i-it-apm", t - 60, t + 300)).stream()
                .filter(r -> "it-web".equals(r.get("service"))).count());
        assertEquals(List.of(), executor.query(builder.trace(QueryScope.of(List.of(T2), scope.from(), scope.to()), trace)), "another tenant sees nothing");

        // Per container (the container page): every span here carries container.id "abab…" (64 characters); Docker's
        // short id (12) finds them too. Two requests, both failed; the WITH ROLLUP row (service '') is their total.
        List<String> shortId = List.of("ab".repeat(6));
        List<Map<String, Object>> perService = executor.query(builder.containerRequestServices(scope, "i-it-apm", shortId));
        Map<String, Long> served = new HashMap<>();
        perService.forEach(r -> served.put(String.valueOf(r.get("service")), ((Number) r.get("n_calls")).longValue()));
        assertEquals(Map.of("", 2L, "it-web", 1L, "it-api", 1L), served, String.valueOf(perService));
        Map<String, Object> total = perService.stream().filter(r -> "".equals(r.get("service"))).findFirst().orElseThrow();
        assertEquals(2L, ((Number) total.get("n_errors")).longValue());
        assertEquals(320.0, ((Number) total.get("p50")).doubleValue(), 100.0, "t-digest p50 of 320 ms and 400 ms: " + total);
        assertTrue(((Number) total.get("p99")).doubleValue() >= ((Number) total.get("p95")).doubleValue());
        List<Map<String, Object>> steps = executor.query(builder.containerRequestSeries(scope, "i-it-apm", List.of("ab".repeat(32)), 60));
        assertEquals(1, steps.size(), String.valueOf(steps));
        assertEquals(2L, ((Number) steps.get(0).get("n_calls")).longValue());
        assertEquals((t / 60) * 60, ((Number) steps.get(0).get("t")).longValue(), "one-minute buckets on the minute");
        List<Map<String, Object>> busiest = executor.query(builder.containerRequestOperations(scope, "i-it-apm", shortId));
        assertEquals(List.of("GET /checkout", "GET /price"), busiest.stream().map(r -> String.valueOf(r.get("name"))).toList(), "most time first");
        assertEquals(List.of(), executor.query(builder.containerRequestServices(scope, "i-it-apm", List.of("cd".repeat(6)))).stream()
                .filter(r -> ((Number) r.get("n_calls")).longValue() > 0).toList(), "another container served nothing");
        Map<String, Object> host = executor.query(builder.hostRequestContainers(scope, "i-it-apm")).get(0);
        assertEquals(2L, ((Number) host.get("tagged")).longValue());
        assertEquals(0L, ((Number) host.get("untagged")).longValue());
        assertEquals(List.of(), executor.query(builder.containerRequestServices(QueryScope.of(List.of(T2), scope.from(), scope.to()), "i-it-apm", shortId))
                .stream().filter(r -> ((Number) r.get("n_calls")).longValue() > 0).toList(), "another tenant's container page sees nothing");

        List<Map<String, Object>> logs = executor.query(builder.search(scope, FilterDslParser.parse("trace_id:" + trace), true, 10, null));
        assertEquals(1, logs.size(), "the log line that printed the trace id is found by it");
    }

    /**
     * The APM page narrowed to some hosts: a call between services on two hosts is seen from either end, and says where
     * each end ran; the hosts a page can be narrowed to are those that sent spans. Real SQL against the live reader.
     */
    @Test
    void aCallBetweenTwoHostsIsSeenFromEitherHostAndTheTracedHostsAreListed() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(14 * 60).getEpochSecond();
        String tenant = String.valueOf(T4);
        String trace = "5cf92f3577b34da6a3ce929d0e0e4737";
        String insert = "INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) "
                + "SELECT toDateTime64(? + ?, 9, 'UTC'), ?, ?, ?, '', ?, ?, ?, map('xp.tenant_id', ?, 'xp.instance_id', ?, 'xp.retain_days', '3'), "
                + "'it', '1', map('http.request.method', 'GET', 'server.address', '10.9.0.2'), ?, ?, '', [], [], [], [], [], [], []";
        Object[][] spans = {
                // offset s, span, parent, name, kind, service, host, duration ns, status
                {0.0, "e1e1e1e1e1e1e1e1", "", "GET /cart", "Server", "it-hf-web", "i-it-hf-a", 200_000_000L, "Unset"},
                {0.01, "e2e2e2e2e2e2e2e2", "e1e1e1e1e1e1e1e1", "GET", "Client", "it-hf-web", "i-it-hf-a", 150_000_000L, "Error"},
                {0.02, "e3e3e3e3e3e3e3e3", "e2e2e2e2e2e2e2e2", "GET /stock", "Server", "it-hf-api", "i-it-hf-b", 120_000_000L, "Error"},
        };
        for (Object[] sp : spans) {
            mutations.execute(insert, List.of(t, sp[0], trace, sp[1], sp[2], sp[3], sp[4], sp[5], tenant, sp[6], sp[7], sp[8]));
        }
        QueryScope all = QueryScope.of(List.of(T4), Instant.ofEpochSecond(t - 60), Instant.ofEpochSecond(t + 300));
        QueryScope onA = new QueryScope(List.of(T4), all.from(), all.to(), List.of(), List.of("i-it-hf-a"), List.of(), List.of());
        QueryScope onB = new QueryScope(List.of(T4), all.from(), all.to(), List.of(), List.of("i-it-hf-b"), List.of(), List.of());
        QueryScope elsewhere = new QueryScope(List.of(T4), all.from(), all.to(), List.of(), List.of("i-it-hf-none"), List.of(), List.of());
        java.util.function.Function<QueryScope, List<Map<String, Object>>> edges = sc -> executor.query(builder.apmEdges(sc, 1)).stream()
                .filter(r -> String.valueOf(r.get("caller")).startsWith("it-hf-")).toList();
        List<Map<String, Object>> fromA = List.of();
        for (int i = 0; i < 10 && fromA.isEmpty(); i++) {
            fromA = edges.apply(onA);
            if (fromA.isEmpty()) {
                Thread.sleep(300);
            }
        }
        assertEquals(1, fromA.size(), String.valueOf(fromA));
        assertEquals("it-hf-api", fromA.get(0).get("callee"));
        assertEquals("i-it-hf-a", fromA.get(0).get("caller_host"));
        assertEquals("i-it-hf-b", fromA.get(0).get("callee_host"), "the callee ran on a host outside the view");
        assertEquals(1L, ((Number) fromA.get(0).get("n_errors")).longValue());
        List<Map<String, Object>> fromB = edges.apply(onB);
        assertEquals(1, fromB.size(), "the same call, seen from the host that answered it: " + fromB);
        assertEquals("i-it-hf-a", fromB.get(0).get("caller_host"));
        assertEquals(List.of(), edges.apply(elsewhere), "neither end in view");
        assertFalse(edges.apply(all).get(0).containsKey("caller_host"), "the whole account reads as before");

        Map<String, Object> a = null;
        Map<String, Object> b = null;
        for (int i = 0; i < 10 && (a == null || b == null); i++) {
            for (Map<String, Object> r : executor.query(builder.apmTracedHosts(all))) {
                if ("i-it-hf-a".equals(r.get("instance_id"))) {
                    a = r;
                } else if ("i-it-hf-b".equals(r.get("instance_id"))) {
                    b = r;
                }
            }
            if (a == null || b == null) {
                Thread.sleep(300);
            }
        }
        assertNotNull(a, "host A sent spans");
        assertNotNull(b, "host B sent spans");
        assertEquals(List.of("it-hf-web"), ApmQueryService.stringList(a.get("svcs")));
        assertEquals(1L, ((Number) a.get("n_calls")).longValue(), "one request on host A");
        assertEquals(List.of("it-hf-api"), ApmQueryService.stringList(b.get("svcs")));
        assertTrue(executor.query(builder.apmTracedHosts(QueryScope.of(List.of(T2), all.from(), all.to()))).stream()
                .noneMatch(r -> String.valueOf(r.get("instance_id")).startsWith("i-it-hf-")), "another tenant sees none of them");
        // The line's operations, opened from the host that answered: the caller ran elsewhere.
        List<Map<String, Object>> ops = executor.query(builder.apmServiceCalls(onB, "it-hf-web", "it-hf-api"));
        assertEquals(1, ops.size(), String.valueOf(ops));
        assertEquals("GET /stock", ops.get(0).get("request"));
        assertEquals(List.of(), executor.query(builder.apmServiceCalls(elsewhere, "it-hf-web", "it-hf-api")));
        // The peer reads follow the hosts in view: host B made no calls out.
        assertTrue(executor.query(builder.apmPeerPorts(onB, List.of("10.9.0.2"))).isEmpty());
        assertEquals(1, executor.query(builder.apmPeerPorts(onA, List.of("10.9.0.2"))).size());
    }

    /**
     * What an eBPF tracer (Beyla) sends, as on UAT: a background job's AWS call is a root client span (a call out, never
     * one of the service's requests); a SockJS poll is held open 25 s by design (counted, left out of response times and
     * the slowest list); a server span named only by wildcards is named after its path with ids as {id}.
     */
    /**
     * The entry points: requests no traced service made, by caller (V015), through the whole chain from the landing
     * table. A private address as recorded, public ones (an IPv4-mapped one too) as one internet caller, messages by
     * their system, work no request started as a job. Requests with a traced caller and a container's own health checks
     * are not callers, so the callers add up to the service's requests less those a traced service made.
     */
    @Test
    void entryPointsCountTheRequestsNoTracedServiceMadeByCaller() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(9 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String insert = "INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) "
                + "SELECT toDateTime64(? + number, 9, 'UTC'), lower(hex(randomString(16))), lower(hex(randomString(8))), ?, '', ?, ?, 'it-callers', "
                + "map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-callers'), '', '', map(?, ?, 'url.path', '/orders'), "
                + "2000000, if(number < ?, 'Error', 'Unset'), '', [], [], [], [], [], [], [] FROM numbers(?)";
        // parent, name, kind, attribute, value, failed, count
        mutations.execute(insert, List.of(t, "", "GET /orders", "Server", tenant, "client.address", "10.1.1.10", 2, 10));
        mutations.execute(insert, List.of(t, "", "GET /orders", "Server", tenant, "client.address", "::ffff:52.66.1.2", 0, 6));
        mutations.execute(insert, List.of(t, "bbbbbbbbbbbbbbbb", "GET /orders", "Server", tenant, "client.address", "10.1.10.136", 0, 4));
        mutations.execute(insert, List.of(t, "", "GET /health", "Server", tenant, "client.address", "127.0.0.1", 0, 3));
        mutations.execute(insert, List.of(t, "", "orders process", "Consumer", tenant, "messaging.system", "kafka", 0, 2));
        mutations.execute(insert, List.of(t, "", "nightly", "Internal", tenant, "job.name", "nightly", 0, 1));

        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(t - 60), Instant.ofEpochSecond(t + 300));
        Map<String, long[]> callers = new HashMap<>();
        for (int i = 0; i < 10 && callers.values().stream().mapToLong(c -> c[0]).sum() < 19; i++) {
            callers.clear();
            for (Map<String, Object> r : executor.query(builder.apmCallers(scope))) {
                if ("it-callers".equals(r.get("service"))) {
                    callers.put((String) r.get("caller"), new long[] {((Number) r.get("n_calls")).longValue(), ((Number) r.get("n_errors")).longValue()});
                }
            }
            if (callers.values().stream().mapToLong(c -> c[0]).sum() < 19) {
                Thread.sleep(300);
            }
        }
        assertEquals(Set.of("10.1.1.10", "internet", "queue:kafka", "job"), callers.keySet());
        assertArrayEquals(new long[] {10, 2}, callers.get("10.1.1.10"));
        assertArrayEquals(new long[] {6, 0}, callers.get("internet"));
        assertArrayEquals(new long[] {2, 0}, callers.get("queue:kafka"));
        assertArrayEquals(new long[] {1, 0}, callers.get("job"));
        Map<String, Object> svc = executor.query(builder.apmServices(scope)).stream().filter(r -> "it-callers".equals(r.get("service"))).findFirst().orElseThrow();
        assertEquals(23L, ((Number) svc.get("n_calls")).longValue(), "its requests: the callers' 19 and the 4 a traced service made");
        Map<String, Object> since = executor.query(builder.apmCallersSince(scope)).get(0);
        assertTrue(((Number) since.get("n_rows")).longValue() > 0);
        assertTrue(((Number) since.get("first_min")).longValue() <= t, String.valueOf(since));
    }

    @Test
    void ebpfTracesCountRequestsNotCallsOutAndLeaveHeldRequestsOutOfLatency() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(12 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String insert = "INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) "
                + "SELECT toDateTime64(? + number, 9, 'UTC'), lower(hex(randomString(16))), lower(hex(randomString(8))), ?, '', ?, ?, 'it-beyla', "
                + "map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-ebpf'), '', '', map('url.path', ?, 'server.address', ?, 'http.response.status_code', ?), "
                + "?, ?, '', [], [], [], [], [], [], [] FROM numbers(?)";
        // parent, name, kind, url.path, peer, status code, duration ns, status, count
        mutations.execute(insert, List.of(t, "", "POST /", "Client", tenant, "", "ec2.ap-south-1.amazonaws.com", "403", 300_000_000L, "Error", 20));
        mutations.execute(insert, List.of(t, "aaaaaaaaaaaaaaaa", "POST /*/*/*/*", "Server", tenant, "/xamops-ws/617/qfar4wua/xhr", "", "200", 25_000_000_000L, "Unset", 10));
        mutations.execute(insert, List.of(t, "aaaaaaaaaaaaaaaa", "GET /*/*/*/*/*", "Server", tenant, "/api/xamops/accounts/123/resources/9f8e7d6c5b4a39281706f5e4d3c2b1a0", "", "200", 8_000_000L, "Unset", 30));
        // A pooled SQL connection seen with its ends reversed: the caller's own address and ephemeral port as the "server".
        mutations.execute("INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) "
                + "SELECT toDateTime64(? + number, 9, 'UTC'), lower(hex(randomString(16))), lower(hex(randomString(8))), '', '', 'SELECT', 'Client', 'it-beyla', "
                + "map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-ebpf'), '', '', "
                + "map('db.system.name', 'postgresql', 'server.address', ?, 'server.port', ?), 1000000, 'Unset', '', [], [], [], [], [], [], [] FROM numbers(5)",
                List.of(t, tenant, "192.168.176.5", "45496"));
        // An Azure call whose answer the tracer could not read (HTTP/2 over TLS): status 0, marked failed by the tracer.
        mutations.execute("INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) "
                + "SELECT toDateTime64(? + number, 9, 'UTC'), lower(hex(randomString(16))), lower(hex(randomString(8))), '', '', 'GET /*/*/providers/Microsoft.Security/alerts', 'Client', 'it-beyla', "
                + "map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-ebpf'), '', '', map('http.request.method', 'GET', 'http.response.status_code', '0', "
                + "'server.address', '4.150.240.10', 'server.port', '443', 'url.full', '/subscriptions/904f8213-cabb-4591-b6e4-2cb80ac93158/providers/Microsoft.Security/alerts'), "
                + "800000000, 'Error', '', [], [], [], [], [], [], [] FROM numbers(4)", List.of(t, tenant));
        // Its own health check, from inside its container over loopback.
        mutations.execute("INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) "
                + "SELECT toDateTime64(? + number, 9, 'UTC'), lower(hex(randomString(16))), lower(hex(randomString(8))), '', '', 'GET /health', 'Server', 'it-beyla', "
                + "map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-ebpf'), '', '', map('url.path', '/health', 'client.address', '127.0.0.1'), 900000, 'Unset', '', "
                + "[], [], [], [], [], [], [] FROM numbers(7)", List.of(t, tenant));

        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(t - 60), Instant.ofEpochSecond(t + 300));
        Map<String, Object> svc = null;
        for (int i = 0; i < 10 && svc == null; i++) {
            svc = executor.query(builder.apmServices(scope)).stream().filter(r -> "it-beyla".equals(r.get("service"))).findFirst().orElse(null);
            if (svc == null) {
                Thread.sleep(300);
            }
        }
        assertNotNull(svc);
        assertEquals(30L, ((Number) svc.get("n_calls")).longValue(), "requests: the 30 real ones; not the 20 AWS calls, not the 10 held polls");
        assertEquals(0L, ((Number) svc.get("n_errors")).longValue(), "the failed AWS calls are not the service's errors");
        assertTrue(((Number) svc.get("p99")).doubleValue() < 100, "a poll held for 25 s is not a response time: " + svc);

        Map<String, Map<String, Object>> ops = new HashMap<>();
        executor.query(builder.apmOperations(scope, "it-beyla")).forEach(r -> ops.put(String.valueOf(r.get("name")), r));
        assertEquals(java.util.Set.of("POST /", "POST /xamops-ws/{id}/{id}/xhr", "GET /api/xamops/accounts/{id}/resources/{id}", "SELECT", "GET /health",
                "GET /*/*/providers/Microsoft.Security/alerts"), ops.keySet());
        assertEquals(0L, ((Number) ops.get("POST /").get("entry")).longValue(), "a root client span is a call out");
        assertEquals("", String.valueOf(ops.get("SELECT").get("peer")), "a reversed address (an ephemeral port) is not a database");
        assertEquals(1L, ((Number) ops.get("POST /xamops-ws/{id}/{id}/xhr").get("held")).longValue());
        assertEquals(0L, ((Number) ops.get("GET /api/xamops/accounts/{id}/resources/{id}").get("held")).longValue());
        assertEquals(2L, ((Number) ops.get("GET /health").get("held")).longValue(), "its own health check is not one of its requests");
        List<Map<String, Object>> azure = executor.query(builder.apmPeerCalls(scope, List.of("4.150.240.10")));
        assertEquals(1, azure.size(), String.valueOf(azure));
        assertEquals("GET /subscriptions/{id}/providers/Microsoft.Security/alerts", azure.get(0).get("request"));
        assertEquals(4L, ((Number) azure.get(0).get("n_noresp")).longValue(), "no response seen");
        assertEquals(0L, ((Number) azure.get(0).get("n_failed")).longValue(), "an answer the tracer could not read is not a failure");
        // An AWS service endpoint by endpoint (the map's AWS APIs drill-down): one row per address, failed first, with
        // the latest failure's message (none here: the tracer saw a bare 403).
        List<Map<String, Object>> byPeer = executor.query(builder.apmPeerCalls(scope, List.of("4.150.240.10", "ec2.ap-south-1.amazonaws.com"), "it-beyla", true));
        assertEquals("ec2.ap-south-1.amazonaws.com", byPeer.get(0).get("peer"), "failed first: " + byPeer);
        assertEquals(20L, ((Number) byPeer.get(0).get("n_failed")).longValue());
        assertEquals("", byPeer.get(0).get("ex_msg"));
        assertTrue(byPeer.stream().anyMatch(r -> "4.150.240.10".equals(r.get("peer"))));
        assertEquals("Azure Resource Manager", ApmPeers.recognizeApi(ApmQueryService.stringList(
                executor.query(builder.apmPeerSamples(scope, List.of("4.150.240.10"))).get(0).get("paths"))));
        List<Map<String, Object>> slowest = executor.query(builder.traceSearch(scope,
                new TenantScopedQueryBuilder.TraceFilter("it-beyla", null, false, null, null), TenantScopedQueryBuilder.TraceSort.SLOWEST, 5));
        assertTrue(slowest.stream().allMatch(r -> String.valueOf(r.get("name")).startsWith("GET /api/")), "no held poll among the slowest: " + slowest);
    }

    /**
     * Unbounded names cannot push calls off the pages: a service with 130 endpoints and 251 destinations gets its
     * {@link TenantScopedQueryBuilder#APM_MAX_OPERATIONS} busiest endpoints and {@link TenantScopedQueryBuilder#APM_MAX_PEERS}
     * busiest destinations one by one, and the rest as one row each whose calls are exact (so the totals are), with
     * percentiles over all of them. Also: the one-service summary and where its requests ran (host and container).
     */
    @Test
    void apmFoldsTheLongTailWithExactTotals() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(14 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String head = "INSERT INTO xp_land_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "`Events.Timestamp`, `Events.Name`, `Events.Attributes`, `Links.TraceId`, `Links.SpanId`, `Links.TraceState`, `Links.Attributes`) ";
        // 130 endpoints, two requests each; endpoint n takes (n + 1) ms, so time ranks them; every tenth request failed.
        mutations.execute(head + "SELECT toDateTime64(? + intDiv(number, 130), 9, 'UTC'), lower(hex(randomString(16))), lower(hex(randomString(8))), "
                + "'', '', concat('GET /route-', toString(number % 130)), 'Server', 'it-fold', map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-fold', "
                + "'container.id', 'c0ffee000000000000000000000000000000000000000000000000000000f01d'), '', '', map('http.response.status_code', '200'), "
                + "((number % 130) + 1) * 1000000, if(number % 10 = 0, 'Error', 'Unset'), '', [], [], [], [], [], [], [] FROM numbers(260)", List.of(t, tenant));
        // 250 destinations called once, and one called ten times.
        mutations.execute(head + "SELECT toDateTime64(? + number % 50, 9, 'UTC'), lower(hex(randomString(16))), lower(hex(randomString(8))), "
                + "'', '', 'GET', 'Client', 'it-fold', map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-fold'), '', '', "
                + "map('server.address', if(number < 250, concat('host-', toString(number), '.example.com'), 'busy.example.com'), 'server.port', '443'), "
                + "2000000, 'Unset', '', [], [], [], [], [], [], [] FROM numbers(260)", List.of(t, tenant));

        QueryScope scope = QueryScope.of(List.of(T1), Instant.ofEpochSecond(t - 60), Instant.ofEpochSecond(t + 300));
        List<Map<String, Object>> ops = List.of();
        for (int i = 0; i < 10 && ops.stream().mapToLong(r -> ((Number) r.get("n_calls")).longValue()).sum() < 520; i++) {
            Thread.sleep(i == 0 ? 0 : 300);
            ops = executor.query(builder.apmOperations(scope, "it-fold"));
        }
        List<Map<String, Object>> entry = ops.stream().filter(r -> ((Number) r.get("entry")).longValue() == 1).toList();
        assertEquals(TenantScopedQueryBuilder.APM_MAX_OPERATIONS + 1, entry.size(), "the busiest endpoints one by one, the rest as one row");
        Map<String, Object> rest = entry.stream().filter(r -> ((Number) r.get("other")).longValue() == 1).findFirst().orElseThrow();
        assertEquals(30L, ((Number) rest.get("n_folded")).longValue());
        assertEquals(60L, ((Number) rest.get("n_calls")).longValue(), "the folded endpoints' requests are all there");
        assertEquals(260L, entry.stream().mapToLong(r -> ((Number) r.get("n_calls")).longValue()).sum(), "and so is every request");
        assertEquals(26L, entry.stream().mapToLong(r -> ((Number) r.get("n_errors")).longValue()).sum());
        assertTrue(entry.stream().filter(r -> ((Number) r.get("other")).longValue() == 0).noneMatch(r -> String.valueOf(r.get("name")).matches("GET /route-([0-9]|[12][0-9])")),
                "the least busy (the fastest) are the ones folded");
        double p95 = ((Number) rest.get("p95")).doubleValue();
        assertTrue(p95 >= 25 && p95 <= 31, "the folded rows' percentiles are over all of them (1-30 ms): " + p95);
        ApmQueryService.splitOperations(ops, new ArrayList<>(), new ArrayList<>()); // reads every row it returns

        List<Map<String, Object>> out = executor.query(builder.apmCallsOut(scope)).stream().filter(r -> "it-fold".equals(r.get("service"))).toList();
        assertEquals(TenantScopedQueryBuilder.APM_MAX_PEERS + 1, out.size(), "the busiest destinations one by one, the rest as one row");
        Map<String, Object> others = out.stream().filter(r -> ((Number) r.get("other")).longValue() == 1).findFirst().orElseThrow();
        assertEquals(51L, ((Number) others.get("n_folded")).longValue());
        assertEquals("", others.get("peer"));
        assertEquals(260L, out.stream().mapToLong(r -> ((Number) r.get("n_calls")).longValue()).sum(), "every call is counted");
        assertTrue(out.stream().anyMatch(r -> "busy.example.com".equals(r.get("peer")) && ((Number) r.get("n_calls")).longValue() == 10));

        Map<String, Object> summary = executor.query(builder.apmServiceSummary(scope, "it-fold")).get(0);
        assertEquals(260L, ((Number) summary.get("n_calls")).longValue());
        assertEquals(1L, ((Number) summary.get("n_hosts")).longValue());
        List<Map<String, Object>> places = executor.query(builder.apmServicePlaces(scope, "it-fold"));
        assertEquals(1, places.size(), String.valueOf(places));
        assertEquals("i-it-fold", places.get(0).get("instance_id"));
        assertEquals("c0ffee000000000000000000000000000000000000000000000000000000f01d", places.get(0).get("container_id"));
    }

    /**
     * Throttle Radar end to end: the xampulse_ec2 receiver's metrics, as it sends them, through landing, V011 and the
     * minute rollup. ens5's PPS allowance counter rises 100 per 30 s scrape (1,800 in the 9 measured minutes), CPU
     * PSI "some" rises 9 s per 30 s (30% of the time stalled), and IMDS reports a Spot terminate notice.
     */
    @Test
    void throttleRadarFindsAwsAndKernelLimitsFromReceiverData() throws Exception {
        long base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(40 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String sum = "INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, "
                + "AggregationTemporality, IsMonotonic) SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-radar'), ?, map(%s), "
                + "toDateTime64(? + number * 30, 9, 'UTC'), %s, 2, true FROM numbers(21)";
        mutations.execute(sum.formatted("'device', 'ens5', 'allowance', 'pps'", "toFloat64(5000 + number * 100)"),
                List.of(tenant, "xp.ena.allowance_exceeded", base));
        mutations.execute(sum.formatted("'device', 'ens5', 'allowance', 'bw_in'", "toFloat64(7)"),
                List.of(tenant, "xp.ena.allowance_exceeded", base));
        mutations.execute(sum.formatted("'resource', 'cpu', 'level', 'some'", "toFloat64(1000 + number * 9)"),
                List.of(tenant, "xp.pressure.stall_time", base));
        mutations.execute("INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-radar'), 'xp.ec2.spot.interruption', "
                + "map('action', 'terminate', 'time', '2026-11-12T10:42:00Z'), toDateTime64(? + 590, 9, 'UTC'), toFloat64(1)",
                List.of(tenant, base));

        QueryScope host = new QueryScope(List.of(T1), Instant.ofEpochSecond(base + 60), Instant.ofEpochSecond(base + 600),
                List.of(), List.of("i-it-radar"), List.of(), List.of());
        com.xammer.cloud.xampulse.service.insight.ThrottleRadarService radar =
                new com.xammer.cloud.xampulse.service.insight.ThrottleRadarService(null, executor);
        com.xammer.cloud.xampulse.dto.XpHostLimits limits = null;
        for (int i = 0; i < 10 && (limits == null || limits.findings().size() < 3); i++) {
            limits = radar.limitsInScope(host, "i-it-radar", null);
            if (limits.findings().size() < 3) {
                Thread.sleep(300);
            }
        }
        Map<String, com.xammer.cloud.xampulse.dto.XpHostLimits.Finding> byCode = new HashMap<>();
        limits.findings().forEach(f -> byCode.put(f.code(), f));
        assertEquals(java.util.Set.of("spot_interruption", "ena_pps", "psi_cpu_some"), byCode.keySet(), String.valueOf(limits.findings()));
        assertEquals("spot_interruption", limits.findings().get(0).code(), "the critical Spot notice comes first");
        assertEquals(1800.0, byCode.get("ena_pps").evidence().get("packets"), 1e-9, "exact count over the 9 measured minutes");
        assertEquals(0.30, byCode.get("psi_cpu_some").evidence().get("stalled_share"), 1e-9);
        assertTrue(byCode.get("spot_interruption").title().contains("terminate"));
        Map<String, String> states = new HashMap<>();
        limits.signals().forEach(s -> states.put(s.code(), s.state()));
        assertEquals("LIMITED", states.get("ena"));
        assertEquals("NOT_MEASURED", states.get("conntrack_table"), "no conntrack data was sent");
    }

    /**
     * OS limits end to end, shaped the way hostmetrics (inodes: one series per mount and state) and the agent's
     * receiver (gauges with a state label, cumulative counters by type / event) send them: each must reach its check.
     */
    @Test
    void throttleRadarFindsOsLimitsFromHostmetricsAndReceiverData() throws Exception {
        long base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(30 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-os'), ?, map(%s), toDateTime64(? + 590, 9, 'UTC'), toFloat64(?)";
        Object[][] gauges = {
                {"system.filesystem.inodes.usage", "'device', 'nvme0n1p1', 'mountpoint', '/', 'state', 'used'", 970_000},
                {"system.filesystem.inodes.usage", "'device', 'nvme0n1p1', 'mountpoint', '/', 'state', 'free'", 30_000},
                {"xp.process.open_files", "'pid', '4121', 'name', 'java', 'limit', '1024'", 990},
                {"xp.fs.file_handles", "'state', 'allocated'", 9_000}, {"xp.fs.file_handles", "'state', 'max'", 9_000_000},
                {"xp.net.local_ports", "'state', 'used'", 25_000}, {"xp.net.local_ports", "'state', 'range'", 28_232},
        };
        for (Object[] g : gauges) {
            mutations.execute(gauge.formatted(g[1]), List.of(tenant, g[0], base, g[2]));
        }
        String sum = "INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, "
                + "AggregationTemporality, IsMonotonic) SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-os'), ?, map(%s), "
                + "toDateTime64(? + number * 30, 9, 'UTC'), %s, 2, true FROM numbers(21)";
        mutations.execute(sum.formatted("'type', 'out'", "toFloat64(50000000 + number * 100000)"), List.of(tenant, "xp.tcp.segments", base));
        mutations.execute(sum.formatted("'type', 'retrans'", "toFloat64(900000 + number * 3500)"), List.of(tenant, "xp.tcp.segments", base));
        mutations.execute(sum.formatted("'event', 'overflow'", "toFloat64(12 + number * 45)"), List.of(tenant, "xp.tcp.listen_queue", base));

        QueryScope host = new QueryScope(List.of(T1), Instant.ofEpochSecond(base + 60), Instant.ofEpochSecond(base + 600),
                List.of(), List.of("i-it-os"), List.of(), List.of());
        com.xammer.cloud.xampulse.service.insight.ThrottleRadarService radar =
                new com.xammer.cloud.xampulse.service.insight.ThrottleRadarService(null, executor);
        java.util.Set<String> expected = java.util.Set.of("inodes", "file_handles_process", "local_ports", "tcp_retransmits", "listen_queue");
        Map<String, com.xammer.cloud.xampulse.dto.XpHostLimits.Finding> byCode = new HashMap<>();
        for (int i = 0; i < 15 && !byCode.keySet().containsAll(expected); i++) {
            byCode.clear();
            radar.limitsInScope(host, "i-it-os", null).findings().forEach(f -> byCode.put(f.code(), f));
            if (!byCode.keySet().containsAll(expected)) {
                Thread.sleep(300);
            }
        }
        assertEquals(expected, byCode.keySet(), String.valueOf(byCode.values()));
        assertTrue(byCode.get("inodes").title().contains("Inodes on / are 97% used"), byCode.get("inodes").title());
        assertEquals("java has 990 of its 1024 open files in use", byCode.get("file_handles_process").title());
        assertEquals(0.035, byCode.get("tcp_retransmits").evidence().get("share"), 1e-9, "3,500 of 100,000 segments per scrape");
    }

    /**
     * Change Intelligence end to end: container "api" runs image api:1 (CPU 21% of one CPU) and is redeployed as api:2
     * at minute 40 (CPU 81%); the host's kernel CPU counter starts again from zero at minute 70 (a reboot). Container
     * CPU is the rate of Docker's cumulative usage counter, as docker_stats sends it (its utilization gauge, which also
     * carries the image, stays at its first value on real hosts, so it only marks the deploy here).
     */
    @Test
    void changeIntelligenceSeesADeployItsEffectAndAReboot() throws Exception {
        long base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(150 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-chg', 'container.id', ?, 'container.name', 'api', "
                + "'container.image.name', ?), 'container.cpu.utilization', map(), toDateTime64(? + number * 30, 9, 'UTC'), "
                + "toFloat64(%s + (number %% 3)) FROM numbers(%d)";
        mutations.execute(gauge.formatted("20", 80), List.of(tenant, "aaaaaaaaaaaa1111", "api:1", base));              // minutes 0..39
        mutations.execute(gauge.formatted("80", 92), List.of(tenant, "bbbbbbbbbbbb2222", "api:2", base + 40 * 60));    // minutes 40..85 (still running at the end)
        String usage = "INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, AggregationTemporality, IsMonotonic) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-chg', 'container.id', ?, 'container.name', 'api', 'container.image.name', ?), "
                + "'container.cpu.usage.total', map(), toDateTime64(? + number * 30, 9, 'UTC'), toFloat64(%s) + number * toFloat64(%s), 2, true FROM numbers(%d)";
        // 0.21 and 0.81 of a CPU: 6.3 s and 24.3 s of CPU time per 30 s scrape, in nanoseconds.
        mutations.execute(usage.formatted("4000000000000", "6300000000", 80), List.of(tenant, "aaaaaaaaaaaa1111", "api:1", base));
        mutations.execute(usage.formatted("100000000", "24300000000", 92), List.of(tenant, "bbbbbbbbbbbb2222", "api:2", base + 40 * 60));
        mutations.execute("INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, AggregationTemporality, IsMonotonic) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-chg'), 'system.cpu.time', map('state', 'idle'), "
                + "toDateTime64(? + number * 30, 9, 'UTC'), if(number < 140, toFloat64(900000 + number * 25), (toFloat64(number) - 140) * 25 + 10), 2, true "
                + "FROM numbers(170)", List.of(tenant, base));

        com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService svc =
                new com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService(null, executor);
        Instant from = Instant.ofEpochSecond(base + 10 * 60);
        Instant to = Instant.ofEpochSecond(base + 85 * 60);
        List<com.xammer.cloud.xampulse.dto.XpChange> changes = List.of();
        for (int i = 0; i < 10 && changes.size() < 2; i++) {
            changes = svc.changesInScope(T1, "i-it-chg", null, from, to, Instant.now());
            if (changes.size() < 2) {
                Thread.sleep(300);
            }
        }
        Map<String, com.xammer.cloud.xampulse.dto.XpChange> byKind = new HashMap<>();
        changes.forEach(c -> byKind.put(c.kind(), c));
        assertEquals(java.util.Set.of("DEPLOY", "REBOOT"), byKind.keySet(), String.valueOf(changes));
        com.xammer.cloud.xampulse.dto.XpChange deploy = byKind.get("DEPLOY");
        assertEquals(Instant.ofEpochSecond(base + 40 * 60), deploy.ts());
        assertEquals("Container api deployed api:2", deploy.title());
        assertEquals("api", deploy.subject());
        assertEquals("FOLLOWED_BY_CHANGE", deploy.verdict(), String.valueOf(deploy));
        com.xammer.cloud.xampulse.dto.XpChange.Effect cpu = deploy.effects().stream()
                .filter(e -> e.signal().equals("container_cpu")).findFirst().orElseThrow();
        assertEquals("STRONG", cpu.strength());
        assertEquals(21.0, cpu.before(), 1.0);
        assertEquals(81.0, cpu.after(), 1.0);
        assertEquals(Instant.ofEpochSecond(base + 70 * 60), byKind.get("REBOOT").ts(), "the minute the counter started again");
    }

    private static long backtestLast(Instant to) {
        return to.getEpochSecond() / 60 * 60 - 60;
    }

    private static long backtestFrom(Instant to) {
        return backtestLast(to) - 1800;
    }

    /**
     * Alert backtest equals live evaluation: at every replayed minute m the backtest value must be exactly what the
     * live evaluator's own statement returns when it runs at m + 60 over the rule window (absent where it has no row).
     * Two CPU series with a four-minute gap; a network counter that restarts and has a gap.
     */
    @Test
    void backtestReplaysExactlyWhatTheLiveEvaluatorWouldHaveRead() throws Exception {
        long base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(60 * 60).getEpochSecond();
        String tenant = String.valueOf(T3);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-bt'), 'system.cpu.utilization', map('cpu', ?), "
                + "toDateTime64(? + number * 30, 9, 'UTC'), %s FROM numbers(90) WHERE number < 30 OR number >= 38";
        mutations.execute(gauge.formatted("toFloat64((number * 37) % 100) / 100"), List.of(tenant, "0", base));
        mutations.execute(gauge.formatted("toFloat64((number * 53) % 90) / 100"), List.of(tenant, "1", base));
        mutations.execute("INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, "
                + "AggregationTemporality, IsMonotonic) SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-bt'), 'system.network.io', "
                + "map('device', 'ens5', 'direction', 'receive'), toDateTime64(? + number * 30, 9, 'UTC'), "
                + "if(number < 50, toFloat64(9000000 + number * number * 700), toFloat64((number - 50) * 30000)), 2, true "
                + "FROM numbers(90) WHERE number < 60 OR number >= 66", List.of(tenant, base));

        long w = 300;
        long fromMin = base + 6 * 60;
        long lastMin = base + 44 * 60;
        QueryScope scope = new QueryScope(List.of(T3), Instant.ofEpochSecond(fromMin), Instant.ofEpochSecond(lastMin + 60),
                List.of(), List.of("i-it-bt"), List.of(), List.of());
        List<MetricSpec> specs = new java.util.ArrayList<>();
        for (String agg : List.of("avg", "min", "max", "sum", "p95")) {
            specs.add(new MetricSpec("system.cpu.utilization", agg, List.of("instance_id"), List.of()));
        }
        specs.add(new MetricSpec("system.network.io", "rate", List.of("instance_id"), List.of(new MetricSpec.LabelFilter("direction", "=", "receive"))));
        for (int i = 0; i < 20 && executor.query(builder.backtestMetric(scope, specs.get(0), fromMin, lastMin, w, 10_000)).size() < 30; i++) {
            Thread.sleep(300);
        }
        for (MetricSpec spec : specs) {
            ScopedSql bt = "rate".equals(spec.agg()) ? builder.backtestCounterRate(scope, spec, fromMin, lastMin, w, 10_000)
                    : builder.backtestMetric(scope, spec, fromMin, lastMin, w, 10_000);
            Map<Long, Double> replay = new java.util.TreeMap<>();
            for (Map<String, Object> r : executor.query(bt)) {
                assertEquals("i-it-bt", r.get("g0"));
                replay.put(((Number) r.get("t")).longValue(), ((Number) r.get("v")).doubleValue());
            }
            int compared = 0;
            for (long m = fromMin; m <= lastMin; m += 60) {
                QueryScope live = new QueryScope(List.of(T3), Instant.ofEpochSecond(m + 60 - w), Instant.ofEpochSecond(m + 60),
                        List.of(), List.of("i-it-bt"), List.of(), List.of());
                List<Map<String, Object>> rows = executor.query(builder.alertMetric(live, spec));
                Double expected = rows.isEmpty() || rows.get(0).get("v") == null ? null : ((Number) rows.get(0).get("v")).doubleValue();
                if (expected != null && Double.isNaN(expected)) {
                    expected = null;
                }
                String at = spec.agg() + " at minute " + (m - base) / 60;
                if (expected == null) {
                    assertFalse(replay.containsKey(m), at + ": live reads nothing, so the replay must not invent a value");
                } else {
                    assertTrue(replay.containsKey(m), at + ": live reads " + expected);
                    assertEquals(expected, replay.get(m), Math.abs(expected) * 1e-9 + 1e-12, at);
                    compared++;
                }
            }
            assertTrue(compared >= 25, spec.agg() + ": compared " + compared + " minutes");
        }
    }

    /**
     * Exposure check on real data: listening sockets the way the xampulse_ec2 receiver sends them (a gauge per socket
     * with protocol, port, bind and address) must come back through the rollup as labels the exposure service reads,
     * and a socket that stopped being reported (closed) must not count as listening.
     */
    @Test
    void listeningSocketsArriveAsLabelsTheExposureCheckReads() throws Exception {
        long now = Instant.now().getEpochSecond();
        String tenant = String.valueOf(T3);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-exp'), 'xp.net.listening', "
                + "map('protocol', ?, 'port', ?, 'bind', ?, 'address', ?), toDateTime64(?, 9, 'UTC'), toFloat64(1)";
        mutations.execute(gauge, List.of(tenant, "tcp", "22", "all", "0.0.0.0", now - 30));
        mutations.execute(gauge, List.of(tenant, "tcp", "6379", "loopback", "127.0.0.1", now - 30));
        mutations.execute(gauge, List.of(tenant, "tcp", "8080", "all", "::", now - 600)); // closed ten minutes ago
        QueryScope scope = new QueryScope(List.of(T3), Instant.ofEpochSecond(now - 900), Instant.ofEpochSecond(now + 60),
                List.of(), List.of("i-it-exp"), List.of(), List.of());
        List<Map<String, Object>> rows = List.of();
        for (int i = 0; i < 20 && rows.size() < 3; i++) {
            rows = executor.query(builder.latestMetrics(scope, now - 900, List.of("xp.net.listening")));
            if (rows.size() < 3) {
                Thread.sleep(300);
            }
        }
        assertEquals(3, rows.size(), String.valueOf(rows));
        var socks = com.xammer.cloud.xampulse.service.insight.ExposureTestAccess.latest(rows);
        assertEquals(List.of("tcp|22|all|0.0.0.0", "tcp|6379|loopback|127.0.0.1"), socks, "the closed socket is not listening any more");
    }

    /**
     * Java runtime end to end, shaped as the agent's JVM reader sends it: gauges per generation and state, collection
     * time as one cumulative counter per collector, all labelled with the JVM. xamops-service never gets below 95% of
     * its 2 GiB heap and its young collector adds 9 s every 30 s (30% of the time; the concurrent one adds nothing);
     * billops is healthy. The host page must add the generations up and read the share exactly, and only
     * xamops-service may trip the two predefined alerts.
     */
    @Test
    void javaHeapAndGarbageCollectionArriveAndAreJudgedPerJvm() throws Exception {
        long base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(50 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-jvm'), ?, map(%s), toDateTime64(? + number * 30, 9, 'UTC'), %s FROM numbers(21)";
        String sum = "INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, "
                + "AggregationTemporality, IsMonotonic) SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-jvm'), 'xp.jvm.gc.time', map(%s), "
                + "toDateTime64(? + number * 30, 9, 'UTC'), %s, 2, true FROM numbers(21)";
        String svc = "'jvm', 'xamops-service', 'container.name', 'xamops-service'";
        long gib = 1L << 30;
        mutations.execute(gauge.formatted(svc + ", 'generation', 'young'", "toFloat64(" + (gib / 10) + ")"), List.of(tenant, "xp.jvm.heap.used", base));
        mutations.execute(gauge.formatted(svc + ", 'generation', 'old'", "toFloat64(" + (gib * 18 / 10) + ")"), List.of(tenant, "xp.jvm.heap.used", base));
        mutations.execute(gauge.formatted(svc, "toFloat64(" + (2 * gib) + ")"), List.of(tenant, "xp.jvm.heap.max", base));
        mutations.execute(gauge.formatted(svc, "0.95 + (number % 2) * 0.03"), List.of(tenant, "xp.jvm.heap.utilization", base));
        mutations.execute(gauge.formatted(svc + ", 'state', 'live'", "toFloat64(80)"), List.of(tenant, "xp.jvm.threads", base));
        mutations.execute(gauge.formatted(svc + ", 'state', 'daemon'", "toFloat64(60)"), List.of(tenant, "xp.jvm.threads", base));
        mutations.execute(gauge.formatted(svc + ", 'pid', '222', 'version', '25.0.1', 'vm', 'OpenJDK 64-Bit Server VM', 'main', 'app.jar'", "toFloat64(1)"),
                List.of(tenant, "xp.jvm.info", base));
        mutations.execute(sum.formatted(svc + ", 'collector', 'G1 young collection pauses'", "toFloat64(1000 + number * 9)"), List.of(tenant, base));
        mutations.execute(sum.formatted(svc + ", 'collector', 'G1 concurrent cycle pauses'", "toFloat64(40)"), List.of(tenant, base));
        mutations.execute(gauge.formatted("'jvm', 'billops', 'generation', 'old'", "toFloat64(" + (gib * 3 / 10) + ")"), List.of(tenant, "xp.jvm.heap.used", base));
        mutations.execute(gauge.formatted("'jvm', 'billops'", "0.3"), List.of(tenant, "xp.jvm.heap.utilization", base));
        mutations.execute(sum.formatted("'jvm', 'billops', 'collector', 'G1 young collection pauses'", "toFloat64(5 + number * 0.3)"), List.of(tenant, base));

        QueryScope host = new QueryScope(List.of(T1), Instant.ofEpochSecond(base + 60), Instant.ofEpochSecond(base + 600),
                List.of(), List.of("i-it-jvm"), List.of(), List.of());
        JvmQueryService service = new JvmQueryService(null, executor);
        com.xammer.cloud.xampulse.dto.XpHostJvms out = null;
        for (int i = 0; i < 10 && (out == null || out.jvms().size() < 2 || out.jvms().get(1).gcSharePct() == null); i++) {
            out = service.jvmsInScope(host, "i-it-jvm");
            if (out.jvms().size() < 2 || out.jvms().get(1).gcSharePct() == null) {
                Thread.sleep(300);
            }
        }
        assertEquals(List.of("billops", "xamops-service"), out.jvms().stream().map(com.xammer.cloud.xampulse.dto.XpHostJvms.Jvm::name).toList());
        var j = out.jvms().get(1);
        assertEquals(1.9 * gib, j.heapUsedBytes(), 1.0, "young and old added up");
        assertEquals(2.0 * gib, j.heapMaxBytes(), 1e-6);
        assertEquals(95.0, j.heapFloorPct(), 1e-9, "the lowest point of the last 5 minutes");
        assertEquals(30.0, j.gcSharePct(), 1e-9, "90 s of collection in 300 s; the idle collector adds nothing");
        assertEquals(80.0, j.threadsLive());
        assertEquals("222", j.pid());
        assertEquals("xamops-service", j.container());
        assertEquals("OpenJDK 64-Bit Server VM", j.vm());
        assertFalse(j.series().isEmpty());
        j.series().stream().filter(p -> p.heapUsedBytes() != null).forEach(p -> assertEquals(1.9 * gib, p.heapUsedBytes(), 1.0, "minute " + (p.t() - base) / 60));
        j.series().stream().filter(p -> p.gcSharePct() != null).forEach(p -> assertEquals(30.0, p.gcSharePct(), 1e-9, "minute " + (p.t() - base) / 60));
        assertEquals(1.0, out.jvms().get(0).gcSharePct(), 1e-9, "billops: 3 s in 300 s");
        assertNull(out.jvms().get(0).container(), "not in a container");

        QueryScope judged = QueryScope.of(List.of(T1), Instant.ofEpochSecond(base + 300), Instant.ofEpochSecond(base + 600));
        List<PredefinedHostSignalsAccess.Hit> heap = PredefinedHostSignalsAccess.jvmHeap(
                executor.query(builder.labelWindowAgg(judged, "xp.jvm.heap.utilization", "min", "jvm")),
                executor.query(builder.latestMetrics(judged, base + 300, List.of("xp.jvm.heap.max"))), 90);
        assertEquals(1, heap.size(), String.valueOf(heap));
        assertTrue(heap.get(0).text().contains("xamops-service never below 95% of its 2.0 GB maximum"), heap.get(0).text());
        List<PredefinedHostSignalsAccess.Hit> gc = PredefinedHostSignalsAccess.jvmGc(
                executor.query(builder.counterIncreaseByLabel(judged, "xp.jvm.gc.time", "jvm")), 20);
        assertEquals(1, gc.size(), String.valueOf(gc));
        assertTrue(gc.get(0).text().contains("xamops-service 30% of the time (90 s in 300 s)"), gc.get(0).text());
    }

    /**
     * Where the memory and the disk go, as agent 1.8.0 sends them: the RAM split, owners in RAM and swap (a container
     * that stopped minutes ago must not count now), and two disk scans 25 minutes apart. The newest scan wins per
     * filesystem; a folder deleted since the first scan is gone; growth comes from the first scan in the range; df's
     * used beyond what the scan saw is "not measured"; Docker's accounting is from its newest report only.
     */
    @Test
    void memoryAndDiskUsageArriveAndReadAsTheNewestScrapeAndScan() throws Exception {
        long base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(50 * 60).getEpochSecond();
        String tenant = String.valueOf(T1);
        String id = "i-it-usage";
        long mib = 1L << 20;
        long gib = 1L << 30;
        String every30s = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', ?), ?, map(%s), toDateTime64(? + number * 30, 9, 'UTC'), toFloat64(?) FROM numbers(%d)";
        String once = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', ?), ?, map(%s), toDateTime64(?, 9, 'UTC'), toFloat64(?)";
        for (Object[] k : new Object[][] {{"apps", 600}, {"file_cache", 250}, {"free", 150}, {"kernel", 0}}) {
            mutations.execute(every30s.formatted("'kind', '" + k[0] + "'", 21), List.of(tenant, id, "xp.memory.usage", base, (int) k[1] * mib));
        }
        mutations.execute(every30s.formatted("'state', 'used'", 21), List.of(tenant, id, "xp.memory.swap", base, 30 * mib));
        mutations.execute(every30s.formatted("'state', 'free'", 21), List.of(tenant, id, "xp.memory.swap", base, 20 * mib));
        String billops = "'owner', 'billops', 'owner.type', 'container', 'state', ";
        mutations.execute(every30s.formatted(billops + "'resident'", 21), List.of(tenant, id, "xp.memory.owner.usage", base, 400 * mib));
        mutations.execute(every30s.formatted(billops + "'swap'", 21), List.of(tenant, id, "xp.memory.owner.usage", base, 25 * mib));
        mutations.execute(every30s.formatted("'owner', 'other', 'owner.type', 'other', 'state', 'resident'", 21),
                List.of(tenant, id, "xp.memory.owner.usage", base, 500 * mib));
        mutations.execute(every30s.formatted("'owner', 'old-job', 'owner.type', 'container', 'state', 'resident'", 4), // stopped at minute 1
                List.of(tenant, id, "xp.memory.owner.usage", base, 300 * mib));

        long scanA = base + 5;
        long scanB = base + 25 * 60 + 7;
        String dir = "'mountpoint', '%s', 'path', '%s', 'type', '%s'";
        for (Object[] e : new Object[][] {
                {scanA, "/", "/", "dir", 70}, {scanA, "/", "/var", "dir", 45}, {scanA, "/", "/old", "dir", 10},
                {scanB, "/", "/", "dir", 80}, {scanB, "/", "/var", "dir", 50}, {scanB, "/", "/var/lib/docker", "docker", 40},
                {scanB, "/data", "/data", "dir", 5}}) {
            mutations.execute(once.formatted(dir.formatted(e[1], e[2], e[3])), List.of(tenant, id, "xp.disk.dir.usage", e[0], (int) e[4] * gib));
        }
        mutations.execute(once.formatted("'mountpoint', '/', 'complete', 'false'"), List.of(tenant, id, "xp.disk.scan.duration", scanA, 300));
        mutations.execute(once.formatted("'mountpoint', '/', 'complete', 'true'"), List.of(tenant, id, "xp.disk.scan.duration", scanB, 12));
        for (Object[] k : new Object[][] {{scanA, "images", "total", 25}, {scanB, "images", "total", 30}, {scanB, "images", "reclaimable", 12},
                {scanB, "logs", "total", 6}, {scanB, "logs", "reclaimable", 0}}) {
            mutations.execute(once.formatted("'kind', '" + k[1] + "', 'state', '" + k[2] + "'"), List.of(tenant, id, "xp.docker.disk.usage", k[0], (int) k[3] * gib));
        }
        for (Object[] i : new Object[][] {{scanA, "pruned:0", "image", "false", 9}, {scanB, "app:1", "image", "false", 12}, {scanB, "billops", "logs", "true", 5}}) {
            mutations.execute(once.formatted("'item', '" + i[1] + "', 'kind', '" + i[2] + "', 'in_use', '" + i[3] + "'"),
                    List.of(tenant, id, "xp.docker.item.usage", i[0], (int) i[4] * gib));
        }
        for (Object[] r : new Object[][] {{"xp.docker.repository.usage", "true", 2}, {"xp.docker.repository.images", "true", 1},
                {"xp.docker.repository.usage", "false", 12}, {"xp.docker.repository.images", "false", 15}}) {
            long v = (int) r[2] * ("xp.docker.repository.usage".equals(r[0]) ? gib : 1);
            mutations.execute(once.formatted("'repository', 'akshay172/app', 'in_use', '" + r[1] + "'"), List.of(tenant, id, r[0], scanB, v));
        }
        String fs = "INSERT INTO xp_land_metrics_sum (ResourceAttributes, MetricName, Attributes, TimeUnix, Value, AggregationTemporality, IsMonotonic) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', ?), 'system.filesystem.usage', "
                + "map('device', '/dev/nvme0n1p1', 'mode', 'rw', 'mountpoint', '/', 'type', 'xfs', 'state', ?), toDateTime64(?, 9, 'UTC'), toFloat64(?), 2, false";
        mutations.execute(fs, List.of(tenant, id, "used", scanB, 83 * gib));
        mutations.execute(fs, List.of(tenant, id, "free", scanB, 17 * gib));

        HostUsageQueryService service = new HostUsageQueryService(null, executor);
        QueryScope memRange = new QueryScope(List.of(T1), Instant.ofEpochSecond(base), Instant.ofEpochSecond(base + 660),
                List.of(), List.of(id), List.of(), List.of());
        com.xammer.cloud.xampulse.dto.XpHostMemory m = null;
        for (int i = 0; i < 10 && (m == null || m.owners().size() < 2 || m.history().isEmpty()); i++) {
            m = service.memoryInScope(memRange, id);
            if (m.owners().size() < 2 || m.history().isEmpty()) {
                Thread.sleep(300);
            }
        }
        assertEquals(List.of("apps", "file_cache", "kernel", "free"),
                m.kinds().stream().map(com.xammer.cloud.xampulse.dto.XpHostMemory.Kind::kind).toList());
        assertEquals(1000.0 * mib, m.totalBytes(), 1.0);
        assertEquals(30.0 * mib, m.swapUsedBytes(), 1.0);
        assertEquals(50.0 * mib, m.swapTotalBytes(), 1.0);
        assertEquals(base + 600, m.at().getEpochSecond(), "the newest minute");
        assertEquals(List.of("billops", "other"), m.owners().stream().map(com.xammer.cloud.xampulse.dto.XpHostMemory.Owner::name).toList(),
                "a container that stopped is not in memory now; the rest last");
        assertEquals(25.0 * mib, m.owners().get(0).swapBytes(), 1.0);
        var billopsSeries = m.history().get(0);
        assertEquals("billops", billopsSeries.name());
        assertEquals(11, billopsSeries.points().size(), "one point a minute over the 10 minutes sent");
        billopsSeries.points().forEach(p -> assertEquals(400.0 * mib, p.residentBytes(), 1.0, "minute " + (p.t() - base) / 60));

        QueryScope diskRange = new QueryScope(List.of(T1), Instant.ofEpochSecond(base), Instant.ofEpochSecond(base + 26 * 60),
                List.of(), List.of(id), List.of(), List.of());
        com.xammer.cloud.xampulse.dto.XpHostDisk d = null;
        for (int i = 0; i < 10 && (d == null || d.filesystems().size() < 2 || d.filesystems().get(0).usedBytes() == null); i++) {
            d = service.diskInScope(diskRange, id);
            if (d.filesystems().size() < 2 || d.filesystems().get(0).usedBytes() == null) {
                Thread.sleep(300);
            }
        }
        assertEquals(List.of("/", "/data"), d.filesystems().stream().map(com.xammer.cloud.xampulse.dto.XpHostDisk.Filesystem::mountpoint).toList());
        var root = d.filesystems().get(0);
        assertEquals(80.0 * gib, root.measuredBytes(), 1.0);
        assertEquals(70.0 * gib, root.measuredBytesAtStart(), 1.0, "from the first scan in the range");
        assertEquals(83.0 * gib, root.usedBytes(), 1.0);
        assertEquals(100.0 * gib, root.sizeBytes(), 1.0);
        assertEquals(3.0 * gib, root.notMeasuredBytes(), 1.0);
        assertEquals(Boolean.TRUE, root.complete(), "the newest scan's flag, not the earlier cut-short one");
        assertEquals(12.0, root.scanSeconds(), 1e-9);
        assertEquals(base + 25 * 60, root.measuredAt().getEpochSecond());
        assertEquals(List.of("/var", "/var/lib/docker"), root.entries().stream().map(com.xammer.cloud.xampulse.dto.XpHostDisk.Entry::path).toList(),
                "/old was deleted after the first scan");
        assertEquals(45.0 * gib, root.entries().get(0).bytesAtStart(), 1.0);
        assertNull(root.entries().get(1).bytesAtStart(), "first seen in the newest scan: no growth to show");
        assertEquals("docker", root.entries().get(1).type());
        assertNull(d.filesystems().get(1).notMeasuredBytes(), "df did not report /data: unknown, not 0");

        assertEquals(List.of("images", "logs"), d.docker().kinds().stream().map(com.xammer.cloud.xampulse.dto.XpHostDisk.Kind::kind).toList());
        assertEquals(30.0 * gib, d.docker().kinds().get(0).totalBytes(), 1.0);
        assertEquals(12.0 * gib, d.docker().kinds().get(0).reclaimableBytes(), 1.0);
        assertEquals(List.of("app:1", "billops"), d.docker().items().stream().map(com.xammer.cloud.xampulse.dto.XpHostDisk.Item::name).toList(),
                "the image pruned after the first scan is gone");
        assertFalse(d.docker().items().get(0).inUse());
        var repo = d.docker().repositories().get(0);
        assertEquals("akshay172/app", repo.name());
        assertEquals(1, repo.inUseImages());
        assertEquals(15, repo.unusedImages());
        assertEquals(12.0 * gib, repo.unusedBytes(), 1.0);
    }

    private Map<Long, Double> awaitSeries(QueryScope scope, MetricSpec spec, TenantScopedQueryBuilder.MetricPlan plan, int expected)
            throws InterruptedException {
        Map<Long, Double> out = new java.util.TreeMap<>();
        for (int i = 0; i < 10 && out.size() < expected; i++) {
            out.clear();
            for (Map<String, Object> r : executor.query(builder.metricSeries(scope, spec, plan))) {
                out.put(((Number) r.get("t")).longValue(), ((Number) r.get("v")).doubleValue());
            }
            if (out.size() < expected) {
                Thread.sleep(300);
            }
        }
        return out;
    }

    /**
     * The Infrastructure layers end to end: every host's processes from its latest scrape (an ended pid keeps its
     * older time), and connections as the agent's xampulse_ec2 receiver sends them, read back with their labels.
     */
    @Test
    void layersReadEveryHostsProcessesAndTheConnectionsAgentsSend() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(5 * 60).getEpochSecond();
        String tenant = String.valueOf(T3);
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', ?%s), ?, map(%s), toDateTime64(?, 9, 'UTC'), toFloat64(?)";
        String java = ", 'process.pid', '4121', 'process.executable.name', 'java', 'process.owner', 'app'";
        String cron = ", 'process.pid', '77', 'process.executable.name', 'cron-job', 'process.owner', 'root'";
        mutations.execute(gauge.formatted(java, "'state', 'user'"), List.of(tenant, "i-it-l1", "process.cpu.utilization", t, 0.30));
        mutations.execute(gauge.formatted(java, "'state', 'system'"), List.of(tenant, "i-it-l1", "process.cpu.utilization", t, 0.10));
        mutations.execute(gauge.formatted(cron, "'state', 'user'"), List.of(tenant, "i-it-l1", "process.cpu.utilization", t - 120, 0.50));
        mutations.execute(gauge.formatted(java, ""), List.of(tenant, "i-it-l2", "process.memory.utilization", t, 12.5));
        String c = "'direction', ?, 'process', ?, 'peer', ?, 'port', ?";
        String conn = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-l1'), 'xp.net.connections', map(" + c + "%s), toDateTime64(?, 9, 'UTC'), toFloat64(?)";
        mutations.execute(conn.formatted(""), List.of(tenant, "out", "java", "10.0.1.50", "5432", t, 3));
        mutations.execute(conn.formatted(", 'peer_process', ?"), List.of(tenant, "out", "java", "local", "6379", "redis-server", t, 4));
        mutations.execute(conn.formatted(""), List.of(tenant, "in", "java", "10.0.1.60", "8080", t - 6 * 3600, 5)); // idle for six hours

        QueryScope scope = QueryScope.of(List.of(T3), Instant.ofEpochSecond(t - 900), Instant.ofEpochSecond(t + 600));
        List<Map<String, Object>> procs = List.of();
        for (int i = 0; i < 20 && procs.size() < 3; i++) {
            procs = executor.query(builder.processLatestAll(scope, t - 900));
            if (procs.size() < 3) {
                Thread.sleep(300);
            }
        }
        Map<String, Map<String, Object>> byPid = new HashMap<>();
        procs.forEach(r -> byPid.put(r.get("instance_id") + "/" + r.get("pid") + "/" + r.get("metric"), r));
        assertEquals(3, procs.size(), String.valueOf(procs));
        Map<String, Object> j = byPid.get("i-it-l1/4121/process.cpu.utilization");
        assertEquals(0.40, ((Number) j.get("v")).doubleValue(), 1e-9, "the states of one scrape are added up");
        assertEquals(t, ((Number) j.get("last_t")).longValue());
        assertEquals("java", String.valueOf(j.get("name")));
        assertEquals(t - 120, ((Number) byPid.get("i-it-l1/77/process.cpu.utilization").get("last_t")).longValue(), "an ended pid keeps its older scrape");
        assertEquals(12.5, ((Number) byPid.get("i-it-l2/4121/process.memory.utilization").get("v")).doubleValue(), 1e-9);

        List<Map<String, Object>> conns = List.of();
        for (int i = 0; i < 20 && conns.size() < 3; i++) {
            conns = executor.query(builder.latestMetrics(scope, t - 72 * 3600, List.of("xp.net.connections")));
            if (conns.size() < 3) {
                Thread.sleep(300);
            }
        }
        assertEquals(3, conns.size(), String.valueOf(conns));
        Map<String, Long> lastByPeer = new HashMap<>();
        for (Map<String, Object> r : conns) {
            Map<String, String> l = ContainerQueryService.labels(String.valueOf(r.get("labels_key")));
            lastByPeer.put(l.get("direction") + " " + l.get("process") + " " + l.get("peer") + ":" + l.get("port")
                    + (l.containsKey("peer_process") ? " " + l.get("peer_process") : "") + " x" + Math.round(((Number) r.get("v")).doubleValue()),
                    ((Number) r.get("last_ts")).longValue());
        }
        assertEquals(Map.of("out java 10.0.1.50:5432 x3", t, "out java local:6379 redis-server x4", t, "in java 10.0.1.60:8080 x5", t - 6 * 3600), lastByPeer);
    }

    /** Log lines carry a container's id only; its name comes from the container metrics, for its own tenant only. */
    @Test
    void containerNamesComeFromTheContainerMetricsOfTheSameTenant() throws Exception {
        long t = Instant.now().truncatedTo(ChronoUnit.HOURS).minusSeconds(3600).getEpochSecond();
        String gauge = "INSERT INTO xp_land_metrics_gauge (ResourceAttributes, MetricName, Attributes, TimeUnix, Value) "
                + "SELECT map('xp.tenant_id', ?, 'xp.instance_id', 'i-it-names', 'container.id', ?, 'container.name', ?, 'container.image.name', 'img:1'), "
                + "'container.cpu.utilization', map(), toDateTime64(?, 9, 'UTC'), toFloat64(1)";
        String id = "cd3873256b9c" + "0".repeat(52);
        mutations.execute(gauge, List.of(String.valueOf(T3), id, "xamops-service", t));
        mutations.execute(gauge, List.of(String.valueOf(T2), id, "someone-else", t)); // the same id in another tenant
        Map<String, String> names = new HashMap<>();
        for (int i = 0; i < 20 && names.isEmpty(); i++) {
            for (Map<String, Object> r : executor.query(builder.containerNames(QueryScope.of(List.of(T3), Instant.ofEpochSecond(t - 86_400), Instant.now())))) {
                names.put(String.valueOf(r.get("cid")), String.valueOf(r.get("cname")));
            }
            if (names.isEmpty()) {
                Thread.sleep(300);
            }
        }
        assertEquals(Map.of(id, "xamops-service"), names, "only this tenant's name for the id");
    }

    /**
     * DNS answers from heartbeats: kept for the agent's own tenant, a pair sent again (every 10 minutes while in use)
     * counts once at its newest time, an address that answered to two names lists the newer first, and no tenant reads
     * another's names.
     */
    @Test
    void dnsNamesFromHeartbeatsNameAddressesForTheirOwnTenantOnly() throws Exception {
        long now = Instant.now().getEpochSecond();
        com.xammer.cloud.xampulse.service.agent.DnsNameRecorder rec =
                new com.xammer.cloud.xampulse.service.agent.DnsNameRecorder(new JdbcClickHouseWrites(connections));
        com.xammer.cloud.xampulse.domain.XpAgent a1 = new com.xammer.cloud.xampulse.domain.XpAgent();
        a1.setCloudAccountId(T1);
        a1.setInstanceId("i-it-dns");
        com.xammer.cloud.xampulse.domain.XpAgent a2 = new com.xammer.cloud.xampulse.domain.XpAgent();
        a2.setCloudAccountId(T2);
        a2.setInstanceId("i-it-dns");
        assertEquals(3, rec.record(a1, List.of(dns("198.51.100.10", "management.azure.com", now - 700),
                dns("203.0.113.7", "api.stripe.com", now - 300), dns("203.0.113.7", "files.stripe.com", now - 30))));
        assertEquals(1, rec.record(a1, List.of(dns("198.51.100.10", "management.azure.com", now - 60)))); // resent
        assertEquals(1, rec.record(a2, List.of(dns("198.51.100.10", "evil.example.com", now))));

        QueryScope s1 = QueryScope.of(List.of(T1), Instant.ofEpochSecond(now - 3600), Instant.ofEpochSecond(now));
        List<Map<String, Object>> rows = List.of();
        for (int i = 0; i < 20 && rows.size() < 3; i++) {
            rows = executor.query(builder.apmDnsNames(s1, List.of("198.51.100.10", "203.0.113.7")));
            if (rows.size() < 3) {
                Thread.sleep(250);
            }
        }
        List<String> got = rows.stream().map(r -> r.get("ip") + "=" + r.get("name")).toList();
        assertEquals(List.of("198.51.100.10=management.azure.com", "203.0.113.7=files.stripe.com", "203.0.113.7=api.stripe.com"), got,
                "one row per pair, the newer name first, and nothing of the other tenant's");
        assertEquals((now - 60) * 1000L, ((Number) rows.get(0).get("seen_ms")).longValue(), "the resend's time");
        List<Map<String, Object>> ips = executor.query(builder.apmDnsAddresses(s1, List.of("management.azure.com", "evil.example.com")));
        assertEquals(List.of("198.51.100.10"), ips.stream().map(r -> String.valueOf(r.get("ip"))).toList());
        QueryScope s2 = QueryScope.of(List.of(T2), Instant.ofEpochSecond(now - 3600), Instant.ofEpochSecond(now));
        assertEquals(List.of("evil.example.com"), executor.query(builder.apmDnsNames(s2, List.of("198.51.100.10"))).stream()
                .map(r -> String.valueOf(r.get("name"))).toList());
    }

    private static com.xammer.cloud.xampulse.dto.agent.HeartbeatRequest.DnsName dns(String ip, String name, long at) {
        return new com.xammer.cloud.xampulse.dto.agent.HeartbeatRequest.DnsName(ip, name, at);
    }

    @Test
    void changesAreReadBackForTheirOwnTenantOnceEach() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        com.xammer.cloud.xampulse.service.change.ChangeWriter writer =
                new com.xammer.cloud.xampulse.service.change.ChangeWriter(new JdbcClickHouseWrites(connections));
        java.util.function.BiFunction<Long, String, com.xammer.cloud.xampulse.dto.ChangeEvent> change = (tenant, title) ->
                new com.xammer.cloud.xampulse.dto.ChangeEvent("it-change-1", tenant, now.minusSeconds(60), "DEPLOY_API", "DEPLOY", "SUCCEEDED",
                        title, "checkout-api", "prod", "v1.42", "3f9c2ab", "acme/shop", "ci", "us-east-1", List.of("i-it-1", "asg-web"),
                        "https://ci.example.com/1", "{\"stage\":\"prod\"}");
        writer.write(change.apply(T1, "first post"), now.minusSeconds(5));
        writer.write(change.apply(T1, "retried post"), now); // same change id: FINAL keeps the newest received_at
        writer.write(change.apply(T2, "other tenant"), now);
        java.util.function.Function<Long, ScopedSql> read = tenant -> new ScopedSql(
                "SELECT change_id, title, service, arrayStringConcat(resources, '\\n') AS resources, detail FROM xp_changes FINAL"
                        + " WHERE tenant_id IN (?) AND ts >= fromUnixTimestamp64Milli(?) ORDER BY ts DESC LIMIT 1 BY change_id",
                List.of(tenant, now.minusSeconds(600).toEpochMilli()), List.of(tenant));
        List<Map<String, Object>> mine = List.of();
        for (int i = 0; i < 20 && mine.isEmpty(); i++) {
            mine = executor.query(read.apply(T1));
            if (mine.isEmpty()) {
                Thread.sleep(250);
            }
        }
        assertEquals(1, mine.size(), "one row per change id: " + mine);
        assertEquals("retried post", String.valueOf(mine.get(0).get("title")));
        assertEquals("i-it-1\nasg-web", String.valueOf(mine.get(0).get("resources")));
        assertEquals("{\"stage\":\"prod\"}", String.valueOf(mine.get(0).get("detail")));
        List<Map<String, Object>> theirs = executor.query(read.apply(T2));
        assertEquals(List.of("other tenant"), theirs.stream().map(r -> String.valueOf(r.get("title"))).toList());
    }

    @Test
    void writerRowsAreVisibleToTheReaderOnlyForTheirOwnTenant() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        EventWriter writer = new EventWriter(new JdbcClickHouseWrites(connections));
        writer.record(T1, "ALERT", "it", "round trip", "detail", now);

        QueryScope s1 = QueryScope.of(List.of(T1), now.minusSeconds(600), now.plusSeconds(600));
        QueryScope s2 = QueryScope.of(List.of(T2), now.minusSeconds(600), now.plusSeconds(600));
        // Inserts are asynchronous-free on the native format, but allow a short settle.
        List<Map<String, Object>> mine = awaitRows(s1);
        assertFalse(mine.isEmpty(), "tenant 1 should read its own event");
        assertEquals("round trip", String.valueOf(mine.get(0).get("title")));
        assertTrue(executor.query(builder.events(s2, List.of("ALERT"), 10)).isEmpty(), "tenant 2 must see nothing");
    }

    @Test
    void aReaderStatementWithoutTheTenantSettingReturnsNoRows() throws Exception {
        try (Connection c = DriverManager.getConnection(url, readerUser, readerPassword);
             Statement st = c.createStatement();
             var rs = st.executeQuery("SELECT count() FROM xp_events")) {
            assertTrue(rs.next());
            assertEquals(0L, rs.getLong(1), "the row policy must hide every row when SQL_xp_tenant is the default");
        }
    }

    @Test
    void everyQueryShapeTheServicesUseExecutesAgainstTheLiveReader() {
        Instant to = Instant.now();
        QueryScope scope = QueryScope.of(List.of(T1), to.minusSeconds(3600), to);
        FilterAst none = FilterDslParser.parse("");
        MetricSpec avg = new MetricSpec("system.cpu.utilization", "avg", List.of(), List.of());
        MetricSpec rate = new MetricSpec("system.disk.io", "rate", List.of("direction"), List.of());
        // Filtered shapes too: an unfiltered search never reached the WHERE clause where a SELECT alias named like a
        // column ("toString(severity) AS severity") broke every severity filter on ClickHouse 25.8.
        FilterAst errors = FilterDslParser.parse("severity:>=error service:api \"connection reset\"");
        List<ScopedSql> shapes = List.of(
                builder.search(scope, none, true, 10, null),
                builder.search(scope, errors, true, 10, null),
                builder.search(scope, FilterDslParser.parse("severity:warn"), false, 10, null),
                builder.histogram(scope, errors, 60),
                builder.facet(scope, errors, LogField.SEVERITY, null, 5),
                builder.patterns(scope, errors, 10),
                builder.histogram(scope, none, 60),
                builder.facet(scope, none, LogField.SOURCE, null, 5),
                builder.patterns(scope, none, 10),
                builder.metricSeries(scope, avg, TenantScopedQueryBuilder.planMetric(scope, null)),
                builder.metricSeries(scope, rate, TenantScopedQueryBuilder.planMetric(scope, null)),
                builder.alertMetric(scope, rate),
                builder.lastHeartbeat(scope),
                builder.seriesSpans(scope, "container.cpu.utilization", List.of(new MetricSpec.LabelFilter("container.name", "=", "api"))),
                builder.counterSteps(scope, "system.cpu.time", List.of(new MetricSpec.LabelFilter("state", "=", "idle")), 300),
                builder.errorsPerMinute(scope, "i-it"),
                builder.counterIncrease(scope, "xp.ena.allowance_exceeded", List.of(), "allowance"),
                builder.latestMetrics(scope, to.getEpochSecond() - 3600, List.of("system.cpu.utilization")),
                builder.metricNames(scope),
                builder.baselineSamples(scope, "system.cpu.utilization", 7),
                builder.processLatest(scope, "i-it", to.getEpochSecond()),
                builder.processLatestAll(scope, to.getEpochSecond() - 900),
                builder.processMinutes(scope, "i-it", "process.cpu.utilization", to.getEpochSecond() - 3600, to.getEpochSecond()),
                builder.containerCpuCounters(scope, to.getEpochSecond() - 300),
                builder.apmServices(scope),
                builder.apmServiceSdks(scope),
                builder.apmServiceHosts(scope, "svc"),
                builder.apmOperations(scope, "svc"),
                builder.apmOperationSummary(scope, "svc", new TenantScopedQueryBuilder.OperationKey("SERVER", "GET /x", 0)),
                builder.apmOperationSeries(scope, "svc", new TenantScopedQueryBuilder.OperationKey("SERVER", "GET /x", 0), 300),
                builder.apmOperationErrors(scope, "svc", new TenantScopedQueryBuilder.OperationKey("SERVER", "GET /x", 0), 20),
                builder.apmOperationPlaces(scope, "svc", new TenantScopedQueryBuilder.OperationKey("SERVER", "GET /x", 0)),
                builder.apmCallSearch(scope, "svc", new TenantScopedQueryBuilder.OperationKey("CLIENT", "SELECT x", 0, "postgresql", "db"), true,
                        TenantScopedQueryBuilder.TraceSort.SLOWEST, 10),
                builder.apmCallSample(scope, "svc", new TenantScopedQueryBuilder.OperationKey("CLIENT", "SELECT x", 0, "postgresql", "db")),
                builder.apmCallNoResponse(scope, "svc", new TenantScopedQueryBuilder.OperationKey("CLIENT", "GET", 0, null, "api.example.com")),
                builder.apmCallCallers(scope, "svc", new TenantScopedQueryBuilder.OperationKey("CLIENT", "SELECT x", 0, "postgresql", "db"), 1),
                builder.apmCallCallers(scope, "svc", new TenantScopedQueryBuilder.OperationKey("PRODUCER", "orders publish", 0, null, "kafka"), 3),
                builder.apmSeries(scope, "svc", "GET /x", 300),
                builder.apmCallsOut(scope),
                builder.apmPeerPorts(scope, List.of("192.168.176.5")),
                builder.apmPeerCalls(scope, List.of("4.150.240.10", "uat.xamops.com")),
                builder.apmPeerCalls(scope, List.of("4.150.240.10"), "svc"),
                builder.apmServiceCalls(scope, "caller", "callee"),
                builder.apmPeerSamples(scope, List.of("4.150.240.10")),
                builder.apmDnsNames(scope, List.of("4.150.240.10", "2603:1030:7::1")),
                builder.apmDnsAddresses(scope, List.of("management.azure.com")),
                builder.apmEdges(scope, 1),
                builder.apmEdges(scope, 3),
                builder.traceSearch(scope, new TenantScopedQueryBuilder.TraceFilter("svc", "op", true, 5L, "i-it"), TenantScopedQueryBuilder.TraceSort.RECENT, 20),
                builder.traceSummaries(scope, List.of("0123456789abcdef0123456789abcdef")),
                builder.trace(scope, "0123456789abcdef0123456789abcdef"),
                builder.apmHostOperations(scope, "i-it", to.getEpochSecond() - 3600, to.getEpochSecond()),
                builder.metricSeries(scope, new MetricSpec(ContainerCpu.COUNTER, "rate", List.of("container.name"), List.of()), TenantScopedQueryBuilder.planMetric(scope, null)),
                builder.search(scope, FilterDslParser.parse("container:billops-service -container:api* container:bbbfbd3ba3e4"), true, 10, null),
                builder.facet(scope, none, LogField.CONTAINER, null, 10),
                builder.noise(scope, none, 100, false),
                builder.noise(scope, errors, 50, true),
                builder.noiseTotals(scope, none),
                builder.noiseCoverage(scope),
                builder.containerNames(scope),
                builder.latestMetrics(scope, to.getEpochSecond() - 72 * 3600, List.of("xp.net.connections")),
                builder.events(scope, List.of("ALERT"), 10),
                builder.usageByDay(scope),
                builder.usageBySource(scope),
                builder.backtestLogCount(scope, FilterDslParser.parse("severity:error"), backtestFrom(to), backtestLast(to), 300, 1000),
                builder.backtestPresence(scope, to.getEpochSecond() - 7200, to.getEpochSecond(), 1000));
        for (ScopedSql q : shapes) {
            assertDoesNotThrow(() -> executor.query(q), q.sql());
        }
    }

    @Test
    void v009RejectsRaisingLimitsOrChangingReadonly() throws Exception {
        try (Connection c = DriverManager.getConnection(url, readerUser, readerPassword); Statement st = c.createStatement()) {
            // Only meaningful when V009 has been applied (apply-schema.sh); a profile without it would accept these.
            boolean raised = accepts(st, "SELECT 1 SETTINGS max_rows_to_read = 9999999999");
            boolean readonlyOff = accepts(st, "SELECT 1 SETTINGS readonly = 0");
            assertFalse(raised, "max_rows_to_read above the V009 MAX must be rejected");
            assertFalse(readonlyOff, "readonly must not be lowered by the reader");
        }
    }

    // ------------------------------------------------------------------ helpers

    private List<Map<String, Object>> awaitRows(QueryScope scope) throws InterruptedException {
        List<Map<String, Object>> rows = List.of();
        for (int i = 0; i < 10 && rows.isEmpty(); i++) {
            rows = executor.query(builder.events(scope, List.of("ALERT"), 10));
            if (rows.isEmpty()) {
                Thread.sleep(300);
            }
        }
        return rows;
    }

    private static boolean accepts(Statement st, String sql) {
        try {
            st.execute(sql);
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    private static boolean reachable(String jdbcUrl) {
        try {
            URI u = URI.create(jdbcUrl.substring("jdbc:".length()));
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 8123), 1500);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static Map<String, String> readDotEnv() {
        Map<String, String> out = new HashMap<>();
        for (Path p : List.of(Path.of("deploy/xampulse/.env"), Path.of("../deploy/xampulse/.env"))) {
            if (Files.isRegularFile(p)) {
                try {
                    for (String line : Files.readAllLines(p)) {
                        int i = line.indexOf('=');
                        if (!line.startsWith("#") && i > 0) {
                            out.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
                        }
                    }
                } catch (Exception ignored) {
                    // fall through to the environment
                }
                break;
            }
        }
        return out;
    }
}
