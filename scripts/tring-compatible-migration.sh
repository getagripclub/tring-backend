#!/usr/bin/env bash
# Root-owned installed helper; invoked under the normal deploy operator's flock.
set -Eeuo pipefail
umask 077
die() { printf 'Compatible migration stopped: %s\n' "$*" >&2; exit 1; }
[[ $# == 8 ]] || exit 2
active=$1 current=$2 requested=$3 db_id=$4 candidate_id=$5 repo=$6 from=$7 to=$8
[[ "$active" == blue || "$active" == green ]] || exit 2
[[ "$current" =~ ^[0-9a-f]{40}$ && "$requested" =~ ^[0-9a-f]{40}$ &&
   "$db_id" =~ ^[0-9a-f]{64}$ && "$candidate_id" =~ ^sha256:[0-9a-f]{64}$ &&
   "$from" =~ ^[1-9][0-9]{0,8}$ && "$to" =~ ^[1-9][0-9]{0,8}$ ]] || exit 2
(( from >= 14 && to > from )) || die 'Unexpected version range.'
migrator=${TRING_DEPLOY_SQL_MIGRATOR_IMAGE:?Missing pinned SQL migrator}
tooling=${TRING_DEPLOY_SQL_MIGRATOR_REVISION:?Missing installed tooling revision}
[[ "$migrator" =~ ^sha256:[0-9a-f]{64}$ && "$tooling" =~ ^[0-9a-f]{40}$ &&
   "$migrator" != "$candidate_id" ]] || die 'Missing distinct pinned migrator image.'
validator=/usr/local/libexec/tring-validate-compatible-migrations
[[ -f "$validator" && ! -L "$validator" && "$(stat -c %u "$validator")" == 0 ]] || die 'Untrusted validator.'
permissions=$(stat -c %a "$validator")
(( (8#$permissions & 022) == 0 )) || die 'Validator writable by non-root.'
for file in compose.yaml app.env pg-admin.env ACTIVE_RELEASE DEPLOYED_SHA .app-deploy.lock; do
    [[ -f "$file" && ! -L "$file" ]] || die 'Unexpected release file type.'
done
[[ "$(readlink /proc/$$/fd/9)" == "$(realpath .app-deploy.lock)" ]] && flock -n 9 ||
    die 'Missing inherited deployment lock.'
release_unchanged() {
    [[ "$(cat ACTIVE_RELEASE)" == "$active $current" && "$(cat DEPLOYED_SHA)" == "$current" &&
       ! -e .app-deploy-pending && ! -L .app-deploy-pending ]]
}
plan_ok() {
    [[ "$(python3 "$validator" "$repo" "$current" "$requested" --tooling-revision "$tooling")" == "migration-automatic $from $to" ]]
}
release_unchanged && plan_ok || die 'Release marker or exact cumulative compatibility review refused.'
image="tring-app:$requested"
image_ok() {
    [[ "$(docker image inspect --format '{{.Id}}' "$image")" == "$candidate_id" &&
       "$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$candidate_id")" == "$requested" &&
       "$(docker image inspect --format '{{.Id}}' "$migrator")" == "$migrator" &&
       "$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$migrator")" == "$tooling" ]]
}
image_ok || die 'Candidate or pinned migrator image metadata changed.'
migration_env=${TRING_DEPLOY_MIGRATION_ENV:?Missing migration environment}
backup_root=${TRING_DEPLOY_BACKUP_DIR:?Missing backup directory}
key_root=${TRING_DEPLOY_BACKUP_KEY_DIR:?Missing backup key directory}
release_owner=$(stat -c %u ACTIVE_RELEASE)
for file in "$migration_env" app.env pg-admin.env; do
    [[ -f "$file" && ! -L "$file" && "$(stat -c %a "$file")" == 600 &&
       ( "$(stat -c %u "$file")" == 0 || "$(stat -c %u "$file")" == "$release_owner" ) ]] ||
        die 'Secret environment path, owner, or mode changed.'
done
for dir in "$backup_root" "$key_root"; do
    [[ -d "$dir" && ! -L "$dir" && "$(stat -c %a "$dir")" == 700 &&
       ( "$(stat -c %u "$dir")" == 0 || "$(stat -c %u "$dir")" == "$release_owner" ) ]] ||
        die 'Backup directory path, owner, or mode changed.'
done
backup_real=$(realpath "$backup_root")
key_real=$(realpath "$key_root")
[[ "$backup_real" != "$key_real" && "$backup_real/" != "$key_real/"* && "$key_real/" != "$backup_real/"* ]] ||
    die 'Backup and key directories must be separate.'
compose=(docker compose -p tring-pg --project-directory "$PWD" -f compose.yaml)
active_service=app
[[ "$active" == green ]] && active_service=app-green
active_id=$("${compose[@]}" ps -q "$active_service")
[[ "$active_id" =~ ^[a-f0-9]{64}$ ]] || die 'Active app container changed.'
db_target_ok() {
    local db_alias_count=0 network_ids network_id aliases alias_state
    [[ "$("${compose[@]}" ps -q db)" == "$db_id" && -z "$(docker port "$db_id")" &&
       "$(docker inspect --format '{{.State.Health.Status}}' "$db_id")" == healthy ]] || return 1
    network_ids=$(docker network inspect --format '{{range $id, $container := .Containers}}{{$id}}{{" "}}{{end}}' tring-pg_dbnet) || return 1
    for network_id in $network_ids; do
        [[ "$network_id" =~ ^[a-f0-9]{64}$ ]] || return 1
        aliases=$(docker inspect --format '{{json (index .NetworkSettings.Networks "tring-pg_dbnet").Aliases}}' "$network_id") || return 1
        alias_state=$(python3 -c 'import sys,json; a=json.loads(sys.argv[1]); assert a is None or isinstance(a,list) and all(isinstance(v,str) for v in a); print("yes" if "db" in (a or []) else "no")' "$aliases") || return 1
        if [[ "$alias_state" == yes ]]; then
            [[ "$network_id" == "$db_id" ]] || return 1
            ((db_alias_count+=1))
        fi
    done
    [[ "$db_alias_count" == 1 ]]
}
admin_sql() { docker exec "$db_id" psql -X -q -v ON_ERROR_STOP=1 -U tring_admin -d tring -Atc "$1" 2>/dev/null; }
schema_ok() {
    local expected=$1
    [[ "$(admin_sql 'SELECT current_database()')" == tring &&
       "$(admin_sql 'SELECT version FROM public.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1')" == "$expected" &&
       "$(admin_sql 'SELECT count(*) FROM public.flyway_schema_history WHERE NOT success')" == 0 ]]
}
roles_ok() {
    [[ "$(admin_sql "SELECT count(*) FROM pg_roles WHERE rolname IN ('tring_app','tring_migration') AND NOT (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication OR rolinherit) AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member=pg_roles.oid) AND NOT EXISTS (SELECT FROM pg_database WHERE datname=current_database() AND datdba=pg_roles.oid)")" == 2 &&
       "$(admin_sql "SELECT NOT has_schema_privilege('tring_app','public','CREATE') AND NOT has_database_privilege('tring_app',current_database(),'CREATE,TEMP') AND NOT EXISTS (SELECT FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','p') AND (c.relowner='tring_app'::regrole OR has_table_privilege('tring_app',c.oid,'TRUNCATE,TRIGGER,REFERENCES')))")" == t ]]
}
db_target_ok && schema_ok "$from" && roles_ok || die 'Database target, history, or role preflight refused.'
# Parse environments as data, validate both slot configs, and never output values.
keys_ok() {
[[ "$("${compose[@]}" ps -q "$active_service")" == "$active_id" ]] || return 1
python3 - "$migration_env" "$active_id" "$db_id" "$from" "$to" <<'PY_CONFIG'
import hashlib,hmac,json,pathlib,re,subprocess,sys
mig, active, db, before, after = sys.argv[1:]
def require(ok):
    if not ok: raise ValueError()
def envfile(path):
    items = {}
    for raw in pathlib.Path(path).read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"): continue
        key, sep, value = raw.partition("=")
        require(sep == "=" and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key) and key not in items)
        items[key] = value
    return items
def command(args):
    return subprocess.check_output(args, stderr=subprocess.DEVNULL, text=True)
try:
    app = envfile("app.env")
    migration = envfile(mig)
    require(set(migration) == {"TRING_DB_URL","TRING_MIGRATION_DB_PASSWORD"})
    require(migration["TRING_DB_URL"] == "jdbc:postgresql://db:5432/tring")
    password = migration["TRING_MIGRATION_DB_PASSWORD"]
    require(password and not re.search(r"[\s\"'\x00-\x1f]", password))
    critical = ["JWT_SECRET", "TRING_DDAY_KEYRING"]
    if int(after) >= 17: critical.append("TRING_TAG_NAME_INDEX_KEY")
    require(all(k in app and app[k] and not re.search(r"[\x00-\x1f\"'$]", app[k]) for k in critical))
    require(len(app["JWT_SECRET"].encode("utf-8")) >= 32)
    entries = app["TRING_DDAY_KEYRING"].split(",")
    require(1 <= len(entries) <= 64)
    parsed = [re.fullmatch(r"([1-9][0-9]{0,9}):([0-9a-fA-F]{64})", e) for e in entries]
    require(all(parsed))
    ids = [int(m.group(1)) for m in parsed]
    keys = [m.group(2).lower() for m in parsed]
    require(all(n <= 2147483647 for n in ids) and len(set(ids)) == len(ids) and len(set(keys)) == len(keys))
    if int(after) >= 17:
        key = app["TRING_TAG_NAME_INDEX_KEY"]
        require(re.fullmatch(r"[0-9a-fA-F]{64}", key) and key.lower() not in keys)
        if int(before) >= 17:
            marker = command(["docker","exec",db,"psql","-X","-q","-v","ON_ERROR_STOP=1","-U","tring_admin","-d","tring","-Atc",
                              "SELECT encode(key_marker,'hex') FROM public.dday_tag_index_key WHERE singleton"]).strip()
            expected = hmac.new(bytes.fromhex(key),b"tring:dday-tag:name-index:key-check:v1\0",hashlib.sha256).hexdigest()
            require(hmac.compare_digest(marker,expected))
    require(app.get("TRING_DDAY_BACKFILL_ENABLED", "false") == "false")
    active_pairs = json.loads(command(["docker","inspect","--format","{{json .Config.Env}}",active]))
    active_env = dict(pair.split("=",1) for pair in active_pairs if "=" in pair)
    existing = critical if int(before) >= 17 else critical[:2]
    require(all(active_env.get(k) == app[k] for k in existing))
    require(active_env.get("TRING_DDAY_BACKFILL_ENABLED","false") == "false")
    config = json.loads(command(["docker","compose","-p","tring-pg","--project-directory",str(pathlib.Path.cwd()),
                                 "-f","compose.yaml","config","--format","json"]))
    for svc in ("app","app-green"):
        effective = config["services"][svc]["environment"]
        require(isinstance(effective, dict) and all(effective.get(k) == app[k] for k in critical))
        require(effective.get("TRING_DB_USER") == "tring_app" and effective.get("TRING_DB_URL") == migration["TRING_DB_URL"])
        require(bool(effective.get("TRING_DB_PASSWORD")) and "TRING_MIGRATION_DB_PASSWORD" not in effective)
        require(all(active_env.get(k) == effective.get(k) for k in ("TRING_DB_USER","TRING_DB_URL","TRING_DB_PASSWORD")))
        require(effective.get("TRING_DDAY_BACKFILL_ENABLED","false") == "false")
        # The existing app uses a single heap limit, not arbitrary JVM property/agent arguments.
        java_options = effective.get("JAVA_TOOL_OPTIONS") or ""
        require(java_options == (active_env.get("JAVA_TOOL_OPTIONS") or ""))
        require(not java_options or re.fullmatch(r"-Xmx[1-9][0-9]{0,6}[kKmMgG]", java_options))
        forbidden = {"SPRING_APPLICATION_JSON", "DDAY_CRYPTO_KEYRING", "TRING_CRYPTO_KEYRING",
                     "DDAY_AUTH_JWT_SECRET", "TRING_AUTH_JWT_SECRET", "TRING_CRYPTO_TAG_NAME_INDEX_KEY",
                     "DDAY_CRYPTO_BACKFILL_ENABLED", "TRING_CRYPTO_BACKFILL_ENABLED",
                     "JDK_JAVA_OPTIONS", "SPRING_CONFIG_LOCATION",
                     "SPRING_CONFIG_ADDITIONAL_LOCATION", "SPRING_CONFIG_IMPORT"}
        require(not forbidden.intersection(k for k,v in effective.items() if v))
except Exception:
    sys.exit(1)
PY_CONFIG
}
keys_ok || die 'Required runtime or migration environment/key preflight refused.'

scratch=$(mktemp -d "$PWD/.compatible-migration-XXXXXXXX")
backup_created=0
backup_verified=0
backup=''
cleanup() {
    local result=$?
    trap - EXIT
    if (( result != 0 && backup_created && !backup_verified )); then
        printf 'Backup failed before migration; retain partial artifacts for review.\n' > "$backup/INCOMPLETE"
    fi
    # Mounted SQL is read-only inside the container; permit owner cleanup afterwards.
    if [[ -d "$scratch/migrations" ]]; then chmod u+w "$scratch/migrations"; fi
    rm -rf -- "$scratch"
    exit "$result"
}
trap cleanup EXIT
# Only plain SQL blobs from the approved Git tree, never repository execution.
mkdir -m 755 "$scratch/migrations"
python3 - "$repo" "$requested" "$scratch/migrations" <<'PY_SQL'
import pathlib,re,subprocess,sys
repo,revision,destination = sys.argv[1:]
path="src/main/resources/db/migration"
def git(*args): return subprocess.check_output(["git","-C",repo,*args])
count=0
for raw in git("ls-tree","-rz",revision,"--",path).split(b"\0"):
    if not raw: continue
    info,name=raw.split(b"\t",1)
    mode,kind,oid=info.split()
    prefix=(path+"/").encode()
    leaf=name[len(prefix):]
    if not name.startswith(prefix) or mode != b"100644" or kind != b"blob" or not re.fullmatch(rb"[VB][1-9][0-9]*__[A-Za-z0-9_]+\.sql",leaf):
        sys.exit("Unexpected migration tree entry.")
    target=pathlib.Path(destination,leaf.decode("ascii"))
    target.write_bytes(git("cat-file","blob",oid.decode("ascii")))
    target.chmod(0o444)
    count+=1
if count == 0: sys.exit("Missing migration SQL.")
PY_SQL
chmod 555 "$scratch/migrations"
# Preserve all pre-existing ownership, ACL, RLS, column/constraint and routine
# metadata, permitting new objects/columns. No application row data is queried.
snapshot() {
    admin_sql "$(cat <<'SQL'
WITH relations AS (
    SELECT c.* FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
    WHERE n.nspname='public' AND c.relkind IN ('r','p','v','m','S','f')
), entries AS (
    SELECT jsonb_build_array('relation',relname)::text k,
           jsonb_build_array(relkind,relowner,relrowsecurity,relforcerowsecurity,
             COALESCE((SELECT jsonb_agg(x::text ORDER BY x::text) FROM unnest(relacl) x),'[]'::jsonb)) v
    FROM relations
    UNION ALL
    SELECT jsonb_build_array('column',r.relname,a.attname)::text,
           jsonb_build_array(a.attnum,format_type(a.atttypid,a.atttypmod),a.attnotnull,a.attidentity,a.attgenerated,
             pg_get_expr(d.adbin,d.adrelid),COALESCE((SELECT jsonb_agg(x::text ORDER BY x::text) FROM unnest(a.attacl) x),'[]'::jsonb))
    FROM relations r JOIN pg_attribute a ON a.attrelid=r.oid LEFT JOIN pg_attrdef d ON d.adrelid=r.oid AND d.adnum=a.attnum
    WHERE a.attnum>0 AND NOT a.attisdropped
    UNION ALL
    SELECT jsonb_build_array('constraint',r.relname,c.conname)::text,
           jsonb_build_array(pg_get_constraintdef(c.oid),c.convalidated)
    FROM relations r JOIN pg_constraint c ON c.conrelid=r.oid
    UNION ALL
    SELECT jsonb_build_array('policy',r.relname,p.polname)::text,
           jsonb_build_array(p.polcmd,p.polpermissive,p.polroles,pg_get_expr(p.polqual,p.polrelid),pg_get_expr(p.polwithcheck,p.polrelid))
    FROM relations r JOIN pg_policy p ON p.polrelid=r.oid
    UNION ALL
    SELECT jsonb_build_array('routine',p.proname,pg_get_function_identity_arguments(p.oid))::text,
           jsonb_build_array(p.proowner,p.prosecdef,p.proconfig,md5(p.prosrc),
             COALESCE((SELECT jsonb_agg(x::text ORDER BY x::text) FROM unnest(p.proacl) x),'[]'::jsonb))
    FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace WHERE n.nspname='public'
    UNION ALL
    SELECT jsonb_build_array('schema',nspname)::text,
           jsonb_build_array(nspowner,COALESCE((SELECT jsonb_agg(x::text ORDER BY x::text) FROM unnest(nspacl) x),'[]'::jsonb))
    FROM pg_namespace WHERE nspname='public'
)
SELECT COALESCE(jsonb_object_agg(k,v),'{}'::jsonb) FROM entries;
SQL
)"
}
snapshot > "$scratch/metadata.before"
python3 - "$scratch/metadata.before" <<'PY'
import json,sys
data=json.load(open(sys.argv[1],encoding="utf-8"))
assert isinstance(data,dict) and data
PY
backup_id="compatible-$(date -u +%Y%m%dT%H%M%SZ)-${requested:0:12}"
backup="$backup_root/$backup_id"
key="$key_root/$backup_id.key"
mkdir -m 700 "$backup"
backup_created=1
(umask 077; set -o noclobber; openssl rand -hex 32 > "$key")
enc=(gpg --batch --yes --pinentry-mode loopback --passphrase-file "$key" --symmetric --cipher-algo AES256)
dec=(gpg --batch --pinentry-mode loopback --passphrase-file "$key" --decrypt)
docker exec "$db_id" pg_dump -U tring_admin -d tring -Fc --lock-wait-timeout=5s 2>/dev/null | "${enc[@]}" -o "$backup/tring.dump.gpg" 2>/dev/null
docker exec "$db_id" pg_dumpall -U tring_admin --roles-only 2>/dev/null | "${enc[@]}" -o "$backup/roles.sql.gpg" 2>/dev/null
tar -cf - compose.yaml app.env pg-admin.env DEPLOYED_SHA ACTIVE_RELEASE | "${enc[@]}" -o "$backup/config.tar.gpg" 2>/dev/null
"${dec[@]}" "$backup/tring.dump.gpg" 2>/dev/null | docker exec -i "$db_id" pg_restore -l >/dev/null 2>&1
"${dec[@]}" "$backup/roles.sql.gpg" >/dev/null 2>&1
"${dec[@]}" "$backup/config.tar.gpg" 2>/dev/null | tar -tf - >/dev/null
(cd "$backup"; sha256sum tring.dump.gpg roles.sql.gpg config.tar.gpg > SHA256SUMS; sha256sum -c --status SHA256SUMS)
backup_verified=1
printf 'Fresh encrypted compatible migration backup verified.\n'
release_unchanged && db_target_ok && schema_ok "$from" && roles_ok && image_ok && plan_ok && keys_ok ||
    die 'Release, migration review, or environment changed during backup.'
snapshot > "$scratch/metadata.preflight"
cmp -s "$scratch/metadata.before" "$scratch/metadata.preflight" || die 'Database metadata changed during backup.'
( set -o noclobber; printf '%s %s %s\n' "$active" "$current" "$requested" > .app-deploy-pending )
# Never pass migration credentials to the candidate image or mount its code.
docker run --rm --pull never --network tring-pg_dbnet --read-only --tmpfs /tmp:rw,noexec,nosuid,nodev,size=64m \
    --cap-drop ALL --security-opt no-new-privileges --user 10001:10001 \
    --mount "type=bind,source=$scratch/migrations,target=/reviewed-migrations,readonly" \
    --env-file "$migration_env" -e TRING_DB_URL=jdbc:postgresql://db:5432/tring \
    "$migrator" --migrate-reviewed-sql /reviewed-migrations "$from" "$to" >/dev/null 2>&1 ||
    die 'Pinned SQL migration failed; retain pending marker and inspect history.'
db_target_ok && schema_ok "$to" && roles_ok || die 'Post-migration database metadata did not verify.'
snapshot > "$scratch/metadata.after"
python3 - "$scratch/metadata.before" "$scratch/metadata.after" <<'PY_COMPARE'
import json,sys
a,b=(json.load(open(p,encoding="utf-8")) for p in sys.argv[1:])
if not isinstance(a,dict) or not a or not isinstance(b,dict) or any(k not in b or b[k]!=v for k,v in a.items()):
    sys.exit("Existing database metadata changed; retain pending marker.")
PY_COMPARE
printf 'Compatible migration V%s -> V%s verified; pending marker retained for Blue-Green switch.\n' "$from" "$to"