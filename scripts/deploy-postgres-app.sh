#!/usr/bin/env bash
# Run on the production Docker host, from its PostgreSQL deployment directory.
set -Eeuo pipefail
umask 077

usage() {
    printf '%s\n' 'Usage: deploy-postgres-app.sh --check | --apply <40-character main commit>'
}
die() {
    printf 'Deployment stopped: %s\n' "$*" >&2
    exit 1
}

mode=${1:-}
case "$mode" in
    --check) [[ $# -eq 1 ]] || { usage; exit 2; } ;;
    --apply) [[ $# -eq 2 && "$2" =~ ^[0-9a-f]{40}$ ]] || { usage; exit 2; }; requested=$2 ;;
    *) usage; exit 2 ;;
esac

[[ -f compose.yaml && ! -L compose.yaml && -f app.env && -f pg-admin.env ]] || die 'Not a PostgreSQL release directory.'
compose=(docker compose -f compose.yaml)
loopback=http://127.0.0.1:18088
check_http() {
    curl -fsS --max-time 3 "$loopback/actuator/health" 2>/dev/null |
        grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"' || return 1
    curl -fsS --max-time 3 "$loopback/ping" 2>/dev/null |
        grep -Eq '"status"[[:space:]]*:[[:space:]]*"ok"' || return 1
    curl -fsS --max-time 3 "$loopback/holidays?year=$(date +%Y)&month=1" 2>/dev/null |
        python3 -c 'import json,sys; assert isinstance(json.load(sys.stdin), list)' 2>/dev/null || return 1
    [[ $(curl -sS --max-time 3 -o /dev/null -w '%{http_code}' "$loopback/users/me" 2>/dev/null) == 401 ]]
}
metadata() {
    local svc=$1 id
    id=$("${compose[@]}" ps -q "$svc")
    [[ "$id" =~ ^[0-9a-f]{12,64}$ ]] || die "Expected one running $svc container."
    docker inspect --format '{{.State.Health.Status}} {{.Image}}' "$id"
}
read_revision() {
    docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$1"
}

if [[ "$mode" == --apply ]]; then
    exec 9>.app-deploy.lock
    flock -n 9 || die 'Another deployment is running.'
    [[ ! -e .app-deploy-pending ]] || die 'Previous deployment needs inspection; do not retry automatically.'
fi
read -r db_health db_image <<< "$(metadata db)"
read -r app_health app_image <<< "$(metadata app)"
[[ "$db_health" == healthy && "$app_health" == healthy ]] || die 'Current app or database is unhealthy.'
[[ -z $(docker port "$("${compose[@]}" ps -q db)") ]] || die 'PostgreSQL has a host port.'
check_http || die 'Current app HTTP checks failed.'
current=$(read_revision "$app_image")
[[ "$current" =~ ^[0-9a-f]{40}$ ]] || die 'Cannot identify current app release.'
printf 'Current release: %s. App/DB healthy; PostgreSQL is not published.\n' "$current"
[[ "$mode" == --apply && "$current" != "$requested" ]] || exit 0

scratch=$(mktemp -d "$PWD/.app-deploy-XXXXXXXX")
switched=0
app_probe() {
    local expected=$1 h i
    for (( attempt=0; attempt<45; attempt++ )); do
        read -r h i <<< "$(metadata app 2>/dev/null || true)"
        if [[ "$h" == healthy && "$i" == "$expected" ]] && check_http; then return 0; fi
        sleep 2
    done
    return 1
}
cleanup() {
    local status=$?
    trap - EXIT HUP INT TERM
    if (( status != 0 && switched == 1 )); then
        printf '%s\n' 'Candidate did not pass. Restoring previous app image; PostgreSQL is not restarted or restored.' >&2
        if install -m 600 "$scratch/compose.previous.yaml" "$scratch/restore.yaml" &&
           mv -f "$scratch/restore.yaml" compose.yaml &&
           "${compose[@]}" up -d --no-deps --no-build app &&
           app_probe "$app_image"; then
            rm -f -- .app-deploy-pending
            printf '%s\n' 'Previous app restored and healthy.' >&2
        else
            printf '%s\n' "Previous app not verified; inspect the deployment before retrying. Config backup: $scratch/compose.previous.yaml" >&2
            exit 90
        fi
    fi
    rm -rf -- "$scratch"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 91' HUP INT TERM

git clone --quiet --no-checkout --single-branch --branch main https://github.com/getagripclub/tring-backend.git "$scratch/repo"
git -C "$scratch/repo" merge-base --is-ancestor "$requested" refs/remotes/origin/main ||
    die 'Requested release is not on main.'
git -C "$scratch/repo" merge-base --is-ancestor "$current" "$requested" ||
    die 'Only forward releases are accepted.'
# This app-only path is deliberately conservative about schema and migration behavior.
git -C "$scratch/repo" diff --quiet "$current" "$requested" --     src/main/resources src/main/kotlin/club/getagrip/dday/time src/main/kotlin/club/getagrip/tring/time src/main/kotlin/club/getagrip/tring/database build.gradle.kts settings.gradle.kts gradle Dockerfile compose.yml scripts/provision-db-roles.sql scripts/provision-db-roles.sh scripts/verify-db-runtime.sql ||
    die 'Schema, migration, runtime configuration, or build inputs changed; use a separate reviewed deployment.'
mkdir "$scratch/src"
git -C "$scratch/repo" archive "$requested" | tar -xf - -C "$scratch/src"
image="tring-app:$requested"
docker build --label "org.opencontainers.image.revision=$requested" -t "$image" "$scratch/src"
new_image=$(docker image inspect --format '{{.Id}}' "$image")
[[ "$(read_revision "$new_image")" == "$requested" ]] || die 'Candidate image revision label mismatch.'
[[ "$(metadata db)" == "healthy $db_image" && "$(metadata app)" == "healthy $app_image" ]] ||
    die 'Runtime changed while building the image.'
cp compose.yaml "$scratch/compose.previous.yaml"
python3 - "$image" "$scratch/compose.next.yaml" <<'PY'
import pathlib, re, sys
original=pathlib.Path("compose.yaml").read_text()
# This edits only the one app image line in the deployed Compose layout.
pattern=r"(?m)(^  app:\n    image: )tring-app:[a-f0-9]{12,40}$"
updated,count=re.subn(pattern,lambda m:m.group(1)+sys.argv[1],original)
if count != 1:
    sys.exit("Expected exactly one Tring app image in Compose; no changes made.")
pathlib.Path(sys.argv[2]).write_text(updated)
PY
"${compose[@]}" --project-directory "$PWD" -f "$scratch/compose.next.yaml" config --quiet 2>/dev/null ||
    die 'Candidate Compose did not validate.'
printf '%s\n' "$current $requested" > .app-deploy-pending
switched=1
mv -f "$scratch/compose.next.yaml" compose.yaml
"${compose[@]}" up -d --no-deps --no-build app
app_probe "$new_image" || die 'Candidate app failed health or HTTP checks.'
[[ "$(metadata db)" == "healthy $db_image" ]] || die 'PostgreSQL health check failed.'
rm -f -- .app-deploy-pending
switched=0
printf 'Deployed %s. PostgreSQL unchanged.\n' "$requested"
