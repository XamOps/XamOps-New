-- Security findings open or join XamPulse SECURITY incidents (xampulse.security.incidents.enabled).
-- Additive only: nullable columns, no FK, no backfill. Rows stored before keep NULLs.
ALTER TABLE cloud_security_finding ADD COLUMN IF NOT EXISTS xp_incident_id BIGINT;
ALTER TABLE cloud_security_finding ADD COLUMN IF NOT EXISTS instance_id VARCHAR(128);
ALTER TABLE cloud_security_finding ADD COLUMN IF NOT EXISTS principal VARCHAR(1024);
ALTER TABLE cloud_security_finding ADD COLUMN IF NOT EXISTS source_ip VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_csf_account_incident ON cloud_security_finding (cloud_account_id, xp_incident_id);
