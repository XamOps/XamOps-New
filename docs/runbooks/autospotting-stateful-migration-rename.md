# AutoSpotting stateful: migration history before release

Two changes were made to the stateful data preservation migrations before release:

1. **Renumbered.** `V20261224_1__stateful_slots.sql` became `V20261228_1__stateful_slots.sql` (commit 87a02faaa, branch
   `as-stateful-data-preservation`) at the rebase onto main, because main has its own
   `V20261224_1__autospotting_group_platform.sql` and Flyway refuses two migrations with one version. Content unchanged.
2. **A column added in its own migration.** `V20261228_2__stateful_planned_operation_phase.sql` adds
   `spot_stateful_handoff.planned_operation_phase`. For one commit (9fd032026) the column was edited into
   `V20261228_1` instead; that edit was reverted, so `V20261228_1` has its original content and checksum again.

## Who is affected

Only a database that ran a build of this branch: the branch was never pushed, UAT and production run main, and the only
databases that ran it were local live-test databases (`xamops_e2e_p23d`, `xamops_e2e_stf`) on a developer Mac. The local
profile disables Flyway. For a throwaway test database, dropping and recreating it is the simplest repair in every case.

## History state A: the database applied the old `V20261224_1__stateful_slots.sql`

Flyway sees version 20261224.1 as `stateful slots`, while main's file of that version is `autospotting group platform`:
startup validation fails, or `group_platform` is taken as applied.

1. Stop the service.
2. Delete the history row of the old file: `DELETE FROM flyway_schema_history WHERE version = '20261224.1' AND description = 'stateful slots';`
3. Start the service. Flyway applies `V20261224_1__autospotting_group_platform` (idempotent: `ADD COLUMN IF NOT EXISTS`),
   `V20261228_1__stateful_slots` (every statement is `IF NOT EXISTS`, so the existing stateful tables are kept) and
   `V20261228_2` (adds the column). Check `flyway info` shows all three as Success.

## History state B: the database applied `V20261228_1` from commit 9fd032026 (with the column inside it)

The stored checksum of 20261228.1 differs from the file, so validation fails at startup. The table already has the
column.

1. Stop the service.
2. Run `flyway repair` (it realigns the stored checksum of 20261228.1 with the file).
3. Start the service. Flyway applies `V20261228_2`, which is a no-op there (`ADD COLUMN IF NOT EXISTS`).

## History state C: the database applied `V20261228_1` before 9fd032026

No action. Flyway applies `V20261228_2`, which adds the column (covered by `StatefulPlannedPhaseUpgradeIT`).
