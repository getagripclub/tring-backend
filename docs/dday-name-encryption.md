# D-Day title storage encryption

This release is based on main. It is server-side field encryption, not E2EE.
The HTTP contract stays plaintext JSON over HTTPS. User IDs, dates, timestamps,
and OAuth/account profile fields are unchanged. The server can decrypt D-Day names.

## Storage and API contract

- V8 widens `dday.name` to TEXT and adds an explicit format: 0 = legacy plaintext,
  1 = Tink AES-256-GCM ciphertext in Base64. Every create/update explicitly writes
  format 1. Each encryption is randomized and authenticated with the owner UUID,
  record UUID, purpose, and format version as AAD. A corrupt or wrong-key ciphertext
  fails closed; a decryption failure is never treated as legacy plaintext.
- Ownership is checked in the data lookup. Only the service decrypts an owned row;
  the repository reads/writes stored strings and the response DTO preserves the
  existing external shape. Create/update may return the validated input directly.
- Date/createdAt/updatedAt sorts still use indexed SQL pagination. A NAME sort
  decrypts at most 10,000 owned records and sorts before slicing, with Unicode
  code-point order for names and UUID ascending as the tie-breaker. This avoids
  leaking plaintext sort keys to PostgreSQL. For larger owned sets it returns 422
  and the caller can use date sorting. The database locale is no longer used for
  name ordering. The current mobile bridge uses only normal page/size requests.
- The legacy format is temporary. The explicitly enabled worker locks and verifies
  up to 100 rows every five seconds, replaces only the name and format, and commits
  each batch atomically. It is restartable, and SKIP LOCKED allows concurrent writers
  to finish. IDs, dates and timestamps are unchanged. Do not enable it before the
  ciphertext-capable application is deployed. Turn it off after checking
  SELECT COUNT(*) FROM dday WHERE name_format=0; a later reviewed migration should
  enforce format 1 after legacy writers are gone.

## Provisioning and rotation

Set `TRING_DDAY_KEYRING` as a separate, private runtime secret (never Git or DB).
Generate 32 independent random bytes per key, e.g. `openssl rand -hex 32`, and
use `positive-key-id:64-hex-digits` as the value. For multiple keys, comma separate
the entries with the active key FIRST. No default key or automatic initialization
exists, and missing, duplicate, malformed IDs/keys fail startup. The test fixture
is only for disposable databases; never use it in production.

Store the secret in the host's protected app.env or secret provider with minimum
permissions and back it up separately from database snapshots. The application
process and administrators with runtime/deployment access can still decrypt.

To rotate without losing data:

1. Generate a unique new key ID and independent key. Add it after the current
   primary, preserving all old keys; restart/distribute to **every** reader.
2. After verifying every instance can read with the expanded set, move the new
   ID to the first position and restart writers. The primary now encrypts; the
   previous primary and all retained keys can decrypt.
3. Retain old keys until every dependent row and restorable backup has been
   retired or securely re-encrypted. This version supports key rotation and old
   key reads; scheduling automatic rotation and rewriting already-encrypted rows
   are not implemented. Do not silently drop keys or change the meaning of an ID.

## Production release gates

- V8 and Gradle changes are intentionally rejected by the existing app-only
  deploy script. Use a separate reviewed migration release; do not weaken the guard.
- Drain all old writers/readers before first encrypted write. After activation
  a pre-encryption binary cannot interpret the rows; rollback requires an image
  that supports both formats and the retained keyring. Rehearse this on a disposable
  restore first. Do not restore an older dump over new user writes.
- Back up before migration, retain the encryption keyring independently, verify
  isolated restore and HTTP create/read/update/delete, including the legacy row
  count. Historical H2/PostgreSQL backups and WAL may still contain plaintext.
- Ensure log/APM/proxy configuration does not record request or response bodies,
  SQL bind values or exception details. DTO string conversion is redacted but
  HTTPS terminators and application memory still handle plaintext. No claim is made
  that runtime administrators or intentional logging are prevented from reading it.

## Future RLS rollout

Before enabling row-level security, review the separate [RLS encryption migration,
backup and restore plan](rls-encryption-backup-plan.md). The existing backfill must
not use a privileged HTTP runtime connection or assume an empty application-role
query proves migration completion. Full backup/restore and key retention must be
rehearsed under the separated role design.
