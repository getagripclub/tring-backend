#!/usr/bin/env bash
# CI-only classification; no host access or deployment credentials.
# The live Blue-Green guard still checks cumulative deployed -> requested diff.
set -euo pipefail
blocked() { printf 'Production deployment classification blocked: %s\n' "$*" >&2; exit 1; }
[[ $# == 3 ]] || blocked 'expected ref, before SHA and target SHA'
ref=$1 before=$2 target=$3
[[ "$ref" == refs/heads/main ]] || blocked 'not main'
[[ "$before" =~ ^[0-9a-f]{40}$ && "$target" =~ ^[0-9a-f]{40}$ &&
   "$before" != 0000000000000000000000000000000000000000 && "$before" != "$target" ]] ||
    blocked 'missing or invalid before/target SHA'
[[ "$(git rev-parse HEAD)" == "$target" ]] || blocked 'checked-out commit is not target'
git cat-file -e "$before^{commit}" 2>/dev/null && git cat-file -e "$target^{commit}" 2>/dev/null ||
    blocked 'before or target commit not available'
git merge-base --is-ancestor "$before" "$target" || blocked 'before is not ancestor of target'
# Keep these paths in sync with the automatic deployment guard. Any protected
# change (even mixed with ordinary code) needs the separate operator procedure.
if git diff --quiet --no-ext-diff --no-textconv --no-renames "$before" "$target" -- \
    src/main/resources src/main/kotlin/club/getagrip/dday/time src/main/kotlin/club/getagrip/tring/time src/main/kotlin/club/getagrip/tring/database \
    compose.yml compose.pg-cron.yml Dockerfile.postgres-cron scripts/provision-db-roles.sql scripts/provision-db-roles.sh scripts/provision-refresh-token-cron.sql; then
    printf 'automatic\n'
else
    status=$?
    [[ "$status" == 1 ]] || blocked 'git diff failed'
    printf 'operator-required\n'
fi
