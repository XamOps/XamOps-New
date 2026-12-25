-- The mapped reason of a failed launch (a stable code such as INSUFFICIENT_INSTANCE_CAPACITY). Only the code is
-- stored, never the AWS message (FR-SEC-06). Null on rows recorded before this column existed.
ALTER TABLE spot_group_event ADD COLUMN IF NOT EXISTS failure_code VARCHAR(48);
