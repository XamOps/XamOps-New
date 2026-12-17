-- XamPulse on Azure: an Azure VM's host id is "az-" plus its 36-character vmId (39 characters), which does not fit the
-- 32 characters sized for EC2 ids ("i-" plus up to 17 hex digits). Widening a varchar is a catalogue-only change in
-- PostgreSQL: no table rewrite and no index rebuild. Every other column that holds a host id is already wider or TEXT.
ALTER TABLE xp_agent ALTER COLUMN instance_id TYPE VARCHAR(64);
