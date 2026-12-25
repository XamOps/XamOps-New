-- A group that left fallback by revert, re-enable or compensation kept config_mode = FALLBACK, so the drift check
-- compared the live config to the old fallback fingerprint and paused it (DR2_MANAGED_FIELD). Repair those rows.
-- No state, drift or pause column changes: a PAUSED group stays paused until its owner resumes or re-applies it.
UPDATE spot_group
   SET config_mode = 'MANAGED', fallback_fingerprint = NULL
 WHERE config_mode = 'FALLBACK'
   AND (state IN ('ACTIVE', 'REVERTED', 'UNMANAGED', 'GONE')
        OR (state = 'PAUSED' AND paused_from_state = 'ACTIVE'));
