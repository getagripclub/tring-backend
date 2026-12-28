#!/usr/bin/env bash
# Uses only a disposable database with synthetic rows, never the production service.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"
name="tring-cron-smoke-$$-$RANDOM"
image="${TRING_CRON_TEST_IMAGE:-tring-postgres-cron:smoke}"
if [[ -z "${TRING_CRON_TEST_IMAGE:-}" ]]; then
    docker build -f Dockerfile.postgres-cron -t "$image" .
fi
docker run --rm -d --name "$name" -e POSTGRES_PASSWORD=disposable-test-only -e POSTGRES_DB=tring "$image" \
    -c shared_preload_libraries=pg_cron -c cron.database_name=tring \
    -c cron.use_background_workers=on -c cron.timezone=Asia/Seoul >/dev/null
trap 'docker stop "$name" >/dev/null' EXIT
for attempt in {1..30}; do
    if docker exec "$name" pg_isready -q -h 127.0.0.1 -U postgres -d tring; then
        break
    fi
    if [[ "$attempt" == 30 ]]; then exit 1; fi
    sleep 1
done
sql() { docker exec -i "$name" psql -X -v ON_ERROR_STOP=1 -U postgres -d tring -At; }
sql <<'SQL'
CREATE ROLE tring_migration LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT;
CREATE ROLE tring_app LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT;
ALTER SCHEMA public OWNER TO tring_migration;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO tring_app;
SQL
{
    echo 'SET ROLE tring_migration;'
    cat src/main/resources/db/migration/B8__baseline.sql
    echo 'BEGIN;'
    cat src/main/resources/db/migration/V10__refresh_token_cleanup.sql
    echo 'COMMIT; RESET ROLE;'
} | sql
sql < scripts/provision-refresh-token-cron.sql
sql < scripts/provision-refresh-token-cron.sql
sql <<'SQL'
INSERT INTO public.app_user (id,created_at)
    VALUES ('00000000-0000-0000-0000-000000000001',now());
INSERT INTO public.refresh_token(id,user_id,token_hash,family_id,expires_at,revoked_at,created_at) VALUES
('00000000-0000-0000-0000-000000000011','00000000-0000-0000-0000-000000000001','test-expired','00000000-0000-0000-0000-000000000010',now()-interval '1 day',null,now()-interval '2 days'),
('00000000-0000-0000-0000-000000000012','00000000-0000-0000-0000-000000000001','test-revoked-expired','00000000-0000-0000-0000-000000000020',now()-interval '1 day',now()-interval '2 days',now()-interval '3 days'),
('00000000-0000-0000-0000-000000000013','00000000-0000-0000-0000-000000000001','test-live','00000000-0000-0000-0000-000000000020',now()+interval '14 days',null,now()),
('00000000-0000-0000-0000-000000000014','00000000-0000-0000-0000-000000000001','test-revoked-unexpired','00000000-0000-0000-0000-000000000020',now()+interval '2 days',now(),now()-interval '1 day');
DO $$
BEGIN
    IF (SELECT count(*) FROM cron.job WHERE username='tring_token_cleanup') <> 2 THEN
        RAISE EXCEPTION 'Duplicate cron jobs';
    END IF;
    IF has_function_privilege('tring_app','public.cleanup_expired_refresh_tokens()','EXECUTE') THEN
        RAISE EXCEPTION 'Runtime role can call cleanup';
    END IF;
    IF has_table_privilege('tring_token_cleanup','public.refresh_token','SELECT,INSERT,UPDATE,DELETE')
       OR has_table_privilege('tring_token_cleanup','public.app_user','SELECT,INSERT,UPDATE,DELETE') THEN
        RAISE EXCEPTION 'Cleanup role has direct app table privileges';
    END IF;
END $$;
-- Accelerate only the isolated test job. Production remains at 03:20 KST.
SET ROLE tring_token_cleanup;
SELECT cron.schedule('tring-refresh-cleanup','5 seconds','SELECT public.cleanup_expired_refresh_tokens()');
RESET ROLE;
SQL
for attempt in {1..30}; do
    count="$(echo 'SELECT count(*) FROM public.refresh_token;' | sql)"
    if [[ "$count" == 2 ]]; then
        echo 'Actual pg_cron deletion passed.'
        break
    fi
    if [[ "$attempt" == 30 ]]; then
        echo 'SELECT status FROM cron.job_run_details ORDER BY start_time DESC LIMIT 4;' | sql
        exit 1
    fi
    sleep 1
