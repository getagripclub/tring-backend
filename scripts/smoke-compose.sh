#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# Override any inherited application credentials and port; this stack is disposable.
export TRING_DB_PASSWORD JWT_SECRET TRING_DDAY_KEYRING TRING_DDAY_BACKFILL_ENABLED
TRING_DB_PASSWORD="$(openssl rand -hex 32)"
JWT_SECRET="$(openssl rand -hex 32)"
TRING_DDAY_KEYRING="1:$(openssl rand -hex 32)"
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
    rm -rf -- "$tmp"
    if (( status == 0 )); then status=$teardown; fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

"${compose[@]}" up --detach --build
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

# V6 lives in Kotlin; the other versions are derived from the checked-in SQL files.
{
    printf '6:true\n'
    for migration in "$root"/src/main/resources/db/migration/V*__*.sql; do
        version="${migration##*/V}"
        version="${version%%__*}"
        printf '%s:true\n' "${version//_/.}"
    done
} | LC_ALL=C sort > "$tmp/expected"
"${compose[@]}" exec --no-tty db psql --no-psqlrc --tuples-only --no-align \
    --username=tring --dbname=tring --set=ON_ERROR_STOP=1 \
    --command="SELECT version || ':' || success::text FROM public.flyway_schema_history WHERE version IS NOT NULL;" \
    | LC_ALL=C sort > "$tmp/applied"
diff -u "$tmp/expected" "$tmp/applied"
printf 'Compose smoke passed: /actuator/health UP, /ping ok, Flyway versions %s.\n' \
    "$(cut -d: -f1 "$tmp/applied" | paste -sd ',' -)"
