-- Periods in which XamOps could not control a feature connection's groups (role missing, stack unreadable,
-- permissions denied). The savings ledger excludes measured time inside a gap (billing). No foreign key to
-- feature_connection: the row is deleted with the account, the gap is a financial record and stays.
CREATE TABLE IF NOT EXISTS feature_connection_control_gap (
    id               BIGSERIAL PRIMARY KEY,
    cloud_account_id BIGINT       NOT NULL,
    feature          VARCHAR(32)  NOT NULL,
    reason           VARCHAR(32)  NOT NULL,
    started_at       TIMESTAMPTZ  NOT NULL,
    ended_at         TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_fccg_account_started ON feature_connection_control_gap (cloud_account_id, started_at);
CREATE UNIQUE INDEX IF NOT EXISTS uq_fccg_one_open ON feature_connection_control_gap (cloud_account_id, feature)
    WHERE ended_at IS NULL;
