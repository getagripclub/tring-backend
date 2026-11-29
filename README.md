# dday

D-Day countdown service. This repository is the Kotlin backend. Korean public holidays are stored in an embedded H2 database.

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

JDK 25.

## Run

```bash
./gradlew bootRun
```

- `GET http://localhost:8080/ping` returns `{"status":"ok"}`
- `GET http://localhost:8080/actuator/health` is the Actuator health endpoint

## Korean public holidays

Holidays come from the KASI 특일 정보 API on data.go.kr. Sync calls three operations on `SpcdeInfoService`, with the same service key, timeouts, and retries:

| Operation | What it returns | `kind` |
| --- | --- | --- |
| `getRestDeInfo` | Public rest days (days off) | `rest` |
| `getHoliDeInfo` | National holidays, including days that are not days off (for example 제헌절) | `national` |
| `getAnniversaryInfo` | Anniversaries (for example 식목일) | `anniversary` |

Rows are upserted on `(locdate, date name)`. The same date and name from more than one operation is stored once. A rest-day row wins, and `isHoliday` is true when any operation says the day is off. `source` records the catalog (`rest`, `national`, or `anniversary`), and `date_kind` is the KASI `dateKind`. The schema is a Flyway migration, and access is Spring JDBC (`JdbcClient`) on H2. Local data lives in `./data`, which is gitignored. There is no JPA.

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

Mobile clients sign up and log in with email and password. Passwords are stored as BCrypt hashes. A successful signup or login starts a session.

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `POST` | `/auth/signup` | Public | Create an account and a session |
| `POST` | `/auth/login` | Public | Start a session |
| `POST` | `/auth/refresh` | Refresh token in the JSON body | Rotate the refresh token and issue a new access token |
| `POST` | `/auth/logout` | Refresh token in the JSON body | Delete that refresh token |
| `GET` | `/users/me` | `Authorization: Bearer` access JWT | Current user |

`GET /holidays`, `GET /ping`, and `GET /actuator/health` stay public. `POST /admin/**` still uses `ADMIN_API_TOKEN`.

Access tokens are HMAC-SHA256 JWTs. The filter checks the signature and expiry and does not look the token up. Access tokens are not revoked before they expire, and there is no access-token blacklist. Refresh tokens are 32 random bytes. Only their SHA-256 hash is stored. Each refresh revokes the presented token and returns a new one in the same family. Presenting a revoked refresh token again revokes that whole family, so a stolen predecessor cannot keep minting access tokens after the legitimate client has rotated. Refresh one token at a time and replace the stored refresh token on every success. Logout deletes only the refresh token you send. A session on another device keeps its own token.

Sessions are stateless. CSRF protection is off because the client sends `Authorization` headers, not cookies.

## D-Days

A signed-in user stores their own named dates. Send `Authorization: Bearer` with an access JWT. The id is a UUID generated by the server. A D-Day owned by someone else, and an id that does not exist, both respond `404` with the same `{"error":"D-Day was not found"}` body.

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `POST` | `/ddays` | Bearer access JWT | Create a D-Day. `201` and the created item |
| `GET` | `/ddays` | Bearer access JWT | List one page of the caller's D-Days |
| `GET` | `/ddays/{id}` | Bearer access JWT | Get one of the caller's D-Days |
| `PUT` | `/ddays/{id}` | Bearer access JWT | Replace `name` and `date` |
| `PATCH` | `/ddays/{id}` | Bearer access JWT | Replace `name` and `date` |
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
  "createdAt": "2026-11-28T15:04:05.123Z",
  "updatedAt": "2026-11-28T15:04:05.123Z"
}
```

`name` is required, stored trimmed, and at most 100 characters. `date` is required and must be `yyyy-MM-dd`. Both fields are required on `PUT` and `PATCH`. Validation failures are `400` with `{"error":"..."}`. A missing or invalid access token is `401`.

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
      "createdAt": "2026-11-28T15:04:05.123Z",
      "updatedAt": "2026-11-28T15:04:05.123Z"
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

`GET /schedules?year=2026&month=12` returns the caller's D-Days and the stored special days for that month in one response. There is no paging. Send `Authorization: Bearer` with an access JWT. A missing or invalid token is `401`.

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
      "createdAt": "2026-11-28T15:04:05.123Z",
      "updatedAt": "2026-11-28T15:04:05.123Z"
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
| `API_DOCS_ENABLED` | `false` | `true` turns on Swagger UI and `/v3/api-docs`. |

When `JWT_SECRET` is unset, any profile other than `prod` generates an ephemeral 32-byte key and logs a warning. Tokens from that process stop verifying after a restart. The `prod` profile refuses to start without `JWT_SECRET`. A secret shorter than 32 bytes also refuses to start, in every profile. `JWT_ACCESS_TTL` and `JWT_REFRESH_TTL` must be at least one second.

```bash
export JWT_SECRET="$(openssl rand -base64 32)"
export JWT_ACCESS_TTL=30m
export JWT_REFRESH_TTL=14d
./gradlew bootRun
```

Signup body: `{"email":"person@example.com","password":"a-long-password"}`. The response contains `accessToken`, `refreshToken`, `tokenType` (`Bearer`), `expiresIn` (access token lifetime in seconds), and `user` (`id`, `email`, `createdAt`). Login and refresh use the same shape. Refresh and logout send `{"refreshToken":"..."}`. Logout responds `204` even when the token is already gone. Passwords are 8 to 72 characters. Email is stored in lowercase. A duplicate email is `409`. A wrong login is `401` with `{"error":"..."}`. Missing authentication on a protected route is `401` JSON, and a forbidden authenticated request is `403` JSON.

### API docs

Swagger UI and the OpenAPI document are off unless you opt in. springdoc-openapi 3.2.1 is the line built for Spring Boot 4.2. Leave the docs off outside a local run. The UI is not authenticated by itself.

```bash
export JWT_SECRET="$(openssl rand -base64 32)"
export SPRING_PROFILES_ACTIVE=local
./gradlew bootRun
```

`API_DOCS_ENABLED=true` enables the same pages without the `local` profile.

- Swagger UI: http://localhost:8080/swagger-ui.html
- OpenAPI: http://localhost:8080/v3/api-docs

In Authorize, paste a user access token to call `/users/me`, `/ddays`, and `/schedules`, or paste `ADMIN_API_TOKEN` to call `/admin/holidays/sync`. Both use the Bearer scheme.

## Build

```bash
./gradlew build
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
