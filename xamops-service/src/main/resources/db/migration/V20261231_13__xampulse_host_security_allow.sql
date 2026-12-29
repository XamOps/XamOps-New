-- XamPulse host security rules: per-account allow-lists. kind CIDR (a source network whose SSH activity is expected)
-- or USER (a user name whose logins and account changes are expected). No FK, like xp_change_ingest_token.
CREATE TABLE IF NOT EXISTS xp_host_security_allow (
    id BIGSERIAL PRIMARY KEY,
    cloud_account_id BIGINT NOT NULL,
    kind VARCHAR(8) NOT NULL,
    value VARCHAR(64) NOT NULL,
    note VARCHAR(200),
    created_by VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_xp_host_security_allow UNIQUE (cloud_account_id, kind, value)
);
CREATE INDEX IF NOT EXISTS idx_xp_host_security_allow_account ON xp_host_security_allow (cloud_account_id);
