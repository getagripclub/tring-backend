-- Runs only on disposable test stacks as tring_app. All fixture writes roll back.
\set ON_ERROR_STOP on
BEGIN;
DO $$
DECLARE
    forbidden text;
BEGIN
    IF current_user <> 'tring_app' THEN
        RAISE EXCEPTION 'Not the runtime role';
    END IF;
    IF NOT EXISTS (
        SELECT FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relname = 'dday'
        AND c.relowner = 'tring_migration'::regrole
    ) THEN
        RAISE EXCEPTION 'Migration role must own schedule table';
    END IF;
    FOREACH forbidden IN ARRAY ARRAY[
        'CREATE TABLE public.forbidden (id integer)',
        'CREATE TEMP TABLE forbidden (id integer)',
        'ALTER TABLE public.dday ADD COLUMN forbidden text',
        'DROP TABLE public.dday',
        'TRUNCATE public.dday',
        'DELETE FROM public.flyway_schema_history',
        'UPDATE public.login_log SET logged_in_at = now()',
        'DELETE FROM public.login_log',
        'DELETE FROM public.device',
        'DELETE FROM public.account_device',
        'SELECT public.cleanup_inactive_devices()',
        'DELETE FROM public.admin_alert',
        'UPDATE public.admin_alert SET kind = ''changed''',
        'UPDATE public.flyway_schema_history SET success = false',
        'SET ROLE tring_migration',
        'SET ROLE tring',
        'CREATE ROLE forbidden',
        'ALTER TABLE public.dday DISABLE ROW LEVEL SECURITY'
    ] LOOP
        BEGIN
            EXECUTE forbidden;
            RAISE EXCEPTION 'Runtime unexpectedly authorized: %', forbidden;
        EXCEPTION WHEN insufficient_privilege THEN
            NULL;
        END;
    END LOOP;
END $$;

INSERT INTO public.app_user (id, email, nickname, created_at)
VALUES ('00000000-0000-0000-0000-000000000001', NULL, NULL, now());
INSERT INTO public.dday (id, user_id, name, name_format, target_date, created_at, updated_at)
VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001','synthetic fixture',0, current_date, now(), now());
UPDATE public.dday SET name = 'updated fixture' WHERE id = '00000000-0000-0000-0000-000000000002';
DO $$ BEGIN
    IF (SELECT name FROM public.dday WHERE id = '00000000-0000-0000-0000-000000000002') <> 'updated fixture' THEN
        RAISE EXCEPTION 'Runtime CRUD failed';
    END IF;
END $$;
DELETE FROM public.dday WHERE id = '00000000-0000-0000-0000-000000000002';
INSERT INTO public.admin_alert (id, kind, occurred_at, delivery_status)
VALUES ('00000000-0000-0000-0000-000000000003', 'HTTP_5XX', now(), 'PENDING');
UPDATE public.admin_alert SET delivery_status = 'SENT', finished_at = now()
WHERE id = '00000000-0000-0000-0000-000000000003';
DO $$ BEGIN
    IF (SELECT delivery_status FROM public.admin_alert WHERE id = '00000000-0000-0000-0000-000000000003') <> 'SENT' THEN
        RAISE EXCEPTION 'Runtime alert history write failed';
    END IF;
END $$;
INSERT INTO public.device (id, installation_id, platform, created_at, last_login_at, last_token_issued_at)
VALUES ('00000000-0000-0000-0000-000000000004', '00000000-0000-0000-0000-000000000005', 'WEB', now(), now(), now());
INSERT INTO public.account_device (user_id, device_id, linked_at, last_login_at)
VALUES ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000004', now(), now());
INSERT INTO public.login_session (id, user_id, device_id, created_at)
VALUES ('00000000-0000-0000-0000-000000000006', '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000004', now());
INSERT INTO public.login_log (id, user_id, session_id, provider, logged_in_at)
VALUES ('00000000-0000-0000-0000-000000000007', '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000006', 'google', now());
UPDATE public.account_device SET last_login_at = now() WHERE device_id = '00000000-0000-0000-0000-000000000004';
DO $$ BEGIN
    IF (SELECT count(*) FROM public.login_log WHERE id = '00000000-0000-0000-0000-000000000007') <> 1 THEN
        RAISE EXCEPTION 'Runtime login history write failed';
    END IF;
END $$;
ROLLBACK;
