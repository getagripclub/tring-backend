#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# Override any inherited application credentials and port; this stack is disposable.
export TRING_DB_ADMIN_PASSWORD TRING_MIGRATION_DB_PASSWORD TRING_DB_PASSWORD JWT_SECRET TRING_DDAY_KEYRING TRING_TAG_NAME_INDEX_KEY TRING_DDAY_BACKFILL_ENABLED
TRING_DB_ADMIN_PASSWORD="$(openssl rand -hex 32)"
TRING_MIGRATION_DB_PASSWORD="$(openssl rand -hex 32)"
TRING_DB_PASSWORD="$(openssl rand -hex 32)"
JWT_SECRET="$(openssl rand -hex 32)"
TRING_DDAY_KEYRING="1:$(openssl rand -hex 32)"
TRING_TAG_NAME_INDEX_KEY="$(openssl rand -hex 32)"
TRING_DDAY_BACKFILL_ENABLED=false
export TRING_HTTP_PORT=0 DATA_GO_KR_SERVICE_KEY='' ADMIN_API_TOKEN=''
export OAUTH_GOOGLE_CLIENT_IDS='' OAUTH_APPLE_CLIENT_IDS='' OAUTH_KAKAO_CLIENT_IDS='' OAUTH_NAVER_CLIENT_IDS=''
tmp="$(mktemp -d "${TMPDIR:-/tmp}/tring-smoke.XXXXXXXX")"
project="tring-smoke-$(basename "$tmp" | sed 's/.*\.//' | tr '[:upper:]' '[:lower:]')"
: > "$tmp/compose.env"
compose=(docker compose --project-name "$project" --env-file "$tmp/compose.env" --file "$root/compose.yml")
cleanup() {
    local status=$? teardown=0
    trap - EXIT
    if (( status != 0 )); then
        "${compose[@]}" ps --all >&2 || true
        "${compose[@]}" logs --no-color --tail 100 >&2 || true
    fi
    "${compose[@]}" down --volumes --remove-orphans --rmi local || teardown=$?
    docker image rm "$project-app" >/dev/null 2>&1 || true
    rm -rf -- "$tmp"
    if (( status == 0 )); then status=$teardown; fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if [[ -n "${TRING_SMOKE_LOCAL_IMAGE:-}" ]]; then
    # Optional local-only fallback when the registry is unreachable.
    # CI uses the canonical Dockerfile build; this image must already contain the candidate JAR.
    docker image inspect "$TRING_SMOKE_LOCAL_IMAGE" >/dev/null
    docker tag "$TRING_SMOKE_LOCAL_IMAGE" "$project-app"
    "${compose[@]}" up --detach --no-build --pull never
else
    "${compose[@]}" up --detach --build
fi
address="$("${compose[@]}" port app 8080)"
case "$address" in
    127.0.0.1:[1-9]*) ;;
    *) printf 'Expected a dynamically published loopback port; found %s\n' "$address" >&2; exit 1 ;;
esac

ready=false
for ((attempt = 0; attempt < 90; attempt++)); do
    if health="$(curl --silent --fail --max-time 2 "http://$address/actuator/health")" \
        && grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"' <<< "$health"; then
        ready=true
        break
    fi
    sleep 1
done
if [[ "$ready" != true ]]; then
    printf 'Tring did not report UP at /actuator/health.\n' >&2
    exit 1
fi
ping="$(curl --silent --show-error --fail --max-time 5 "http://$address/ping")"
if ! grep -Eq '^[[:space:]]*\{[[:space:]]*"status"[[:space:]]*:[[:space:]]*"ok"[[:space:]]*\}[[:space:]]*$' <<< "$ping"; then
    printf 'Tring /ping returned an unexpected body: %s\n' "$ping" >&2
    exit 1
fi

