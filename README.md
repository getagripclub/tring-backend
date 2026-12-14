# dday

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
# Set TRING_DB_PASSWORD and JWT_SECRET to different generated values in .env.
docker compose up --build -d
curl -f http://localhost:8080/actuator/health
```

The app waits for PostgreSQL and Flyway runs pending migrations at startup. PostgreSQL is not published to the host. Its named volume keeps data across `docker compose down`; do not use `down -v` for data you want to keep. The HTTP port is published to loopback; put a reverse proxy in front for remote access. This creates a new PostgreSQL database and does not import an existing H2 file. Back up and separately verify a data transfer before switching a live deployment. See the [synthetic transfer and rollback rehearsal](docs/database-cutover-rehearsal.md).

For host-side development, set `TRING_DB_URL`, `TRING_DB_USER`, and `TRING_DB_PASSWORD` for a reachable PostgreSQL server, then use `./gradlew bootRun`.

## Migrations and tests

- Add schema changes in `src/main/resources/db/migration/V8__description.sql` (or the next unused version). Never edit an applied migration. V6 remains in Kotlin so its previously applied checksum does not change.
- Every PR runs the app tests against a temporary PostgreSQL instance. The migration test builds a fresh schema and upgrades a seeded schema at the PR base version. It checks that both apply the same versions and the seeded row survives. PRs have no production database credentials.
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

The data.go.kr service key is the `DATA_GO_KR_SERVICE_KEY` environment variable, bound to `dday.holidays.service-key`. Do not commit a key. The app starts without one: sync is skipped and a warning is logged, so CI and local runs work. Paste the key as issued, either the URL-encoded or the decoded form. It is normalized and encoded once (encoding it twice is API error 30).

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

## Accounts

Clients sign in only with Google, Naver, Kakao, or Apple. There is no email and password signup or login. The client gets a token from the provider and exchanges it here. The first successful exchange for a `(provider, provider user id)` pair creates the user. A later exchange for that pair starts another session for the same user.

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `POST` | `/auth/oauth/{provider}` | Public | Exchange a provider token for a session |
| `POST` | `/auth/refresh` | Refresh token in the JSON body | Rotate the refresh token and issue a new access token |
| `POST` | `/auth/logout` | Refresh token in the JSON body | Delete that refresh token |
| `GET` | `/users/me` | Access JWT or WebView session | Current user |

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

Access tokens are HMAC-SHA256 JWTs. The filter checks the signature and expiry and does not look the token up. Access tokens are not revoked before they expire, and there is no access-token blacklist. Refresh tokens are 32 random bytes. Only their SHA-256 hash is stored. Each refresh revokes the presented token and returns a new one in the same family. Presenting a revoked refresh token again revokes that whole family, so a stolen predecessor cannot keep minting access tokens after the legitimate client has rotated. Refresh one token at a time and replace the stored refresh token on every success. Logout deletes only the refresh token you send. A session on another device keeps its own token.

Native requests authenticate with their access JWT and use stateless Spring Security. WebView sessions use the proof and origin checks below.

### WebView sessions

Set `WEB_AUTH_ORIGIN` to the browser's canonical HTTPS origin, for example `https://app.example.com`, to enable the WebView session routes. Use one origin without a trailing slash, path, query, credentials, or explicit port 443. Serve the web UI and API through that same HTTPS origin. If route names overlap, the reverse proxy can expose the API under a prefix, for example by forwarding `/api/ddays` to the backend's `/ddays`. Leave the variable empty to keep the routes disabled.

| Method | Path | Request | Success |
| --- | --- | --- | --- |
| `POST` | `/auth/web/handoffs` | Native access JWT and JSON `{"challenge":"..."}` | `201` with `{"code":"..."}` |
| `POST` | `/auth/web/session` | Same-origin JSON `{"code":"...","verifier":"..."}` | `204` and a new session cookie |
| `DELETE` | `/auth/web/session` | Same-origin request with the browser's session cookie, if present | `204` and an expired session cookie |

