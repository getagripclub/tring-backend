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

Holidays come from the KASI 특일 정보 API (`getRestDeInfo` on data.go.kr). Rows are upserted on `(locdate, seq)` and read back from the database. The schema is a Flyway migration, and access is Spring JDBC (`JdbcClient`) on H2. Local data lives in `./data`, which is gitignored. There is no JPA.

The data.go.kr service key is the `DATA_GO_KR_SERVICE_KEY` environment variable, bound to `dday.holidays.service-key`. Do not commit a key. The app starts without one: sync is skipped and a warning is logged, so CI and local runs work. Paste the key as issued, either the URL-encoded or the decoded form. It is normalized and encoded once (encoding it twice is API error 30).

```bash
export DATA_GO_KR_SERVICE_KEY='your-key'
export ADMIN_API_TOKEN='a-long-random-token'
./gradlew bootRun
```

- `GET /holidays?year=2026` returns `date`, `name`, and `isHoliday` from the database. `month` (1–12) is optional.
- A daily job at 00:00 Asia/Seoul syncs the current year through two years ahead (for example 2026, 2027, and 2028). Past years are left as stored.
- `POST /admin/holidays/sync` runs that same range immediately. `POST /admin/holidays/sync?year=2026` syncs one year. Send `Authorization: Bearer $ADMIN_API_TOKEN`. The project has no user accounts, so this static token is the admin check. If `ADMIN_API_TOKEN` is unset the endpoint is disabled and responds 404. A missing or wrong token responds 401. There is no public sync endpoint.

Each KASI call uses a 3 second connect timeout and a 5 second read timeout, and is tried up to 3 times with exponential backoff and jitter. A year that still fails is logged and skipped. Stored rows for that year stay as they are. An empty successful response also leaves stored rows unchanged. A successful response with holidays upserts them and removes rows for that year that are no longer returned.

`getRestDeInfo` is called for the whole year first, without `solMonth`. If that call is rejected, sync requests January through December.

## Build

```bash
./gradlew build
```
