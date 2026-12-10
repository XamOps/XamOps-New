-- XamPulse: when the incident cleanup found this server terminated or gone from AWS. Alert checks skip a server with a
-- value here, so a deleted server can no longer have its incident closed and reopened (with a new email each time).
-- Cleared when the agent checks in or enrols again. NULL for every existing server, which keeps them all watched.
ALTER TABLE xp_agent ADD COLUMN IF NOT EXISTS gone_at TIMESTAMPTZ;
