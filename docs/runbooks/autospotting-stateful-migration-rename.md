# AutoSpotting stateful: migration history before release

Two changes were made to the stateful data preservation migrations before release:

1. **Renumbered.** `V20261224_1__stateful_slots.sql` became `V20261228_1__stateful_slots.sql` (commit 87a02faaa, branch
   `as-stateful-data-preservation`) at the rebase onto main, because main has its own
   `V20261224_1__autospotting_group_platform.sql` and Flyway refuses two migrations with one version. Content unchanged.
2. **A column added in its own migration.** `V20261228_2__stateful_planned_operation_phase.sql` adds
   `spot_stateful_handoff.planned_operation_phase`. For one commit (9fd032026) the column was edited into
   `V20261228_1` instead; that edit was reverted, so `V20261228_1` has its original content and checksum again.

## Where this applies

- **UAT and production:** not affected. They never ran this branch; their first deploy of it applies `V20261228_1` and
  `V20261228_2` in order (Flyway is on there).
- **Developer databases that ran this branch:** the local live-test databases `xamops_e2e_p23d` and `xamops_e2e_stf`
  (127.0.0.1:55490). The `local` profile disables Flyway (`application-local.properties`: `spring.flyway.enabled=false`),
  so starting the service with that profile migrates nothing. Every step below therefore runs Flyway explicitly, once.

**First choice for a throwaway test database: drop it and recreate it** (Hibernate base plus all migrations, as the
live-test harness does). Use the steps below only to keep its data.

## Running Flyway once against a local database

Run the service jar once with Flyway enabled for that run (the run migrates, then you stop it):

```
java -jar xamops-service.jar --spring.profiles.active=local \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:55490/<db> --spring.datasource.username=<user> \
  --spring.datasource.password=<password> \
  --spring.flyway.enabled=true --spring.flyway.baseline-on-migrate=true --spring.flyway.baseline-version=20260929.2
```

Stop it once the log shows `Successfully applied` (or `Schema ... is up to date`).

`repair` is not run by the service. The project has no Flyway Maven plugin, so use the Flyway CLI against the same
database:

```
flyway -url=jdbc:postgresql://127.0.0.1:55490/<db> -user=<user> -password=<password> \
  -locations=filesystem:xamops-service/src/main/resources/db/migration repair
```

Without the CLI, the same call from a one-file Java program on the service jar's classpath works
(`Flyway.configure().dataSource(url, user, password).locations("filesystem:...").load().repair()`; the live-test harness
used this pattern, `FlywayBaseline.java`).

## History state A: the database applied the old `V20261224_1__stateful_slots.sql`

This assumes the database last migrated from commit 4a5b575b3 (the only build that applied the old file; its highest
version is 20261224.1). Flyway sees 20261224.1 as `stateful slots`, while main's file of that version is
`autospotting group platform`.

1. Stop the service.
2. `DELETE FROM flyway_schema_history WHERE version = '20261224.1' AND description = 'stateful slots';`
3. Run Flyway once (command above). It applies `V20261224_1__autospotting_group_platform` (`ADD COLUMN IF NOT EXISTS`),
   `V20261228_1__stateful_slots` (every statement `IF NOT EXISTS`, the stateful tables are kept) and `V20261228_2`. If the
   database also has rows above 20261228.2, add `--spring.flyway.out-of-order=true` for that run.

## History state B: the database applied `V20261228_1` from commit 9fd032026 (column inside it)

The stored checksum of 20261228.1 differs from the file, so validation fails.

1. Stop the service.
2. Run `flyway repair` (command above): it realigns the stored checksum of 20261228.1.
3. Run Flyway once. It applies `V20261228_2`, a no-op there (`ADD COLUMN IF NOT EXISTS`).

## History state C: the database applied `V20261228_1` before 9fd032026

Run Flyway once (command above). It applies `V20261228_2`, which adds the column. Under the `local` profile without
that run, nothing is applied and the F-3 query fails at runtime on the missing column.

## Check after every state

```
SELECT version, description, success FROM flyway_schema_history
 WHERE version IN ('20261224.1', '20261228.1', '20261228.2') ORDER BY installed_rank;
SELECT table_name, column_name FROM information_schema.columns
 WHERE (table_name, column_name) IN (('spot_group', 'platform_details'), ('spot_stateful_handoff', 'planned_operation_phase'));
```

Expect three successful rows (`autospotting group platform`, `stateful slots`, `stateful planned operation phase`) and
both columns.
