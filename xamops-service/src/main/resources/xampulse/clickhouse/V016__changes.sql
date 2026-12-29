-- XamPulse ClickHouse V016: deploys and configuration changes, per tenant. Holds no credentials.
--
-- A CI/CD pipeline posts a deploy to /api/v1/agent/xampulse/changes with a change token; the backend writes it here
-- for the tenant the token belongs to (never one named in the body). Later sources (CloudTrail) use the same table.
-- Keys and values that look like credentials are stripped from detail before the write.
--
-- ReplacingMergeTree on (tenant, time, change id): a retried post of the same change keeps one row, the newest
-- received_at. Readers use FINAL and LIMIT 1 BY change_id. 90 days: enough to look back on past incidents.
CREATE TABLE IF NOT EXISTS xp_changes
(
    tenant_id UInt64,
    change_id String,
    ts DateTime64(3, 'UTC'),
    received_at DateTime64(3, 'UTC'),
    source LowCardinality(String),
    category LowCardinality(String),
    status LowCardinality(String),
    title String,
    service String,
    environment String,
    version String,
    commit_sha String,
    repo String,
    actor String,
    region LowCardinality(String),
    resources Array(String),
    url String,
    detail String
)
ENGINE = {{REPLICATED}}ReplacingMergeTree(received_at)
PARTITION BY toYYYYMM(ts)
ORDER BY (tenant_id, ts, change_id)
TTL toDateTime(ts) + toIntervalDay(90);
GRANT SELECT ON xp_changes TO xp_reader_role;
GRANT INSERT, SELECT ON xp_changes TO xp_writer_role;
CREATE ROW POLICY IF NOT EXISTS xp_tenant_changes ON xp_changes
    USING tenant_id = toUInt64OrZero(getSetting('SQL_xp_tenant')) AS permissive TO xp_reader_role;
