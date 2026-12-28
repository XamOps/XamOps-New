-- XamPulse: when a predefined alert condition (one key on one resource) was last seen healthy again, continuously
-- since then. Cleared on every new breach signal, so a re-fire restarts the hold. An unresolved incident whose
-- conditions have all been healthy for the hold time (xampulse.incidents.auto-resolve.hold, 15 min) is resolved by
-- the system. NULL for every existing row: nothing resolves until fresh health evidence arrives.
ALTER TABLE xp_predefined_alert_state ADD COLUMN IF NOT EXISTS recovered_at TIMESTAMPTZ;