done
# Validate both surviving rows, not just the count.
echo "DO \$\$ BEGIN IF (SELECT array_agg(token_hash ORDER BY token_hash) FROM public.refresh_token) IS DISTINCT FROM ARRAY['test-live','test-revoked-unexpired']::varchar[] THEN RAISE EXCEPTION 'Unexpected survivors'; END IF; END \$\$;" | sql
# Upgrade a populated V10 database, preserving legacy active family IDs without invented login events.
{
    echo 'SET ROLE tring_migration; BEGIN;'
    cat src/main/resources/db/migration/V11__device_login_session_and_log.sql
    echo 'COMMIT; RESET ROLE;'
} | sql
sql < scripts/provision-refresh-token-cron.sql
sql < scripts/provision-refresh-token-cron.sql
sql <<'SQL'
DO $$ BEGIN
    IF (SELECT count(*) FROM public.login_session) <> 1 OR (SELECT count(*) FROM public.login_log) <> 0 THEN
        RAISE EXCEPTION 'V11 failed to preserve legacy session without creating history';
    END IF;
    IF (SELECT count(*) FROM cron.job WHERE username='tring_token_cleanup') <> 3 THEN
        RAISE EXCEPTION 'Expected exactly three named jobs';
    END IF;
    IF has_function_privilege('tring_app','public.cleanup_expired_login_history()','EXECUTE') OR
       has_table_privilege('tring_token_cleanup','public.login_log','SELECT,INSERT,UPDATE,DELETE') OR
       has_table_privilege('tring_token_cleanup','public.login_session','SELECT,INSERT,UPDATE,DELETE') THEN
        RAISE EXCEPTION 'Login history cleanup privileges are excessive';
    END IF;
END $$;
INSERT INTO public.login_session (id,user_id,created_at) VALUES
('00000000-0000-0000-0000-000000000031','00000000-0000-0000-0000-000000000001',now()-interval '4 months'),
('00000000-0000-0000-0000-000000000032','00000000-0000-0000-0000-000000000001',now()-interval '1 month'),
('00000000-0000-0000-0000-000000000033','00000000-0000-0000-0000-000000000001',now()-interval '4 months');
INSERT INTO public.login_log (id,user_id,session_id,provider,logged_in_at) VALUES
('00000000-0000-0000-0000-000000000041','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000031','google',now()-interval '3 months 1 day'),
('00000000-0000-0000-0000-000000000042','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000032','google',now()-interval '3 months'+interval '1 day'),
('00000000-0000-0000-0000-000000000043','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000033','google',now()-interval '4 months');
INSERT INTO public.refresh_token (id,user_id,token_hash,family_id,expires_at,created_at) VALUES
('00000000-0000-0000-0000-000000000015','00000000-0000-0000-0000-000000000001','active-recently-rotated','00000000-0000-0000-0000-000000000033',now()+interval '14 days',now());
SET ROLE tring_token_cleanup;
SELECT cron.schedule('tring-login-history-cleanup','5 seconds','SELECT public.cleanup_expired_login_history()');
RESET ROLE;
SQL
for attempt in {1..30}; do
    count="$(echo 'SELECT count(*) FROM public.login_log;' | sql)"
    if [[ "$count" == 1 ]]; then
        echo 'Actual pg_cron login-history deletion passed.'
        break
    fi
    if [[ "$attempt" == 30 ]]; then
        echo 'SELECT status FROM cron.job_run_details ORDER BY start_time DESC LIMIT 4;' | sql
        exit 1
    fi
    sleep 1
done
sql <<'SQL'
DO $$ BEGIN
    IF (SELECT session_id FROM public.login_log) <> '00000000-0000-0000-0000-000000000032'::uuid OR
       EXISTS (SELECT 1 FROM public.login_session WHERE id='00000000-0000-0000-0000-000000000031') OR
       NOT EXISTS (SELECT 1 FROM public.login_session WHERE id='00000000-0000-0000-0000-000000000033') OR
       NOT EXISTS (SELECT 1 FROM public.refresh_token WHERE token_hash='active-recently-rotated') THEN
        RAISE EXCEPTION 'History cleanup removed active data or failed to remove orphan session';
    END IF;
END $$;
SQL
# Install V12 on populated V11 schema; old installs receive a conservative grace window.
sql <<'SQL'
INSERT INTO public.device (id,installation_id,platform,created_at,last_login_at)
VALUES ('00000000-0000-0000-0000-000000000101','00000000-0000-0000-0000-000000000201','WEB',now()-interval '150 days',now()-interval '150 days');
SQL
{
    echo 'SET ROLE tring_migration; BEGIN;'
    cat src/main/resources/db/migration/V12__inactive_device_retention.sql
    echo 'COMMIT; RESET ROLE;'
} | sql
sql < scripts/provision-refresh-token-cron.sql
sql < scripts/provision-refresh-token-cron.sql
sql <<'SQL'
DO $$ BEGIN
    IF (SELECT last_token_issued_at FROM public.device WHERE id='00000000-0000-0000-0000-000000000101') < now()-interval '1 minute' THEN
        RAISE EXCEPTION 'V12 backfill did not protect preexisting installation';
    END IF;
    IF (SELECT count(*) FROM cron.job WHERE username='tring_token_cleanup') <> 4 OR
       NOT EXISTS (SELECT 1 FROM cron.job WHERE jobname='tring-device-cleanup' AND schedule='35 3 * * *' AND active) THEN
        RAISE EXCEPTION 'Unexpected inactive-device job';
    END IF;
    IF has_function_privilege('tring_app','public.cleanup_inactive_devices()','EXECUTE') OR
       has_table_privilege('tring_token_cleanup','public.device','SELECT,INSERT,UPDATE,DELETE') OR
       has_table_privilege('tring_token_cleanup','public.account_device','SELECT,INSERT,UPDATE,DELETE') THEN
        RAISE EXCEPTION 'Inactive device cleanup privileges are excessive';
    END IF;
