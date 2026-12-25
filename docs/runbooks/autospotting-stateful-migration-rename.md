# AutoSpotting stateful: migration renumbered before release

The stateful data preservation migration was renamed from `V20261224_1__stateful_slots.sql` to
`V20261228_1__stateful_slots.sql` (commit 87a02faaa, branch `as-stateful-data-preservation`) when the branch was
rebased onto main, because main has its own `V20261224_1__autospotting_group_platform.sql` and Flyway refuses two
migrations with one version. The file content was unchanged by the rename; review #7 later added the column
`spot_stateful_handoff.planned_operation_phase` to the same unreleased file.

## Who is affected

Only a database that applied the old `V20261224_1__stateful_slots.sql`, which means a database that ran a build of this
branch before the rebase. No shared environment did: the branch was never pushed, UAT and production run main, and the
only databases that ran it were local live-test databases (`xamops_e2e_p23d` and `xamops_e2e_stf` on a developer Mac).
The local profile disables Flyway.

## If a database did apply the old name

Flyway sees version 20261224.1 with the description `stateful slots` and the stateful checksum, while main's file of the
same version is `autospotting group platform`. Startup validation fails, or `group_platform` is skipped as applied.

1. Stop the service.
2. Run `flyway repair` against the database, so the history row of 20261224.1 is aligned with main's file.
3. Apply `V20261224_1__autospotting_group_platform.sql` by hand (it is idempotent), then start the service so Flyway
   applies `V20261228_1__stateful_slots.sql`.
4. For a throwaway test database, dropping and recreating it is simpler.
