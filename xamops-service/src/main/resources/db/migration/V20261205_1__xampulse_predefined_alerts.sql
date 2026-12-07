-- XamPulse predefined infrastructure incidents: durable repeat qualification and email deduplication.

ALTER TABLE xp_incident
    ADD COLUMN IF NOT EXISTS origin VARCHAR(16) NOT NULL DEFAULT 'RULE';
ALTER TABLE xp_incident
    ADD COLUMN IF NOT EXISTS predefined_email_sent_at TIMESTAMPTZ;

CREATE TABLE IF NOT EXISTS xp_predefined_alert_state (
    id BIGSERIAL PRIMARY KEY,
    cloud_account_id BIGINT NOT NULL REFERENCES cloud_account(id),
    condition_key VARCHAR(64) NOT NULL,
    resource_key VARCHAR(512) NOT NULL,
    instance_id VARCHAR(128),
    occurrence_1_at TIMESTAMPTZ,
    occurrence_2_at TIMESTAMPTZ,
    occurrence_3_at TIMESTAMPTZ,
    last_signal_at TIMESTAMPTZ,
    active_incident_id BIGINT REFERENCES xp_incident(id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    version BIGINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_xp_predefined_alert_state_key ON xp_predefined_alert_state (cloud_account_id, condition_key, resource_key);
CREATE INDEX IF NOT EXISTS idx_xp_predefined_alert_state_account ON xp_predefined_alert_state (cloud_account_id);
