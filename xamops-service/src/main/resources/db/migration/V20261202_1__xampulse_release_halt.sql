-- XamPulse staged rollout: an agent release that made servers stop reporting is halted for good, so its servers go back
-- to the stable release and stay there (a fixed build ships under a new version name). Not tenant data: one row per
-- halted release. To clear a halt that was wrong: DELETE FROM xp_release_halt WHERE version = '<version>';
CREATE TABLE IF NOT EXISTS xp_release_halt (
    version VARCHAR(32) PRIMARY KEY,
    halted_at TIMESTAMPTZ NOT NULL,
    reason VARCHAR(500) NOT NULL
);
