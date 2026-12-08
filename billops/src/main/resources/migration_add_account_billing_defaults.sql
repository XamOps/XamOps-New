-- Migration: per-account billing defaults
--
-- The invoices page's "Manage accounts" dialog saves, per cloud account, an "Entire
-- invoice" discount and a set of manual private rates. Each new draft for the account
-- (Create draft or Upload draft) gets them copied on as ordinary invoice discounts and
-- invoice_private_pricing rows, so nothing downstream changes. Existing invoices are not
-- touched.
--
-- billops has no Flyway and runs ddl-auto=update, so Hibernate creates both tables on its
-- own. This file is here so the change can be applied deliberately and reviewed, and so the
-- CHECKs and index below, which ddl-auto doesn't produce, exist. Safe to run before or
-- after deploying.
--
-- Run once against PostgreSQL.

-- ── Default discount ─────────────────────────────────────────────────────────
--
-- One row per account at most. Deleting the account deletes its default: accounts are
-- removed through JPA with their invoices cascaded, and a plain foreign key would block it.
CREATE TABLE IF NOT EXISTS account_default_discount (
    id                  BIGSERIAL PRIMARY KEY,
    cloud_account_id    BIGINT          NOT NULL
                            REFERENCES cloud_account (id) ON DELETE CASCADE,
    percentage          NUMERIC(5, 2)   NOT NULL,
    updated_at          TIMESTAMP       NULL,
    updated_by_user_id  BIGINT          NULL,
    CONSTRAINT uk_account_default_discount_account UNIQUE (cloud_account_id),
    CONSTRAINT ck_account_default_discount_pct CHECK (percentage > 0 AND percentage <= 100)
);

-- ── Saved private rates ──────────────────────────────────────────────────────
--
-- Same scope and rate columns as invoice_private_pricing. Only level scopes (service,
-- region, usage type) are saved; a single-charge rate names a line no other draft has.
CREATE TABLE IF NOT EXISTS account_private_pricing_rule (
    id                              BIGSERIAL PRIMARY KEY,
    cloud_account_id                BIGINT          NOT NULL
                                        REFERENCES cloud_account (id) ON DELETE CASCADE,
    service_name                    VARCHAR(255)    NOT NULL,
    region_name                     VARCHAR(255)    NULL,
    usage_type                      VARCHAR(255)    NULL,
    unit_rate                       NUMERIC(19, 10) NOT NULL,
    rate_unit                       VARCHAR(255)    NULL,
    exclude_from_overall_discount   BOOLEAN         DEFAULT TRUE,
    -- For reference only: the draft the rate was saved from may later be deleted.
    source_invoice_id               BIGINT          NULL,
    saved_at                        TIMESTAMP       NULL,
    saved_by_user_id                BIGINT          NULL,
    CONSTRAINT ck_account_private_pricing_rule_rate CHECK (unit_rate >= 0)
);

-- Read for one account every time a draft is created.
CREATE INDEX IF NOT EXISTS idx_account_private_pricing_rule_account
    ON account_private_pricing_rule (cloud_account_id);

-- ── Saved single-charge rates ────────────────────────────────────────────────
--
-- A rate on one charge line is saved by what identifies the line on the bill: service,
-- region and usage type exactly as the line carried them, plus its description. Each new
-- draft applies it to the one line matching all four, and skips it otherwise.
ALTER TABLE account_private_pricing_rule
    ADD COLUMN IF NOT EXISTS line_scope BOOLEAN DEFAULT FALSE;
ALTER TABLE account_private_pricing_rule
    ADD COLUMN IF NOT EXISTS line_description VARCHAR(255) NULL;

-- ── Rates applied from the saved ones ────────────────────────────────────────
--
-- Only labels the rate "Saved" on the draft page. It prices like any other rate.
ALTER TABLE invoice_private_pricing
    ADD COLUMN IF NOT EXISTS from_account_default BOOLEAN DEFAULT FALSE;

-- ── Saved rates a draft was created without ──────────────────────────────────
--
-- One row per saved rate that couldn't be applied to a new draft, with the reason, shown
-- on the draft page until it is finalized. A copy of the rate, not a reference, so the
-- notice still reads right after the saved rate changes. Deleted with the draft.
CREATE TABLE IF NOT EXISTS invoice_skipped_default_rate (
    id              BIGSERIAL PRIMARY KEY,
    invoice_id      BIGINT          NOT NULL
                        REFERENCES invoice (id) ON DELETE CASCADE,
    rule_id         BIGINT          NULL,
    scope_label     VARCHAR(1000)   NULL,
    line_scope      BOOLEAN         DEFAULT FALSE,
    unit_rate       NUMERIC(19, 10) NULL,
    rate_unit       VARCHAR(255)    NULL,
    reason          VARCHAR(1000)   NULL,
    recorded_at     TIMESTAMP       NULL
);

CREATE INDEX IF NOT EXISTS idx_invoice_skipped_default_rate_invoice
    ON invoice_skipped_default_rate (invoice_id);