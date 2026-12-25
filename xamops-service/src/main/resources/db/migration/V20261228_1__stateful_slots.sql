-- Stateful data preservation for AutoSpotting on AWS (design.md 9.1). Additive and idempotent: no existing
-- table, index or enum changes. Handoffs live in their own tables so they never collide with
-- ux_spot_op_running or the group-keyed spot_operation finders.

CREATE TABLE IF NOT EXISTS spot_stateful_group (
  group_id UUID PRIMARY KEY, cloud_account_id BIGINT NOT NULL,
  declared_by VARCHAR(160) NOT NULL, declared_at TIMESTAMPTZ NOT NULL,
  ack_json JSONB NOT NULL, tagged BOOLEAN NOT NULL DEFAULT false,
  hooks_installed BOOLEAN NOT NULL DEFAULT false,
  state VARCHAR(16) NOT NULL,                       -- DECLARED | ACTIVE | DISABLING
  version BIGINT NOT NULL DEFAULT 0);
CREATE INDEX IF NOT EXISTS ix_ssg_account ON spot_stateful_group (cloud_account_id);

CREATE TABLE IF NOT EXISTS spot_stateful_slot (
  id UUID PRIMARY KEY, group_id UUID NOT NULL, name VARCHAR(64) NOT NULL,
  az VARCHAR(32) NOT NULL, volume_ids JSONB NOT NULL, device_map JSONB NOT NULL,
  mount_path VARCHAR(255) NOT NULL, first_use BOOLEAN NOT NULL DEFAULT false,
  state VARCHAR(16) NOT NULL, owner_instance_id VARCHAR(32), last_owner_instance_id VARCHAR(32),
  slot_index INT NOT NULL DEFAULT 0,
  generation BIGINT NOT NULL DEFAULT 0,             -- +1 on every ownership change; sent to the document
  available_since TIMESTAMPTZ, stranded_notified_at TIMESTAMPTZ, updated_at TIMESTAMPTZ NOT NULL,
  version BIGINT NOT NULL DEFAULT 0, UNIQUE (group_id, name));
CREATE INDEX IF NOT EXISTS ix_sss_group ON spot_stateful_slot (group_id);

CREATE TABLE IF NOT EXISTS spot_stateful_handoff (
  id UUID PRIMARY KEY, group_id UUID NOT NULL, cloud_account_id BIGINT NOT NULL,
  slot_id UUID,                                     -- null until SELECT_SLOT, and for ABANDON
  trigger VARCHAR(16) NOT NULL,                     -- LAUNCH_HOOK | TERMINATE_HOOK | INTERRUPTION | REBALANCE | RECONCILE
  decision VARCHAR(24), decision_row VARCHAR(4),    -- row id of table 4.4: 0, W, 1 to 4. CLAIM | MOVE | ABANDON | SLOTLESS_CONTINUE | NOOP
  donor_instance_id VARCHAR(32), recipient_instance_id VARCHAR(32),
  hook_name VARCHAR(64), hook_action_token VARCHAR(64), event_id VARCHAR(64),
  planned_operation_id UUID,                        -- the spot_operation id of the planned operation (P) when decided; null otherwise
  planned_operation_phase VARCHAR(12),              -- FORWARD | COMPENSATING: the leg of P that planned this handoff (review #7)
  idempotency_key VARCHAR(64) NOT NULL,
  status VARCHAR(16) NOT NULL,                      -- QUEUED | RUNNING | WAITING | SUCCEEDED | FAILED
  phase VARCHAR(12) NOT NULL DEFAULT 'FORWARD',     -- FORWARD | COMPENSATING
  step_seq INT NOT NULL DEFAULT 0, first_mutation_seq INT,
  error_code VARCHAR(64), error_message VARCHAR(1000),
  requested_by VARCHAR(160) NOT NULL DEFAULT 'SYSTEM',
  group_action_applied BOOLEAN NOT NULL DEFAULT false, -- failed-handoff-group-action done (PD-12)
  event_time TIMESTAMPTZ,                           -- interruption: the notice time; the deadline is +120 s
  deadline_at TIMESTAMPTZ NOT NULL, created_at TIMESTAMPTZ NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL, finished_at TIMESTAMPTZ,
  version BIGINT NOT NULL DEFAULT 0);
CREATE UNIQUE INDEX IF NOT EXISTS ux_ssh_idem ON spot_stateful_handoff (cloud_account_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS ux_ssh_active_slot ON spot_stateful_handoff (slot_id)
  WHERE slot_id IS NOT NULL AND status IN ('QUEUED','RUNNING','WAITING');
CREATE INDEX IF NOT EXISTS ix_ssh_planned ON spot_stateful_handoff (planned_operation_id) WHERE planned_operation_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS ix_ssh_group_active ON spot_stateful_handoff (group_id) WHERE status IN ('QUEUED','RUNNING','WAITING');

CREATE TABLE IF NOT EXISTS spot_stateful_handoff_step (
  handoff_id UUID NOT NULL, seq INT NOT NULL, name VARCHAR(48) NOT NULL,
  status VARCHAR(20) NOT NULL,                      -- INTENT_RECORDED | DONE | IN_PROGRESS | FAILED | SKIPPED
  idempotency_token VARCHAR(64) NOT NULL,           -- uuidv5(handoff_id, seq)
  cloud_request_ids JSONB, input JSONB, output JSONB,
  lease_generation BIGINT NOT NULL, attempts INT NOT NULL DEFAULT 0,
  intent_at TIMESTAMPTZ NOT NULL, completed_at TIMESTAMPTZ,
  PRIMARY KEY (handoff_id, seq));

-- The stack outputs the coverage job reads (stateful design 7.1): whether the stateful statements, document and rule
-- are deployed, and the document name with the stack's suffix.
DO $$
BEGIN
  IF to_regclass('cloud_account') IS NOT NULL THEN
    ALTER TABLE cloud_account ADD COLUMN IF NOT EXISTS as_stateful_enabled VARCHAR(5);
    ALTER TABLE cloud_account ADD COLUMN IF NOT EXISTS as_stateful_document_name VARCHAR(128);
  END IF;
END $$;
