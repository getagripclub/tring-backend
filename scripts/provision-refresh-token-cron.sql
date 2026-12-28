-- Run only as the dedicated database administrator, following the V10 migration.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
    IF current_database() <> 'tring'
        OR NOT (SELECT rolsuper FROM pg_roles WHERE rolname = current_user)
        OR current_setting('cron.database_name', true) IS DISTINCT FROM 'tring'
        OR current_setting('cron.use_background_workers', true) IS DISTINCT FROM 'on'
        OR current_setting('cron.timezone', true) IS DISTINCT FROM 'Asia/Seoul'
        OR to_regprocedure('public.cleanup_expired_refresh_tokens()') IS NULL
    THEN
        RAISE EXCEPTION 'Expected the dedicated Tring database, administrator, pg_cron preload/background workers/timezone and V10';
    END IF;
END $$;

CREATE EXTENSION IF NOT EXISTS pg_cron;

-- Background workers do not need a database password or trust authentication.
SELECT 'CREATE ROLE tring_token_cleanup LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT PASSWORD NULL'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'tring_token_cleanup') \gexec

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM pg_roles r WHERE rolname = 'tring_token_cleanup'
        AND (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication OR rolinherit OR NOT rolcanlogin
            OR EXISTS (SELECT FROM pg_auth_members WHERE member = r.oid))
    ) THEN
        RAISE EXCEPTION 'Unexpected cleanup role attributes or membership; inspect before provisioning';
    END IF;
    IF has_table_privilege('tring_token_cleanup', 'public.refresh_token', 'SELECT,INSERT,UPDATE,DELETE')
        OR has_table_privilege('tring_token_cleanup', 'public.app_user', 'SELECT,INSERT,UPDATE,DELETE')
    THEN
        RAISE EXCEPTION 'Cleanup role must not have direct app table privileges';
    END IF;
END $$;

GRANT CONNECT ON DATABASE tring TO tring_token_cleanup;
GRANT USAGE ON SCHEMA public, cron TO tring_token_cleanup;
GRANT EXECUTE ON FUNCTION public.cleanup_expired_refresh_tokens() TO tring_token_cleanup;

-- Mixed deployments may provision V10 before V11. Grant the additional bounded function only when installed.
SELECT to_regprocedure('public.cleanup_expired_login_history()') IS NOT NULL AS has_login_history \gset
\if :has_login_history
DO $$
BEGIN
    IF has_table_privilege('tring_token_cleanup', 'public.login_log', 'SELECT,INSERT,UPDATE,DELETE')
        OR has_table_privilege('tring_token_cleanup', 'public.login_session', 'SELECT,INSERT,UPDATE,DELETE')
    THEN
        RAISE EXCEPTION 'Cleanup role must not have direct login table privileges';
    END IF;
END $$;
GRANT EXECUTE ON FUNCTION public.cleanup_expired_login_history() TO tring_token_cleanup;
\endif

-- V12 is additive; old deployments can still provision the previous jobs independently.
SELECT to_regprocedure('public.cleanup_inactive_devices()') IS NOT NULL AS has_inactive_devices \gset
\if :has_inactive_devices
DO $$
BEGIN
    IF has_table_privilege('tring_token_cleanup', 'public.device', 'SELECT,INSERT,UPDATE,DELETE')
        OR has_table_privilege('tring_token_cleanup', 'public.account_device', 'SELECT,INSERT,UPDATE,DELETE')
    THEN
        RAISE EXCEPTION 'Cleanup role must not have direct device table privileges';
    END IF;
END $$;
GRANT EXECUTE ON FUNCTION public.cleanup_inactive_devices() TO tring_token_cleanup;
\endif

-- Named schedules are idempotent per role. Do not schedule as superuser or app.
SET ROLE tring_token_cleanup;
SELECT cron.schedule(
    'tring-refresh-cleanup',
    '20 3 * * *',
    'SELECT public.cleanup_expired_refresh_tokens()'
);
\if :has_login_history
SELECT cron.schedule(
    'tring-login-history-cleanup',
    '25 3 * * *',
    'SELECT public.cleanup_expired_login_history()'
);
\endif
\if :has_inactive_devices
SELECT cron.schedule(
    'tring-device-cleanup',
    '35 3 * * *',
    'SELECT public.cleanup_inactive_devices()'
);
\endif
-- Limit pg_cron's own per-role run history so this cleanup does not create another unbounded log.
SELECT cron.schedule(
    'tring-cron-history-cleanup',
    '30 3 * * *',
    'DELETE FROM cron.job_run_details WHERE end_time < now() - interval ''7 days'''
);
RESET ROLE;
COMMIT;
