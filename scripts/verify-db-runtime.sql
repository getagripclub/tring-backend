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
ROLLBACK;
