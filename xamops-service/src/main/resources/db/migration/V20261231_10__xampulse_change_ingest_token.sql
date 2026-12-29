-- XamPulse: tokens CI/CD pipelines use to post deploys and changes (POST /api/v1/agent/xampulse/changes).
-- Only the SHA-256 hex of a token is stored; the raw value is shown once when it is created.
CREATE TABLE IF NOT EXISTS xp_change_ingest_token (
    id BIGSERIAL PRIMARY KEY,
    cloud_account_id BIGINT NOT NULL,
    name VARCHAR(80) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    token_prefix VARCHAR(16) NOT NULL,
    created_by VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL,
    last_used_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    CONSTRAINT uq_xp_change_ingest_token_hash UNIQUE (token_hash)
);
CREATE INDEX IF NOT EXISTS idx_xp_change_ingest_token_account ON xp_change_ingest_token (cloud_account_id, revoked_at);
