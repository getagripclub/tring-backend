#!/usr/bin/env bash
# Root-owned host entry point for the two Tring application slots.
set -Eeuo pipefail
umask 077
die() { printf 'Blue-green deployment stopped: %s\n' "$*" >&2; exit 1; }
case "${1:-}" in
    --check) [[ $# == 1 ]] || exit 2; mode=check ;;
    --rehearse) [[ $# == 1 ]] || exit 2; mode=rehearse ;;
    --apply) [[ $# == 2 && "$2" =~ ^[a-f0-9]{40}$ ]] || exit 2; mode=apply; requested=$2 ;;
    # Never exposed through the SSH gate/runner. Operator installs this exact reviewed runner.
    --apply-reviewed-rls)
        [[ $# == 2 && "$2" =~ ^[a-f0-9]{40}$ && $(id -u) == 0 ]] || exit 2
        mode=reviewed; requested=$2 ;;
    *) exit 2 ;;
esac
if [[ "$mode" == reviewed ]]; then
    config=/etc/tring-deploy.conf
    [[ -f "$config" && ! -L "$config" && "$(stat -c %u "$config")" == 0 ]] || die 'Untrusted static deployment configuration.'
    permissions=$(stat -c %a "$config")
    (( (8#$permissions & 022) == 0 )) || die 'Deployment config is writable by non-root.'
    source "$config"
    [[ "$(pwd -P)" == "$(realpath "${TRING_DEPLOY_RELEASE_DIR:?Missing release directory}")" ]] ||
        die 'Reviewed migration must run from configured release directory.'
    export TRING_DEPLOY_MIGRATION_ENV TRING_DEPLOY_BACKUP_DIR TRING_DEPLOY_BACKUP_KEY_DIR
    for file in compose.yaml app.env pg-admin.env ACTIVE_RELEASE DEPLOYED_SHA; do
        [[ -f "$file" && ! -L "$file" ]] || die 'Unexpected release file type.'
    done
    [[ ! -L .app-deploy.lock && ! -L .app-deploy-pending ]] || die 'Unexpected symlink in release markers.'
fi
[[ -f compose.yaml && -f app.env && -f DEPLOYED_SHA && -f ACTIVE_RELEASE && ! -L compose.yaml && ! -L ACTIVE_RELEASE ]] || die 'Invalid blue-green release directory.'
router_dir=${TRING_DEPLOY_ROUTER_DIR:?Missing root-owned deployment configuration}
public_base=${TRING_DEPLOY_PUBLIC_BASE:?Missing public API base}
router_url=http://127.0.0.1:18090
router_template=${TRING_DEPLOY_ROUTER_TEMPLATE:-/usr/local/libexec/tring-router.conf.template}
if [[ "$mode" == reviewed ]]; then
    [[ -d "$router_dir" && ! -L "$router_dir" && -f "$router_dir/default.conf" && ! -L "$router_dir/default.conf" &&
       -f "$router_template" && ! -L "$router_template" ]] || die 'Unexpected router path type.'
fi
compose=(docker compose -p tring-pg --project-directory "$PWD" -f compose.yaml)
if [[ "$mode" != check ]]; then
    exec 9>.app-deploy.lock
    flock -n 9 || die 'Deployment already running.'
    if [[ "$mode" == reviewed ]]; then chown --reference=ACTIVE_RELEASE .app-deploy.lock; fi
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
if [[ "$mode" == rehearse ]]; then
    requested=$current
elif [[ "$mode" == reviewed && "$requested" == "$current" ]]; then
    die 'Reviewed migration target is already active.'
else
    [[ ( "$mode" == apply || "$mode" == reviewed ) && "$requested" != "$current" ]] || exit 0
fi

scratch=$(mktemp -d "$PWD/.bg-deploy-XXXXXXXX")
route_attempted=0
candidate_started=0
committed=0
migration_started=0
compatible_migration=0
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
    if [[ "$mode" == reviewed ]]; then chown --reference="$router_dir/default.conf" "$temp"; fi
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
            if [[ "$mode" == reviewed ]]; then chown --reference="$scratch/compose.previous" "$scratch/restore.yaml"; fi
            mv -f "$scratch/restore.yaml" compose.yaml
        fi
        if ((!migration_started)) && [[ -f .app-deploy-pending ]] && route_ok "$active" && db_unchanged; then
            printf '%s %s\n' "$active" "$current" > "$scratch/ACTIVE_RELEASE"
            printf '%s\n' "$current" > "$scratch/DEPLOYED_SHA"
            if [[ "$mode" == reviewed ]]; then chown --reference=ACTIVE_RELEASE "$scratch/ACTIVE_RELEASE"; chown --reference=DEPLOYED_SHA "$scratch/DEPLOYED_SHA"; fi
            mv -f "$scratch/ACTIVE_RELEASE" ACTIVE_RELEASE
            mv -f "$scratch/DEPLOYED_SHA" DEPLOYED_SHA
            rm -f -- .app-deploy-pending
        fi
    fi
    if ((status != 0 && migration_started)); then
        printf 'Migration may have changed DB; inspect it and retain pending marker. No DB restore performed.\n' >&2
    fi
    rm -rf -- "$scratch"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 91' HUP INT TERM

if [[ "$mode" == apply || "$mode" == reviewed ]]; then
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
if [[ "$mode" == reviewed ]]; then
    approval_dir=/etc/tring-deploy-approved
    approval="$approval_dir/$requested.json"
    used="$approval_dir/$requested.used.json"
    [[ ! -e "$used" && ! -L "$used" ]] || die 'Reviewed authorization was already consumed.'
    # Both slots must be separately approved and descend from the known phase-one
    # revision. Different compatible images are fine; an unknown standby is not.
    old_standby=$("${compose[@]}" ps --all -q "$next_svc")
    [[ "$old_standby" =~ ^[a-f0-9]{12,64}$ ]] || die 'Expected one known standby container.'
    standby=$(read_revision "$(docker inspect --format '{{.Image}}' "$old_standby")")
    [[ "$standby" =~ ^[a-f0-9]{40}$ ]] || die 'Unknown standby revision.'
    python3 /usr/local/libexec/tring-validate-reviewed-rls-plan "$approval_dir" "$current" "$requested" "$standby" "$scratch/repo" ||
        die 'Exact reviewed RLS authorization refused.'
else
    # The installed validator reads commit blobs and manifest data; never execute a
    # script from the target repository under the host or migration account.
    validator=/usr/local/libexec/tring-validate-compatible-migrations
    helper=/usr/local/libexec/tring-compatible-migration
    trusted_file() {
        local path=$1 permissions
        [[ -f "$path" && ! -L "$path" && "$(stat -c %u "$path")" == 0 ]] || return 1
        permissions=$(stat -c %a "$path")
        (( (8#$permissions & 022) == 0 ))
    }
    trusted_file "$validator" || die 'Installed migration policy is not trusted.'
    tooling_args=()
    if [[ -n "${TRING_DEPLOY_SQL_MIGRATOR_REVISION:-}" ]]; then
        [[ "$TRING_DEPLOY_SQL_MIGRATOR_REVISION" =~ ^[a-f0-9]{40}$ ]] || die 'Invalid installed tooling revision.'
        tooling_args=(--tooling-revision "$TRING_DEPLOY_SQL_MIGRATOR_REVISION")
    fi
    plan=$(python3 "$validator" "$scratch/repo" "$current" "$requested" "${tooling_args[@]}") ||
        die 'Compatible migration policy could not be verified.'
    if [[ "$plan" == automatic ]]; then
        :
    elif [[ "$plan" =~ ^migration-automatic\ ([1-9][0-9]*)\ ([1-9][0-9]*)$ ]]; then
        migration_from=${BASH_REMATCH[1]} migration_to=${BASH_REMATCH[2]}
        trusted_file "$helper" || die 'Installed compatible migration helper is not trusted.'
        compatible_migration=1
    else
        die 'Schema/runtime changes require separate operator approval.'
    fi
fi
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
cp -p compose.yaml "$scratch/compose.previous"
cp -p "$router_dir/default.conf" "$scratch/route.previous"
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
if [[ "$mode" == reviewed ]]; then
    # Set conservative pending retention before the helper can begin a database mutation.
    # The helper creates the pending marker only after backup/preflight succeeds.
    migration_started=1
    /usr/local/libexec/tring-reviewed-rls-migration "$active" "$current" "$requested" "$standby" "$db_id" "$new_image" "$scratch/repo" ||
        die 'Reviewed migration failed; inspect before retry.'
    db_unchanged && route_ok "$active" || die 'Previous compatible slot unhealthy after migration.'
elif ((compatible_migration)); then
    # Only the installed helper may use migration credentials, and only with the
    # separately pinned SQL-only migrator. It must create pending before DB mutation.
    migration_started=1
    if ! "$helper" "$active" "$current" "$requested" "$db_id" "$new_image" "$scratch/repo" "$migration_from" "$migration_to"; then
        [[ -e .app-deploy-pending ]] || migration_started=0
        die 'Compatible migration/preflight failed; inspect before retry.'
    fi
    [[ -f .app-deploy-pending && "$(cat .app-deploy-pending)" == "$active $current $requested" ]] ||
        die 'Compatible migration pending marker not verified.'
    db_unchanged && route_ok "$active" || die 'Previous compatible slot unhealthy after migration.'
else
    printf '%s %s %s\n' "$active" "$current" "$requested" > .app-deploy-pending
fi
candidate_started=1
if [[ "$mode" == reviewed ]]; then chown --reference=compose.yaml "$scratch/compose.next.yaml"; fi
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
if [[ "$mode" == reviewed ]]; then chown --reference=ACTIVE_RELEASE "$scratch/ACTIVE_RELEASE"; chown --reference=DEPLOYED_SHA "$scratch/DEPLOYED_SHA"; fi
mv -f "$scratch/ACTIVE_RELEASE" ACTIVE_RELEASE
mv -f "$scratch/DEPLOYED_SHA" DEPLOYED_SHA
committed=1
rm -f -- .app-deploy-pending
if [[ "$mode" == reviewed ]]; then
    printf 'Reviewed RLS migration release %s: %s -> %s, DB container unchanged.\n' "$requested" "$active" "$next"
elif ((compatible_migration)); then
    printf 'Compatible SQL migration V%s -> V%s; release %s: %s -> %s, DB container unchanged.\n' \
        "$migration_from" "$migration_to" "$requested" "$active" "$next"
else
    printf 'Blue-green release %s: %s -> %s, DB unchanged.\n' "$requested" "$active" "$next"
fi
