# Module availability and administrator status

The application reports two independent dimensions instead of equating configured credentials with operational success.

- Configuration: `UNCHECKED`, `DISABLED`, `MISSING`, `INVALID`, `VALID`. These are local checks; a valid provider configuration does not certify an accepted request by the provider.
- Runtime: `UNKNOWN` until a genuine operation or a side-effect-free local probe succeeds or fails, `UP` on success, `DOWN` on an observed system/provider failure. Invalid end-user OAuth tokens, invalid message input and invalid FCM device registrations are not provider outages. Google revocation is client-managed and Naver revocation is unsupported in this backend.

`GET /admin/system/status` is available only through the existing administrator-token security chain. Access it via the trusted internal administration route, not the public user-facing Cloudflare allowlist. The response includes a process-specific `instanceId`, fixed module names, required/optional flags, safe configuration/runtime reasons and configuration checked, last operation checked, last operation succeeded, and status changed times. No token, password, endpoint secret, provider response, account identifier or message is returned. Unobserved external operations remain `UNKNOWN` even if configuration is valid. Current state resets on process restart; durable alerts are stored in `admin_alert` using the existing append-only history and delivery status. This separates current state from history without a database migration.

## Health groups

| Endpoint | Meaning |
| --- | --- |
| `/actuator/health` | Existing deploy/compose health contract; required DB/readiness failures still block activation. |
| `/actuator/health/liveness` | Process liveness only. |
| `/actuator/health/readiness` | Application readiness and DB check, no mail/FCM/provider calls. |
| `/actuator/health/optional` | Aggregate optional availability: `DEGRADED` for missing/invalid configurations or observed outages, `UNKNOWN` for unobserved configured modules, `UP` otherwise. The custom status is not a root `DOWN` or `OUT_OF_SERVICE` and does not fail the deployment. |

Public health responses suppress component names and details. The DB health indicator uses one read-only `SELECT 1`; it records only a safe result. The same indicator runs at ApplicationReady before the startup summary, with its existing query timeout and bounded connection acquisition. Required JWT, encryption, and tag index configuration retains existing fail-closed startup validation and performs local-only synthetic cryptographic round trips. No application health probe sends an email or notification, unlinks a provider account, or modifies customer records.

## Status transitions and delivery

Each domain reports its own known configuration and observed operation results. Module transitions log safe enum reasons and reuse the asynchronous Discord administrator-alert history; repeated identical errors only update timestamps, not the alert queue. Recovery is recorded separately. At ApplicationReady, the instance logs each module on a separate safe local line before queuing the grouped notification, records startup history, and sends one grouped message with counts and module names: 🟡 configuration error, 🔴 observed runtime error, 🟢 confirmed operational, 🔵 valid configuration with no runtime observation, ⚪ disabled, and 🟣 configuration unchecked. Configuration errors and observed failures are listed first with safe enum reasons; client-managed or unsupported disabled modules are marked separately. Local per-module log lines retain the complete enum state and reason. No user data is included. Startup unavailable and mail-disabled history rows retain their original kinds and share the summary delivery result. Subsequent transitions retain independent alerts. SMTP-disabled warnings remain in local logs. Discord's own transition is recorded without attempting to notify the failing webhook recursively. The alert queue is bounded and sized for the finite module startup burst; saturation and persistence failures are logged without blocking the request path. A database outage may prevent persisting the failure event until the database recovers; the local warning and attempted Discord alert remain available.

OAuth provider state is a last observed result, not a continuous synthetic login. FCM OAuth authorization errors and provider HTTP 5xx/429 affect availability; an invalid/unregistered individual device does not. A healthy OAuth token refresh alone is not a successful FCM message submission. Email success means acceptance by SMTP, not confirmed recipient delivery. Local JWT/crypto checks are performed with synthetic data only.

## Blue-Green deployment and required failures

Each slot owns its in-memory snapshot. The administrator path on the active router serves that active process; a candidate cannot overwrite its current state. Candidate events append to history, not a shared current-state row. If required keys or DB validation prevent JVM startup entirely, the existing guarded deployment checks record the candidate failure in the deployment log/failed Actions job and preserve the old healthy slot: an application that cannot start cannot emit its own runtime alert. Do not route failed candidate probes to the active service or loosen the DB/key validation to report a health response. The production deployment guide covers the existing rollback and failed-candidate checks. No new migration or production secret is required.
