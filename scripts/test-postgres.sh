#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
export TRING_TEST_DB_USER=tring
export TRING_TEST_DB_PASSWORD="$(openssl rand -hex 32)"
container="$(docker run --detach --rm --publish 127.0.0.1::5432 \
    --tmpfs /var/lib/postgresql/data \
    -e POSTGRES_DB=tring_test -e POSTGRES_USER=tring \
    -e "POSTGRES_PASSWORD=$TRING_TEST_DB_PASSWORD" postgres:17-alpine)"
trap 'docker stop "$container" >/dev/null 2>&1 || true' EXIT
ready=false
for _ in $(seq 1 60); do
    if docker exec "$container" pg_isready -q -h 127.0.0.1 -U tring -d tring_test; then
        ready=true
        break
    fi
    sleep 1
done
if [[ "$ready" != true ]]; then
    docker logs "$container" >&2
    exit 1
fi
address="$(docker port "$container" 5432/tcp)"
export TRING_TEST_DB_URL="jdbc:postgresql://$address/tring_test"
if [[ $# == 0 ]]; then
    set -- build
fi
./gradlew --no-daemon "$@"