The browser generates a fresh verifier from at least 32 random bytes and keeps it in the browser. Send only `challenge = BASE64URL(SHA256(verifier))` to native, with no base64 padding. The verifier accepts 43–128 ASCII characters in the PKCE unreserved alphabet. Native obtains the code with its own access JWT and returns only that code to the browser. The browser sends the code with its verifier to the exchange route. A code expires after 60 seconds. An incorrect verifier leaves a valid code available for the correct verifier. [S256 definition](https://www.rfc-editor.org/rfc/rfc7636#section-4.2)

The exchange sets a new opaque `__Host-tring-session` cookie with `Path=/`, `Secure`, `HttpOnly`, `SameSite=Strict`, and a 14-day lifetime. The backend stores hashes of the handoff code and the cookie value. Consuming the code, storing the new session, and revoking the session in any previous cookie are a single transaction. Logout revokes only the session in the supplied cookie and succeeds if the cookie is absent or expired. Issuance prunes expired handoffs, and a successful exchange prunes expired sessions. [Cookie prefix requirements](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Set-Cookie#cookie_prefixes)

The cookie can authenticate `/users/me`, `/ddays`, and `/schedules`. D-Day writes with a cookie, exchange, and WebView logout require exactly one `Origin` header matching `WEB_AUTH_ORIGIN`. An explicit `Authorization` header takes precedence over the cookie even if the header is invalid. No cross-origin credentialed API access is enabled. The handoff, exchange, logout, and responses authenticated by the cookie use `Cache-Control: no-store`. [Origin verification guidance](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html#checking-the-origin-header)

Invalid input returns `400`. A missing native access JWT, rejected proof, expired handoff, or replay returns `401`. A rejected browser origin returns `403`. Disabled WebView session routes return `404`.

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

A signed-in user stores their own named dates. Authenticate with an access JWT or a WebView session cookie. For writes with a cookie, send the configured same-origin `Origin`. The id is a UUID generated by the server. A D-Day owned by someone else, and an id that does not exist, both respond `404` with the same `{"error":"D-Day was not found"}` body.

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `POST` | `/ddays` | Bearer JWT or WebView cookie + Origin | Create a D-Day. `201` and the created item |
| `GET` | `/ddays` | Bearer JWT or WebView cookie | List one page of the caller's D-Days |
| `GET` | `/ddays/{id}` | Bearer JWT or WebView cookie | Get one of the caller's D-Days |
| `PUT` | `/ddays/{id}` | Bearer JWT or WebView cookie + Origin | Replace `name` and `date` |
| `PATCH` | `/ddays/{id}` | Bearer JWT or WebView cookie + Origin | Replace `name` and `date` |
| `DELETE` | `/ddays/{id}` | Bearer JWT or WebView cookie + Origin | Delete one of the caller's D-Days. `204` |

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
  "createdAt": "2026-11-30T08:55:00.123+09:00",
  "updatedAt": "2026-11-30T08:55:00.123+09:00"
}
```

`name` is required, stored trimmed, and at most 100 characters. `date` is required and must be `yyyy-MM-dd`. Both fields are required on `PUT` and `PATCH`. `days` is computed when the response is built and is not stored. The sample `days` of 25 is today 2026-11-30 in Asia/Seoul and a date of 2026-12-25. `createdAt` and `updatedAt` are UTC instants rendered at `+09:00`. Validation failures are `400` with `{"error":"..."}`. Missing or invalid credentials return `401`.

`GET /ddays` is paged. `page` is zero-based and defaults to 0. `size` defaults to 20 and is capped at 100. `sort` is `field,direction`. Allowed fields are `date`, `name`, `createdAt`, and `updatedAt`. Direction is `asc` or `desc` and defaults to `asc`. Repeat `sort` to combine fields. The default order is `date` ascending, then `id` ascending so a tie keeps the same row on the same page. An unknown field, a bad direction, a negative page, or a size below 1 is `400` with `{"error":"..."}`.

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

## Monthly schedule

`GET /schedules?year=2026&month=12` returns the caller's D-Days and the stored special days for that month in one response. There is no paging. Authenticate with an access JWT or a WebView session cookie. Missing or invalid credentials return `401`.

`year` is required, from 1900 through 2100. `month` is required, from 1 through 12. A missing or invalid value is `400` with `{"error":"..."}`.

D-Days are only the caller's rows whose `date` falls in the month, including the first and last day. They use the same item shape as one element of `GET /ddays` `content` and are sorted by date. Special days are every stored rest day, national holiday, and anniversary in that month, sorted by date. `isHoliday` is true when the day is a day off. `kind` is `rest`, `national`, or `anniversary`.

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
| `JWT_ACCESS_TTL` | `30m` | Access token lifetime. A Spring `Duration`, such as `30m` or `1h`. |
| `JWT_REFRESH_TTL` | `14d` | Refresh token lifetime. |
| `WEB_AUTH_ORIGIN` | none | Canonical HTTPS origin for WebView session exchange and cookie-authenticated writes. An empty value disables WebView sessions. |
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
export JWT_ACCESS_TTL=30m
export JWT_REFRESH_TTL=14d
export OAUTH_GOOGLE_CLIENT_IDS='google-web-client-id,google-ios-client-id'
export OAUTH_APPLE_CLIENT_IDS='club.getagrip.dday'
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
./gradlew bootRun
```

`local` 프로파일에서도 같은 아이디와 비밀번호가 필요합니다.

```bash
export API_DOCS_USERNAME='docs-admin'
export API_DOCS_PASSWORD="$(openssl rand -base64 32)"
export JWT_SECRET="$(openssl rand -base64 32)"
export SPRING_PROFILES_ACTIVE=local
./gradlew bootRun
```

- Scalar: http://localhost:8080/docs
- OpenAPI: http://localhost:8080/v3/api-docs

브라우저가 Basic 인증을 묻습니다. 스펙의 `bearer` 스킴은 사용자 access JWT입니다. Scalar에서 요청을 보낼 때 Authorize에 access token을 넣으면 `/users/me`, `/ddays`, `/schedules`를 호출할 수 있고, `ADMIN_API_TOKEN`을 넣으면 `/admin/holidays/sync`를 호출할 수 있습니다. 문서 화면의 Basic 인증은 이 API 호출의 인증이 아닙니다.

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
