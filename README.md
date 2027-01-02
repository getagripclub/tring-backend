# Tring

The application package is `club.getagrip.tring` and configuration uses `tring.*`. Existing documented environment variables remain unchanged; previous direct `dday.*` property overrides are accepted as fallback during the naming transition. The `/ddays` and `/schedules` API contracts, D-Day storage schema and cryptographic associated data remain unchanged. The historical V6 Java migration stays at its original package/path and checksum.

D-Day countdown service. This repository is the Kotlin backend. The application stores data in PostgreSQL 17.

## Versions

Spring Boot and Kotlin do not publish an LTS label. Versions below are the current stable lines with the longest open-source support window as of 25 November 2026.

| Component | Version | Why |
| --- | --- | --- |
| Java | 25 (LTS) | Current Java LTS. [Oracle's Java SE support roadmap](https://www.oracle.com/java/technologies/java-se-support-roadmap.html) (updated 20 October 2026) gives JDK 25 Premier Support until September 2030. JDK 21 Premier Support runs until September 2028, and JDK 17 Premier Support ended in September 2026. Spring Boot 4.2 runs on Java 17 through 27. |
| Spring Boot | 4.2.0 | Latest OSS generation. [api.spring.io](https://api.spring.io/projects/spring-boot/generations/4.2.x) lists 4.2.x OSS support through 31 December 2027 (commercial through 31 December 2028) and 4.2.0 as the latest patch. The [support policy](https://github.com/spring-projects/spring-boot/wiki/Supported-Versions) keeps a minor supported for at least 12 months and recommends the latest supported release. 4.0.x OSS support ends 31 December 2026, and 3.5.x OSS support already ended. |
| Kotlin | 2.4.21 | Latest stable release (8 October 2026). Spring Boot 4.2.0 manages this same version. The [2.4 release line](https://kotlinlang.org/docs/releases.html) is supported until 3 December 2027. Kotlin 2.5.0 is still a release candidate, planned for December 2026. |
| Gradle | 9.9.2 | Current supported Gradle 9 patch (19 November 2026). Spring Boot 4.2 supports Gradle 8.14+ and 9.x, and 9.9.2 runs on Java 25. |

`spring-boot-starter-web` is deprecated in Spring Boot 4.2 in favor of `spring-boot-starter-webmvc` (Spring MVC and Tomcat). This project uses `spring-boot-starter-webmvc`. Jackson's Kotlin module is `tools.jackson.module:jackson-module-kotlin` (Jackson 3, version managed by the Spring Boot BOM). Tests use `spring-boot-starter-test`, which brings JUnit Jupiter 6.1.3. That is the Jupiter line Spring Boot 4.2 manages; the context-load test uses `org.junit.jupiter.api`.

## Requirements

Docker with Compose to run the stack. Use JDK 25 for host-side development and tests.

## Run with PostgreSQL

```bash
cp .env.example .env
# Set the three independent DB passwords, JWT_SECRET, TRING_DDAY_KEYRING, and TRING_TAG_NAME_INDEX_KEY in .env.
docker compose up --build -d
curl -f http://localhost:8080/actuator/health
```

PostgreSQL starts first; a one-shot role provisioning job and a separate Flyway migration job must succeed before the app starts. The app uses only the restricted runtime role and validates the applied migration history. See [database role separation](docs/database-role-separation.md). PostgreSQL is not published to the host. Its named volume keeps data across `docker compose down`; do not use `down -v` for data you want to keep. The HTTP port is published to loopback; put a reverse proxy in front for remote access. This creates a new PostgreSQL database and does not import an existing H2 file. Back up and separately verify a data transfer before switching a live deployment. See the [synthetic transfer and rollback rehearsal](docs/database-cutover-rehearsal.md) and [D-Day title encryption rollout](docs/dday-name-encryption.md).

For host-side development, set `TRING_DB_URL`, `TRING_DB_USER`, `TRING_DB_PASSWORD`, `TRING_DDAY_KEYRING`, and `TRING_TAG_NAME_INDEX_KEY` for a reachable PostgreSQL server, then use `./gradlew bootRun` after provisioning and running the separate migration job (the packaged JAR supports `--migrate-db`).

## Migrations and tests

- New PostgreSQL databases start from `B8__baseline.sql` (the final V8 schema). Existing databases keep their V1–V8 history and ignore B8; never remove or edit historical migrations. Future baselines must be additive and verified against the historical upgrade path.
- Add schema changes in `src/main/resources/db/migration/V9__description.sql` (or the next unused version). Never edit an applied migration. V6 remains in Kotlin so its previously applied checksum does not change.
- Every PR runs the app tests against a temporary PostgreSQL instance. The migration test builds a fresh schema and upgrades a seeded schema at the PR base version. It checks that a fresh B8 baseline and a historical upgrade produce the same application schema, preserve existing migration history, and retain seeded rows. PRs have no production database credentials.
- The same required build starts the actual Docker Compose image on an isolated stack and verifies Flyway, /actuator/health, and /ping. Run `./scripts/smoke-compose.sh` to repeat locally.
- The required build also exercises the app deployment guardrails without connecting to production. See the [production deployment guide](docs/production-deploy.md).
- Run `./scripts/test-postgres.sh` with Docker and JDK 25. It creates and stops its own temporary PostgreSQL container. Alternatively, use `TRING_TEST_DB_URL`, `TRING_TEST_DB_USER`, and `TRING_TEST_DB_PASSWORD` with a disposable server; tests create separate schemas.

[이슈·PR 작성 및 병합 규칙](docs/contributing.md)

## Backend boundaries

Controllers handle HTTP and call a service directly for a single use case. A facade coordinates more than one service: `ScheduleFacade` combines the authenticated user's D-Days and special days. Only services call repositories. The architecture test checks dependencies between controllers, facades, services and repositories. DTOs and shared infrastructure are not layers in that test.

Run the app and architecture tests with `./scripts/test-postgres.sh check`. See [TLA+ model checks](tla/README.md) for refresh-token rotation.

## Korean public holidays

Holidays come from the KASI 특일 정보 API on data.go.kr. Sync calls three operations on `SpcdeInfoService`, with the same service key, timeouts, and retries:

| Operation | What it returns | `kind` |
| --- | --- | --- |
| `getRestDeInfo` | Public rest days (days off) | `rest` |
| `getHoliDeInfo` | National holidays, including days that are not days off (for example 제헌절) | `national` |
| `getAnniversaryInfo` | Anniversaries (for example 식목일) | `anniversary` |

Rows are upserted on `(locdate, date name)`. The same date and name from more than one operation is stored once. A rest-day row wins, and `isHoliday` is true when any operation says the day is off. `source` records the catalog (`rest`, `national`, or `anniversary`), and `date_kind` is the KASI `dateKind`. The schema is a Flyway migration, and access is Spring JDBC (`JdbcClient`) on PostgreSQL. There is no JPA and no Hibernate, so there is no `hibernate.jdbc.time_zone`. Instants are `TIMESTAMP WITH TIME ZONE` values written as UTC. See [Time](#time).

The data.go.kr service key is the `DATA_GO_KR_SERVICE_KEY` environment variable, bound to `tring.holidays.service-key`. Do not commit a key. The app starts without one: sync is skipped and a warning is logged, so CI and local runs work. Paste the key as issued, either the URL-encoded or the decoded form. It is normalized and encoded once (encoding it twice is API error 30).

```bash
export DATA_GO_KR_SERVICE_KEY='your-key'
export ADMIN_API_TOKEN='a-long-random-token'
./gradlew bootRun
```

- `GET /holidays?year=2026` returns `date`, `name`, and `isHoliday` for stored rest days (`getRestDeInfo`). `month` (1–12) is optional. National holidays that are not rest days, and anniversaries, are stored but are not included here.
- A daily job at 00:00 Asia/Seoul syncs the current year through two years ahead (for example 2026, 2027, and 2028). Past years are left as stored. Each operation is requested for the whole year first. An operation that returns no rows leaves that operation's stored rows unchanged. Rows are replaced only for operations that returned at least one row. If every operation returns no rows, the stored year is left unchanged.
- `POST /admin/holidays/sync` runs that same range immediately. `POST /admin/holidays/sync?year=2026` syncs one year. Send `Authorization: Bearer $ADMIN_API_TOKEN`. User access JWTs are not accepted here. If `ADMIN_API_TOKEN` is unset the endpoint is disabled and responds 404. A missing or wrong token responds 401. There is no public sync endpoint.

Each KASI call uses a 3 second connect timeout and a 5 second read timeout, and is tried up to 3 times with exponential backoff and jitter. A year that still fails is logged and skipped. Stored rows for that year stay as they are. An operation that returns rows upserts them and removes that operation's stored rows for the year that were not returned. An operation that returns no rows does not change its stored rows.

Each operation is called for the whole year first, without `solMonth`. If that call is rejected, sync requests January through December for that operation.

## API errors

Application errors use an HTTP status and a JSON object with `code`, `message`, and the legacy `error` field (an alias of `message`). Handle specific cases by `code`, not by matching prose. For example, concurrent first sign-ins for the same provider account return one success and one HTTP 409:

```json
{
  "code": "ACCOUNT_ALREADY_REGISTERED",
  "message": "동일 계정의 가입이 이미 완료되었습니다. 다시 로그인해 주세요.",
  "error": "동일 계정의 가입이 이미 완료되었습니다. 다시 로그인해 주세요."
}
```

The rejected transaction rolls back; the client can initiate a new sign-in. Every deliberate error is a concrete subclass of the abstract `ApiException` with its own HTTP status, stable code, and explicit public message; unexpected failures return HTTP 500 with `INTERNAL_SERVER_ERROR` and a generic message. Request validation and routing errors retain their HTTP status (and protocol headers). Authentication/authorization failures remain 401/403. Never pass a raw exception message, rejected value, stack trace, SQL detail, or provider response to an API error.

Clients must fall back to a local generic message if the response is missing, unrecognized, or invalid (including errors produced by the proxy or network); existing clients may continue reading `error`. Only safe, explicitly defined application messages should be displayed.

## Accounts

Clients sign in only with Google, Naver, Kakao, or Apple. There is no email and password signup or login. The client gets a token from the provider and exchanges it here. The first successful exchange for a `(provider, provider user id)` pair creates the user. A later exchange for that pair starts another session for the same user.

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `POST` | `/auth/oauth/{provider}` | Public | Exchange a provider token for a session |
| `POST` | `/auth/refresh` | Refresh token in the JSON body | Rotate the refresh token and issue a new access token |
| `POST` | `/auth/logout` | Refresh token in the JSON body | Delete that refresh token |
| `GET` | `/user` | `Authorization: Bearer` access JWT | Current user |
| `GET` | `/users/me` | `Authorization: Bearer` access JWT | Deprecated; same response as `GET /user` for existing clients |
| `DELETE` | `/user` | `Authorization: Bearer` access JWT plus same social identity | Permanently delete current account |

`provider` is `google`, `naver`, `kakao`, or `apple`, matched without case sensitivity. Any other value is `400` with `{"error":"Unsupported OAuth provider"}`.

```json
{"token":"<provider token>","nonce":"<optional Apple nonce>","name":"<optional Apple name>"}
```

`token` is an OpenID Connect `id_token` for Google and Apple, and an OAuth `access_token` for Kakao and Naver.

Google and Apple `id_token` checks:

- The signature is RS256 and is verified against the provider JWKS. Google keys come from `https://www.googleapis.com/oauth2/v3/certs`. Apple keys come from `https://appleid.apple.com/auth/keys`. Keys are cached for one hour, and fetched again once when the token's `kid` is missing from the cache.
- `iss` is `https://accounts.google.com` or `accounts.google.com` for Google, and `https://appleid.apple.com` for Apple.
- `aud` contains one of that provider's configured client ids.
- `exp` is still valid, with 60 seconds of clock skew. When `nbf` or `iat` is present, it cannot be more than 60 seconds in the future.

Apple `nonce` is optional. When it is sent, it must equal the `nonce` claim, or the claim must be the lowercase hex SHA-256 of this value, or the unpadded base64url SHA-256 of this value. Sign in with Apple puts the hex SHA-256 in the token when the client sets a hashed nonce. `name` is stored as `nickname` only when the user is created. Later logins keep the nickname already stored.

Kakao reads the profile from `https://kapi.kakao.com/v2/user/me` with `Authorization: Bearer` set to the access token. Naver reads it from `https://openapi.naver.com/v1/nid/me` the same way. An email the provider marks invalid or unverified is not stored. A bad or rejected token is `401` with `{"error":"OAuth token is invalid"}`. If the provider cannot be reached, the response is `503`.

Email and nickname are profile fields. Email is stored in lowercase and may be null. The same email from two providers is two users. A provider nickname longer than 100 characters is truncated. A provider whose client id list is empty responds `503` with `{"error":"<Provider> sign-in is not configured"}`. Client secrets are not used and must not be committed.

The response is `200` and contains `accessToken`, `refreshToken`, `tokenType` (`Bearer`), `expiresIn` (access token lifetime in seconds), and `user` (`id`, `email`, `nickname`, `createdAt`). `createdAt` is an ISO-8601 instant with a `+09:00` offset. `POST /auth/signup` and `POST /auth/login` are not served.

`GET /holidays`, `GET /ping`, and `GET /actuator/health` stay public. `POST /admin/**` still uses `ADMIN_API_TOKEN`.

Access tokens are HMAC-SHA256 JWTs containing the user UUID (`sub`), login session UUID (`sid`, the existing refresh-token family ID), issuance and expiry, and a unique token ID (`jti`). The filter checks signature, expiry and an indexed database lookup for an active refresh token in that session owned by the subject. Refresh tokens are 32 random bytes; only their SHA-256 hash is stored. Each refresh revokes the presented token and returns a new one in the same family. Reuse of a revoked refresh token or logout revokes that whole family, including any rotated successor, and makes its access JWTs unusable on subsequent authentication checks. Other sessions remain active; no device record or in-memory blacklist is needed. Refresh and logout serialize on the same user row. Refresh one token at a time and replace the stored refresh token on every success. Previously issued access JWTs without `sid` are rejected; a valid existing refresh token can obtain a new JWT without signing in again.

Sessions are stateless. CSRF protection is off because the client sends `Authorization` headers, not cookies.

## Time

Instants are stored and compared in UTC. They are converted to Asia/Seoul only in API JSON. Calendar dates stay calendar dates.

| Kind | Examples | In the server and the database | In JSON |
| --- | --- | --- | --- |
| Instant | `createdAt`, `updatedAt`, refresh-token `expires_at` and `revoked_at` | `Instant`, column `TIMESTAMP WITH TIME ZONE` at UTC | ISO-8601 with `+09:00`, such as `2026-11-30T08:55:00+09:00` |
| Korean calendar date | D-Day `date`, holiday `date`, schedule dates | `LocalDate` (`DATE`, or `locdate` as `yyyyMMdd`) | `yyyy-MM-dd` |
| Duration | access-token `expiresIn`, JWT `exp` | seconds | number, not a zoned timestamp |

`app.time.storage-zone` defaults to `UTC`. `app.time.display-zone` defaults to `Asia/Seoul`. Those two properties are the only zone configuration. Jackson's default time zone follows the storage zone. `Instant` fields use one Jackson module that formats with the display zone, so response objects do not convert zones themselves. Stored instants are truncated to microseconds, which is the resolution of PostgreSQL `timestamptz` and of this H2 version.

The JVM default time zone is UTC (`TimeZone.setDefault` at startup, and `-Duser.timezone=UTC` on `bootRun` and tests). Set the same flag when launching the jar. The container sets the same UTC flag. PostgreSQL JDBC reads these values as UTC offsets. Nothing in the write path called `Asia/Seoul` or `LocalDateTime.now()` for these columns.

Existing rows were `BIGINT` epoch milliseconds from `Instant.toEpochMilli()` and `Clock.systemUTC()` (`app_user.created_at`, `refresh_token.expires_at`, `refresh_token.revoked_at`, `refresh_token.created_at`, `dday.created_at`, `dday.updated_at`, `social_account.created_at`, `social_account.updated_at`). An epoch millisecond is already an absolute instant, so Flyway V6 copies each value into `TIMESTAMP WITH TIME ZONE` without adding or subtracting nine hours. On H2 that is `DATEADD('MILLISECOND', column, TIMESTAMP WITH TIME ZONE '1970-01-01 00:00:00+00')`. On PostgreSQL it is `TIMESTAMP WITH TIME ZONE '1970-01-01 00:00:00+00' + (CAST(column AS NUMERIC) * INTERVAL '1 millisecond')`. `revoked_at` stays null when it was null. `target_date` and holiday `locdate` are not instants and are not rewritten.

V6 is a Java Flyway migration because those two expressions are not the same SQL. It runs in a transaction on both databases.

A request body that contains an instant accepts ISO-8601 with `Z` or a numeric offset and stores the matching UTC instant. If the value has no offset, it is read as `app.time.display-zone` (Asia/Seoul). No current request body has an instant field. D-Day `date` is only `yyyy-MM-dd`.

`days` on a D-Day is the number of Korean calendar days from today until `date`. Today is `LocalDate.now` on the `holidayClock` bean, which is `Clock.system(app.time.display-zone)`. The count is `0` on the date, positive before it, and negative after it. The date changes at 00:00 Asia/Seoul, which is 15:00 UTC. The same clock chooses the year for the holiday sync. Tests replace the `holidayClock` bean. The monthly schedule has no start or end time: its D-Days and special days are all-day Korean dates, and the instants inside each D-Day follow the rule above.

## D-Days

A signed-in user stores their own named dates. Send `Authorization: Bearer` with an access JWT. The id is a UUID generated by the server. A D-Day owned by someone else, and an id that does not exist, both respond `404` with the same `{"error":"D-Day was not found"}` body.

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `POST` | `/ddays` | Bearer access JWT | Create a D-Day. `201` and the created item |
| `GET` | `/ddays` | Bearer access JWT | List one page of the caller's D-Days |
| `GET` | `/ddays/{id}` | Bearer access JWT | Get one of the caller's D-Days |
| `PUT` | `/ddays/{id}` | Bearer access JWT | Replace `name` and `date` |
| `PATCH` | `/ddays/{id}` | Bearer access JWT | Replace `name` and `date` |
| `PATCH` | `/ddays/{id}/hide` | Bearer access JWT | Hide the schedule. Bodyless, `204` |
| `PATCH` | `/ddays/{id}/show` | Bearer access JWT | Show the schedule. Bodyless, `204` |
| `DELETE` | `/ddays/{id}` | Bearer access JWT | Delete one of the caller's D-Days. `204` |

Create and update body:

```json
{"name":"Trip","date":"2026-12-25"}
```

Response:

```json
{
  "id": "6f1b1c3e-8a0d-4e2a-9c3b-1d2e3f4a5b6c",
  "name": "Trip",
  "date": "2026-12-25",
  "days": 25,
  "hidden": false,
  "createdAt": "2026-11-30T08:55:00.123+09:00",
  "updatedAt": "2026-11-30T08:55:00.123+09:00"
}
```

`name` is required, stored trimmed, and at most 100 characters. `date` is required and must be `yyyy-MM-dd`. Both fields are required on `PUT` and `PATCH`. `days` is computed when the response is built and is not stored. The sample `days` of 25 is today 2026-11-30 in Asia/Seoul and a date of 2026-12-25. `createdAt` and `updatedAt` are UTC instants rendered at `+09:00`. Validation failures are `400` with `{"error":"..."}`. A missing or invalid access token is `401`.

`GET /ddays` is paged. `page` is zero-based and defaults to 0. `size` defaults to 20 and is capped at 100. `sort` is `field,direction`. Allowed fields are `date`, `name`, `createdAt`, and `updatedAt`. Direction is `asc` or `desc` and defaults to `asc`. Repeat `sort` to combine fields. The default order is `date` ascending, then `id` ascending so a tie keeps the same row on the same page. Name sorting is performed on the authorized, decrypted set before slicing, using Unicode code-point order; for more than 10,000 matching owned records it returns 422 (date sorting remains available). An unknown field, a bad direction, a negative page, or a size below 1 is `400` with `{"error":"..."}`.

```text
GET /ddays?page=0&size=20&sort=date,asc
GET /ddays?sort=name,desc
GET /ddays?sort=date,asc&sort=name,desc
GET /ddays?sort=createdAt,desc
GET /ddays?sort=updatedAt,asc
```

```json
{
  "content": [
    {
      "id": "6f1b1c3e-8a0d-4e2a-9c3b-1d2e3f4a5b6c",
      "name": "Trip",
      "date": "2026-12-25",
      "days": 25,
      "hidden": false,
      "createdAt": "2026-11-30T08:55:00.123+09:00",
      "updatedAt": "2026-11-30T08:55:00.123+09:00"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "hasNext": false
}
```

`content` uses the same item shape as the other D-Day responses. `totalPages` is 0 when the caller has no D-Days. A page past the end is empty and `hasNext` is false.

### Visibility

Every D-Day response includes the boolean `hidden`. New and existing schedules default to visible. Use bodyless `PATCH /ddays/{id}/hide` or `PATCH /ddays/{id}/show` to set the chosen state explicitly. Both return `204`, even if already in the requested state; repeating the same action does not change `updatedAt`. Explicit actions ensure a stale screen or retry cannot unintentionally reverse a choice, unlike a toggle. Normal name/date/recurrence write requests never change visibility.

`GET /ddays?visibility=visible|hidden|all` defaults to `visible`. The selected filter applies in PostgreSQL before counting, paging, and decrypted name sorting. Invalid values return `400 INVALID_DDAY_VISIBILITY`. The owner can still read, edit and delete hidden schedules by ID; another user's ID returns the same `404` as a missing ID. Hidden single dates and every occurrence of a hidden recurring series are excluded from the monthly calendar.

The additive V16 migration defaults existing rows to visible without rewriting their dates, recurrence or timestamps. Review the migration and update the production edge allowlist for `/ddays/{id}/hide` and `/ddays/{id}/show` before enabling the feature. An older application binary does not enforce hidden filtering, so after users hide schedules rollback must preserve the visibility behavior or disable schedule reads until a compatible binary is available.

### Recurring D-Days

Existing `{name, date}` requests and responses remain valid. An optional `recurrence` object adds a rule to a series:

- Weekly: `{"frequency":"WEEKLY","interval":2,"weekdays":["MONDAY","WEDNESDAY"]}`. Interval defaults to 1 and supports 1 or 2. Week parity uses the Monday of the original `date` week, in both directions.
- Monthly: `{"frequency":"MONTHLY","dayOfMonth":31}` or `{"frequency":"MONTHLY","ordinal":-1,"weekday":"MONDAY"}`. Ordinals 1 through 5 mean the nth weekday; -1 means the last.
- Yearly: `{"frequency":"YEARLY","month":2,"dayOfMonth":29}`. Nonexistent dates (including the 31st and leap day) are skipped.
- Optional `startDate` and `endDate` are independent inclusive recurrence bounds. Omitted/null lower or upper bounds are unbounded; reversed bounds are invalid.

POST creates the series. PUT/PATCH still accept the existing name/date form. Omission of `recurrence` preserves the stored rule, an object replaces it, and explicit `"recurrence":null` removes it. A nonrecurring response omits the property entirely. GET /ddays and GET /ddays/{id} return the original series (anchor date); GET /schedules expands matching rules only within the requested month. Rules are validated independently of the anchor date. The series date may be changed by an existing edit request; weekly parity then follows that new date. V15 only adds nullable columns and a partial index; production activation requires a separately reviewed migration. A previous binary may still read and edit single-date fields without erasing a rule, but does not expand recurring occurrences.

## Monthly schedule

`GET /schedules?year=2026&month=12` returns the caller's D-Days and the stored special days for that month in one response. There is no paging. Send `Authorization: Bearer` with an access JWT. A missing or invalid token is `401`.

`year` is required, from 1900 through 2100. `month` is required, from 1 through 12. A missing or invalid value is `400` with `{"error":"..."}`.

D-Days include visible single dates in the month and visible recurring occurrences within that month. They use the same item shape as one element of `GET /ddays` `content`; each occurrence repeats the series id, has its own occurrence `date` and derived `days`, and is sorted by date, creation time, then id. Special days are every stored rest day, national holiday, and anniversary in that month, sorted by date. `isHoliday` is true when the day is a day off. `kind` is `rest`, `national`, or `anniversary`.

```json
{
  "year": 2026,
  "month": 12,
  "ddays": [
    {
      "id": "6f1b1c3e-8a0d-4e2a-9c3b-1d2e3f4a5b6c",
      "name": "Trip",
      "date": "2026-12-25",
      "days": 25,
      "hidden": false,
      "createdAt": "2026-11-30T08:55:00.123+09:00",
      "updatedAt": "2026-11-30T08:55:00.123+09:00"
    }
  ],
  "holidays": [
    {"date": "2026-12-25", "name": "크리스마스", "isHoliday": true, "kind": "rest"}
  ]
}
```

### Environment

| Variable | Default | Meaning |
| --- | --- | --- |
| `JWT_SECRET` | none | HMAC key, UTF-8, at least 32 bytes. Do not commit it. |
| `TRING_DDAY_KEYRING` | required | Separate AES-256 keyring, first key active. See [provisioning and rotation](docs/dday-name-encryption.md). |
| `TRING_TAG_NAME_INDEX_KEY` | required | Stable independent HMAC-SHA256 key, 64 hex digits. Generate once, preserve across all app slots and restarts; see [tag key lifecycle](docs/dday-tags.md#키-프로비저닝-및-회전). |
| `TRING_DDAY_BACKFILL_ENABLED` | false | Explicitly enable the bounded legacy name migration after release review. |
| `JWT_ACCESS_TTL` | `30m` | Access token lifetime. A Spring `Duration`, such as `30m` or `1h`. |
| `JWT_REFRESH_TTL` | `14d` | Refresh token lifetime. |
| `API_DOCS_ENABLED` | `false` | `true`는 Scalar(`/docs`)와 OpenAPI(`/v3/api-docs`)를 켭니다. `local`이 아닐 때 `API_DOCS_USERNAME`과 `API_DOCS_PASSWORD`가 둘 다 없으면 기동하지 않습니다. |
| `API_DOCS_USERNAME` | none | 문서 UI와 OpenAPI 스펙의 HTTP Basic 사용자 이름입니다. |
| `API_DOCS_PASSWORD` | none | 문서용 HTTP Basic 비밀번호입니다. 커밋하지 않습니다. 기동 시 BCrypt 해시로만 보관하며, 최대 72바이트입니다. |
| `OAUTH_GOOGLE_CLIENT_IDS` | none | Comma-separated Google OAuth client ids. The `id_token` `aud` must contain one. Google sign-in stays disabled until this is set. |
| `OAUTH_APPLE_CLIENT_IDS` | none | Comma-separated Apple bundle ids or Services ids. The `id_token` `aud` must contain one. Apple sign-in stays disabled until this is set. |
| `OAUTH_KAKAO_CLIENT_IDS` | none | Comma-separated Kakao REST API keys. Kakao sign-in stays disabled until this is set. The key is not sent to Kakao; the access token is. |
| `OAUTH_NAVER_CLIENT_IDS` | none | Comma-separated Naver client ids. Naver sign-in stays disabled until this is set. The id is not sent to Naver; the access token is. | |

When `JWT_SECRET` is unset, any profile other than `prod` generates an ephemeral 32-byte key and logs a warning. Tokens from that process stop verifying after a restart. The `prod` profile refuses to start without `JWT_SECRET`. A secret shorter than 32 bytes also refuses to start, in every profile. `JWT_ACCESS_TTL` and `JWT_REFRESH_TTL` must be at least one second.

```bash
export JWT_SECRET="$(openssl rand -base64 32)"
# Set TRING_DDAY_KEYRING and TRING_TAG_NAME_INDEX_KEY from existing private runtime secrets.
# Generate independent values once; do not regenerate on restart.
export JWT_ACCESS_TTL=30m
export JWT_REFRESH_TTL=14d
export OAUTH_GOOGLE_CLIENT_IDS='google-web-client-id,google-ios-client-id'
export OAUTH_APPLE_CLIENT_IDS='club.getagrip.tring'
export OAUTH_KAKAO_CLIENT_IDS='kakao-rest-api-key'
export OAUTH_NAVER_CLIENT_IDS='naver-client-id'
./gradlew bootRun
```

Do not put real client secrets in the environment or in the repository. These variables are client ids only. Refresh and logout send `{"refreshToken":"..."}`. Logout responds `204` even when the token is already gone. Missing authentication on a protected route is `401` JSON, and a forbidden authenticated request is `403` JSON.

### API 문서

API 문서는 기본적으로 꺼져 있습니다. Swagger UI는 제거했습니다. 문서를 켜면 springdoc-openapi 3.2.1(API 전용 스타터)이 만든 OpenAPI 문서를 Scalar가 보여 줍니다. UI는 공식 Spring Boot 연동 `com.scalar.maven:scalar-webmvc` 0.8.2이고, JavaScript 번들은 그 JAR 안에 있습니다. 실행 중에 CDN에서 UI를 받지 않습니다.

문서 화면과 OpenAPI 스펙은 HTTP Basic으로만 열립니다. 사용자 API의 JWT와 `/admin/**`의 `ADMIN_API_TOKEN`은 그대로입니다. Basic 인증은 `/docs`와 `/v3/api-docs`에만 적용됩니다.

`local` 프로파일은 문서를 켜려고 합니다. `API_DOCS_USERNAME`과 `API_DOCS_PASSWORD`가 둘 다 없으면 문서를 내려 둔 채 기동하고, 인증 없는 문서는 만들지 않습니다.

`local`이 아닌 프로파일(운영 포함)에서 문서를 켰는데 아이디나 비밀번호가 비어 있으면 애플리케이션은 기동을 거부합니다. 스펙이 인증 없이 열리는 것보다, 설정이 잘못된 프로세스를 띄우지 않는 쪽이 안전합니다. 비밀번호는 환경 변수에만 두고 커밋하지 않습니다. 프로세스는 그 값을 BCrypt 해시로 바꾼 뒤 상수 시간으로 비교합니다. BCrypt가 72바이트에서 잘리므로 비밀번호는 최대 72바이트입니다.

```bash
export API_DOCS_USERNAME='docs-admin'
export API_DOCS_PASSWORD="$(openssl rand -base64 32)"
export API_DOCS_ENABLED=true
export JWT_SECRET="$(openssl rand -base64 32)"
# Set TRING_DDAY_KEYRING and TRING_TAG_NAME_INDEX_KEY from existing private runtime secrets.
# Generate independent values once; do not regenerate on restart.
./gradlew bootRun
```

`local` 프로파일에서도 같은 아이디와 비밀번호가 필요합니다.

```bash
export API_DOCS_USERNAME='docs-admin'
export API_DOCS_PASSWORD="$(openssl rand -base64 32)"
export JWT_SECRET="$(openssl rand -base64 32)"
# Set TRING_DDAY_KEYRING and TRING_TAG_NAME_INDEX_KEY from existing private runtime secrets.
# Generate independent values once; do not regenerate on restart.
export SPRING_PROFILES_ACTIVE=local
./gradlew bootRun
```

- Scalar: http://localhost:8080/docs
- OpenAPI: http://localhost:8080/v3/api-docs

브라우저가 Basic 인증을 묻습니다. 스펙의 `bearer` 스킴은 사용자 access JWT입니다. Scalar에서 요청을 보낼 때 Authorize에 access token을 넣으면 `/user`, `/ddays`, `/schedules`를 호출할 수 있고, `ADMIN_API_TOKEN`을 넣으면 `/admin/holidays/sync`를 호출할 수 있습니다. 문서 화면의 Basic 인증은 이 API 호출의 인증이 아닙니다.

## Build

```bash
./scripts/test-postgres.sh build
```

## 코드 포맷

포맷은 [Spotless](https://github.com/diffplug/spotless) Gradle 플러그인으로 강제합니다. Spotless는 포매터를 Gradle 태스크로 연결하는 도구이고, Kotlin 파일의 스타일 규칙과 자동 수정은 [ktlint](https://github.com/ktlint/ktlint)가 담당합니다. `src/**/*.kt`와 `*.gradle.kts`는 ktlint의 Kotlin 공식 스타일(`ktlint_official`)을 따릅니다. Spotless와 ktlint 버전은 `gradle/libs.versions.toml`에 고정되어 있습니다. `.editorconfig`에 같은 스타일을 적어 두어서 IntelliJ와 vim이 빌드와 같은 들여쓰기, 줄 길이, import 순서를 사용합니다.

YAML과 SQL은 줄 끝 공백과 파일 끝 개행만 맞춥니다. Markdown은 줄 끝 두 칸이 줄바꿈이므로 줄 끝 공백은 건드리지 않고 파일 끝 개행만 맞춥니다. Flyway 마이그레이션(`src/main/resources/db/migration`)은 적용된 파일의 체크섬이 바뀌므로 SQL 포맷 대상에서 빼 두었습니다.

어긋난 포맷을 고치려면:

```bash
./gradlew spotlessApply
```

검사만 하려면:

```bash
./gradlew spotlessCheck
```

`spotlessCheck`는 포맷이 어긋나면 실패합니다. CI도 테스트 전에 이 태스크를 실행합니다.


### Account withdrawal

`DELETE /user` requires an active bearer session and independently verified reauthentication with the same stored social account. Send a JSON body with `provider`, `token` (the same provider token format as login), optional `nonce`, and, when available, a fresh native `appleAuthorizationCode` (Apple) or `googleAuthorizationCode` (Google). Obtain the proof through an explicit sign-in prompt rather than presenting a saved credential. A provider/subject mismatch, invalid proof, or invalid session returns 401; inability to verify the identity returns 503. Neither outcome deletes the account or calls the irreversible revoke endpoint.

A confirmed `204 No Content` means the local account and its owned data were permanently deleted. It does not alone prove provider revocation. Read `X-OAuth-Revocation-Status`:

| Value | Meaning |
| --- | --- |
| `revoked` | Google, Apple or Kakao accepted the revocation/unlink for the verified account. |
| `not_attempted` | Naver withdrawal retains its existing local-only behavior; provider revocation is outside this scope. |
| `client_action_required` | Google client supplied no authorization code; the native or web SDK must disconnect/revoke its own grant (legacy clients). |
| `manual_action_required` | Provider revocation could not be confirmed (for example, an unavailable provider or missing/expired authorization code/configuration). Local deletion is complete; show the user the provider's connected-app removal instructions and verified support contact. |

The authenticated identity (including mandatory Kakao application binding), the Apple/Google code-exchange preflight (when possible), and the locked account/session recheck precede deletion. Explicit provider app/subject mismatch rejects the request before deleting; Apple and Google separately verify the exchanged ID token and Kakao authentication checks the access token app ID, member ID, and expiry, matching the profile member ID. Provider revocation happens after the local DB transaction commits, using only transient request credentials; an unavailable revocation cannot retain a verified account indefinitely. This follows [Apple TN3194](https://developer.apple.com/documentation/technotes/tn3194-handling-account-deletions-and-revoking-tokens-for-sign-in-with-apple). Account deletion and a remote provider grant cannot be committed atomically. The client must wait for the outcome, not immediately start a new provider sign-in or retry deletion with the old token. If another device independently reauthorizes the same provider during the brief post-commit window, the remote grant may still be revoked; that device may need to reauthenticate. No provider tokens or revocation jobs are persisted, and no account-wide provider revocation is claimed for social identities without proof. The current service has no account-linking API: signing in with another provider creates an independent account.

Account withdrawal is irreversible. The database deletes the account, social identity, personal D-Days, account-device links, login logs, sessions and refresh tokens atomically through foreign keys. Devices are independent installation records and shared installations are preserved; inactive installations expire under the existing 90-day cleanup policy. Public holidays and other users' records remain. Re-registration creates an unrelated new account. Historical encrypted backups may retain deleted data until the backup retention period expires; restoration procedures must prevent resurrecting deleted accounts. Backup retention and restore handling need an operational policy before launch. Separately confirm any mandatory legal retention policy before enabling account withdrawal; account-linked login logs are removed by this implementation.

Provider operations and server-only settings (never log or commit any credential):

- Apple: the native authorization code is exchanged at `/auth/token`, the returned signed ID token is checked against the configured client and same subject, and its refresh token (or access token when no refresh token is available) is sent to `/auth/revoke`. Supply `OAUTH_APPLE_REVOCATION_CLIENT_ID` (one allowed native client ID), `OAUTH_APPLE_REVOCATION_TEAM_ID`, `OAUTH_APPLE_REVOCATION_KEY_ID`, and `OAUTH_APPLE_REVOCATION_PRIVATE_KEY_BASE64` (base64-encoded PKCS#8 DER from a Sign in with Apple P-256 .p8 key, not an App Store Connect API key). The backend generates a five-minute ES256 client-secret JWT per request. Existing `OAUTH_APPLE_REVOCATION_CLIENT_SECRET` static client-secret JWT remains supported only when no dynamic settings are supplied; its expiration requires rotation. A partially configured dynamic key never falls back to an old JWT. Web redirect authorization codes are not supported by this native endpoint. See [Apple token validation](https://developer.apple.com/documentation/signinwithapplerestapi/generate-and-validate-tokens) and [Apple revocation](https://developer.apple.com/documentation/signinwithapplerestapi/revoke-tokens).
- Kakao: configure `OAUTH_KAKAO_APP_ID` to the numeric app ID of the configured Kakao application, not the REST/native app key. This value is mandatory for Kakao login and reauthentication: verify `GET /v1/user/access_token_info` app_id, id and positive expiry, and compare the profile member ID. Missing configuration or a verification outage returns 503 without local account deletion; a mismatched/expired token returns 401. After local deletion, call `POST /v1/user/unlink` with the same verified bearer token, without a redundant token-info request. The provider returns the member ID. See [Kakao Login REST API](https://developers.kakao.com/docs/ko/kakaologin/rest-api) and [app-specific member IDs](https://developers.kakao.com/docs/ko/documentation-guideline/glossary).
- Google: the original ID token continues to authenticate the user. A separate fresh one-time `googleAuthorizationCode` obtained via Google native server auth code flow is exchanged at `https://oauth2.googleapis.com/token` with the dedicated Tring server Web client ID and secret. Verify the returned signed ID token (Google issuer, expiry, exact singleton server audience and same account subject) before deletion. Only the exchange-returned refresh token or access token is passed to the fixed `https://oauth2.googleapis.com/revoke` POST endpoint after commit; HTTP 200 is the only confirmed success. No token is persisted or logged. No arbitrary user-supplied access token, tokeninfo, or userinfo assertion is accepted. An invalid exchanged identity rejects deletion (401); a consumed/unavailable code or provider outage preserves local hard deletion and reports manual revocation. A missing code preserves the legacy client-action outcome. Google revocation affects the entire user's grants to all OAuth clients within the Google Cloud project: use only the dedicated Tring project and verify it is not shared with other products before activation.
  - Server-only settings: `OAUTH_GOOGLE_REVOCATION_CLIENT_ID` (Web OAuth client ID already allowed by `OAUTH_GOOGLE_CLIENT_IDS`), `OAUTH_GOOGLE_REVOCATION_CLIENT_SECRET`, and optional `OAUTH_GOOGLE_REVOCATION_REDIRECT_URI` (empty by default for native server-auth-code exchange; if using a web redirect flow, set the exact HTTPS registered URI, never accept it from the request). See [Google iOS server auth code exchange](https://developers.google.com/identity/sign-in/ios/offline-access), [Android exchange](https://developers.google.com/identity/sign-in/android/migration-guide), [Google token revocation](https://developers.google.com/identity/protocols/oauth2/web-server).
  - React Native follow-up: use `webClientId` matching the server client and `offlineAccess: true` to obtain `serverAuthCode` on explicit same-account reauthentication; pass both the fresh ID token and code transiently over the existing authenticated DELETE API. Verify actual iOS/Android exchange behavior and redirect URI in provider test accounts before activation. Do not request extra Google API scopes solely for revocation. Do not persist the code or token, pass credentials to WebView, or expose the Web client secret to the frontend. On confirmed server revocation clear local SDK state without another revoke; legacy `client_action_required` uses the same-account native SDK disconnect/revoke or [GIS ID-consent revoke](https://developers.google.com/identity/gsi/web/guides/revoke). Offer Google connected-app removal instructions if manual action is required. [React Native Google Sign In](https://react-native-google-signin.github.io/docs/integration-notes).

Before release, arrange a verified support-assisted deletion path for users unable to complete reauthorization (for example an unavailable or already revoked login provider). This does not waive same-account proof on this API. For provider revocation not confirmed after 204, local data has already been removed; do not tell the user to retry this DELETE.

Client follow-up (tring-front #20): show an explicit irreversible confirmation separate from logout, obtain the provider credential in native code, submit the DELETE request with bearer token and JSON body, and disable duplicate submission. Do not pass provider credentials into the WebView. On confirmed 204, handle the revocation status before clearing provider session, token storage, local schedules, WebView/query caches and navigation history, and discard late responses from the old account. A 401 after an ambiguous transport failure indicates the old session is invalid, not proof of deletion; clear the session and present a support path. Server-side verification checks credential validity and identity; it cannot universally attest that an interactive sign-in just occurred, so the client must prompt rather than reuse a stored provider token. The server currently configures no cross-origin CORS access; the existing native bridge needs to relay the header with the response. Same-origin requests can read it directly. No frontend change is included.

The existing mobile main branch calls `GET /users/me`; that route remains available as a deprecated read-only alias. New clients use `GET /user`. There is no legacy DELETE alias. The mobile/native bridge also needs to permit the new DELETE route with its reauthentication body; existing D-Day deletion handling alone is insufficient.

All revocation variables are optional process environment aliases. Explicit Spring properties under `tring.auth.oauth` (lowercase hyphen-separated names matching the suffix) take precedence. Production slots consume `app.env`; local Compose does not forward arbitrary host environment variables, so use a private, untracked override or directly launched app properties. Never create provider credentials in repository files. Existing login and DB configuration are unchanged.

## D-Day tags

Authenticated users can manage encrypted tag names and RGB colors, assign tags to D-Days, and filter the paginated list by tag ID. See [D-Day tag API](docs/dday-tags.md).

### Schedule push notifications

`notificationEnabled` defaults to false on new and existing D-Days. `targetTime` is optional Asia/Seoul local time (null means 00:00). An omitted value preserves existing settings during ordinary edits; explicit null clears the schedule time. Hidden schedules retain their independent notification setting. Recurrences notify on the actual occurrence date.

Register the current authenticated installation with `PUT /devices/push-subscription`, body `{"kind":"FID","target":"<Firebase installation ID>"}` (preferred) or `"kind":"TOKEN"` for legacy FCM registration tokens. DELETE the same path when the app disables notifications. No device ID is accepted. Each installation is bound to its newest authenticated session only; a new login requires registration again. Expired or logged-out sessions cannot receive new sends. A generic notification contains neither schedule name nor account data. The unavoidable race between the last server-side validation and external transport cannot be made an atomic DB operation; no user identity is included.

The operator must separately set `TRING_PUSH_ENABLED=true`, `TRING_FCM_PROJECT_ID`, and mount a private service account JSON through `GOOGLE_APPLICATION_CREDENTIALS` with only FCM send permission. The default is disabled. For local Compose set the container path in `GOOGLE_APPLICATION_CREDENTIALS` and use a separate Compose override with an `app.volumes` bind of the host JSON to that path (`:ro`); ensure UID 10001 can read it. Do not add the JSON to the repository or image. An enabled but invalid/missing configuration logs a sanitized warning and does not process jobs. The frontend owner must arrange Firebase SDK registration (including APNs configuration for iOS, Android and Web Push permissions) and update subscription whenever Firebase changes the identifier. See [FCM HTTP v1](https://firebase.google.com/docs/cloud-messaging/send/v1-api) and [FID migration](https://firebase.google.com/docs/cloud-messaging/migrate/tokens-to-fids).

Changes by an older application slot mark the reservation dirty in the same database transaction; the next worker regenerates it from the change time before claiming any delivery.

The next occurrence is persisted in an indexed PostgreSQL queue in the same transaction as schedule edits. Disabling or deleting a schedule removes its queue row. The worker polls due jobs only; it does not scan all schedules. A newly created or edited schedule with a time already past is not backfilled. Jobs with no eligible active devices advance to the next recurrence (or are removed for a one-time event). Delivery is claimed once per occurrence/device in PostgreSQL before network calls. Credential refresh is performed before any delivery claim, and an authorization failure leaves the unclaimed reservation intact. A process crash after a claim can leave an unsent device terminal rather than risk a duplicate. Only explicit quota rejection is retried (at most three attempts); ambiguous transport failures are terminal to avoid known duplicate sends. This is not a distributed exactly-once guarantee. No past-day backlog is sent; a 15-minute same-day delivery window and provider TTL prevent late notifications.
## Email sending

The internal SMTP foundation is disabled by default and has no public endpoint or business trigger. See [email configuration and result handling](docs/email.md).
