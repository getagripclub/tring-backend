#!/usr/bin/env bash
# Actual packaged SQL-only entry point and old app on a disposable local database.
set -Eeuo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
root=$PWD
[[ $# == 0 ]] || exit 2
docker_host="${DOCKER_HOST:-}"
if [[ -n "${DOCKER_CONTEXT:-}" || -z "$docker_host" ]]; then
    docker_host="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
fi
[[ "$docker_host" == unix://* ]] || { echo 'Use a local Docker Unix socket.' >&2; exit 1; }
jar="$(find build/libs -name '*-SNAPSHOT.jar' -type f -print)"
[[ -f "$jar" ]] || { echo 'Build the bootJar first.' >&2; exit 1; }
jar="$root/$jar"
tmp="$(mktemp -d)"
container='' old_pid='' new_pid=''
cleanup() {
    local status=$?
    if [[ -n "$new_pid" ]]; then kill "$new_pid" 2>/dev/null || true; wait "$new_pid" 2>/dev/null || true; fi
    if [[ -n "$old_pid" ]]; then kill "$old_pid" 2>/dev/null || true; wait "$old_pid" 2>/dev/null || true; fi
    if ((status != 0)); then tail -50 "$tmp/old.log" "$tmp/new.log" "$tmp/old-build.log" 2>/dev/null || true; fi
    if [[ -n "$container" ]]; then docker stop "$container" >/dev/null 2>&1 || true; fi
    rm -rf -- "$tmp"
}
trap cleanup EXIT
# Stable, previously reviewed compatibility fixture, not a second live deployment.
mkdir "$tmp/old" "$tmp/reviewed"
git archive 7db529c144cff9952863da58444dc46eb6753b08 | tar -xf - -C "$tmp/old"
git archive 182dfba517b406a9c5f9b4fbd76d2d3532dfef5d src/main/resources/db/migration scripts/verify-db-runtime.sql | tar -xf - -C "$tmp/reviewed"
(cd "$tmp/old" && ./gradlew bootJar --no-daemon) > "$tmp/old-build.log" 2>&1
oldjar="$(find "$tmp/old/build/libs" -name '*-SNAPSHOT.jar' -type f -print)"
[[ -f "$oldjar" ]]
sql="$tmp/reviewed/src/main/resources/db/migration"
admin="$(openssl rand -hex 32)"
runtime="$(openssl rand -hex 32)"
migration="$(openssl rand -hex 32)"
jwt="$(openssl rand -hex 32)"
keyring="1:$(openssl rand -hex 32)"
tagindex="$(openssl rand -hex 32)"
container="$(docker run --detach --rm --publish 127.0.0.1::5432 --tmpfs /var/lib/postgresql/data \
    -e POSTGRES_DB=tring -e POSTGRES_USER=tring -e "POSTGRES_PASSWORD=$admin" postgres:17-alpine)"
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
docker cp scripts/provision-db-roles.sh "$container:/tmp/provision-db-roles.sh"
docker cp scripts/provision-db-roles.sql "$container:/tmp/provision-db-roles.sql"
docker exec -i -e "PGPASSWORD=$admin" -e "TRING_DB_PASSWORD=$runtime" -e "TRING_MIGRATION_DB_PASSWORD=$migration" \
    -e PGHOST=127.0.0.1 -e PGUSER=tring -e PGDATABASE=tring "$container" sh /tmp/provision-db-roles.sh
env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_MIGRATION_DB_PASSWORD="$migration" java -jar "$oldjar" --migrate-db
[[ "$(admin_sql -Atc "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")" == 14 ]]
admin_sql <<'SQL'
INSERT INTO app_user (id,created_at) VALUES ('11111111-1111-4111-8111-111111111111',now());
INSERT INTO login_session (id,user_id,created_at) VALUES ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','11111111-1111-4111-8111-111111111111',now());
INSERT INTO refresh_token (id,user_id,token_hash,family_id,expires_at,created_at)
VALUES ('44444444-4444-4444-8444-444444444444','11111111-1111-4111-8111-111111111111',
repeat('a',64),'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',now()+interval '1 day',now());
INSERT INTO dday (id,user_id,name,name_format,target_date,created_at,updated_at)
VALUES ('33333333-3333-4333-8333-333333333333','11111111-1111-4111-8111-111111111111','synthetic schedule',0,'2027-01-01',now(),now());
SQL
free_port() { python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1]); s.close()'; }
old_port=$(free_port)
env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_DB_USER=tring_app TRING_DB_PASSWORD="$runtime" \
    JWT_SECRET="$jwt" TRING_DDAY_KEYRING="$keyring" TRING_DDAY_BACKFILL_ENABLED=false DATA_GO_KR_SERVICE_KEY='' \
    java -jar "$oldjar" --server.address=127.0.0.1 --server.port="$old_port" > "$tmp/old.log" 2>&1 &
old_pid=$!
await_health() {
    local port=$1 pid=$2
    for _ in $(seq 1 60); do
        curl -fsS "http://127.0.0.1:$port/actuator/health" >/dev/null 2>&1 && return 0
        kill -0 "$pid" || return 1
        sleep 1
    done
    return 1
}
await_health "$old_port" "$old_pid"
# Wrong source cannot change the schema. Legitimate migration uses only SQL + role env.
if env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_MIGRATION_DB_PASSWORD="$migration" \
    java -jar "$jar" --migrate-reviewed-sql "$sql" 15 17 > "$tmp/wrong-source.log" 2>&1; then
    echo 'Wrong reviewed source accepted.' >&2; exit 1
fi
[[ "$(admin_sql -Atc "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")" == 14 ]]
env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_MIGRATION_DB_PASSWORD="$migration" \
    java -jar "$jar" --migrate-reviewed-sql "$sql" 14 17
[[ "$(admin_sql -Atc "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")" == 17 ]]
runtime_sql < "$tmp/reviewed/scripts/verify-db-runtime.sql" >/dev/null
await_health "$old_port" "$old_pid"
# The fixture remains V17 even when future main adds later migrations.
latest=$(find src/main/resources/db/migration -maxdepth 1 -name 'V*__*.sql' -printf '%f\n' | sed -En 's/^V([0-9]+)__.*$/\1/p' | sort -n | tail -1)
if [[ "$latest" == 17 ]]; then
    new_port=$(free_port)
    env -i PATH="$PATH" HOME="$tmp" TRING_DB_URL="$url" TRING_DB_USER=tring_app TRING_DB_PASSWORD="$runtime" \
        JWT_SECRET="$jwt" TRING_DDAY_KEYRING="$keyring" TRING_TAG_NAME_INDEX_KEY="$tagindex" \
        TRING_DDAY_BACKFILL_ENABLED=false DATA_GO_KR_SERVICE_KEY='' \
        java -jar "$jar" --server.address=127.0.0.1 --server.port="$new_port" > "$tmp/new.log" 2>&1 &
    new_pid=$!
    await_health "$new_port" "$new_pid"
else
    new_port=''
fi
TRING_TEST_JWT="$jwt" TRING_OLD_PORT="$old_port" TRING_NEW_PORT="$new_port" python3 - <<'PY'
import base64,hashlib,hmac,json,os,time,urllib.request
def enc(b): return base64.urlsafe_b64encode(b).rstrip(b'=')
claims={'sub':'11111111-1111-4111-8111-111111111111','sid':'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','exp':int(time.time())+120}
unsigned=enc(b'{"alg":"HS256","typ":"JWT"}')+b'.'+enc(json.dumps(claims).encode())
token=(unsigned+b'.'+enc(hmac.new(os.environ['TRING_TEST_JWT'].encode(),unsigned,hashlib.sha256).digest())).decode()
def req(port,path,method='GET',body=None):
    with urllib.request.urlopen(urllib.request.Request('http://127.0.0.1:'+port+path,method=method,
        headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'},
        data=json.dumps(body).encode() if body is not None else None),timeout=5) as response:
        return json.load(response)
old=os.environ['TRING_OLD_PORT']; new=os.environ['TRING_NEW_PORT']; item='33333333-3333-4333-8333-333333333333'
assert req(old,'/ddays/'+item)['name']=='synthetic schedule'
if new:
    assert req(new,'/ddays/'+item)['name']=='synthetic schedule'
    tag=req(new,'/dday-tags','POST',{'name':'fixture tag','color':'#123456'})
    assert req(new,'/ddays/'+item+'/tags','PUT',{'tagIds':[tag['id']]})[0]['id']==tag['id']
    assert req(old,'/ddays/'+item)['id']==item
print('Reviewed SQL only migration, old slot serving, role grants and compatible candidate verified.')
PY