# Fresh databases apply the latest baseline and only later versioned migrations.
versions() {
    for migration in "$root"/src/main/resources/db/migration/"$1"*__*.sql; do
        [[ -f "$migration" ]] || continue
        version="${migration##*/$1}"
        version="${version%%__*}"
        printf '%s\n' "${version//_/.}"
    done
}
baseline="$(versions B | sort -V | tail -n 1)"
{
    printf '6\n'
    versions V
    if [[ -n "$baseline" ]]; then printf '%s\n' "$baseline"; fi
} | sort -Vu | awk -v baseline="$baseline" 'baseline == "" || $0 == baseline { emit=1 } emit { print $0 ":true" }' | LC_ALL=C sort > "$tmp/expected"
"${compose[@]}" exec --no-tty db psql --no-psqlrc --tuples-only --no-align \
    --username=tring --dbname=tring --set=ON_ERROR_STOP=1 \
    --command="SELECT version || ':' || success::text FROM public.flyway_schema_history WHERE version IS NOT NULL;" \
    | LC_ALL=C sort > "$tmp/applied"
diff -u "$tmp/expected" "$tmp/applied"
printf 'Compose smoke passed: /actuator/health UP, /ping ok, Flyway versions %s.\n' \
    "$(cut -d: -f1 "$tmp/applied" | paste -sd ',' -)"

# Exercise privileges through the actual runtime login, not SET ROLE on an admin session.
runtime_sql() {
    "${compose[@]}" exec --no-tty -e "PGPASSWORD=$TRING_DB_PASSWORD" db \
        psql --no-psqlrc --host=127.0.0.1 --username=tring_app --dbname=tring --set=ON_ERROR_STOP=1 "$@"
}
runtime_sql < "$root/scripts/verify-db-runtime.sql"
# Re-running a completed migration job must preserve existing data and history.
"${compose[@]}" run --rm --no-deps migrate
runtime_sql --command="SELECT count(*) FROM public.flyway_schema_history WHERE success;"
# Neither long-running application nor one-shot migrator inherits unrelated secrets.
for service in app migrate; do
    container="$("${compose[@]}" ps --all --quiet "$service")"
    keys="$(docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "$container" | cut -d= -f1)"
    if grep -Eq '^TRING_DB_ADMIN_PASSWORD$|^PGPASSWORD$' <<< "$keys"; then
        printf 'Administrator credentials reached %s.\n' "$service" >&2; exit 1
    fi
    if [[ "$service" == app ]]; then
        ! grep -qx TRING_MIGRATION_DB_PASSWORD <<< "$keys"
    else
        ! grep -Eq '^TRING_DB_PASSWORD$|^JWT_SECRET$|^TRING_DDAY_KEYRING$|^TRING_TAG_NAME_INDEX_KEY$' <<< "$keys"
    fi
done
printf 'Runtime CRUD, denied DDL/role escalation/history writes, and credential separation passed.\n'

# An accidentally configured owner/admin account cannot start the HTTP application.
if "${compose[@]}" run --rm --no-deps -e TRING_DB_USER=tring \
    -e "TRING_DB_PASSWORD=$TRING_DB_ADMIN_PASSWORD" app > "$tmp/privileged-app.log" 2>&1; then
    echo 'Privileged runtime unexpectedly started.' >&2; exit 1
fi
grep -q 'Database role is not the separately provisioned tring_app role' "$tmp/privileged-app.log"
# A failed migration job must block app startup. Test after stopping the isolated app.
"${compose[@]}" stop app
cat > "$tmp/invalid-migration.yml" <<'YAML'
services:
  migrate:
    environment:
      TRING_MIGRATION_DB_PASSWORD: deliberately-invalid-test-password
YAML
if "${compose[@]}" -f "$tmp/invalid-migration.yml" up -d --no-build migrate app; then
    echo 'Compose unexpectedly succeeded with invalid migration credentials.' >&2; exit 1
fi
[[ -z $("${compose[@]}" ps --status running --quiet app) ]]
printf 'Privileged runtime and failed-migration startup gates passed.\n'
