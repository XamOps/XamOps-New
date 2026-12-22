-- XamPulse ClickHouse V015: who sends each service its requests, for the entry points of the service map.
--
-- A request that a traced service made carries that service's trace context (a parent span), so the map draws it as a
-- call between the two services. Every other request came from something that is not traced: a load balancer, a
-- browser or other client on the internet, a server or container without the tracer, a queue, or a timer. Those are
-- counted here per minute, per service and host, by caller:
--   internet          any public address, as one caller (a public site would otherwise have a row per visitor)
--   an address        a private address as the tracer recorded it (the backend names it: a load balancer, a server)
--   queue:SYSTEM      a message taken from a queue (a consumer span), by messaging system
--   job               work that no request started (a root span that is not a server span, such as a scheduled job)
--   empty             a request whose caller address the tracer did not record
-- Only what counts as a request (entry = 1, held = 0), so the callers of a service add up to its requests that no
-- traced service made. A request from loopback is held = 2 (a container checking its own health), so it is not here.
-- Kept 90 days, like the per-minute stats.
--
-- The last day is filled from the spans already stored, once: only while the table holds nothing older than the
-- current minute, so a second run (after a failed first one) never counts a span twice. The view is created first, so
-- new spans are counted even if that fill fails. The two minutes before it runs are not filled: spans of those minutes
-- that were already stored are left out, rather than risk counting late ones twice.

CREATE TABLE IF NOT EXISTS xp_span_callers_1m
(
    tenant_id UInt64,
    minute DateTime('UTC'),
    service LowCardinality(String),
    instance_id LowCardinality(String),
    caller LowCardinality(String),
    calls SimpleAggregateFunction(sum, UInt64),
    errors SimpleAggregateFunction(sum, UInt64),
    q_state AggregateFunction(quantilesTDigest(0.5, 0.95, 0.99), Float64)
)
ENGINE = {{REPLICATED}}AggregatingMergeTree
PARTITION BY toYYYYMM(minute)
ORDER BY (tenant_id, service, caller, instance_id, minute)
TTL minute + toIntervalDay(90);

CREATE MATERIALIZED VIEW IF NOT EXISTS xp_mv_span_callers_1m TO xp_span_callers_1m AS
WITH
    replaceRegexpOne(multiIf(attrs['client.address'] != '', attrs['client.address'], attrs['network.peer.address'] != '', attrs['network.peer.address'],
        attrs['net.sock.peer.addr'] != '', attrs['net.sock.peer.addr'], attrs['net.peer.ip']), '^::ffff:', '') AS caller_addr,
    toUInt32(toIPv4OrZero(caller_addr)) AS caller_v4
SELECT
    tenant_id,
    toStartOfMinute(ts) AS minute,
    service,
    instance_id,
    multiIf(kind = 'CONSUMER', concat('queue:', if(messaging_system != '', messaging_system, 'unknown')),
            kind != 'SERVER', 'job',
            caller_addr = '', '',
            caller_v4 != 0 AND NOT (bitShiftRight(caller_v4, 24) = 10 OR bitShiftRight(caller_v4, 20) = 2753 OR bitShiftRight(caller_v4, 16) = 49320
                OR bitShiftRight(caller_v4, 22) = 401 OR bitShiftRight(caller_v4, 16) = 43518 OR bitShiftRight(caller_v4, 24) = 127), 'internet',
            isIPv6String(caller_addr) AND NOT match(lower(caller_addr), '^(f[cd]|fe[89ab]|::1$)'), 'internet',
            caller_addr) AS caller,
    count() AS calls,
    countIf(status = 'ERROR') AS errors,
    quantilesTDigestState(0.5, 0.95, 0.99)(duration_ns / 1e6) AS q_state
FROM xp_spans
WHERE entry = 1 AND held = 0 AND parent_span_id = ''
GROUP BY tenant_id, minute, service, instance_id, caller;

INSERT INTO xp_span_callers_1m (tenant_id, minute, service, instance_id, caller, calls, errors, q_state)
WITH
    replaceRegexpOne(multiIf(attrs['client.address'] != '', attrs['client.address'], attrs['network.peer.address'] != '', attrs['network.peer.address'],
        attrs['net.sock.peer.addr'] != '', attrs['net.sock.peer.addr'], attrs['net.peer.ip']), '^::ffff:', '') AS caller_addr,
    toUInt32(toIPv4OrZero(caller_addr)) AS caller_v4
SELECT
    tenant_id,
    toStartOfMinute(ts) AS minute,
    service,
    instance_id,
    multiIf(kind = 'CONSUMER', concat('queue:', if(messaging_system != '', messaging_system, 'unknown')),
            kind != 'SERVER', 'job',
            caller_addr = '', '',
            caller_v4 != 0 AND NOT (bitShiftRight(caller_v4, 24) = 10 OR bitShiftRight(caller_v4, 20) = 2753 OR bitShiftRight(caller_v4, 16) = 49320
                OR bitShiftRight(caller_v4, 22) = 401 OR bitShiftRight(caller_v4, 16) = 43518 OR bitShiftRight(caller_v4, 24) = 127), 'internet',
            isIPv6String(caller_addr) AND NOT match(lower(caller_addr), '^(f[cd]|fe[89ab]|::1$)'), 'internet',
            caller_addr) AS caller,
    count() AS calls,
    countIf(status = 'ERROR') AS errors,
    quantilesTDigestState(0.5, 0.95, 0.99)(duration_ns / 1e6) AS q_state
FROM xp_spans
WHERE entry = 1 AND held = 0 AND parent_span_id = ''
    AND ts >= toStartOfMinute(now()) - INTERVAL 1 DAY AND ts < toStartOfMinute(now()) - INTERVAL 1 MINUTE
    AND (SELECT count() FROM xp_span_callers_1m WHERE minute < toStartOfMinute(now()) - INTERVAL 1 MINUTE) = 0
GROUP BY tenant_id, minute, service, instance_id, caller
SETTINGS max_execution_time = 900;

GRANT SELECT ON xp_span_callers_1m TO xp_reader_role;
GRANT INSERT, SELECT ON xp_span_callers_1m TO xp_writer_role;

CREATE ROW POLICY IF NOT EXISTS xp_tenant_span_callers_1m ON xp_span_callers_1m
    USING tenant_id = toUInt64OrZero(getSetting('SQL_xp_tenant')) AS permissive TO xp_reader_role;
