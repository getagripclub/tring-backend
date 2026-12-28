#!/usr/bin/env bash
# Root-owned host entry point for the two Tring application slots.
set -Eeuo pipefail
umask 077
die() { printf 'Blue-green deployment stopped: %s\n' "$*" >&2; exit 1; }
case "${1:-}" in
    --check) [[ $# == 1 ]] || exit 2; mode=check ;;
    --rehearse) [[ $# == 1 ]] || exit 2; mode=rehearse ;;
    --apply) [[ $# == 2 && "$2" =~ ^[a-f0-9]{40}$ ]] || exit 2; mode=apply; requested=$2 ;;
    *) exit 2 ;;
esac
[[ -f compose.yaml && -f app.env && -f DEPLOYED_SHA && -f ACTIVE_RELEASE && ! -L compose.yaml && ! -L ACTIVE_RELEASE ]] || die 'Invalid blue-green release directory.'
router_dir=${TRING_DEPLOY_ROUTER_DIR:?Missing root-owned deployment configuration}
public_base=${TRING_DEPLOY_PUBLIC_BASE:?Missing public API base}
router_url=http://127.0.0.1:18090
router_template=${TRING_DEPLOY_ROUTER_TEMPLATE:-/usr/local/libexec/tring-router.conf.template}
compose=(docker compose -p tring-pg --project-directory "$PWD" -f compose.yaml)
if [[ "$mode" != check ]]; then
    exec 9>.app-deploy.lock
    flock -n 9 || die 'Deployment already running.'
    [[ ! -e .app-deploy-pending ]] || die 'Pending release requires inspection.'
fi
read -r active current extra < ACTIVE_RELEASE
[[ -z "${extra:-}" && "$current" =~ ^[a-f0-9]{40}$ && "$(cat DEPLOYED_SHA)" == "$current" ]] || die 'Release markers disagree.'
case "$active" in
    blue) svc=app; next=green; next_svc=app-green; active_port=18088; candidate_port=18091 ;;
    green) svc=app-green; next=blue; next_svc=app; active_port=18091; candidate_port=18088 ;;
    *) die 'Invalid active slot.' ;;
