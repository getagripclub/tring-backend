# Device, session and login history

A device identifies a client installation, not a credential. The account_device table models the many-to-many connection between devices and accounts; the session references the authenticated account-device pair. A session belongs to one login and survives token rotation. Each successful OAuth login records one history event in the same transaction; refresh and logout do not create extra events. The existing client API remains compatible when `device` is omitted, with a nullable legacy device association and no fabricated historical records.

To register a device, send the installation ID with the verified OAuth exchange:

```json
{"token":"provider-token","device":{"installationId":"11111111-1111-4111-8111-111111111111","platform":"WEB"}}
```

Supported platforms are `WEB`, `IOS`, and `ANDROID`. Kotlin DevicePlatform and the PostgreSQL device_platform enum define the same allowed names; the runtime role receives USAGE on the type, not type ownership. Generate a random UUID once per installation. Web clients persist it in the browser profile's localStorage; native clients persist it separately from auth tokens in secure storage. Reuse it on login and logout, and never use a device ID as proof of identity. Private browsing and cleared storage naturally create fresh installations. The server upserts only after verified login, with a uniqueness constraint on platform and installation ID for device and a composite primary key on user and device for account_device. Repeated logins update the existing connection rather than creating duplicates. Authentication, device registration, account linkage, new session, login history and refresh credential are atomic; logout revokes the session but leaves the account linkage. Never authorize access to another account solely by knowing an installation UUID. A WebView using native auth sends the native platform, not WEB.

A new account-device association at or above 10 registered devices triggers a sanitized administrator Discord alert after the login transaction commits. This is a warning threshold, not a login limit: the 10th and subsequent new installations can sign in. An existing association only updates its last login time; it never triggers another device alert. Counts are scoped to an account and serialized by its existing user-row lock. The existing per-category five-minute Discord cooldown and bounded queue prevent alert storms across accounts; alerts contain no user/device identifiers or credentials. Operators can inspect the account-device counts through their authorized database access if needed.

Push subscriptions are independent of authentication and installation identity. No notification route is implied by an installation UUID. A separate optional subscription per device is intended when the push provider and registration API are introduced; no Firebase integration is necessary for device registration itself.

## Retention

Successful login records are held for three calendar months as a conservative initial security/privacy policy, based on Korea's communications metadata retention rules for applicable telecommunications operators, not a blanket statutory requirement for all login records. Verify Tring's applicable operator classification and the exact required metadata separately before launch. Personal-data processing-system administrator audit records are separate from ordinary user login history. Do not store raw tokens, email, IP or user-agent in this login history by default.

V11 indexes login timestamps and adds a restricted cleanup function. The existing pg_cron provisioning script registers `tring-login-history-cleanup` daily at 03:25 KST after refresh-token cleanup, with up to 5,000 rows per run. It deletes records older than `statement_timestamp() - interval '3 months'` using Korea time. It also removes old sessions only when neither a refresh token nor a retained login log references the session. Active sessions and registered devices remain intact. Monitor deletion backlog and job failures; backups and separate legally required records need their own retention controls.

The runtime account can insert/read login events but cannot change or delete them. Only the restricted cron role or migration owner may run the cleanup function. Deploying pg_cron requires the PostgreSQL extension setup and reviewed restart documented in [refresh-token-cleanup.md](refresh-token-cleanup.md).

References: https://www.law.go.kr/법령/통신비밀보호법시행령/제41조 , https://www.law.go.kr/행정규칙/개인정보의안전성확보조치기준 , https://www.law.go.kr/법령/개인정보보호법/제21조 .
