-- XamPulse ClickHouse V014: the names apps looked up, per address (agent 1.6.0+). Holds no credentials.
--
-- An eBPF tracer sees an HTTPS call's address but often not the host name the code used, because that travels
-- encrypted; the call then shows only as an IP. The agent reads the answers to the DNS lookups made on its host and
-- in its containers ("management.azure.com is 4.150.240.10") and sends the pairs with its heartbeat; the backend
-- writes them here for the tenant and host the agent's token names. The APM map uses them to name what was called.
--
-- ReplacingMergeTree on (tenant, address, name, host): the agent resends a pair still in use every 10 minutes, and
-- only the newest last_seen is kept. Readers aggregate (max(last_seen)), so rows not yet merged count once.
-- 30 days: long enough for a pooled connection opened after one lookup, short enough that reused cloud addresses
-- age out.

CREATE TABLE IF NOT EXISTS xp_dns_names
(
    tenant_id UInt64,
    instance_id LowCardinality(String),
    ip String,
    name String,
    last_seen DateTime64(3, 'UTC')
)
ENGINE = {{REPLICATED}}ReplacingMergeTree(last_seen)
ORDER BY (tenant_id, ip, name, instance_id)
TTL toDateTime(last_seen) + toIntervalDay(30);

GRANT SELECT ON xp_dns_names TO xp_reader_role;
GRANT INSERT, SELECT ON xp_dns_names TO xp_writer_role;

CREATE ROW POLICY IF NOT EXISTS xp_tenant_dns_names ON xp_dns_names
    USING tenant_id = toUInt64OrZero(getSetting('SQL_xp_tenant')) AS permissive TO xp_reader_role;
