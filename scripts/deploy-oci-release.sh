#!/usr/bin/env bash
# Installed as a root-owned entry point on the Tring OCI host. No repository shell script
# is executed with the deployment account's host privileges.
set -Eeuo pipefail
umask 077

die() { printf 'Deployment stopped: %s\n' "$*" >&2; exit 1; }
mode=${1:-}
case "$mode" in
    --check) [[ $# == 1 ]] || exit 2 ;;
    --apply) [[ $# == 2 && "$2" =~ ^[0-9a-f]{40}$ ]] || exit 2; requested=$2 ;;
    *) exit 2 ;;
esac

[[ -f compose.yaml && ! -L compose.yaml && -f app.env && -f pg-admin.env && -f DEPLOYED_SHA ]] || die 'Unexpected live release directory.'
compose=(docker compose -p tring-pg --project-directory "$PWD" -f compose.yaml)
loopback=http://127.0.0.1:18088
check_http() {
    curl -fsS --max-time 5 "$loopback/actuator/health" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"' &&
    curl -fsS --max-time 5 "$loopback/ping" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"ok"' &&
    curl -fsS --max-time 5 "$loopback/holidays?year=$(date +%Y)&month=1" | python3 -c 'import json,sys; assert isinstance(json.load(sys.stdin), list)' &&
    [[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$loopback/users/me") == 401 ]]
}
metadata() {
    local id
    id=$("${compose[@]}" ps -q "$1")
    [[ "$id" =~ ^[0-9a-f]{12,64}$ ]] || return 1
    docker inspect --format '{{.State.Health.Status}} {{.Image}}' "$id"
}
read_revision() { docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$1"; }
db_id=$("${compose[@]}" ps -q db)
[[ "$db_id" =~ ^[0-9a-f]{12,64}$ ]] || die 'Expected exactly one Tring database.'
if [[ "$mode" == --apply ]]; then
    exec 9>.app-deploy.lock
    flock -n 9 || die 'Another deployment holds the host lock.'
    [[ ! -e .app-deploy-pending ]] || die 'Previous deployment needs inspection; do not retry automatically.'
fi
read -r db_health db_image <<< "$(metadata db)"
read -r app_health app_image <<< "$(metadata app)"
[[ "$db_health" == healthy && "$app_health" == healthy ]] || die 'Current app or DB is unhealthy.'
[[ -z $(docker port "$db_id") ]] || die 'PostgreSQL is published.'
check_http || die 'Current API checks failed.'
current=$(cat DEPLOYED_SHA)
[[ "$current" =~ ^[0-9a-f]{40}$ ]] || die 'Invalid release marker.'
label=$(read_revision "$app_image")
if [[ "$label" != "$current" ]]; then
    # Bootstrap only the known manually deployed V11 image; new releases must be labeled.
    [[ "$current" == aad84a1b1cb28bd56b4c479819c5f5ba09d5cb9a &&
        "$app_image" == "$(docker image inspect --format '{{.Id}}' tring-app:v11-aad84a1)" ]] ||
        die 'Running image revision disagrees with the release marker.'
fi
printf 'Current revision: %s; app and database healthy.\n' "$current"
[[ "$mode" == --apply && "$current" != "$requested" ]] || exit 0

scratch=$(mktemp -d "$PWD/.app-deploy-XXXXXXXX")
switched=0
migration=0
migration_started=0
db_unchanged() {
    [[ "$("${compose[@]}" ps -q db)" == "$db_id" && "$(metadata db)" == "healthy $db_image" ]]
}
app_probe() {
    local expected=$1 h i
    for ((attempt=0; attempt<60; attempt++)); do
        read -r h i <<< "$(metadata app 2>/dev/null || true)"
        if [[ "$h" == healthy && "$i" == "$expected" ]] && check_http; then return 0; fi
        sleep 2
    done
    return 1
}
disable_device_cron() {
    docker exec "$db_id" psql -X -q -v ON_ERROR_STOP=1 -U tring_admin -d tring -c \
        "SELECT cron.alter_job(jobid, active := false) FROM cron.job WHERE jobname = 'tring-device-cleanup' AND username = 'tring_token_cleanup'" >/dev/null
}
cleanup() {
    local status=$?
    trap - EXIT HUP INT TERM
    if ((status != 0 && switched == 1)); then
        if ((migration_started)); then disable_device_cron || printf 'Inspect device cron before retrying.\n' >&2; fi
        printf 'Candidate failed; restoring previous app only. Database is not restored.\n' >&2
        if install -m 600 "$scratch/compose.previous.yaml" "$scratch/restore.yaml" &&
            mv -f "$scratch/restore.yaml" compose.yaml &&
            "${compose[@]}" up -d --no-deps --no-build app >/dev/null && app_probe "$app_image" && db_unchanged; then
            if ((!migration_started)); then rm -f -- .app-deploy-pending; fi
            printf 'Previous app restored and healthy.\n' >&2
        else
            printf 'Rollback not verified; retained config at %s.\n' "$scratch" >&2
            exit 90
        fi
    fi
    # No automatic DB restore; preserve the pending marker after a failed migration.
    if ((status != 0 && migration_started)); then
        printf 'Migrated or partially migrated DB requires operator inspection.\n' >&2
    fi
    rm -rf -- "$scratch"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 91' HUP INT TERM

git clone --quiet --no-checkout --single-branch --branch main https://github.com/getagripclub/tring-backend.git "$scratch/repo"
tip=$(git -C "$scratch/repo" rev-parse refs/remotes/origin/main)
if [[ "$requested" != "$tip" ]]; then
    git -C "$scratch/repo" merge-base --is-ancestor "$requested" "$tip" || die 'Requested revision not on main.'
    printf 'Superseded revision; latest main workflow will deploy.\n'
    exit 0
fi
git -C "$scratch/repo" merge-base --is-ancestor "$current" "$requested" || die 'Non-forward deployment refused.'
migration_path=src/main/resources/db/migration/V12__inactive_device_retention.sql
# Unknown DB, server configuration or role changes are explicitly not automatically applied.
git -C "$scratch/repo" diff --quiet "$current" "$requested" -- \
    src/main/resources src/main/kotlin/club/getagrip/dday/time src/main/kotlin/club/getagrip/tring/time src/main/kotlin/club/getagrip/tring/database \
    compose.yml compose.pg-cron.yml Dockerfile.postgres-cron scripts/provision-db-roles.sql scripts/provision-db-roles.sh \
    ":(exclude)$migration_path" || die 'Unreviewed schema/runtime change; separate deployment required.'
# V12 is an explicitly reviewed exception: V11 writes remain compatible. New versions
# require an operator to review compatibility and update the installed runner policy.
if ! git -C "$scratch/repo" diff --quiet "$current" "$requested" -- "$migration_path" scripts/provision-refresh-token-cron.sql; then
    [[ "$current" == aad84a1b1cb28bd56b4c479819c5f5ba09d5cb9a ]] || die 'Unreviewed cron or migration edit.'
    migration=1
fi
mkdir "$scratch/src"
git -C "$scratch/repo" archive "$requested" | tar -xf - -C "$scratch/src"
if ((migration)); then
    (cd "$scratch/src"; printf '%s\n' \
      "7526411d331f6e0eb24f44a309ba6154ade93e833eefc8c459f4857b0195350b  $migration_path" \
      'd923febdb274918e86183cf0dfa44e770a3785d5c4b3d7b9d75309bd35a5330a  scripts/provision-refresh-token-cron.sql' | sha256sum -c --status) ||
      die 'V12 reviewed SQL hashes disagree.'
    [[ "$(docker exec "$db_id" psql -X -U tring_admin -d tring -Atc 'SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1')" == 11 ]] ||
      die 'Expected V11 DB before migration.'
    [[ -f "${TRING_DEPLOY_MIGRATION_ENV:?Missing host migration config}" ]] || die 'Missing migration credentials on host.'
fi

image="tring-app:$requested"
docker build --label "org.opencontainers.image.revision=$requested" -t "$image" "$scratch/src"
new_image=$(docker image inspect --format '{{.Id}}' "$image")
[[ "$(read_revision "$new_image")" == "$requested" ]] || die 'Candidate image revision mismatch.'
db_unchanged && [[ "$(metadata app)" == "healthy $app_image" ]] || die 'Runtime changed during build.'
cp compose.yaml "$scratch/compose.previous.yaml"
python3 - "$image" "$scratch/compose.next.yaml" <<'PY'
import pathlib, re, sys
original=pathlib.Path("compose.yaml").read_text()
match=re.search(r"(?ms)^  app:\n(?P<body>.*?)(?=^  \S|^\S|\Z)",original)
if not match: sys.exit("Tring app service not found")
body,count=re.subn(r"(?m)^    image: tring-app:[A-Za-z0-9_.-]+$", "    image: "+sys.argv[1],match["body"])
if count != 1: sys.exit("Expected exactly one Tring app image")
pathlib.Path(sys.argv[2]).write_text(original[:match.start("body")]+body+original[match.end("body"):])
PY
docker compose -p tring-pg --project-directory "$PWD" -f "$scratch/compose.next.yaml" config --quiet >/dev/null 2>&1 || die 'Invalid candidate Compose.'

printf '%s %s\n' "$current" "$requested" > .app-deploy-pending
if ((migration)); then
    backup_id="cd-v12-$(date -u +%Y%m%dT%H%M%SZ)-${requested:0:12}"
    backup="${TRING_DEPLOY_BACKUP_DIR:?Missing host backup directory}/$backup_id"
    key="${TRING_DEPLOY_BACKUP_KEY_DIR:?Missing host backup key directory}/$backup_id.key"
    mkdir -m 700 "$backup"
    (umask 077; openssl rand -hex 32 > "$key")
    enc=(gpg --batch --yes --pinentry-mode loopback --passphrase-file "$key" --symmetric --cipher-algo AES256)
    dec=(gpg --batch --pinentry-mode loopback --passphrase-file "$key" --decrypt)
    docker exec "$db_id" pg_dump -U tring_admin -d tring -Fc | "${enc[@]}" -o "$backup/tring.dump.gpg"
    docker exec "$db_id" pg_dumpall -U tring_admin --roles-only | "${enc[@]}" -o "$backup/roles.sql.gpg"
    tar -cf - compose.yaml app.env pg-admin.env DEPLOYED_SHA | "${enc[@]}" -o "$backup/config.tar.gpg"
    "${dec[@]}" "$backup/tring.dump.gpg" | docker exec -i "$db_id" pg_restore -l >/dev/null
    "${dec[@]}" "$backup/roles.sql.gpg" >/dev/null
    "${dec[@]}" "$backup/config.tar.gpg" | tar -tf - >/dev/null
    (cd "$backup"; sha256sum *.gpg > SHA256SUMS; sha256sum -c --status SHA256SUMS)
    printf 'Encrypted migration backup verified.\n'
    migration_started=1
    docker run --rm --network tring-pg_dbnet --env-file "$TRING_DEPLOY_MIGRATION_ENV" "$image" --migrate-db
    [[ "$(docker exec "$db_id" psql -X -U tring_admin -d tring -Atc 'SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1')" == 12 ]] || die 'V12 migration was not verified.'
fi
switched=1
mv -f "$scratch/compose.next.yaml" compose.yaml
"${compose[@]}" up -d --no-deps --no-build app
app_probe "$new_image" && db_unchanged || die 'Candidate app or DB failed health checks.'
if ((migration)); then
    docker exec -i "$db_id" psql -X -q -v ON_ERROR_STOP=1 -U tring_admin -d tring < "$scratch/src/scripts/provision-refresh-token-cron.sql"
    [[ "$(docker exec "$db_id" psql -X -U tring_admin -d tring -Atc "SELECT count(*) FROM cron.job WHERE jobname = 'tring-device-cleanup' AND username = 'tring_token_cleanup' AND active AND schedule = '35 3 * * *'")" == 1 ]] || die 'Device cron not active.'
fi
printf '%s\n' "$requested" > "$scratch/DEPLOYED_SHA"
mv -f "$scratch/DEPLOYED_SHA" DEPLOYED_SHA
rm -f -- .app-deploy-pending
switched=0
printf 'Deployed %s; database container unchanged.\n' "$requested"
