-- DBOps findings marked Done or Snoozed, shared by everyone on the account (they were kept in
-- each browser's localStorage before). One row per account and finding id; reopening deletes it.
CREATE TABLE IF NOT EXISTS dbops_finding_status (
    id                 BIGSERIAL PRIMARY KEY,
    cloud_account_id   BIGINT       NOT NULL,
    fix_id             VARCHAR(400) NOT NULL,
    status             VARCHAR(16)  NOT NULL,
    marked_at          TIMESTAMP    NOT NULL,
    snoozed_until      TIMESTAMP,
    marked_by_user_id  BIGINT,
    marked_by          VARCHAR(254),
    CONSTRAINT uq_dbops_finding_status UNIQUE (cloud_account_id, fix_id),
    CONSTRAINT ck_dbops_finding_status CHECK (status IN ('done', 'snoozed'))
);
