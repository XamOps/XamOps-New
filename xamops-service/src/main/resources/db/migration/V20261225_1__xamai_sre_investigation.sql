-- XamAI SRE: one automatic, view-only investigation per XamPulse incident.
CREATE TABLE IF NOT EXISTS xamai_investigation (
    id                BIGSERIAL PRIMARY KEY,
    incident_id       BIGINT       NOT NULL,
    cloud_account_id  BIGINT       NOT NULL,
    status            VARCHAR(16)  NOT NULL,
    probable_cause    TEXT,
    confidence        VARCHAR(8),
    report            TEXT,
    steps_json        TEXT,
    sources_json      TEXT,
    protection        VARCHAR(64),
    error             TEXT,
    trigger_reason    VARCHAR(16)  NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL,
    started_at        TIMESTAMPTZ,
    finished_at       TIMESTAMPTZ,
    CONSTRAINT uq_xamai_investigation_incident UNIQUE (incident_id)
);
CREATE INDEX IF NOT EXISTS idx_xamai_investigation_account ON xamai_investigation (cloud_account_id, created_at);
