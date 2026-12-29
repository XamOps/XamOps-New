-- Kytte Agent Observability customers onboarded from BillOps admin (AIOps Admin), and the agent keys issued
-- to them through Kytte. The key itself is never stored: Kytte returns it once and keeps only a hash.
CREATE TABLE IF NOT EXISTS kytte_customer (
    id                  BIGSERIAL PRIMARY KEY,
    name                VARCHAR(120) NOT NULL,
    aws_account_id      VARCHAR(12),
    contact_email       VARCHAR(254),
    plan                VARCHAR(16)  NOT NULL,
    status              VARCHAR(16)  NOT NULL,
    agent_limit         INT          NOT NULL,
    kytte_group_id      VARCHAR(80),
    group_state         VARCHAR(24)  NOT NULL DEFAULT 'NOT_CREATED',
    created_by_user_id  BIGINT,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_kytte_customer_name UNIQUE (name),
    CONSTRAINT ck_kytte_customer_plan CHECK (plan IN ('STARTER','GROWTH','ENTERPRISE')),
    CONSTRAINT ck_kytte_customer_status CHECK (status IN ('TRIAL','ACTIVE','SUSPENDED')),
    CONSTRAINT ck_kytte_customer_group_state CHECK (group_state IN ('NOT_CREATED','LINKED'))
);

CREATE TABLE IF NOT EXISTS kytte_customer_key (
    id                  BIGSERIAL PRIMARY KEY,
    customer_id         BIGINT       NOT NULL REFERENCES kytte_customer(id),
    kytte_key_id        VARCHAR(80)  NOT NULL,
    name                VARCHAR(80)  NOT NULL,
    prefix              VARCHAR(40),
    agent_name          VARCHAR(80)  NOT NULL,
    created_by_user_id  BIGINT,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    revoked_at          TIMESTAMPTZ,
    revoked_by_user_id  BIGINT,
    CONSTRAINT uq_kytte_customer_key_kytte_id UNIQUE (kytte_key_id)
);
CREATE INDEX IF NOT EXISTS ix_kytte_customer_key_customer ON kytte_customer_key (customer_id);
