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
        AND c.relowner = 'tring_migration'::regrole AND c.relrowsecurity AND NOT c.relforcerowsecurity
    ) THEN
        RAISE EXCEPTION 'Migration role must own schedule table';
    END IF;
    IF NOT has_table_privilege(current_user, 'public.app_user', 'DELETE') OR
       has_table_privilege(current_user, 'public.app_user', 'UPDATE') OR
       NOT has_column_privilege(current_user, 'public.app_user', 'email', 'UPDATE') OR
       NOT has_column_privilege(current_user, 'public.app_user', 'nickname', 'UPDATE') OR
       has_column_privilege(current_user, 'public.app_user', 'id', 'UPDATE') OR
       has_column_privilege(current_user, 'public.app_user', 'created_at', 'UPDATE') THEN
        RAISE EXCEPTION 'Unexpected account withdrawal privileges';
    END IF;
    IF NOT EXISTS (
        SELECT FROM pg_class WHERE oid='public.app_user'::regclass
        AND relowner='tring_migration'::regrole AND relrowsecurity AND NOT relforcerowsecurity
    ) OR (SELECT count(*) FROM pg_policies WHERE schemaname='public' AND tablename='app_user') <> 4 OR
       NOT EXISTS (
           SELECT FROM pg_policies
           WHERE schemaname='public' AND tablename='app_user' AND policyname='app_user_owner_delete'
             AND roles=ARRAY['tring_app']::name[] AND cmd='DELETE'
             AND qual=$predicate$(id = (NULLIF(current_setting('app.user_id'::text, true), ''::text))::uuid)$predicate$
             AND with_check IS NULL
       ) THEN
        RAISE EXCEPTION 'Unexpected account withdrawal RLS';
    END IF;
    IF (SELECT count(*) FROM pg_class WHERE oid IN ('public.dday_tag'::regclass, 'public.dday_tag_assignment'::regclass)
        AND relowner='tring_migration'::regrole AND relrowsecurity AND NOT relforcerowsecurity) <> 2 OR
       (SELECT count(*) FROM pg_policies WHERE schemaname='public'
         AND tablename IN ('dday_tag','dday_tag_assignment') AND roles=ARRAY['tring_app']::name[]
         AND cmd='ALL'
         AND qual=$predicate$(user_id = (NULLIF(current_setting('app.user_id'::text, true), ''::text))::uuid)$predicate$
         AND with_check=qual) <> 2 THEN
        RAISE EXCEPTION 'Unexpected tag RLS';
    END IF;
    IF NOT has_table_privilege(current_user,'public.dday_tag','SELECT') OR
       NOT has_table_privilege(current_user,'public.dday_tag','INSERT') OR
       NOT has_table_privilege(current_user,'public.dday_tag','DELETE') OR
       has_table_privilege(current_user,'public.dday_tag','UPDATE,TRUNCATE') OR
       NOT has_column_privilege(current_user,'public.dday_tag','name_ciphertext','UPDATE') OR
       NOT has_column_privilege(current_user,'public.dday_tag','name_hash','UPDATE') OR
       has_column_privilege(current_user,'public.dday_tag','index_key','UPDATE') OR
       NOT has_column_privilege(current_user,'public.dday_tag','color','UPDATE') OR
       has_column_privilege(current_user,'public.dday_tag','id','UPDATE') OR
       has_column_privilege(current_user,'public.dday_tag','user_id','UPDATE') OR
       NOT has_table_privilege(current_user,'public.dday_tag_assignment','SELECT') OR
       NOT has_table_privilege(current_user,'public.dday_tag_assignment','INSERT') OR
       NOT has_table_privilege(current_user,'public.dday_tag_assignment','DELETE') OR
       has_table_privilege(current_user,'public.dday_tag_assignment','UPDATE,TRUNCATE') OR
       has_any_column_privilege(current_user,'public.dday_tag_assignment','UPDATE') THEN
        RAISE EXCEPTION 'Unexpected tag grants';
    END IF;
    IF NOT EXISTS (SELECT FROM pg_class WHERE oid='public.dday_tag_index_key'::regclass
                   AND relowner='tring_migration'::regrole) OR
       NOT has_table_privilege(current_user,'public.dday_tag_index_key','SELECT') OR
       NOT has_table_privilege(current_user,'public.dday_tag_index_key','INSERT') OR
       has_table_privilege(current_user,'public.dday_tag_index_key','UPDATE,DELETE,TRUNCATE') OR
       has_any_column_privilege(current_user,'public.dday_tag_index_key','UPDATE') THEN
        RAISE EXCEPTION 'Unexpected index key marker grants';
    END IF;
    IF (SELECT count(*) FROM pg_class WHERE oid IN ('public.device_push_session'::regclass,
        'public.device_push_subscription'::regclass,'public.dday_push_job'::regclass,'public.dday_push_delivery'::regclass)
        AND relowner='tring_migration'::regrole AND relrowsecurity AND NOT relforcerowsecurity) <> 4 OR
       NOT has_table_privilege(current_user,'public.device_push_session','SELECT') OR
       has_table_privilege(current_user,'public.device_push_session','INSERT,UPDATE,DELETE,TRUNCATE') OR
       NOT has_table_privilege(current_user,'public.device_push_subscription','SELECT') OR
       NOT has_table_privilege(current_user,'public.device_push_subscription','DELETE') OR
       has_table_privilege(current_user,'public.device_push_subscription','INSERT,UPDATE,TRUNCATE') OR
       has_table_privilege(current_user,'public.dday_push_delivery','UPDATE,DELETE,TRUNCATE') OR
       has_column_privilege(current_user,'public.dday_push_delivery','user_id','UPDATE') OR
       has_column_privilege(current_user,'public.dday_push_delivery','device_id','UPDATE') OR
       NOT has_column_privilege(current_user,'public.dday_push_delivery','state','UPDATE') OR
       has_table_privilege(current_user,'public.dday_push_job','UPDATE,TRUNCATE') OR
       has_column_privilege(current_user,'public.dday_push_job','user_id','UPDATE') OR
       NOT has_column_privilege(current_user,'public.dday_push_job','next_check_at','UPDATE') OR
       NOT has_column_privilege(current_user,'public.dday_push_job','recalculate_from','UPDATE') OR
       NOT has_function_privilege(current_user,'public.register_device_push(uuid,text,character varying)','EXECUTE') OR
       NOT has_function_privilege(current_user,'public.push_due_jobs()','EXECUTE') OR
       NOT has_function_privilege(current_user,'public.push_next_job_time()','EXECUTE') OR
       has_function_privilege(current_user,'public.wake_push_scheduler()','EXECUTE') OR
       has_function_privilege(current_user,'public.invalidate_device_push_session()','EXECUTE') THEN
        RAISE EXCEPTION 'Unexpected push RLS or grants';
    END IF;
    FOREACH forbidden IN ARRAY ARRAY[
        'CREATE TABLE public.forbidden (id integer)',
        'CREATE TEMP TABLE forbidden (id integer)',
        'ALTER TABLE public.dday ADD COLUMN forbidden text',
        'DROP TABLE public.dday',
        'TRUNCATE public.dday',
        'TRUNCATE public.dday_tag',
        'TRUNCATE public.dday_tag_assignment',
        'UPDATE public.dday_tag_index_key SET key_marker=key_marker',
        'DELETE FROM public.dday_tag_index_key',
        'TRUNCATE public.dday_tag_index_key',
        'UPDATE public.dday_tag SET user_id=user_id',
        'UPDATE public.dday_tag_assignment SET tag_id=tag_id',
        'ALTER TABLE public.dday_tag DISABLE ROW LEVEL SECURITY',
        'TRUNCATE public.app_user',
        'UPDATE public.app_user SET id=id',
        'UPDATE public.app_user SET created_at=created_at',
        'ALTER TABLE public.app_user DISABLE ROW LEVEL SECURITY',
        'DELETE FROM public.flyway_schema_history',
        'UPDATE public.login_log SET logged_in_at = now()',
        'DELETE FROM public.login_log',
        'DELETE FROM public.device',
        'DELETE FROM public.social_account',
        'DELETE FROM public.login_session',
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

-- Before startup, this temporary marker is rolled back with the fixture. An
-- already initialized stack keeps its own marker, never compares or prints it.
INSERT INTO public.dday_tag_index_key (singleton,key_marker)
VALUES (TRUE,decode(repeat('00',32),'hex')) ON CONFLICT (singleton) DO NOTHING;

INSERT INTO public.app_user (id, email, nickname, created_at)
VALUES ('00000000-0000-0000-0000-000000000001', NULL, NULL, now()),
       ('00000000-0000-0000-0000-000000000099', NULL, NULL, now());
-- Existing auth pre-context lookup, row locking, profile update and signup remain legal.
SELECT id FROM public.app_user WHERE id='00000000-0000-0000-0000-000000000001' FOR NO KEY UPDATE;
UPDATE public.app_user SET nickname='updated fixture' WHERE id='00000000-0000-0000-0000-000000000001';
DO $$
DECLARE affected INTEGER;
BEGIN
    DELETE FROM public.app_user;
    GET DIAGNOSTICS affected = ROW_COUNT;
    IF affected <> 0 THEN RAISE EXCEPTION 'Missing-context account DELETE must affect zero rows'; END IF;
    BEGIN
        PERFORM set_config('app.user_id','invalid',true);
        DELETE FROM public.app_user;
        RAISE EXCEPTION 'Invalid UUID context unexpectedly accepted';
    EXCEPTION WHEN invalid_text_representation THEN NULL;
    END;
END $$;
SELECT set_config('app.user_id','00000000-0000-0000-0000-000000000001',true);
INSERT INTO public.dday (id, user_id, name, name_format, target_date, created_at, updated_at)
VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001','synthetic fixture',0, current_date, now(), now());
UPDATE public.dday SET name = 'updated fixture' WHERE id = '00000000-0000-0000-0000-000000000002';
DO $$ BEGIN
    IF (SELECT name FROM public.dday WHERE id = '00000000-0000-0000-0000-000000000002') IS DISTINCT FROM 'updated fixture' THEN
        RAISE EXCEPTION 'Runtime CRUD failed';
    END IF;
END $$;
INSERT INTO public.dday_tag (id,user_id,name_ciphertext,name_hash,color)
VALUES ('00000000-0000-0000-0000-000000000008','00000000-0000-0000-0000-000000000001','synthetic ciphertext',decode(repeat('11',32),'hex'),'#AABBCC');
INSERT INTO public.dday_tag_assignment (user_id,dday_id,tag_id)
VALUES ('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000008');
UPDATE public.dday_tag SET color='#000000' WHERE id='00000000-0000-0000-0000-000000000008';
DO $$ BEGIN
    IF (SELECT count(*) FROM public.dday_tag_assignment) <> 1 OR
       (SELECT color FROM public.dday_tag WHERE id='00000000-0000-0000-0000-000000000008') <> '#000000' THEN
        RAISE EXCEPTION 'Runtime tag CRUD failed';
    END IF;
    PERFORM set_config('app.user_id','00000000-0000-0000-0000-000000000099',true);
    IF EXISTS (SELECT FROM public.dday_tag) OR EXISTS (SELECT FROM public.dday_tag_assignment) THEN
        RAISE EXCEPTION 'Foreign tag RLS leak';
    END IF;
    PERFORM set_config('app.user_id','',true);
    IF EXISTS (SELECT FROM public.dday_tag) OR EXISTS (SELECT FROM public.dday_tag_assignment) THEN
        RAISE EXCEPTION 'Missing tag context RLS leak';
    END IF;
    PERFORM set_config('app.user_id','00000000-0000-0000-0000-000000000001',true);
END $$;
DELETE FROM public.dday_tag WHERE id='00000000-0000-0000-0000-000000000008';
DO $$ BEGIN
    IF EXISTS (SELECT FROM public.dday_tag_assignment) OR NOT EXISTS (SELECT FROM public.dday WHERE id='00000000-0000-0000-0000-000000000002') THEN
        RAISE EXCEPTION 'Tag deletion must delete only assignments';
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
-- The DELETE policy permits only the authenticated parent row, including an omitted WHERE.
INSERT INTO public.dday (id,user_id,name,name_format,target_date,created_at,updated_at)
VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001','cascade fixture',0,current_date,now(),now());
INSERT INTO public.dday_tag (id,user_id,name_ciphertext,name_hash,color)
VALUES ('00000000-0000-0000-0000-000000000008','00000000-0000-0000-0000-000000000001','synthetic ciphertext',decode(repeat('11',32),'hex'),'#AABBCC');
INSERT INTO public.dday_tag_assignment (user_id,dday_id,tag_id)
VALUES ('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000008');
DO $$
DECLARE affected INTEGER;
BEGIN
    DELETE FROM public.app_user WHERE id='00000000-0000-0000-0000-000000000099';
    GET DIAGNOSTICS affected = ROW_COUNT;
    IF affected <> 0 THEN RAISE EXCEPTION 'Foreign account unexpectedly deleted'; END IF;
    DELETE FROM public.app_user;
    GET DIAGNOSTICS affected = ROW_COUNT;
    IF affected <> 1 OR
       EXISTS (SELECT FROM public.app_user WHERE id='00000000-0000-0000-0000-000000000001') OR
       EXISTS (SELECT FROM public.dday WHERE id='00000000-0000-0000-0000-000000000002') OR
       EXISTS (SELECT FROM public.dday_tag WHERE id='00000000-0000-0000-0000-000000000008') OR
       EXISTS (SELECT FROM public.dday_tag_assignment WHERE tag_id='00000000-0000-0000-0000-000000000008') OR
       EXISTS (SELECT FROM public.login_log WHERE id='00000000-0000-0000-0000-000000000007') OR
       NOT EXISTS (SELECT FROM public.app_user WHERE id='00000000-0000-0000-0000-000000000099') THEN
        RAISE EXCEPTION 'Scoped account withdrawal cascade failed';
    END IF;
END $$;
ROLLBACK;
