#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version=v1.7.4
expected=936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88
jar="${TLC_JAR:-$HOME/.cache/tla/tla2tools-$version.jar}"
url="https://github.com/tlaplus/tlaplus/releases/download/$version/tla2tools.jar"
if [[ ! -f "$jar" ]]; then
    printf 'Download %s to %s or point TLC_JAR at it.\n' "$url" "$jar" >&2
    exit 2
fi
if command -v sha256sum >/dev/null; then
    actual=$(sha256sum "$jar")
else
    actual=$(shasum -a 256 "$jar")
fi
if [[ "${actual%% *}" != "$expected" ]]; then
    printf 'Unexpected SHA-256 for %s; use the pinned TLC release.\n' "$jar" >&2
    exit 2
fi
jar="$(cd "$(dirname "$jar")" && pwd)/$(basename "$jar")"

tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
for model in RefreshRotation ScheduleProjection; do
    cp "$root/tla/$model.tla" "$tmp/"
    matrix="$root/tla/$model.matrix"
    read -r _ _ properties < <(grep '^check INVARIANTS ' "$matrix")
    while IFS='|' read -r label constants; do
        printf '%s: %s\n' "$model" "$label"
        printf 'SPECIFICATION Spec\nCONSTANTS %s\nINVARIANTS %s\n' "$constants" "$properties" > "$model.cfg"
        "${JAVA:-java}" -cp "$jar" tlc2.TLC -workers 1 -config "$model.cfg" "$model.tla"
    done < <(grep '^run ' "$matrix")
done
