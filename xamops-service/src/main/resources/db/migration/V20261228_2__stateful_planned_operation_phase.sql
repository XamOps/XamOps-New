-- Stateful data preservation (AutoSpotting): the leg of the planned operation (FORWARD | COMPENSATING) that planned a
-- handoff, so the safety pause ignores only failures of a leg that was undone (review #7). Additive, its own migration
-- so a database that already has spot_stateful_handoff (from V20261228_1) gets the column too.
ALTER TABLE spot_stateful_handoff ADD COLUMN IF NOT EXISTS planned_operation_phase VARCHAR(12);
