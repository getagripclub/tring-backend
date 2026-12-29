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
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# This workflow may classify the exact reviewed main commit, but can never
# supply the root-owned tooling installation anchor used by the host.
plan=$(python3 "$script_dir/validate-compatible-migrations.py" "$PWD" "$before" "$target") ||
    blocked 'compatible migration review failed'
if [[ "$plan" == operator-required ]]; then
    printf 'operator-required\n'
    exit 0
elif [[ "$plan" =~ ^migration-automatic\ [1-9][0-9]*\ [1-9][0-9]*$ ]]; then
    printf 'migration-automatic\n'
    exit 0
elif [[ "$plan" != automatic ]]; then
    blocked 'invalid compatibility classification'
fi
# Keep the existing policy-only no-op behavior after the tooling/protected
# checks. These exact verification files are not packaged into the application.
if git diff --quiet --no-ext-diff --no-textconv --no-renames "$before" "$target" -- . \
    ':(top,exclude,literal).github/pull_request_template.md' \
    ':(top,exclude,literal).github/workflows/pr-policy.yml' \
    ':(top,exclude,literal)docs/contributing.md' \
    ':(top,exclude,literal)scripts/github-workflow.mjs' \
    ':(top,exclude,literal)scripts/github-workflow.test.mjs'; then
    printf 'verification-only\n'
else
    status=$?
    [[ "$status" == 1 ]] || blocked 'git diff failed'
    printf 'automatic\n'
fi
