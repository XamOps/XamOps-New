-- First failed role check of a run of failures (set at failure 1, cleared on the next successful check). The
-- control gap for ROLE_MISSING starts here, not at role_missing_since (third failure), so billed savings can only
-- be understated (PD-21a). Additive and nullable.
ALTER TABLE feature_connection ADD COLUMN IF NOT EXISTS check_failing_since TIMESTAMPTZ;
