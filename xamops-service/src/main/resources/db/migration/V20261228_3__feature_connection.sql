-- A customer-created, feature-scoped write connection into a read-only AWS account (AutoSpotting-only stack).
-- Named generically (feature = 'AUTOSPOTTING') so other automations can follow (OQ-06).
CREATE TABLE IF NOT EXISTS feature_connection (
    id                   BIGSERIAL PRIMARY KEY,
    cloud_account_id     BIGINT       NOT NULL REFERENCES cloud_account(id),
    feature              VARCHAR(32)  NOT NULL,
    state                VARCHAR(24)  NOT NULL,
    external_id          TEXT,                       -- encrypted at rest; null once DISCONNECTED
    next_external_id     TEXT,                       -- encrypted at rest; set while an owner rotation is pending
    role_arn             VARCHAR(2048),              -- computed server side, never from a request
    role_name            VARCHAR(64)  NOT NULL,
    stack_name           VARCHAR(128) NOT NULL,
    stack_id             VARCHAR(2048),
    stack_region         VARCHAR(32),
    template_version     VARCHAR(32),
    forwarder_role_id    VARCHAR(128),
    stack_status         VARCHAR(48),
    permissions_verified BOOLEAN,                    -- null = unknown, true = simulated ok, false = simulated denied
    missing_actions      TEXT,                       -- comma separated, set with permissions_verified = false
    failure_code         VARCHAR(48),
    consecutive_failures INT          NOT NULL DEFAULT 0,
    pending_expires_at   TIMESTAMPTZ,
    role_missing_since   TIMESTAMPTZ,
    last_probe_at        TIMESTAMPTZ,
    last_verified_at     TIMESTAMPTZ,
    connected_at         TIMESTAMPTZ,
    disconnected_at      TIMESTAMPTZ,
    created_by_user_id   BIGINT,
    quick_create_window_start TIMESTAMPTZ,           -- rate limit: start of the current hour window
    quick_create_count   INT          NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_feature_connection_account_feature UNIQUE (cloud_account_id, feature),
    CONSTRAINT ck_feature_connection_state CHECK (state IN
        ('PENDING','CONNECTED','STACK_UNREADABLE','ROLE_MISSING','DISCONNECTED'))
);
CREATE INDEX IF NOT EXISTS ix_feature_connection_state ON feature_connection (state, last_probe_at);
