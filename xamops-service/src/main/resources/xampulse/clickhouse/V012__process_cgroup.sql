-- XamPulse ClickHouse V012: keep process.cgroup in metric labels.
-- The agent (1.4.3 and later) has the hostmetrics process scraper send each process's cgroup as a resource attribute.
-- It names the Docker or containerd container a process runs in (or the systemd service of a host process), so a
-- process can be told apart from its namesakes ("java" in xamops-service, not one of three javas) and joined to its
-- container. It is one value per process: no new series. The landing views keep the identity keys V011 listed plus
-- this one; datapoint attributes still win on a clash. Re-running the statements sets the same queries again.

ALTER TABLE xp_mv_land_metrics_gauge MODIFY QUERY
SELECT
    toUInt64OrZero(ResourceAttributes['xp.tenant_id']) AS tenant_id,
    toDateTime64(TimeUnix, 3, 'UTC') AS ts,
    MetricName AS metric,
    ResourceAttributes['xp.instance_id'] AS instance_id,
    mapUpdate(mapFilter((k, v) -> k IN ('container.id', 'container.name', 'container.image.name', 'process.pid', 'process.executable.name', 'process.owner', 'process.cgroup'), ResourceAttributes), Attributes) AS labels,
    Value AS value,
    'GAUGE' AS kind,
    toUInt16OrDefault(ResourceAttributes['xp.retain_days'], toUInt16(14)) AS retain_days
FROM xp_land_metrics_gauge
WHERE toUInt64OrZero(ResourceAttributes['xp.tenant_id']) != 0;

ALTER TABLE xp_mv_land_metrics_sum MODIFY QUERY
SELECT
    toUInt64OrZero(ResourceAttributes['xp.tenant_id']) AS tenant_id,
    toDateTime64(TimeUnix, 3, 'UTC') AS ts,
    MetricName AS metric,
    ResourceAttributes['xp.instance_id'] AS instance_id,
    mapUpdate(mapFilter((k, v) -> k IN ('container.id', 'container.name', 'container.image.name', 'process.pid', 'process.executable.name', 'process.owner', 'process.cgroup'), ResourceAttributes), Attributes) AS labels,
    Value AS value,
    multiIf(NOT IsMonotonic, 'GAUGE', AggregationTemporality = 1, 'DELTA', 'COUNTER') AS kind,
    toUInt16OrDefault(ResourceAttributes['xp.retain_days'], toUInt16(14)) AS retain_days
FROM xp_land_metrics_sum
WHERE toUInt64OrZero(ResourceAttributes['xp.tenant_id']) != 0;
