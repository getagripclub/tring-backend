#!/usr/bin/env bash
set -euo pipefail
request=${SSH_ORIGINAL_COMMAND:-}
if [[ "$request" == status || "$request" =~ ^deploy\ [0-9a-f]{40}$ ]]; then
    printf '%s\n' "$request" | /usr/bin/sudo -n -u ubuntu /usr/local/libexec/tring-deploy-runner
else
    printf '%s\n' 'Only the Tring deployment command is permitted.' >&2
    exit 126
fi
