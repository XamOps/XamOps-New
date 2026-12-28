-- XamAI knowledge base: the confirmed cause and fix of a resolved XamPulse incident or a closed support ticket, drafted by XamAI and approved by a person.
CREATE TABLE IF NOT EXISTS xamai_knowledge_entry (
    id                 BIGSERIAL PRIMARY KEY,
    client_id          BIGINT        NOT NULL,
    cloud_account_id   BIGINT,                      -- incident: always; ticket: when its account resolves inside the ticket's client
    source_type        VARCHAR(16)   NOT NULL,      -- INCIDENT | TICKET
    source_id          BIGINT        NOT NULL,
    status             VARCHAR(16)   NOT NULL,      -- PENDING | DRAFT | APPROVED | REJECTED | SKIPPED | FAILED
    source_title       VARCHAR(300),                -- incident title / ticket subject when drafted
    alert_keys         TEXT,                        -- signature: "rule:12,pre:cpu_high" (incidents)
    hosts              TEXT,                        -- signature: instance ids, comma-joined (incidents)
    resource_keys      TEXT,                        -- signature: predefined resource keys (incidents)
    title_norm         VARCHAR(300),                -- signature: normalised title / subject
    category           VARCHAR(255),                -- signature: ticket category
    service            VARCHAR(255),                -- signature: ticket service
    title              VARCHAR(200),
    cause              TEXT,
    fix                TEXT,
    drafted_cause      TEXT,                        -- XamAI's original text, kept so edits are visible
    drafted_fix        TEXT,
    edited             BOOLEAN       NOT NULL DEFAULT FALSE,
    started_at         TIMESTAMPTZ,                 -- incident opened / ticket created
    resolved_at        TIMESTAMPTZ,                 -- incident resolved / ticket closed
    minutes_to_resolve INTEGER,
    drafted_by         VARCHAR(32)   NOT NULL DEFAULT 'XamAI',
    drafted_at         TIMESTAMPTZ,
    error              VARCHAR(500),
    protection         VARCHAR(64),
    trace_json         TEXT,
    reviewed_by        VARCHAR(255),
    reviewed_at        TIMESTAMPTZ,
    review_note        VARCHAR(500),
    created_at         TIMESTAMPTZ   NOT NULL,
    updated_at         TIMESTAMPTZ   NOT NULL,
    version            BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uq_xamai_knowledge_entry_source UNIQUE (source_type, source_id)
);
CREATE INDEX IF NOT EXISTS idx_xamai_knowledge_entry_client ON xamai_knowledge_entry (client_id, source_type, status);
CREATE INDEX IF NOT EXISTS idx_xamai_knowledge_entry_account ON xamai_knowledge_entry (cloud_account_id, created_at);
