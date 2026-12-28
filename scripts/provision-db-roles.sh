#!/bin/sh
# The SQL file changes roles and ACLs, but never receives plaintext passwords.
set -eu
: "${PGPASSWORD:?Provide the existing administrator password}"
: "${TRING_DB_PASSWORD:?Provide the new application password}"
: "${TRING_MIGRATION_DB_PASSWORD:?Provide the migration password}"
for password in "$TRING_DB_PASSWORD" "$TRING_MIGRATION_DB_PASSWORD"; do
    case "$password" in *[!0-9a-fA-F]*) echo 'Generate a 64-digit hex password.' >&2; exit 1 ;; esac
    [ "${#password}" -eq 64 ] || { echo 'Generate a 64-digit hex password.' >&2; exit 1; }
done
[ "$TRING_DB_PASSWORD" != "$TRING_MIGRATION_DB_PASSWORD" ] &&
    [ "$TRING_DB_PASSWORD" != "$PGPASSWORD" ] &&
    [ "$TRING_MIGRATION_DB_PASSWORD" != "$PGPASSWORD" ] ||
    { echo 'Use three independent database passwords.' >&2; exit 1; }
root=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
psql -X -v ON_ERROR_STOP=1 -f "$root/provision-db-roles.sql"
# psql's password command encrypts the password client-side; cleartext is not sent in SQL.
# The dedicated connection sets password_encryption to SCRAM even on legacy databases.
printf '%s\n%s\n' "$TRING_DB_PASSWORD" "$TRING_DB_PASSWORD" |
    PGOPTIONS='-c password_encryption=scram-sha-256' psql -X -v ON_ERROR_STOP=1 -c '\password tring_app'
printf '%s\n%s\n' "$TRING_MIGRATION_DB_PASSWORD" "$TRING_MIGRATION_DB_PASSWORD" |
    PGOPTIONS='-c password_encryption=scram-sha-256' psql -X -v ON_ERROR_STOP=1 -c '\password tring_migration'