esac
metadata() {
    local id
    id=$("${compose[@]}" ps -q "$1")
    [[ "$id" =~ ^[a-f0-9]{12,64}$ ]] || return 1
    docker inspect --format '{{.State.Health.Status}} {{.Image}}' "$id"
}
read_revision() { docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$1"; }
check_http() {
    local base=$1
    curl -fsS --max-time 5 "$base/actuator/health" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"' &&
    curl -fsS --max-time 5 "$base/ping" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"ok"' &&
    curl -fsS --max-time 5 "$base/holidays?year=$(date +%Y)&month=1" | python3 -c 'import json,sys; assert isinstance(json.load(sys.stdin), list)' &&
    [[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$base/users/me") == 401 ]]
}
route_slot() {
    local base=$1 expected=$2
    local headers slot
    headers=$(curl -fsS --max-time 5 -D - -o /dev/null "$base/ping") || return 1
    slot=$(printf '%s\n' "$headers" | tr -d '\r' | awk 'tolower($1)=="x-tring-slot:"{print tolower($2)}')
    [[ "$slot" == "$expected" ]]
}
route_ok() {
    check_http "$router_url" && route_slot "$router_url" "$1" &&
        route_slot "$public_base" "$1" &&
        [[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$public_base/users/me") == 401 ]]
}
db_id=$("${compose[@]}" ps -q db)
read -r db_health db_image <<< "$(metadata db)"
read -r app_health app_image <<< "$(metadata "$svc")"
db_unchanged() { [[ "$("${compose[@]}" ps -q db)" == "$db_id" && "$(metadata db)" == "healthy $db_image" ]]; }
[[ "$db_health" == healthy && "$app_health" == healthy && "$(read_revision "$app_image")" == "$current" ]] || die 'Current release unhealthy or mislabeled.'
[[ -z $(docker port "$db_id") ]] || die 'DB published.'
route_ok "$active" || die 'Current router and public path disagree.'
printf 'Active slot %s; revision %s; public checks healthy.\n' "$active" "$current"
if [[ "$mode" == rehearse ]]; then requested=$current; else [[ "$mode" == apply && "$requested" != "$current" ]] || exit 0; fi

scratch=$(mktemp -d "$PWD/.bg-deploy-XXXXXXXX")
route_attempted=0
candidate_started=0
committed=0
drained() {
    local processes
    for ((i=0; i<45; i++)); do
        processes=$(docker top tring-router -eo pid,args) || return 1
        # nginx gracefully drains old workers, including requests accepted before reload.
        if [[ "$processes" != *'worker process is shutting down'* ]]; then return 0; fi
        sleep 2
    done
    return 1
}
switch_route() {
    local file=$1 temp
    temp=$(mktemp "$router_dir/.route-XXXXXXXX")
    install -m 644 "$file" "$temp"
    mv -f "$temp" "$router_dir/default.conf"
    docker exec tring-router nginx -t >/dev/null 2>&1 && docker exec tring-router nginx -s reload >/dev/null 2>&1
}
await_route() {
    local expected=$1
    for ((i=0; i<20; i++)); do
        if route_ok "$expected"; then return 0; fi
        sleep 1
    done
    return 1
}
cleanup() {
    local status=$?
    trap - EXIT HUP INT TERM
    if ((status != 0 && !committed)); then
        if ((route_attempted)); then
            # A failed post-switch check may occur after stopping the old slot.
            # Start the old slot again before reversing the router; never route to an unready app.
            if [[ "$(metadata "$svc" 2>/dev/null || true)" != "healthy $app_image" ]]; then
                "${compose[@]}" up -d --no-deps --no-build "$svc" >/dev/null || exit 90
                ready=0
                for ((i=0; i<60; i++)); do
                    if [[ "$(metadata "$svc" 2>/dev/null || true)" == "healthy $app_image" ]] && check_http "http://127.0.0.1:$active_port"; then ready=1; break; fi
                    sleep 2
                done
                ((ready)) || exit 90
            fi
            if ! switch_route "$scratch/route.previous" || ! await_route "$active"; then
                printf 'Router rollback not verified; retain both app slots and pending marker.\n' >&2
                exit 90
            fi
            sleep 2
        fi
        if ((candidate_started)); then
            # Do not stop a candidate if any old nginx worker may still have an in-flight request.
            if ! drained; then printf 'Old nginx workers are still draining; inspect both slots.\n' >&2; exit 90; fi
            "${compose[@]}" stop -t 30 "$next_svc" >/dev/null || exit 90
        fi
        if [[ -f "$scratch/compose.previous" ]]; then
            install -m 600 "$scratch/compose.previous" "$scratch/restore.yaml"
            mv -f "$scratch/restore.yaml" compose.yaml
        fi
        if [[ -f .app-deploy-pending ]] && route_ok "$active" && db_unchanged; then
            printf '%s %s\n' "$active" "$current" > "$scratch/ACTIVE_RELEASE"
            printf '%s\n' "$current" > "$scratch/DEPLOYED_SHA"
            mv -f "$scratch/ACTIVE_RELEASE" ACTIVE_RELEASE
            mv -f "$scratch/DEPLOYED_SHA" DEPLOYED_SHA
            rm -f -- .app-deploy-pending
        fi
    fi
    rm -rf -- "$scratch"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 91' HUP INT TERM

if [[ "$mode" == apply ]]; then
git clone --quiet --no-checkout --single-branch --branch main https://github.com/getagripclub/tring-backend.git "$scratch/repo"
tip=$(git -C "$scratch/repo" rev-parse refs/remotes/origin/main)
if [[ "$requested" != "$tip" ]]; then
    git -C "$scratch/repo" merge-base --is-ancestor "$requested" "$tip" || die 'Not on main.'
    printf 'Superseded revision.\n'
    exit 0
fi
git -C "$scratch/repo" merge-base --is-ancestor "$current" "$requested" || die 'Non-forward release.'
# A dual-slot deployment must not apply schema or role changes that are not
# explicitly reviewed for simultaneous old/new compatibility.
git -C "$scratch/repo" diff --quiet "$current" "$requested" -- \
    src/main/resources src/main/kotlin/club/getagrip/dday/time src/main/kotlin/club/getagrip/tring/time src/main/kotlin/club/getagrip/tring/database \
    compose.yml compose.pg-cron.yml Dockerfile.postgres-cron scripts/provision-db-roles.sql scripts/provision-db-roles.sh scripts/provision-refresh-token-cron.sql ||
    die 'Schema/runtime changes require an explicitly reviewed compatible migration plan.'
mkdir "$scratch/src"
git -C "$scratch/repo" archive "$requested" | tar -xf - -C "$scratch/src"
image="tring-app:$requested"
docker build --label "org.opencontainers.image.revision=$requested" -t "$image" "$scratch/src"
new_image=$(docker image inspect --format '{{.Id}}' "$image")
[[ "$(read_revision "$new_image")" == "$requested" ]] || die 'Invalid candidate image label.'
else
    # Operator-only same-image rehearsal. The SSH gate never allows this command.
    image="tring-app:$current"
    new_image=$(docker image inspect --format '{{.Id}}' "$image")
    [[ "$new_image" == "$app_image" ]] || die 'The active artifact is not available under its full revision.'
fi
db_unchanged && route_ok "$active" && [[ "$(metadata "$svc")" == "healthy $app_image" ]] || die 'Runtime changed during build.'
# Avoid the midnight holiday synchronization window during temporary two-app overlap.
# The scheduler is idempotent, but avoiding the window also avoids duplicate provider requests.
while [[ $(TZ=Asia/Seoul date +%H%M) =~ ^(235[5-9]|000[0-5])$ ]]; do sleep 30; done
drained || die 'Prior nginx workers are still draining.'
cp compose.yaml "$scratch/compose.previous"
cp "$router_dir/default.conf" "$scratch/route.previous"
python3 - "$next_svc" "$image" "$scratch/compose.next.yaml" <<'PY'
import pathlib,re,sys
original=pathlib.Path("compose.yaml").read_text()
service,image,out=sys.argv[1:]
match=re.search(r"(?ms)^  "+re.escape(service)+r":\n(?P<body>.*?)(?=^  \S|^\S|\Z)",original)
if not match: sys.exit("Inactive service missing")
body,count=re.subn(r"(?m)^    image: tring-app:[A-Za-z0-9_.-]+$", "    image: "+image,match["body"])
if count != 1: sys.exit("Expected one slot image")
pathlib.Path(out).write_text(original[:match.start("body")]+body+original[match.end("body"):])
PY
docker compose -p tring-pg --project-directory "$PWD" -f "$scratch/compose.next.yaml" config --quiet >/dev/null 2>&1 || die 'Invalid candidate Compose.'
printf '%s %s %s\n' "$active" "$current" "$requested" > .app-deploy-pending
candidate_started=1
mv -f "$scratch/compose.next.yaml" compose.yaml
"${compose[@]}" up -d --no-deps --no-build "$next_svc"
candidate_healthy=0
for ((attempt=0; attempt<60; attempt++)); do
    read -r h i <<< "$(metadata "$next_svc" 2>/dev/null || true)"
    if [[ "$h" == healthy && "$i" == "$new_image" ]] && check_http "http://127.0.0.1:$candidate_port"; then candidate_healthy=1; break; fi
    sleep 2
done
((candidate_healthy)) && db_unchanged && route_ok "$active" || die 'Candidate failed before traffic switch.'

# Template installed alongside this script; only the two enumerated slots are valid.
sed -e "s/__TRING_SLOT__/$next/g" -e "s/__TRING_APP__/tring-pg-$next_svc-1/g" "$router_template" > "$scratch/route.next"
route_attempted=1
switch_route "$scratch/route.next" && await_route "$next" && db_unchanged || die 'Candidate router/public checks failed.'

# New requests now go to the candidate. Keep old workers' requests alive until drain.
sleep 2
if drained; then
    "${compose[@]}" stop -t 30 "$svc" || printf 'Previous slot could not be stopped; both remain available.\n' >&2
else
    printf 'Previous slot retained because graceful nginx drain is still in progress.\n' >&2
fi
route_ok "$next" && db_unchanged || die 'Post-switch health check failed.'
printf '%s %s\n' "$next" "$requested" > "$scratch/ACTIVE_RELEASE"
printf '%s\n' "$requested" > "$scratch/DEPLOYED_SHA"
mv -f "$scratch/ACTIVE_RELEASE" ACTIVE_RELEASE
mv -f "$scratch/DEPLOYED_SHA" DEPLOYED_SHA
committed=1
rm -f -- .app-deploy-pending
printf 'Blue-green release %s: %s -> %s, DB unchanged.\n' "$requested" "$active" "$next"
