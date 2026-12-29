-- AWS list prices the Waste page uses, stored once for every account (list prices do not depend on who asks).
-- A scan reads them from memory; a price not stored yet is read from the Price List API once and stored. A nightly
-- job re-reads any price AWS has republished since it was stored, and every stored price in a new month.
-- Column types match the JPA entities (AwsPriceCatalogEntry, AwsPriceChange, AwsPriceCatalogRun), so the tables
-- are the same whether this migration or Hibernate (ddl-auto=update) creates them first.
CREATE TABLE IF NOT EXISTS aws_price_catalog (
    id           BIGSERIAL PRIMARY KEY,
    price_key    VARCHAR(512) NOT NULL,             -- PriceQuery.key(): service, region, usage type, unit, filters
    service_code VARCHAR(64)  NOT NULL,
    region_code  VARCHAR(32)  NOT NULL,
    query_json   TEXT         NOT NULL,             -- the query, so the nightly job can ask AWS again
    status       VARCHAR(16)  NOT NULL,             -- FOUND, NOT_FOUND or AMBIGUOUS
    unit         VARCHAR(32)  NOT NULL,
    tiers_json   TEXT,                              -- [{beginRange, endRange, usd}], null unless FOUND
    sku          VARCHAR(64),
    description  TEXT,
    detail       TEXT,                              -- why the selection came out as it did
    published_at TIMESTAMPTZ,                       -- newest Price List publication among the products read
    checked_at   TIMESTAMPTZ  NOT NULL,
    changed_at   TIMESTAMPTZ  NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_aws_price_catalog_key UNIQUE (price_key),
    CONSTRAINT ck_aws_price_catalog_status CHECK (status IN ('FOUND', 'NOT_FOUND', 'AMBIGUOUS'))
);
CREATE INDEX IF NOT EXISTS ix_aws_price_catalog_service ON aws_price_catalog (service_code, checked_at);

-- Every change to a stored price, so a figure the Waste page showed can be traced to the price it used.
CREATE TABLE IF NOT EXISTS aws_price_change (
    id             BIGSERIAL PRIMARY KEY,
    price_key      VARCHAR(512) NOT NULL,
    old_status     VARCHAR(16)  NOT NULL,
    new_status     VARCHAR(16)  NOT NULL,
    old_tiers_json TEXT,
    new_tiers_json TEXT,
    changed_at     TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_aws_price_change_key ON aws_price_change (price_key, changed_at);

-- One row: the server that claims it (one atomic UPDATE) runs the nightly check; the others skip.
CREATE TABLE IF NOT EXISTS aws_price_catalog_run (
    id                   SMALLINT PRIMARY KEY,
    owner                VARCHAR(128),
    started_at           TIMESTAMPTZ,
    last_change_check_at TIMESTAMPTZ,
    last_full_check_at   TIMESTAMPTZ,
    last_outcome         TEXT
);
INSERT INTO aws_price_catalog_run (id) VALUES (1) ON CONFLICT (id) DO NOTHING;
