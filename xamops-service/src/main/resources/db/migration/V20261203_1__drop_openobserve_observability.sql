-- The Observability (Beta) section and every OpenObserve integration were removed. These tables held only
-- OpenObserve org ids and credentials (observability_config, account_observability_config) and the open
-- agent-silence alerts derived from OpenObserve metrics (agent_silence_alert_state). Nothing reads them any more.
-- XamPulse keeps its own xp_* tables and is unaffected.
-- Back up first if the stored data matters: pg_dump -t observability_config -t account_observability_config
-- -t agent_silence_alert_state.
DROP TABLE IF EXISTS agent_silence_alert_state;
DROP TABLE IF EXISTS account_observability_config;
DROP TABLE IF EXISTS observability_config;
