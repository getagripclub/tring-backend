# H2 → PostgreSQL: rehearsal and cutover checklist

This is an operator checklist, not authorization to migrate production. First verify the deployed database engine and latest applied Flyway version through an authorized, read-only check. If PostgreSQL is already live, skip the H2 transfer; rehearse PostgreSQL backup and restore instead.

## Rehearse with generated data

From the repo root, with JDK 25 and Docker:

```sh
./scripts/rehearse-database-transfer.sh
```

The command accepts no input paths or database URLs. It creates a disposable PostgreSQL 17 container with a loopback-only random port and an H2 file under the test's temporary directory. Gradle stores the test report in `build/reports/tests/test/`. This is an opt-in test, not a production importer and not required on each PR. Do not modify the script to point at production.

- Apply the existing Flyway migrations to H2 V5, seed synthetic data, advance to V6, then close the database and copy its file. Open that copy read-only and verify the same results.
- Apply and validate PostgreSQL Flyway V1–V8 in an empty database. Copy only application columns (never H2's Flyway history) in foreign-key order, in one transaction. Verify all five tables by normalized row equality, including user ownership, null values, token family/revocation, a UTC instant crossing the Seoul date boundary, a leap date, and two holidays on the same date.
- Encrypt a synthetic title using a separately retained fixture key. Make a custom-format `pg_dump` and restore into a **different, empty database** with `pg_restore --exit-on-error`. Validate Flyway history and the rows on that database too, including decryption of the restored encrypted title; check representative foreign keys, cascades, uniqueness, and the social provider check constraint.

This does **not** validate the real dataset, existing disk space or cutover duration, the deployed application's credentials, OAuth behavior, or a production restore. Do not treat a passing fixture as production approval.

## Prepare a real rehearsal before cutover

1. Identify the active H2 path, exact application version, H2 library version, Flyway state, and every writer (HTTP traffic, background/sync tasks, admin tools). Record the app version and routing configuration needed to restart the legacy deployment. Confirm where encrypted backups will be stored; keep dumps, secrets, PII and token data out of Git, CI, and logs.
2. Obtain a consistent H2 backup using a version-compatible backup mechanism, or stop all writers, cleanly close H2 and copy the database file to approved storage. **Never** copy a live `.mv.db` file with ordinary file copy. Keep a checksum and a protected original; open a separate copy with the matching H2 version. Do not migrate the original.
3. Rehearse with an approved isolated copy, fresh PostgreSQL, and the production target release. Validate the copy's Flyway state before transfer. If the source is at an older schema, upgrade only the copy through V6 using the matching historical app or migration tooling and verify it. Use approved transfer tooling with the explicit table and column mapping in the rehearsal; verify its behavior on the copy before approving a cutover. Do not point the fixture-only test at the real copy.
4. Compare exact per-table counts and verify keys, relationships, calendar dates, and UTC timestamps (including nullable values). Check synthetic OAuth, login, schedule, and D-Day read/write with a configuration that cannot contact production networks or external identity callbacks unless expressly permitted. Decide before cutover whether to carry compatible refresh-token state or deliberately revoke refresh sessions and require re-login; never reset revocation flags or export raw credentials. Verify the dump restores into a fresh PostgreSQL database; record timings and acceptable downtime.

## Cutover and rollback gates

1. After approval and a maintenance window, make the old deployment read-only or stop all writers; take and verify a final consistent backup. Start with an empty PostgreSQL target, apply Flyway, import from the protected source copy, and repeat the rehearsal checks. No traffic while copying. Keep the old deployment and source backup intact.
2. Start the release against PostgreSQL with client writes and scheduled jobs still blocked. Check health, read paths, and evidence from data comparison. Only after an operator signs off, switch traffic and re-enable writes/jobs. Make and verify a PostgreSQL backup after cutover.
3. **Before accepting PostgreSQL writes:** if verification fails, block target traffic, restart the legacy release against the unchanged H2 database (or verified copy), validate it, and restore routing. Never point the new PostgreSQL-only app at the old file. **After accepting PostgreSQL writes:** H2 is stale. Do not route back automatically. Freeze writers, secure both snapshots and logs, and choose forward recovery from PostgreSQL backup or an explicitly approved reconciliation plan. Record any recovery point and possible missed writes before restoring service.
