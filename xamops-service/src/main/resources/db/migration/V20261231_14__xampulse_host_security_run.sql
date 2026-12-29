-- XamPulse host security rules: the outcome of the latest rule run per account, so coverage can say "rules could not
-- run" instead of "covered" when a ClickHouse read failed or no run finished recently. One row per account, written by
-- the backend that runs the per-minute job and read by every backend. No FK, like xp_host_security_allow.
CREATE TABLE IF NOT EXISTS xp_host_security_run (
    cloud_account_id BIGINT PRIMARY KEY,
    last_run_at TIMESTAMPTZ NOT NULL,
    last_ok_at TIMESTAMPTZ,
    failed_reads VARCHAR(64),
    reason VARCHAR(64)
);
