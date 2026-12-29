#!/usr/bin/env bash
set -euo pipefail
IFS= read -r request
# Root-owned static host configuration contains paths only, no secret values.
source /etc/tring-deploy.conf
cd "$TRING_DEPLOY_RELEASE_DIR"
export TRING_DEPLOY_MIGRATION_ENV TRING_DEPLOY_BACKUP_DIR TRING_DEPLOY_BACKUP_KEY_DIR TRING_DEPLOY_SQL_MIGRATOR_IMAGE TRING_DEPLOY_SQL_MIGRATOR_REVISION
release_script=/usr/local/libexec/tring-oci-release
if [[ -f ACTIVE_RELEASE ]]; then
    release_script=/usr/local/libexec/tring-oci-bluegreen
    export TRING_DEPLOY_ROUTER_DIR TRING_DEPLOY_PUBLIC_BASE
fi
if [[ "$request" == status ]]; then
    exec "$release_script" --check
elif [[ "$request" =~ ^deploy\ ([0-9a-f]{40})$ ]]; then
    exec "$release_script" --apply "${BASH_REMATCH[1]}"
else
    exit 126
fi
