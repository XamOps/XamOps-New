-- XamPulse ClickHouse V013: traces (APM). V001 to V012 are never edited. Holds no credentials.
--
-- Path: the app's OpenTelemetry SDK sends spans to the XamPulse agent on its host, the agent forwards them through the
-- edge (token) to the gateway, which strips any xp.* a client sent and stamps the tenant, instance and retention from
-- the authenticated headers (as for logs and metrics), then the ClickHouse exporter writes xp_land_traces.
--
-- xp_land_traces: the exporter's columns exactly. Probed from otelcol-contrib 0.131.0 with create_schema=true (a
-- missing or mistyped column fails every export). Short TTL: the view below copies rows out at insert time.
CREATE TABLE IF NOT EXISTS xp_land_traces
(
    `Timestamp` DateTime64(9, 'UTC'),
    `TraceId` String,
    `SpanId` String,
    `ParentSpanId` String,
    `TraceState` String,
    `SpanName` LowCardinality(String),
    `SpanKind` LowCardinality(String),
    `ServiceName` LowCardinality(String),
    `ResourceAttributes` Map(LowCardinality(String), String),
    `ScopeName` String,
    `ScopeVersion` String,
    `SpanAttributes` Map(LowCardinality(String), String),
    `Duration` UInt64,
    `StatusCode` LowCardinality(String),
    `StatusMessage` String,
    `Events.Timestamp` Array(DateTime64(9, 'UTC')),
    `Events.Name` Array(LowCardinality(String)),
    `Events.Attributes` Array(Map(LowCardinality(String), String)),
    `Links.TraceId` Array(String),
    `Links.SpanId` Array(String),
    `Links.TraceState` Array(String),
    `Links.Attributes` Array(Map(LowCardinality(String), String))
)
ENGINE = {{REPLICATED}}MergeTree
PARTITION BY toDate(Timestamp)
ORDER BY (ServiceName, Timestamp)
TTL toDateTime(Timestamp) + toIntervalHour(2);

