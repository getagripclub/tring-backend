# Refresh Token retention

Authentication and storage maintenance are separate. Tring stores only a random Refresh Token's hash. The lookup compares hash and expiry in the same SQL statement. A missing, expired or revoked token returns HTTP 401 (INVALID_REFRESH_TOKEN). The atomic UPDATE checks hash, expiry and revocation together, consumes the valid token and returns its session. Only a successful claim issues a new Access Token and rotates the Refresh Token. The owner lock still preserves rotation/logout concurrency.

## Retention rule

Delete individual expired records, including an expired, previously rotated token in a family that still has a valid successor. Before expiry, a reused revoked token still invalidates its family. After expiry, repeating that token is simply rejected with 401 and does not revoke a live successor. This deliberately bounds replay detection to the presented token's lifetime. Access and Refresh Token validation never rely on cleanup having run.

V10 creates an expiry index and a bounded database function. It deletes up to 5,000 expired rows in one statement, skips rows locked by in-flight transactions, and leaves unexpired tokens untouched. Default cleanup is daily at 03:20 KST; monitor backlog if it approaches the batch limit or locked rows accumulate.

## Infrastructure and rollout

Normal app startup and Flyway do not require pg_cron. Installing the extension requires a compatible PostgreSQL 17 binary and a database restart to preload it. Do not add CREATE EXTENSION to the application migration or give the app administrator credentials.

- Local: configure disposable .env passwords as documented, then use `docker compose -f compose.yml -f compose.pg-cron.yml up --build`. The overlay builds pg_cron v1.6.8 against the same PostgreSQL image and registers the job after migrations.
- Production: take and verify a database backup and encryption-key recovery plan; rehearse on a separate volume. Review the existing image, volume, major version, and all shared_preload_libraries before an approved DB restart. Preserve the existing volume and settings; preload pg_cron with cron.database_name=tring, cron.use_background_workers=on, cron.timezone=Asia/Seoul. Apply V10 before scheduling; do not change the DB container in an app-only deploy.
- Run scripts/provision-refresh-token-cron.sql as the administrator against the dedicated tring database. The job runs under a separate restricted LOGIN role with no password (background workers), with permission to execute only the constrained cleanup function rather than direct access to user or token tables. The migration owner owns that function; PUBLIC execution is revoked.
- Verify cron.job (name, owner, schedule), cron.job_run_details and a cleanup result using synthetic tokens before production. Keep job history for seven days; never log token hashes or personal identifiers.
- To pause, disable the named job using cron.alter_job or cron.unschedule as its owner. Leave the applied migration intact. The app remains operational if cron is unavailable, but stale rows accumulate until cleanup is restored.

Sources: https://github.com/citusdata/pg_cron/tree/v1.6.8 and https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14.2 .

Repeat the isolated extension, role and actual scheduler test with ash scripts/test-refresh-token-cron.sh.
