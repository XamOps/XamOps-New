-- XamPulse: the last report the install document sent for each server (its release, whether the install worked, and
-- whether application tracing runs there and why not), so Setup shows it instead of someone reading the server's logs.
ALTER TABLE xp_agent ADD COLUMN IF NOT EXISTS install_json TEXT;
