-- =============================================================================
-- Realized EC2 rightsizing savings: one row per AWS (Compute Optimizer)
-- recommendation that the customer actually applied, inside or outside XamOps.
--
-- HOW A ROW IS WRITTEN
--
-- When the AWS rightsizing recommendations are fetched fresh from AWS (Refresh
-- Analysis, or an expired cache), OptimizationService compares the new list with
-- the previous snapshot (cached_data 'rightsizing-{accountId}'). For every EC2
-- recommendation that is no longer listed, it reads the instance's live type with
-- ec2:DescribeInstances. A row is written only when that type EXACTLY equals the
-- recommended type (t3.xlarge -> r6i.large counts; t3.xlarge -> r6i.xlarge does
-- not). The costs and the monthly saving are the ones the recommendation showed.
--
-- The Rightsizing page shows the rows detected in the current calendar month
-- (UTC), so the figure starts at 0 on the 1st. Rows are never deleted by that
-- reset; older months stay for history.
--
-- One row per (account, instance, old type, new type): the same change is never
-- counted twice, however often the recommendation reappears and disappears.
--
-- COLUMN TYPES MATCH HIBERNATE
--
-- Deployed profiles run spring.jpa.hibernate.ddl-auto=update, so Hibernate may
-- create this table before Flyway sees it. Every type below is what Hibernate maps
-- the Ec2RightsizingRealized field to (BIGINT ids, VARCHAR(n) = @Column length,
-- DOUBLE PRECISION for Double, TIMESTAMPTZ for Instant) and the unique constraint
-- carries the entity's name, so whichever runs first the other has nothing to
-- alter. Everything is IF NOT EXISTS, so the file is safe to run twice.
--
-- REVERSAL
--
--   DROP TABLE IF EXISTS ec2_rightsizing_realized;
--
-- Dropping it loses only the realized-savings history. Nothing references it.
-- =============================================================================
CREATE TABLE IF NOT EXISTS ec2_rightsizing_realized (
    id                BIGSERIAL         PRIMARY KEY,
    cloud_account_id  BIGINT            NOT NULL REFERENCES cloud_account(id) ON DELETE CASCADE,
    instance_id       VARCHAR(32)       NOT NULL,
    instance_name     VARCHAR(255),
    region            VARCHAR(32)       NOT NULL,
    old_type          VARCHAR(64)       NOT NULL,
    new_type          VARCHAR(64)       NOT NULL,
    old_monthly_cost  DOUBLE PRECISION  NOT NULL,
    new_monthly_cost  DOUBLE PRECISION  NOT NULL,
    monthly_savings   DOUBLE PRECISION  NOT NULL,
    detected_at       TIMESTAMPTZ       NOT NULL,
    CONSTRAINT uq_ec2_rightsizing_realized_change UNIQUE (cloud_account_id, instance_id, old_type, new_type)
);

-- The read path: one account's rows detected within a month.
CREATE INDEX IF NOT EXISTS ix_ec2_rightsizing_realized_account_detected
    ON ec2_rightsizing_realized (cloud_account_id, detected_at DESC);

COMMENT ON TABLE ec2_rightsizing_realized IS
    'AWS EC2 rightsizing recommendations the customer applied: the recommendation disappeared and the instance now runs exactly the recommended type. One row per (account, instance, old type, new type).';
COMMENT ON COLUMN ec2_rightsizing_realized.monthly_savings IS
    'Estimated monthly saving in USD, as shown on the recommendation (old_monthly_cost - new_monthly_cost).';
COMMENT ON COLUMN ec2_rightsizing_realized.detected_at IS
    'When XamOps noticed the change (the refresh that found it), not when the customer made it.';
