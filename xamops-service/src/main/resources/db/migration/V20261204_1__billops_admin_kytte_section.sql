-- BillOps admin section "AIOps Admin" (key kytte-admin, route /billops-admin-kytte) shipped after
-- every saved admin section list, so no restricted BillOps admin can see it.
--
-- user_tab_access is an allow-list (no rows = unrestricted, any rows = only those keys), and
-- constants/billopsAdminTabs.ts warns that a new key is invisible to already-restricted admins until
-- someone re-saves them or a migration grants it, the way V20260929_2 did for secops-xamlens.
--
-- kytte-admin sits in the Platform Admin module, so it is granted to every restricted user who already
-- holds a Platform Admin section: autospotting-admin, dspm-admin or user-manager. Those keys exist only
-- in the BillOps admin catalog, so no XamOps-only user is touched. Unrestricted users (no rows) already
-- see it and are untouched. Idempotent.
--
-- To reverse: DELETE FROM user_tab_access WHERE tab_name = 'kytte-admin';
--
-- Guarded because the table is created by Hibernate rather than by a migration, so a fresh database
-- may not have it yet when Flyway runs.
DO $$
BEGIN
    IF to_regclass('user_tab_access') IS NOT NULL THEN
        INSERT INTO user_tab_access (user_id, tab_name)
        SELECT DISTINCT uta.user_id, 'kytte-admin'
        FROM user_tab_access uta
        WHERE uta.tab_name IN ('autospotting-admin', 'dspm-admin', 'user-manager')
          AND NOT EXISTS (
              SELECT 1 FROM user_tab_access existing
              WHERE existing.user_id = uta.user_id
                AND existing.tab_name = 'kytte-admin'
          );
    END IF;
END $$;
