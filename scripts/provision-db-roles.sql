-- Run as the existing DB administrator, against the dedicated Tring database only.
-- Run via provision-db-roles.sh, which configures passwords outside SQL.
\set ON_ERROR_STOP on
BEGIN;
SELECT current_database() = 'tring' AND
       (SELECT rolsuper FROM pg_roles WHERE rolname = current_user) AS correct_database \gset
\if :correct_database
\else
  \echo 'Expected administrator of the dedicated tring database.'
  SELECT 1 / 0;
\endif
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT', name)
FROM (VALUES ('tring_app'), ('tring_migration')) AS roles(name)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = name) \gexec

-- Refuse existing roles that have unexpected privileges or membership; do not silently reuse them.
DO $$
BEGIN
    IF EXISTS (
        SELECT FROM pg_roles r WHERE rolname IN ('tring_app', 'tring_migration')
        AND (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication OR rolinherit OR NOT rolcanlogin
             OR EXISTS (SELECT FROM pg_auth_members WHERE member = r.oid))
    ) THEN
        RAISE EXCEPTION 'Unexpected role attributes or membership; inspect before provisioning';
    END IF;
END $$;

REVOKE CREATE, TEMPORARY ON DATABASE tring FROM PUBLIC, tring_app;
GRANT CONNECT ON DATABASE tring TO tring_app, tring_migration;
ALTER SCHEMA public OWNER TO tring_migration;
REVOKE ALL ON SCHEMA public FROM PUBLIC, tring_app;
GRANT USAGE ON SCHEMA public TO tring_app;

-- Existing volumes may have been migrated by the bootstrap administrator.
-- Limit ownership transfer to known Tring tables. Indexes follow their table.
SELECT format('ALTER TABLE public.%I OWNER TO tring_migration', relname)
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relkind = 'r'
AND c.relname IN ('holiday', 'app_user', 'social_account', 'refresh_token', 'dday', 'flyway_schema_history', 'admin_alert', 'device', 'account_device', 'login_session', 'login_log', 'dday_tag', 'dday_tag_assignment', 'dday_tag_index_key', 'device_push_session', 'device_push_subscription', 'dday_push_delivery', 'dday_push_job')
AND c.relowner <> 'tring_migration'::regrole \gexec
-- Transfer ownership of the known enum if a legacy bootstrap administrator created it.
SELECT format('ALTER TYPE public.%I OWNER TO tring_migration', t.typname)
FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace
WHERE n.nspname = 'public' AND t.typname = 'device_platform' AND t.typtype = 'e'
AND t.typowner <> 'tring_migration'::regrole \gexec
SELECT format('ALTER FUNCTION public.%I(%s) OWNER TO tring_migration', p.proname, pg_get_function_identity_arguments(p.oid))
FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
WHERE n.nspname='public'
AND p.oid IN (to_regprocedure('public.register_device_push(uuid,text,character varying)'),
              to_regprocedure('public.push_due_jobs()'), to_regprocedure('public.cleanup_push_deliveries()'),
              to_regprocedure('public.invalidate_device_push_session()'),
              to_regprocedure('public.push_next_job_time()'), to_regprocedure('public.wake_push_scheduler()'))
AND p.proowner <> 'tring_migration'::regrole \gexec
COMMIT;
