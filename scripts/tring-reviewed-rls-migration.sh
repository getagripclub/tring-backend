#!/usr/bin/env bash
# Installed root-owned next to the Blue-Green runner. Invoked only under its existing flock.
# This script is NOT exposed through the deployment SSH gate.
set -Eeuo pipefail
umask 077
die() { printf 'Reviewed RLS migration stopped: %s\n' "$*" >&2; exit 1; }
[[ $# == 7 && $(id -u) == 0 ]] || exit 2
active=$1 current=$2 requested=$3 standby=$4 db_id=$5 image_id=$6 repo=$7
[[ "$active" == blue || "$active" == green ]] || exit 2
[[ "$current" =~ ^[0-9a-f]{40}$ && "$requested" =~ ^[0-9a-f]{40}$ && "$standby" =~ ^[0-9a-f]{40}$ &&
   "$db_id" =~ ^[0-9a-f]{12,64}$ && "$image_id" =~ ^sha256:[0-9a-f]{64}$ ]] || exit 2
image="tring-app:$requested"
approval_dir=/etc/tring-deploy-approved
approval="$approval_dir/$requested.json"
used="$approval_dir/$requested.used.json"
[[ -f "$approval" && ! -L "$approval" && ! -e "$used" && ! -L "$used" ]] ||
    die 'Reviewed authorization missing or consumed.'
# Require the same inherited lock descriptor and validate the root-reviewed plan again;
# neither the normal CI runner nor an arbitrary path can authorize this operation.
[[ "$(readlink /proc/$$/fd/9)" == "$(realpath .app-deploy.lock)" ]] && flock -n 9 ||
    die 'Missing inherited deployment lock.'
python3 /usr/local/libexec/tring-validate-reviewed-rls-plan "$approval_dir" "$current" "$requested" "$standby" "$repo" ||
    die 'Exact reviewed RLS authorization refused.'
# Require the exact locked release and verified candidate image again before mutating DB.
[[ "$(cat ACTIVE_RELEASE)" == "$active $current" && "$(cat DEPLOYED_SHA)" == "$current" &&
   ! -e .app-deploy-pending ]] || die 'Release marker changed.'
[[ "$(docker image inspect --format '{{.Id}}' "$image")" == "$image_id" &&
   "$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image_id")" == "$requested" ]] ||
    die 'Candidate image ID/revision changed.'
# Check only boolean presence of the active application's keyring and backfill flag.
# Never print, copy to the migration process, or parse actual key bytes.
active_service=app
[[ "$active" == green ]] && active_service=app-green
active_id=$(docker compose -p tring-pg --project-directory "$PWD" -f compose.yaml ps -q "$active_service")
[[ "$active_id" =~ ^[0-9a-f]{12,64}$ ]] || die 'Active application container missing.'
docker exec "$active_id" sh -c 'test -n "$TRING_DDAY_KEYRING" && test "${TRING_DDAY_BACKFILL_ENABLED:-false}" = false' ||
    die 'Active keyring presence or disabled backfill could not be verified.'
[[ -f "${TRING_DEPLOY_MIGRATION_ENV:?Missing migration config}" && ! -L "$TRING_DEPLOY_MIGRATION_ENV" ]] ||
    die 'Migration configuration missing.'
[[ -d "${TRING_DEPLOY_BACKUP_DIR:?Missing backup directory}" &&
   -d "${TRING_DEPLOY_BACKUP_KEY_DIR:?Missing separate key directory}" ]] || die 'Backup directories missing.'
[[ "$(realpath "$TRING_DEPLOY_BACKUP_DIR")" != "$(realpath "$TRING_DEPLOY_BACKUP_KEY_DIR")" ]] ||
    die 'Backup and key directories must differ.'
release_owner=$(stat -c %u ACTIVE_RELEASE)
for dir in "$TRING_DEPLOY_BACKUP_DIR" "$TRING_DEPLOY_BACKUP_KEY_DIR"; do
    [[ ! -L "$dir" && "$(stat -c %a "$dir")" == 700 &&
       ( "$(stat -c %u "$dir")" == 0 || "$(stat -c %u "$dir")" == "$release_owner" ) ]] ||
        die 'Backup directory owner/mode changed.'
done
[[ "$(stat -c %a "$TRING_DEPLOY_MIGRATION_ENV")" == 600 &&
   ( "$(stat -c %u "$TRING_DEPLOY_MIGRATION_ENV")" == 0 ||
     "$(stat -c %u "$TRING_DEPLOY_MIGRATION_ENV")" == "$release_owner" ) ]] || die 'Migration environment owner/mode changed.'
# The separate preflight must restore the approved archive and compare aggregates. Verify
# that its exact encrypted artifact remains present before making a fresh safety backup.
read -r preflight_id preflight_hash aggregate_hash < <(python3 - "$approval" <<'PY_RESTORE'
import json,sys
e=json.load(open(sys.argv[1],encoding="utf-8"))["restore_evidence"]
print(e["backup_id"],e["archive_sha256"],e["aggregate_sha256"])
PY_RESTORE
)
preflight="$TRING_DEPLOY_BACKUP_DIR/$preflight_id"
[[ -d "$preflight" && ! -L "$preflight" && -f "$preflight/tring.dump.gpg" && ! -L "$preflight/tring.dump.gpg" &&
   -f "$preflight/aggregate.sha256" && ! -L "$preflight/aggregate.sha256" ]] || die 'Preflight restore artifacts missing.'
[[ "$(sha256sum "$preflight/tring.dump.gpg" | awk '{print $1}')" == "$preflight_hash" &&
   "$(cat "$preflight/aggregate.sha256")" == "$aggregate_hash" ]] || die 'Preflight archive or aggregate digest modified.'
admin_sql() { docker exec "$db_id" psql -X -q -v ON_ERROR_STOP=1 -U tring_admin -d tring -Atc "$1"; }
# Do not trust the env file's database URL. Prove exactly one container in the
# deployment network owns the db alias, and pin the candidate migration URL to it.
db_alias_count=0
network_ids=$(docker network inspect --format '{{range $id, $container := .Containers}}{{$id}}{{" "}}{{end}}' tring-pg_dbnet)
for network_id in $network_ids; do
    [[ "$network_id" =~ ^[0-9a-f]{64}$ ]] || die 'Unexpected database network metadata.'
    aliases=$(docker inspect --format '{{json (index .NetworkSettings.Networks "tring-pg_dbnet").Aliases}}' "$network_id")
    if python3 -c 'import json,sys; sys.exit(0 if "db" in (json.loads(sys.argv[1]) or []) else 1)' "$aliases"; then
        [[ "$network_id" == "$db_id" ]] || die 'Database alias points to an unexpected container.'
        ((db_alias_count+=1))
    fi
done
[[ "$db_alias_count" == 1 && "$(admin_sql 'SELECT current_database()')" == tring ]] || die 'Database target not verified.'
[[ "$(admin_sql "SELECT version FROM public.flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")" == 12 ]] ||
    die 'Expected V12 before approved RLS migration.'
[[ "$(admin_sql "SELECT NOT relrowsecurity AND relowner='tring_migration'::regrole AND NOT EXISTS (SELECT FROM pg_policies WHERE schemaname='public' AND tablename='dday') FROM pg_class WHERE oid='public.dday'::regclass")" == t ]] ||
    die 'Unexpected pre-migration D-Day policy/owner.'
[[ "$(admin_sql "SELECT count(*) FROM public.dday WHERE name_format<>1")" == 0 ]] || die 'Legacy names remain.'
[[ "$(admin_sql "SELECT count(*) FROM pg_roles WHERE rolname IN ('tring_app','tring_migration') AND NOT (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication OR rolinherit) AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member=pg_roles.oid) AND NOT EXISTS (SELECT FROM pg_database WHERE datname=current_database() AND datdba=pg_roles.oid)")" == 2 ]] ||
    die 'Database roles changed.'
[[ "$(admin_sql "SELECT NOT has_table_privilege('tring_app','public.app_user','DELETE') AND to_regprocedure('public.delete_current_account()') IS NULL AND (SELECT NOT relrowsecurity FROM pg_class WHERE oid='public.app_user'::regclass) AND NOT EXISTS (SELECT FROM pg_policies WHERE schemaname='public' AND tablename='app_user')")" == t ]] ||
    die 'Unexpected pre-migration account withdrawal privileges/policies.'
[[ "$(admin_sql "SELECT (SELECT relowner='tring_migration'::regrole FROM pg_class WHERE oid='public.app_user'::regclass) AND NOT has_schema_privilege('tring_app','public','CREATE') AND NOT has_database_privilege('tring_app',current_database(),'CREATE,TEMP') AND NOT EXISTS (SELECT FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','p') AND (c.relowner='tring_app'::regrole OR has_table_privilege('tring_app',c.oid,'TRUNCATE,TRIGGER,REFERENCES')))")" == t ]] ||
    die 'Database ownership or schema-management privileges changed.'
# An unspecified value is false in the reviewed application. Reject any explicit non-false value.
backfill_count=$(grep -Eic '^[[:space:]]*TRING_DDAY_BACKFILL_ENABLED[[:space:]]*=' app.env || true)
if ((backfill_count > 1)) || { ((backfill_count == 1)) &&
   ! grep -Eq '^[[:space:]]*TRING_DDAY_BACKFILL_ENABLED[[:space:]]*=[[:space:]]*false[[:space:]]*$' app.env; }; then
    die 'Disable D-Day backfill before RLS.'
fi
backup_id="reviewed-rls-$(date -u +%Y%m%dT%H%M%SZ)-${requested:0:12}"
backup="$TRING_DEPLOY_BACKUP_DIR/$backup_id"
key="$TRING_DEPLOY_BACKUP_KEY_DIR/$backup_id.key"
backup_verified=0
backup_created=0
mark_incomplete() {
    local result=$?
    if ((result != 0 && backup_created && !backup_verified)); then
        printf 'Backup failed before migration; retain partial artifacts for review.\n' > "$backup/INCOMPLETE"
    fi
}
trap mark_incomplete EXIT
mkdir -m 700 "$backup"
backup_created=1
(umask 077; set -o noclobber; openssl rand -hex 32 > "$key")
enc=(gpg --batch --yes --pinentry-mode loopback --passphrase-file "$key" --symmetric --cipher-algo AES256)
dec=(gpg --batch --pinentry-mode loopback --passphrase-file "$key" --decrypt)
docker exec "$db_id" pg_dump -U tring_admin -d tring -Fc --lock-wait-timeout=5s | "${enc[@]}" -o "$backup/tring.dump.gpg"
docker exec "$db_id" pg_dumpall -U tring_admin --roles-only | "${enc[@]}" -o "$backup/roles.sql.gpg"
tar -cf - compose.yaml app.env pg-admin.env DEPLOYED_SHA ACTIVE_RELEASE | "${enc[@]}" -o "$backup/config.tar.gpg"
"${dec[@]}" "$backup/tring.dump.gpg" | docker exec -i "$db_id" pg_restore -l >/dev/null
"${dec[@]}" "$backup/roles.sql.gpg" >/dev/null
"${dec[@]}" "$backup/config.tar.gpg" | tar -tf - >/dev/null
(cd "$backup"; sha256sum *.gpg > SHA256SUMS; sha256sum -c --status SHA256SUMS)
backup_verified=1
printf 'Fresh encrypted migration backup verified.\n'
# Recheck database and marker before consuming; the parent retains its flock.
[[ "$(cat ACTIVE_RELEASE)" == "$active $current" && "$(cat DEPLOYED_SHA)" == "$current" &&
   ! -e .app-deploy-pending && "$(admin_sql "SELECT version FROM public.flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")" == 12 ]] ||
    die 'Release or database changed after backup.'
# Write pending marker and consume root-owned manifest before any DB mutation.
printf '%s %s %s\n' "$active" "$current" "$requested" > .app-deploy-pending
mv -T -- "$approval" "$used"
docker run --rm --network tring-pg_dbnet --env-file "$TRING_DEPLOY_MIGRATION_ENV" -e TRING_DB_URL=jdbc:postgresql://db:5432/tring "$image_id" --migrate-db
[[ "$(admin_sql "SELECT version FROM public.flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")" == 14 ]] ||
    die 'Reviewed migration version not verified.'
[[ "$(admin_sql "SELECT relrowsecurity AND NOT relforcerowsecurity AND relowner='tring_migration'::regrole AND (SELECT count(*) FROM pg_policies WHERE schemaname='public' AND tablename='dday')=1 AND EXISTS (SELECT FROM pg_policies WHERE schemaname='public' AND tablename='dday' AND policyname='dday_owner' AND roles=ARRAY['tring_app']::name[] AND cmd='ALL' AND qual=with_check AND qual=\$policy\$(user_id = (NULLIF(current_setting('app.user_id'::text, true), ''::text))::uuid)\$policy\$) FROM pg_class WHERE oid='public.dday'::regclass")" == t ]] ||
    die 'Reviewed D-Day policy metadata did not verify.'
[[ "$(admin_sql "SELECT relrowsecurity AND NOT relforcerowsecurity AND relowner='tring_migration'::regrole AND (SELECT count(*) FROM pg_policies WHERE schemaname='public' AND tablename='app_user')=4 FROM pg_class WHERE oid='public.app_user'::regclass")" == t ]] ||
    die 'Reviewed account RLS metadata did not verify.'
[[ "$(admin_sql "SELECT (SELECT count(*) FROM pg_policies WHERE schemaname='public' AND tablename='app_user' AND roles=ARRAY['tring_app']::name[] AND permissive='PERMISSIVE' AND ((policyname='app_user_auth_select' AND cmd='SELECT' AND qual='true' AND with_check IS NULL) OR (policyname='app_user_auth_insert' AND cmd='INSERT' AND qual IS NULL AND with_check='true') OR (policyname='app_user_auth_update' AND cmd='UPDATE' AND qual='true' AND with_check='true') OR (policyname='app_user_owner_delete' AND cmd='DELETE' AND qual=\$policy\$(id = (NULLIF(current_setting('app.user_id'::text, true), ''::text))::uuid)\$policy\$ AND with_check IS NULL)))=4")" == t ]] ||
    die 'Reviewed account command policies did not verify.'
[[ "$(admin_sql "SELECT has_table_privilege('tring_app','public.app_user','DELETE') AND NOT has_table_privilege('tring_app','public.app_user','UPDATE,TRUNCATE') AND has_column_privilege('tring_app','public.app_user','email','UPDATE') AND has_column_privilege('tring_app','public.app_user','nickname','UPDATE') AND NOT has_column_privilege('tring_app','public.app_user','id','UPDATE') AND NOT has_column_privilege('tring_app','public.app_user','created_at','UPDATE') AND to_regprocedure('public.delete_current_account()') IS NULL")" == t ]] ||
    die 'Reviewed account withdrawal privileges did not verify.'
printf 'Reviewed V13/V14 migration and role metadata verified.\n'