END $$;
INSERT INTO public.app_user (id,created_at) VALUES ('00000000-0000-0000-0000-000000000002',now());
INSERT INTO public.device (id,installation_id,platform,created_at,last_login_at,last_token_issued_at) VALUES
('00000000-0000-0000-0000-000000000102','00000000-0000-0000-0000-000000000202','WEB',now()-interval '150 days',now()-interval '150 days',now()-interval '91 days'),
('00000000-0000-0000-0000-000000000103','00000000-0000-0000-0000-000000000203','IOS',now()-interval '150 days',now()-interval '150 days',now()-interval '89 days'),
('00000000-0000-0000-0000-000000000104','00000000-0000-0000-0000-000000000204','ANDROID',now()-interval '150 days',now()-interval '150 days',now()-interval '91 days'),
('00000000-0000-0000-0000-000000000105','00000000-0000-0000-0000-000000000205','IOS',now()-interval '150 days',now()-interval '150 days',now()-interval '91 days'),
('00000000-0000-0000-0000-000000000106','00000000-0000-0000-0000-000000000206','WEB',now()-interval '150 days',now()-interval '150 days',now()-interval '91 days');
INSERT INTO public.account_device (user_id,device_id,linked_at,last_login_at) VALUES
('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000102',now()-interval '150 days',now()-interval '150 days'),
('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000102',now()-interval '150 days',now()-interval '150 days'),
('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000103',now()-interval '150 days',now()-interval '150 days'),
('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000104',now()-interval '150 days',now()-interval '150 days'),
('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000105',now()-interval '150 days',now()-interval '150 days');
INSERT INTO public.login_session (id,user_id,device_id,created_at) VALUES
('00000000-0000-0000-0000-000000000304','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000104',now()-interval '150 days'),
('00000000-0000-0000-0000-000000000305','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000105',now()-interval '10 days');
INSERT INTO public.refresh_token (id,user_id,token_hash,family_id,expires_at,created_at) VALUES
('00000000-0000-0000-0000-000000000404','00000000-0000-0000-0000-000000000001','active-device-token','00000000-0000-0000-0000-000000000304',now()+interval '14 days',now());
INSERT INTO public.login_log (id,user_id,session_id,provider,logged_in_at) VALUES
('00000000-0000-0000-0000-000000000505','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000305','google',now()-interval '10 days');
SET ROLE tring_token_cleanup;
SELECT cron.schedule('tring-device-cleanup','5 seconds','SELECT public.cleanup_inactive_devices()');
RESET ROLE;
SQL
for attempt in {1..30}; do
    count="$(echo 'SELECT count(*) FROM public.device;' | sql)"
    if [[ "$count" == 4 ]]; then
        echo 'Actual pg_cron inactive device deletion passed.'
        break
    fi
    if [[ "$attempt" == 30 ]]; then
        echo 'SELECT status FROM cron.job_run_details ORDER BY start_time DESC LIMIT 4;' | sql
        exit 1
    fi
    sleep 1
done
sql <<'SQL'
DO $$ BEGIN
    IF (SELECT array_agg(id ORDER BY id) FROM public.device) IS DISTINCT FROM ARRAY[
       '00000000-0000-0000-0000-000000000101'::uuid,'00000000-0000-0000-0000-000000000103'::uuid,
       '00000000-0000-0000-0000-000000000104'::uuid,'00000000-0000-0000-0000-000000000105'::uuid] OR
       (SELECT count(*) FROM public.account_device) <> 3 OR
       (SELECT count(*) FROM public.app_user) <> 2 OR
       NOT EXISTS (SELECT 1 FROM public.refresh_token WHERE token_hash='active-device-token') OR
       NOT EXISTS (SELECT 1 FROM public.login_log WHERE id='00000000-0000-0000-0000-000000000505') THEN
        RAISE EXCEPTION 'Device cleanup removed recent/active/retained data or left orphan links';
    END IF;
END $$;
SQL
