#!/usr/bin/env bash
# Operator-only one-time topology migration. Never called by the restricted deploy key.
set -Eeuo pipefail
umask 077
[[ $(id -un) == ubuntu ]] || { echo "Run bootstrap as the ubuntu deployment operator (not root); required shared nginx edits use sudo." >&2; exit 1; }
source /etc/tring-deploy.conf
shared_base=${TRING_DEPLOY_SHARED_BASE:?Set the externally routed shared nginx Tring base URL}
cd "$TRING_DEPLOY_RELEASE_DIR"
exec 9>.app-deploy.lock
flock -n 9 || { echo 'Deployment running.' >&2; exit 1; }
[[ ! -e ACTIVE_RELEASE && ! -e .app-deploy-pending && -f DEPLOYED_SHA && ! -L compose.yaml ]]
current=$(cat DEPLOYED_SHA)
[[ "$current" =~ ^[0-9a-f]{40}$ ]]
compose=(docker compose -p tring-pg --project-directory "$PWD" -f compose.yaml)
app_id=$("${compose[@]}" ps -q app)
db_id=$("${compose[@]}" ps -q db)
[[ "$app_id" =~ ^[a-f0-9]{12,64}$ && "$db_id" =~ ^[a-f0-9]{12,64}$ ]]
[[ $(docker inspect --format '{{.State.Health.Status}}' "$app_id") == healthy ]]
[[ $(docker inspect --format '{{.State.Health.Status}}' "$db_id") == healthy ]]
[[ $(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$(docker inspect --format '{{.Image}}' "$app_id")") == "$current" ]]
[[ -z $(docker port "$db_id") ]]
[[ $(docker exec "$db_id" psql -X -U tring_admin -d tring -Atc 'SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1') == 12 ]]
[[ -z $(docker ps -a --filter 'name=^/tring-router$' -q) ]]
[[ -z $(ss -lntH '( sport = :18090 or sport = :18091 )') ]]
[[ ! -e "$TRING_DEPLOY_ROUTER_DIR" && -f "$TRING_DEPLOY_SHARED_NGINX_FILE" && ! -L "$TRING_DEPLOY_SHARED_NGINX_FILE" ]]
[[ "$(curl -fsS --max-time 5 "$TRING_DEPLOY_PUBLIC_BASE/ping")" == *'"status":"ok"'* ]]
scratch=$(mktemp -d "$PWD/.bg-bootstrap-XXXXXXXX")
router_started=0
shared_changed=0
compose_changed=0
finished=0
cleanup() {
    local status=$?
    trap - EXIT HUP INT TERM
    if ((status != 0 && !finished)); then
        if ((shared_changed)); then
            sudo install -m 644 "$scratch/shared.previous" "$TRING_DEPLOY_SHARED_NGINX_FILE.rollback"
            sudo mv -f "$TRING_DEPLOY_SHARED_NGINX_FILE.rollback" "$TRING_DEPLOY_SHARED_NGINX_FILE"
            if ! docker exec nginx nginx -t >/dev/null 2>&1 || ! docker exec nginx nginx -s reload >/dev/null 2>&1; then
                echo 'Shared nginx rollback not verified; preserve router and marker.' >&2; exit 90
            fi
            sleep 3
            if ! curl -fsS --max-time 5 "$TRING_DEPLOY_PUBLIC_BASE/ping" >/dev/null; then
                echo 'Public rollback not verified; preserve router and marker.' >&2; exit 90
            fi
        fi
        if ((compose_changed)); then
            install -m 600 "$scratch/compose.previous" "$scratch/restore.yaml"
            mv -f "$scratch/restore.yaml" compose.yaml
        fi
        if ((router_started)); then
            # If nginx workers from the router generation still serve requests,
            # preserve the router rather than forcibly closing them.
            if ! workers=$(docker top nginx -eo pid,args) || [[ "$workers" == *'worker process is shutting down'* ]]; then
                echo 'Nginx workers still draining; retain router and marker.' >&2; exit 90
            fi
            docker stop -t 30 tring-router >/dev/null
            docker rm tring-router >/dev/null
            # Preserve diagnostic config without blocking a verified-safe retry.
            rollback_dir="${TRING_DEPLOY_ROUTER_DIR}.rollback-$(date +%s)"
            [[ ! -e "$rollback_dir" ]]
            mv -T "$TRING_DEPLOY_ROUTER_DIR" "$rollback_dir"
        fi
        rm -f -- .app-deploy-pending
    fi
    rm -rf -- "$scratch"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 91' HUP INT TERM
cp compose.yaml "$scratch/compose.previous"
cp "$TRING_DEPLOY_SHARED_NGINX_FILE" "$scratch/shared.previous"
python3 - "$scratch/compose.next" "$scratch/shared.previous" "$scratch/shared.next" <<'PY'
import pathlib,re,sys
compose=pathlib.Path("compose.yaml").read_text()
if re.search(r"(?m)^  app-green:",compose): sys.exit("Green slot already defined")
match=re.search(r"(?ms)^  app:\n(?P<body>.*?)(?=^  \S|^\S|\Z)",compose)
if not match: sys.exit("Blue app service not found")
body,count=re.subn(r"127\.0\.0\.1:18088:8080", "127.0.0.1:18091:8080", match["body"])
if count!=1: sys.exit("Unexpected blue app port")
pathlib.Path(sys.argv[1]).write_text(compose[:match.end()]+ "  app-green:\n"+body+compose[match.end():])
shared=pathlib.Path(sys.argv[2]).read_text()
old="set $dday_api tring-pg-app-1:8080;"
new="set $dday_api tring-router:8080;"
if shared.count(old)!=3: sys.exit("Expected exactly three Tring route references")
pathlib.Path(sys.argv[3]).write_text(shared.replace(old,new))
PY
docker compose -p tring-pg --project-directory "$PWD" -f "$scratch/compose.next" config --quiet >/dev/null 2>&1
printf 'bootstrap blue %s\n' "$current" > .app-deploy-pending
mkdir -m 700 "$TRING_DEPLOY_ROUTER_DIR"
sed -e 's/__TRING_SLOT__/blue/g' -e 's/__TRING_APP__/tring-pg-app-1/g' /usr/local/libexec/tring-router.conf.template > "$TRING_DEPLOY_ROUTER_DIR/default.conf"
chmod 644 "$TRING_DEPLOY_ROUTER_DIR/default.conf"
router_image=$(docker image inspect --format '{{.Id}}' "${TRING_DEPLOY_ROUTER_IMAGE:?Missing pinned router image}")
[[ "$router_image" =~ ^sha256:[0-9a-f]{64}$ ]]
router_started=1
docker run -d --name tring-router --restart unless-stopped --network tring-pg_outbound \
    -p 127.0.0.1:18090:8080 --memory 128m --memory-swap 128m \
    --mount "type=bind,source=$TRING_DEPLOY_ROUTER_DIR,target=/etc/nginx/conf.d,readonly" "$router_image" >/dev/null
section_ok() {
    local base=$1
    local headers slot auth
    headers=$(curl -fsS --max-time 5 -D - -o /dev/null "$base/ping") || return 1
    slot=$(printf '%s\n' "$headers" | tr -d '\r' | awk 'tolower($1)=="x-tring-slot:"{print tolower($2)}')
    if [[ "$slot" != blue ]]; then printf 'Slot check failed for %s (slot=%s)\n' "$base" "${slot:-missing}" >&2; return 1; fi
    auth=$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$base/users/me") || return 1
    if [[ "$auth" != 401 ]]; then printf 'Auth check failed for %s (status=%s)\n' "$base" "$auth" >&2; return 1; fi
}
ready=0
for ((i=0; i<30; i++)); do if section_ok http://127.0.0.1:18090; then ready=1; break; fi; sleep 1; done
((ready))
cmp -s "$scratch/shared.previous" "$TRING_DEPLOY_SHARED_NGINX_FILE"
shared_changed=1
sudo install -m 644 "$scratch/shared.next" "$TRING_DEPLOY_SHARED_NGINX_FILE.next"
sudo mv -f "$TRING_DEPLOY_SHARED_NGINX_FILE.next" "$TRING_DEPLOY_SHARED_NGINX_FILE"
docker exec nginx nginx -t >/dev/null 2>&1
docker exec nginx nginx -s reload >/dev/null 2>&1
ready=0
for ((i=0; i<30; i++)); do
    if section_ok "$shared_base" && section_ok "$TRING_DEPLOY_PUBLIC_BASE"; then ready=1; break; fi
    sleep 1
done
((ready))
[[ "$("${compose[@]}" ps -q db)" == "$db_id" && "$("${compose[@]}" ps -q app)" == "$app_id" ]]
compose_changed=1
mv -f "$scratch/compose.next" compose.yaml
printf 'blue %s\n' "$current" > "$scratch/ACTIVE_RELEASE"
mv -f "$scratch/ACTIVE_RELEASE" ACTIVE_RELEASE
rm -f -- .app-deploy-pending
finished=1
printf 'Blue-green router bootstrapped without replacing the running app or DB.\n'
