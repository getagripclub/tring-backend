#!/usr/bin/env bash
# Disposable-only rehearsal using the packaged app, including legacy ownership transfer.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
if (( $# != 0 )); then echo 'No external database arguments allowed.' >&2; exit 2; fi
docker_host="${DOCKER_HOST:-}"
if [[ -n "${DOCKER_CONTEXT:-}" || -z "$docker_host" ]]; then
    docker_host="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
fi
[[ "$docker_host" == unix://* ]] || { echo 'Use a local Docker Unix socket.' >&2; exit 1; }
jar="$(find build/libs -name '*-SNAPSHOT.jar' -type f -print)"
[[ -f "$jar" ]] || { echo 'Build the bootJar first.' >&2; exit 1; }
admin="$(openssl rand -hex 32)"
runtime="$(openssl rand -hex 32)"
migration="$(openssl rand -hex 32)"
jwt="$(openssl rand -hex 32)"
keyring="1:$(openssl rand -hex 32)"
tagindex="$(openssl rand -hex 32)"
tmp="$(mktemp -d)"
container="$(docker run --detach --rm --publish 127.0.0.1::5432 \
    --tmpfs /var/lib/postgresql/data -e POSTGRES_DB=tring -e POSTGRES_USER=tring \
    -e "POSTGRES_PASSWORD=$admin" postgres:17-alpine)"
pid=''
cleanup() {
    local status=$?
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
    if (( status != 0 )); then tail -60 "$tmp/app.log" 2>/dev/null || true; fi
    docker stop "$container" >/dev/null 2>&1 || true
    rm -rf "$tmp"
}
trap cleanup EXIT
for _ in $(seq 1 60); do
    docker exec "$container" pg_isready -q -h 127.0.0.1 -U tring -d tring && break
    sleep 1
done
url="jdbc:postgresql://$(docker port "$container" 5432/tcp)/tring"
admin_sql() {
    docker exec -i -e "PGPASSWORD=$admin" "$container" psql -X -h 127.0.0.1 -U tring -d tring -v ON_ERROR_STOP=1 "$@"
}
runtime_sql() {
    docker exec -i -e "PGPASSWORD=$runtime" "$container" psql -X -h 127.0.0.1 -U tring_app -d tring -v ON_ERROR_STOP=1 "$@"
}
provision() {
    docker exec -i -e "PGPASSWORD=$admin" -e "TRING_DB_PASSWORD=$runtime" -e "TRING_MIGRATION_DB_PASSWORD=$migration" \
        -e PGHOST=127.0.0.1 -e PGUSER=tring -e PGDATABASE=tring \
        "$container" sh /tmp/provision-db-roles.sh
}
migrate() {
    env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_MIGRATION_DB_PASSWORD="$migration" java -jar "$jar" --migrate-db
}
docker cp scripts/provision-db-roles.sh "$container:/tmp/provision-db-roles.sh"
docker cp scripts/provision-db-roles.sql "$container:/tmp/provision-db-roles.sql"
provision
[[ "$(admin_sql -Atc "SELECT count(*) FROM pg_authid WHERE rolname IN ('tring_app','tring_migration') AND rolpassword LIKE 'SCRAM-SHA-256$%'")" == 2 ]]
migrate
runtime_sql < scripts/verify-db-runtime.sql
# Rehearse transferring an already-populated schema formerly owned by the administrator.
admin_sql <<'SQL'
INSERT INTO app_user (id, created_at) VALUES
('11111111-1111-4111-8111-111111111111', now()),
('22222222-2222-4222-8222-222222222222', now());
INSERT INTO login_session (id,user_id,created_at) VALUES
('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','11111111-1111-4111-8111-111111111111',now()),
('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb','22222222-2222-4222-8222-222222222222',now());
INSERT INTO refresh_token (id,user_id,token_hash,family_id,expires_at,created_at) VALUES
('44444444-4444-4444-8444-444444444444','11111111-1111-4111-8111-111111111111',repeat('a',64),'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',now()+interval '1 day',now()),
('55555555-5555-4555-8555-555555555555','22222222-2222-4222-8222-222222222222',repeat('b',64),'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',now()+interval '1 day',now());
INSERT INTO dday (id,user_id,name,name_format,target_date,created_at,updated_at)
VALUES ('33333333-3333-4333-8333-333333333333','11111111-1111-4111-8111-111111111111','legacy fixture',0,'2028-01-01',now(),now());
ALTER TABLE dday OWNER TO tring;
ALTER TABLE dday_tag OWNER TO tring;
ALTER TABLE dday_tag_assignment OWNER TO tring;
ALTER TABLE dday_tag_index_key OWNER TO tring;
ALTER TABLE app_user OWNER TO tring;
ALTER TABLE social_account OWNER TO tring;
ALTER TABLE refresh_token OWNER TO tring;
ALTER TABLE holiday OWNER TO tring;
ALTER TABLE flyway_schema_history OWNER TO tring;
ALTER SCHEMA public OWNER TO tring;
SQL
provision
migrate
[[ "$(runtime_sql -qAt <<'SQL'
BEGIN;
SELECT set_config('app.user_id','11111111-1111-4111-8111-111111111111',true) \g /dev/null
SELECT name FROM dday WHERE id = '33333333-3333-4333-8333-333333333333';
ROLLBACK;
SQL
)" == 'legacy fixture' ]]
# An unrelated role with accidental table grants still has no RLS policies for app_user.
admin_sql <<'SQL'
CREATE ROLE tring_withdrawal_denied_fixture NOLOGIN NOSUPERUSER NOBYPASSRLS;
GRANT USAGE ON SCHEMA public TO tring_withdrawal_denied_fixture;
GRANT SELECT, DELETE ON public.app_user TO tring_withdrawal_denied_fixture;
SET ROLE tring_withdrawal_denied_fixture;
DO $$
DECLARE affected INTEGER;
BEGIN
    PERFORM set_config('app.user_id','11111111-1111-4111-8111-111111111111',true);
    DELETE FROM public.app_user;
    GET DIAGNOSTICS affected = ROW_COUNT;
    IF affected <> 0 THEN RAISE EXCEPTION 'Non-runtime role unexpectedly deleted accounts'; END IF;
END $$;
RESET ROLE;
DROP OWNED BY tring_withdrawal_denied_fixture;
DROP ROLE tring_withdrawal_denied_fixture;
SQL
runtime_sql < scripts/verify-db-runtime.sql
port="$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1]); s.close()')"
env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_DB_USER=tring_app TRING_DB_PASSWORD="$runtime" JWT_SECRET="$jwt" \
    TRING_DDAY_KEYRING="$keyring" TRING_TAG_NAME_INDEX_KEY="$tagindex" DATA_GO_KR_SERVICE_KEY='' TRING_DDAY_BACKFILL_ENABLED=false \
    java -jar "$jar" --server.address=127.0.0.1 --server.port="$port" > "$tmp/app.log" 2>&1 &
pid=$!
for _ in $(seq 1 60); do
    if curl -fsS "http://127.0.0.1:$port/actuator/health" > /dev/null 2>&1; then break; fi
    kill -0 "$pid" || exit 1
    sleep 1
done
# Only a freshly generated test signing key is used, and the tokens never leave this process.
TRING_TEST_JWT="$jwt" TRING_TEST_PORT="$port" python3 - <<'PY'
import base64, hashlib, hmac, json, os, time, urllib.error, urllib.request
def enc(data):
    return base64.urlsafe_b64encode(data).rstrip(b'=')
def token(subject, session=None):
    claims={'sub':subject,'exp':int(time.time())+120}
    if session is not None:
        claims['sid']=session
    signed = enc(b'{"alg":"HS256","typ":"JWT"}') + b'.' + enc(json.dumps(claims).encode())
    return (signed+b'.'+enc(hmac.new(os.environ['TRING_TEST_JWT'].encode(),signed,hashlib.sha256).digest())).decode()
user_a='11111111-1111-4111-8111-111111111111'
user_b='22222222-2222-4222-8222-222222222222'
session_a='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
session_b='bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'
a=token(user_a,session_a)
b=token(user_b,session_b)
def request(method,path,tok,status,data=None):
    req=urllib.request.Request('http://127.0.0.1:'+os.environ['TRING_TEST_PORT']+path,
        data=json.dumps(data).encode() if data else None,
        headers={'Authorization':'Bearer '+tok,'Content-Type':'application/json'},method=method)
    try:
        with urllib.request.urlopen(req,timeout=5) as r:
            assert r.status==status,(method,path,r.status,status)
            body=r.read()
            return json.loads(body) if body else None
    except urllib.error.HTTPError as e:
        assert e.code==status,(method,path,e.code,status)
legacy='/ddays/33333333-3333-4333-8333-333333333333'
# Keep the authentication boundary strict for legacy and mismatched session claims.
request('GET',legacy,token(user_a),401)
request('GET',legacy,token(user_a,session_b),401)
assert request('GET',legacy,a,200)['name']=='legacy fixture'
request('GET',legacy,b,404)
created=request('POST','/ddays',a,201,{'name':'synthetic schedule','date':'2028-02-01'})
path='/ddays/'+created['id']
assert request('GET',path,a,200)['name']=='synthetic schedule'
request('GET',path,b,404)
request('PATCH',path,b,404,{'name':'unauthorized','date':'2028-02-02'})
request('DELETE',path,b,404)
assert request('PATCH',path,a,200,{'name':'modified','date':'2028-02-02'})['name']=='modified'
request('DELETE',path,a,204)
request('GET',path,a,404)
print('HTTP CRUD and cross-user denial passed with restricted runtime role.')
PY
kill "$pid"; wait "$pid" || true; pid=''
# Fail closed with a privileged or incomplete runtime even outside of Compose.
TRING_TEST_HOME="$tmp" TRING_TEST_JAR="$jar" TRING_TEST_URL="$url" TRING_TEST_ADMIN="$admin" TRING_TEST_RUNTIME="$runtime" \
    TRING_TEST_JWT="$jwt" TRING_TEST_KEYRING="$keyring" TRING_TEST_TAG_INDEX="$tagindex" python3 - <<'PYFAIL'
import os, subprocess
source=os.environ
env={'PATH':source['PATH'],'HOME':source['TRING_TEST_HOME'],'TRING_DB_URL':source['TRING_TEST_URL'],
     'JWT_SECRET':source['TRING_TEST_JWT'],'TRING_DDAY_KEYRING':source['TRING_TEST_KEYRING'],'TRING_TAG_NAME_INDEX_KEY':source['TRING_TEST_TAG_INDEX'],'DATA_GO_KR_SERVICE_KEY':''}
jar=source['TRING_TEST_JAR']
def reject(user,password,reason,*args):
    result=subprocess.run(['java','-jar',jar,'--server.port=0',*args],
        env={**env,'TRING_DB_USER':user,'TRING_DB_PASSWORD':password},
        stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=40)
    assert result.returncode != 0 and reason in result.stdout, (user,reason,result.returncode)
reject('tring',source['TRING_TEST_ADMIN'],'Database role is not the separately provisioned tring_app role')
reject('tring_app',source['TRING_TEST_RUNTIME'],'Runtime database validation cannot be disabled','--spring.flyway.enabled=false')
reject('tring_app',source['TRING_TEST_RUNTIME'],'Runtime Flyway must use the application datasource','--spring.flyway.user=tring')
print('Privileged runtime and validation-bypass configuration rejected.')
def reject_index_key(value,reason):
    configured={**env,'TRING_DB_USER':'tring_app','TRING_DB_PASSWORD':source['TRING_TEST_RUNTIME']}
    if value is None: del configured['TRING_TAG_NAME_INDEX_KEY']
    else: configured['TRING_TAG_NAME_INDEX_KEY']=value
    result=subprocess.run(['java','-jar',jar,'--server.port=0'],
        env=configured, stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=40)
    assert result.returncode != 0 and reason in result.stdout, (reason,result.returncode)
    assert source['TRING_TEST_TAG_INDEX'] not in result.stdout
reject_index_key(None,'TRING_TAG_NAME_INDEX_KEY is required')
reject_index_key('invalid-fixture','TRING_TAG_NAME_INDEX_KEY is required')
original=source['TRING_TEST_TAG_INDEX']
different=('0' if original[0]!='0' else '1')+original[1:]
reject_index_key(different,'does not match the persisted tag-name index key')
print('Missing, invalid, and mismatched tag-index keys prevented runtime startup.')
PYFAIL
if env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_MIGRATION_DB_PASSWORD=deliberately-invalid-test-password \
    java -jar "$jar" --migrate-db > "$tmp/bad-migration.log" 2>&1; then
    echo 'Invalid migration credentials unexpectedly accepted.' >&2; exit 1
fi
# Simulate missing migration history only in the disposable stack.
admin_sql -c "DELETE FROM public.flyway_schema_history WHERE version = '8'"
env -i PATH="$PATH" HOME="$tmp" TRING_TEST_JAR="$jar" TRING_DB_URL="$url" TRING_DB_USER=tring_app TRING_DB_PASSWORD="$runtime" \
    JWT_SECRET="$jwt" TRING_DDAY_KEYRING="$keyring" TRING_TAG_NAME_INDEX_KEY="$tagindex" DATA_GO_KR_SERVICE_KEY='' python3 - <<'PYPENDING'
import os, subprocess
result=subprocess.run(['java','-jar',os.environ['TRING_TEST_JAR'],'--server.port=0'],
    stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=40)
assert result.returncode != 0 and ('migration' in result.stdout.lower()), result.returncode
PYPENDING
[[ "$(runtime_sql -Atc "SELECT count(*) FROM public.flyway_schema_history WHERE version = '8'")" == 0 ]]
printf 'Existing schema ownership transfer, migration rerun, fixture preservation and runtime permissions passed.\n'
printf 'Incorrect migration credentials and missing migration history fail closed.\n'
