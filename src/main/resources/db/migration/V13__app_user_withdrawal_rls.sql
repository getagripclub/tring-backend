-- Preserve pre-auth account lookup, signup and profile updates; scope only DELETE.
-- Each policy is command-specific: an all-command permissive policy could defeat DELETE RLS.
SET LOCAL lock_timeout = '5s';

CREATE POLICY app_user_auth_select ON "${flyway:defaultSchema}".app_user
    FOR SELECT TO tring_app USING (TRUE);
CREATE POLICY app_user_auth_insert ON "${flyway:defaultSchema}".app_user
    FOR INSERT TO tring_app WITH CHECK (TRUE);
CREATE POLICY app_user_auth_update ON "${flyway:defaultSchema}".app_user
    FOR UPDATE TO tring_app USING (TRUE) WITH CHECK (TRUE);
CREATE POLICY app_user_owner_delete ON "${flyway:defaultSchema}".app_user
    FOR DELETE TO tring_app
    USING (id = NULLIF(current_setting('app.user_id', true), '')::uuid);

ALTER TABLE "${flyway:defaultSchema}".app_user ENABLE ROW LEVEL SECURITY;

-- Prevent rewriting an account's identity/creation timestamp to evade the DELETE predicate.
-- PostgreSQL row locks can use the existing profile column UPDATE privilege.
REVOKE UPDATE ON "${flyway:defaultSchema}".app_user FROM PUBLIC, tring_app;
REVOKE UPDATE (id, created_at) ON "${flyway:defaultSchema}".app_user FROM PUBLIC, tring_app;
GRANT UPDATE (email, nickname) ON "${flyway:defaultSchema}".app_user TO tring_app;
GRANT DELETE ON "${flyway:defaultSchema}".app_user TO tring_app;