-- One row per span. The attributes the pages filter and group on are columns, read from both the current and the older
-- OpenTelemetry semantic conventions (http.request.method / http.method, db.query.text / db.statement, ...). The first
-- "exception" event is kept as columns: the error's type, message and stack. entry = the span starts work in its
-- service: a server or consumer span, or a root span of inner work such as a scheduled job. A root client or producer
-- span is a call the service made with no request around it (a background job's SQL or AWS call, as an eBPF tracer
-- sees it): it is a call out, never one of the service's requests. held = 1: a request held open by design (SockJS
-- polling and streaming transports, a WebSocket upgrade); held = 2: a request the service made to itself over
-- loopback (a container's own health check). Both are listed, but left out of requests and response times.
-- A server span named only by wildcards (Beyla without route information: "POST /*/*/*/*") is named after its path,
-- ids replaced by {id} (all digits, long hex, or six or more characters mixing letters and digits), at most 7 parts.
-- A client span whose server port is in Linux's ephemeral range (32768-60999) has its ends the wrong way round (an eBPF
-- tracer that joined a pooled connection after it opened reports the caller's own address and port as the server):
-- its peer is left empty rather than naming the caller as a database. The map puts such calls with the caller's
-- other calls to the same database system.
-- A client HTTP call marked failed only because no response was seen (status 0, no exception, no message: an eBPF
-- tracer sees the request but cannot read the answer, as with HTTP/2 over TLS) is not counted as failed: its status
-- is UNSET and attrs['xp.outcome'] says 'no response seen'. A refused connection (CONNECT) or a timeout (499) stays failed.
CREATE TABLE IF NOT EXISTS xp_spans
(
    tenant_id UInt64,
    ts DateTime64(6, 'UTC') CODEC(Delta, ZSTD(1)),
    trace_id String CODEC(ZSTD(1)),
    span_id String CODEC(ZSTD(1)),
    parent_span_id String CODEC(ZSTD(1)),
    service LowCardinality(String),
    name LowCardinality(String),
    kind LowCardinality(String),
    entry UInt8,
    held UInt8,
    duration_ns UInt64 CODEC(T64, ZSTD(1)),
    status LowCardinality(String),
    status_message String CODEC(ZSTD(3)),
    instance_id LowCardinality(String),
    container_id String CODEC(ZSTD(1)),
    http_method LowCardinality(String),
    http_route String CODEC(ZSTD(1)),
    http_status UInt16,
    url_path String CODEC(ZSTD(3)),
    peer LowCardinality(String),
    db_system LowCardinality(String),
    db_name LowCardinality(String),
    db_statement String CODEC(ZSTD(3)),
    messaging_system LowCardinality(String),
    exception_type String CODEC(ZSTD(1)),
    exception_message String CODEC(ZSTD(3)),
    exception_stack String CODEC(ZSTD(3)),
    attrs Map(LowCardinality(String), String) CODEC(ZSTD(3)),
    resource Map(LowCardinality(String), String) CODEC(ZSTD(3)),
    retain_days UInt16 DEFAULT 14,
    INDEX idx_trace trace_id TYPE bloom_filter(0.001) GRANULARITY 1,
    INDEX idx_duration duration_ns TYPE minmax GRANULARITY 1
)
ENGINE = {{REPLICATED}}MergeTree
PARTITION BY toDate(ts)
ORDER BY (tenant_id, service, toStartOfHour(ts), name, ts)
TTL toDateTime(ts) + toIntervalDay(retain_days);

-- Rows without a gateway-stamped tenant are dropped here, never stored under tenant 0. Kind and status are upper case
-- without the protobuf prefix whatever form the exporter writes ("Server", "SPAN_KIND_SERVER": SERVER).
-- A process's command line is never kept (it can carry credentials and tokens in its flags); the agent drops it too.
CREATE MATERIALIZED VIEW IF NOT EXISTS xp_mv_land_traces TO xp_spans AS
SELECT
    toUInt64OrZero(ResourceAttributes['xp.tenant_id']) AS tenant_id,
    toDateTime64(Timestamp, 6, 'UTC') AS ts,
    TraceId AS trace_id,
    SpanId AS span_id,
    ParentSpanId AS parent_span_id,
    if(ServiceName = '', 'unknown_service', ServiceName) AS service,
    if(kind = 'SERVER' AND match(SpanName, '^[A-Z]+ /[*/]*$') AND url_path != '',
       concat(splitByChar(' ', SpanName)[1], ' ', arrayStringConcat(arrayMap(x -> multiIf(match(x, '^[0-9]+$'), '{id}',
           match(x, '^[0-9a-fA-F-]{16,}$'), '{id}', length(x) >= 6 AND match(x, '[0-9]') AND match(x, '[A-Za-z]'), '{id}', x),
           arraySlice(splitByChar('/', substring(url_path, 1, 300)), 1, 8)), '/')),
       SpanName) AS name,
    replaceOne(upper(SpanKind), 'SPAN_KIND_', '') AS kind,
    toUInt8(kind IN ('SERVER', 'CONSUMER') OR (ParentSpanId = '' AND kind NOT IN ('CLIENT', 'PRODUCER'))) AS entry,
    multiIf(http_status = 101 OR match(url_path, '/[^/]+/[^/]+/(xhr|xhr_streaming|eventsource|htmlfile|jsonp|websocket)$'), 1,
            kind = 'SERVER' AND (startsWith(if(SpanAttributes['client.address'] != '', SpanAttributes['client.address'], SpanAttributes['net.sock.peer.addr']), '127.')
                OR if(SpanAttributes['client.address'] != '', SpanAttributes['client.address'], SpanAttributes['net.sock.peer.addr']) IN ('::1', 'localhost')), 2,
            0) AS held,
    Duration AS duration_ns,
    if(kind = 'CLIENT' AND http_status = 0 AND http_method NOT IN ('', 'CONNECT') AND replaceOne(upper(StatusCode), 'STATUS_CODE_', '') = 'ERROR' AND StatusMessage = '' AND NOT has(`Events.Name`, 'exception'), 'UNSET', replaceOne(upper(StatusCode), 'STATUS_CODE_', '')) AS status,
    StatusMessage AS status_message,
    ResourceAttributes['xp.instance_id'] AS instance_id,
    ResourceAttributes['container.id'] AS container_id,
    upper(if(SpanAttributes['http.request.method'] != '', SpanAttributes['http.request.method'], SpanAttributes['http.method'])) AS http_method,
    SpanAttributes['http.route'] AS http_route,
    toUInt16OrZero(if(SpanAttributes['http.response.status_code'] != '', SpanAttributes['http.response.status_code'], SpanAttributes['http.status_code'])) AS http_status,
    if(SpanAttributes['url.path'] != '', SpanAttributes['url.path'], splitByChar('?', SpanAttributes['http.target'])[1]) AS url_path,
    multiIf(SpanAttributes['peer.service'] != '', SpanAttributes['peer.service'],
            kind = 'CLIENT' AND toUInt16OrZero(if(SpanAttributes['server.port'] != '', SpanAttributes['server.port'], SpanAttributes['net.peer.port'])) BETWEEN 32768 AND 60999, '',
            SpanAttributes['server.address'] != '', SpanAttributes['server.address'],
            SpanAttributes['net.peer.name'] != '', SpanAttributes['net.peer.name'], '') AS peer,
    if(SpanAttributes['db.system.name'] != '', SpanAttributes['db.system.name'], SpanAttributes['db.system']) AS db_system,
    if(SpanAttributes['db.namespace'] != '', SpanAttributes['db.namespace'], SpanAttributes['db.name']) AS db_name,
    substring(if(SpanAttributes['db.query.text'] != '', SpanAttributes['db.query.text'], SpanAttributes['db.statement']), 1, 4000) AS db_statement,
    SpanAttributes['messaging.system'] AS messaging_system,
    if(has(`Events.Name`, 'exception'), `Events.Attributes`[indexOf(`Events.Name`, 'exception')]['exception.type'], '') AS exception_type,
    substring(if(has(`Events.Name`, 'exception'), `Events.Attributes`[indexOf(`Events.Name`, 'exception')]['exception.message'], ''), 1, 2000) AS exception_message,
    substring(if(has(`Events.Name`, 'exception'), `Events.Attributes`[indexOf(`Events.Name`, 'exception')]['exception.stacktrace'], ''), 1, 16000) AS exception_stack,
    if(kind = 'CLIENT' AND http_status = 0 AND http_method NOT IN ('', 'CONNECT') AND replaceOne(upper(StatusCode), 'STATUS_CODE_', '') = 'ERROR' AND StatusMessage = '' AND NOT has(`Events.Name`, 'exception'), mapUpdate(SpanAttributes, map('xp.outcome', 'no response seen')), SpanAttributes) AS attrs,
    mapFilter((k, v) -> NOT startsWith(k, 'xp.') AND k NOT IN ('process.command_args', 'process.command_line'), ResourceAttributes) AS resource,
    toUInt16OrDefault(ResourceAttributes['xp.retain_days'], toUInt16(14)) AS retain_days
FROM xp_land_traces
WHERE toUInt64OrZero(ResourceAttributes['xp.tenant_id']) != 0;

-- Requests, errors and latency per minute: per service, operation and host, and per database or remote host for the
-- spans that call out. Kept 90 days, like log volume; the spans themselves follow the account's retention.
CREATE TABLE IF NOT EXISTS xp_span_stats_1m
(
    tenant_id UInt64,
    minute DateTime('UTC'),
    service LowCardinality(String),
    entry UInt8,
    held UInt8,
    kind LowCardinality(String),
    name LowCardinality(String),
    instance_id LowCardinality(String),
    db_system LowCardinality(String),
    peer LowCardinality(String),
    calls SimpleAggregateFunction(sum, UInt64),
    errors SimpleAggregateFunction(sum, UInt64),
    time_ms SimpleAggregateFunction(sum, Float64),
    max_ms SimpleAggregateFunction(max, Float64),
    q_state AggregateFunction(quantilesTDigest(0.5, 0.95, 0.99), Float64)
)
ENGINE = {{REPLICATED}}AggregatingMergeTree
PARTITION BY toYYYYMM(minute)
ORDER BY (tenant_id, service, entry, kind, name, instance_id, db_system, peer, minute, held)
TTL minute + toIntervalDay(90);

CREATE MATERIALIZED VIEW IF NOT EXISTS xp_mv_span_stats_1m TO xp_span_stats_1m AS
SELECT
    tenant_id,
    toStartOfMinute(ts) AS minute,
    service,
    entry,
    held,
    kind,
    name,
    instance_id,
    db_system,
    peer,
    count() AS calls,
    countIf(status = 'ERROR') AS errors,
    sum(duration_ns / 1e6) AS time_ms,
    max(duration_ns / 1e6) AS max_ms,
    quantilesTDigestState(0.5, 0.95, 0.99)(duration_ns / 1e6) AS q_state
FROM xp_spans
GROUP BY tenant_id, minute, service, entry, held, kind, name, instance_id, db_system, peer;

GRANT SELECT ON xp_spans TO xp_reader_role;
GRANT SELECT ON xp_span_stats_1m TO xp_reader_role;
GRANT INSERT, SELECT ON xp_land_traces TO xp_writer_role;
GRANT INSERT, SELECT ON xp_spans TO xp_writer_role;
GRANT INSERT, SELECT ON xp_span_stats_1m TO xp_writer_role;

CREATE ROW POLICY IF NOT EXISTS xp_tenant_spans ON xp_spans
    USING tenant_id = toUInt64OrZero(getSetting('SQL_xp_tenant')) AS permissive TO xp_reader_role;
CREATE ROW POLICY IF NOT EXISTS xp_tenant_span_stats_1m ON xp_span_stats_1m
    USING tenant_id = toUInt64OrZero(getSetting('SQL_xp_tenant')) AS permissive TO xp_reader_role;

-- Logs read from files (Docker stdout, application logs) arrive without OpenTelemetry trace context, but an app that
-- prints its trace id (logback "%X{trace_id}" with the OpenTelemetry Java agent, a JSON "traceId" field) can still be
-- joined to its trace: when the line has no TraceId, the first trace_id / traceId / trace.id followed by 32 hex
-- characters in the text is used (and the same for a 16-character span id). Only lines that mention "trace" are
-- searched. Otherwise the view is V001's, unchanged; re-running sets the same query again.
ALTER TABLE xp_mv_land_logs MODIFY QUERY
SELECT
    toUInt64OrZero(ResourceAttributes['xp.tenant_id']) AS tenant_id,
    toDateTime64(Timestamp, 3, 'UTC') AS ts,
    ResourceAttributes['cloud.region'] AS region,
    ResourceAttributes['xp.instance_id'] AS instance_id,
    ServiceName AS service,
    ResourceAttributes['xp.source'] AS source,
    ResourceAttributes['container.id'] AS container_id,
    ResourceAttributes['k8s.namespace.name'] AS k8s_ns,
    ResourceAttributes['k8s.pod.name'] AS k8s_pod,
    multiIf(
        upper(SeverityText) IN ('FATAL', 'CRITICAL', 'EMERGENCY', 'ALERT') OR SeverityNumber >= 21, 'FATAL',
        upper(SeverityText) IN ('ERROR', 'ERR') OR SeverityNumber >= 17, 'ERROR',
        upper(SeverityText) IN ('WARN', 'WARNING') OR SeverityNumber >= 13, 'WARN',
        upper(SeverityText) = 'DEBUG' OR (SeverityNumber >= 5 AND SeverityNumber < 9), 'DEBUG',
        upper(SeverityText) = 'TRACE' OR (SeverityNumber >= 1 AND SeverityNumber < 5), 'TRACE',
        'INFO') AS severity,
    Body AS body,
    if(TraceId != '', TraceId,
       if(positionCaseInsensitive(Body, 'trace') > 0, lower(extract(Body, '(?i)trace[_.]?id"?\\s*[:=]\\s*"?([0-9a-f]{32})')), '')) AS trace_id,
    if(SpanId != '', SpanId,
       if(positionCaseInsensitive(Body, 'span') > 0, lower(extract(Body, '(?i)span[_.]?id"?\\s*[:=]\\s*"?([0-9a-f]{16})')), '')) AS span_id,
    mapUpdate(LogAttributes, map('xp.demo', ResourceAttributes['xp.demo'])) AS attrs,
    toUInt16OrDefault(ResourceAttributes['xp.retain_days'], toUInt16(14)) AS retain_days
FROM xp_land_logs
WHERE toUInt64OrZero(ResourceAttributes['xp.tenant_id']) != 0;
