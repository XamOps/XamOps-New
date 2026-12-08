-- XamPulse predefined alerts, per account: on or off, the threshold (where the alert has one) and email on or off. A
-- predefined alert with no row here runs with the catalog's defaults; resetting it deletes its row. The settings go with
-- the account (ON DELETE CASCADE): they mean nothing without it.
CREATE TABLE IF NOT EXISTS xp_predefined_alert_setting (
    id BIGSERIAL PRIMARY KEY,
    cloud_account_id BIGINT NOT NULL REFERENCES cloud_account(id) ON DELETE CASCADE,
    condition_key VARCHAR(64) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    threshold DOUBLE PRECISION,
    email BOOLEAN NOT NULL DEFAULT TRUE,
    updated_by BIGINT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_xp_predefined_alert_setting ON xp_predefined_alert_setting (cloud_account_id, condition_key);
CREATE INDEX IF NOT EXISTS idx_xp_predefined_alert_setting_account ON xp_predefined_alert_setting (cloud_account_id);
