#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

if (( $# != 0 )); then
    printf '%s\n' 'This rehearsal accepts no database or file arguments; it only uses generated fixtures.' >&2
    exit 2
fi
docker_host="${DOCKER_HOST:-}"
if [[ -n "${DOCKER_CONTEXT:-}" || -z "$docker_host" ]]; then
    docker_host="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
fi
if [[ "$docker_host" != unix://* ]]; then
    printf '%s\n' 'Use a Docker context with a local Unix socket for this rehearsal.' >&2
    exit 2
fi
password="$(openssl rand -hex 32)"
container="$(docker run --detach --rm --publish 127.0.0.1::5432 \
    --label club.getagrip.tring.purpose=synthetic-db-rehearsal \
    --tmpfs /var/lib/postgresql/data -e POSTGRES_DB=tring_rehearsal \
    -e POSTGRES_USER=tring -e "POSTGRES_PASSWORD=$password" postgres:17-alpine)"
trap 'docker stop "$container" >/dev/null 2>&1 || true' EXIT
for _ in $(seq 1 60); do
    if docker exec "$container" pg_isready -q -h 127.0.0.1 -U tring -d tring_rehearsal; then
        export TRING_REHEARSAL_CONTAINER="$container"
        export TRING_REHEARSAL_ADDRESS="$(docker port "$container" 5432/tcp)"
        export TRING_REHEARSAL_PASSWORD="$password"
        ./gradlew --no-daemon test --rerun --tests '*SyntheticDatabaseTransferTest'
        exit
    fi
    sleep 1
done
printf '%s\n' 'Disposable PostgreSQL did not become ready.' >&2
exit 1
