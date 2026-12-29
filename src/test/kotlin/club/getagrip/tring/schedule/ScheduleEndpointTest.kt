package club.getagrip.tring.schedule

import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.HttpResult
import club.getagrip.tring.auth.oauthLoginJson
import club.getagrip.tring.holiday.HolidayRepository
import club.getagrip.tring.holiday.KoreanHoliday
import club.getagrip.tring.holiday.SpecialDaySource
import club.getagrip.tring.holiday.replaceYear
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ScheduleEndpointTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val holidays: HolidayRepository,
) {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @BeforeEach
    fun clear() {
        jdbc.sql("DELETE FROM dday").update()
        jdbc.sql("DELETE FROM refresh_token").update()
        jdbc.sql("DELETE FROM social_account").update()
        jdbc.sql("DELETE FROM app_user").update()
        jdbc.sql("DELETE FROM holiday").update()
    }

    @Test
    fun `a month includes the callers boundary ddays and every special day`() {
        val user = signIn()
        val other = signIn()
        create(user, "Adjacent", "2024-01-31")
        create(user, "Start", "2024-02-01")
        create(user, "Leap", "2024-02-29")
        create(user, "Next", "2024-03-01")
        create(other, "Theirs", "2024-02-14")
        holidays.replaceYear(
            2024,
            listOf(
                KoreanHoliday(20240131, 1, "Prev", true, "01", SpecialDaySource.REST),
                KoreanHoliday(20240201, 1, "Constitution", false, "01", SpecialDaySource.NATIONAL),
                KoreanHoliday(20240210, 1, "Arbor", false, "02", SpecialDaySource.ANNIVERSARY),
                KoreanHoliday(20240210, 1, "Foundation", false, "01", SpecialDaySource.NATIONAL),
                KoreanHoliday(20240229, 1, "LeapDay", true, "01", SpecialDaySource.REST),
                KoreanHoliday(20240301, 1, "March", true, "01", SpecialDaySource.REST),
            ),
        )

        val february = schedule(2024, 2, user.access)
        assertThat(february.path("year").asInt()).isEqualTo(2024)
        assertThat(february.path("month").asInt()).isEqualTo(2)
        assertThat(dates(february.path("ddays"))).containsExactly("2024-02-01", "2024-02-29")
        assertThat(names(february.path("ddays"))).containsExactly("Start", "Leap")
        val start = february.path("ddays").get(0)
        assertThat(start.has("userId")).isFalse()
        assertThat(start.path("name").asString()).isEqualTo("Start")
        val createdAt = Instant.parse(start.path("createdAt").asString())
        assertThat(Instant.parse(start.path("updatedAt").asString())).isEqualTo(createdAt)
        assertThat(names(february.path("holidays"))).containsExactly(
            "Constitution",
            "Arbor",
            "Foundation",
            "LeapDay",
        )
        assertThat(dates(february.path("holidays"))).containsExactly(
            "2024-02-01",
            "2024-02-10",
            "2024-02-10",
            "2024-02-29",
        )
        val constitution = february.path("holidays").get(0)
        assertThat(constitution.path("isHoliday").isBoolean).isTrue()
        assertThat(constitution.path("isHoliday").booleanValue()).isFalse()
        assertThat(constitution.path("kind").asString()).isEqualTo("national")
        assertThat(
            february
                .path("holidays")
                .get(1)
                .path("kind")
                .asString(),
        ).isEqualTo("anniversary")
        assertThat(
            february
                .path("holidays")
                .get(1)
                .path("isHoliday")
                .booleanValue(),
        ).isFalse()
        assertThat(
            february
                .path("holidays")
                .get(2)
                .path("kind")
                .asString(),
        ).isEqualTo("national")
        val leapDay = february.path("holidays").get(3)
        assertThat(leapDay.path("kind").asString()).isEqualTo("rest")
        assertThat(leapDay.path("isHoliday").booleanValue()).isTrue()
        assertThat(february.toString()).doesNotContain("Theirs")

        val listed = mapper.readTree(http.get("/ddays", user.access).body)
        assertThat(dates(listed.path("content"))).containsExactly(
            "2024-01-31",
            "2024-02-01",
            "2024-02-29",
            "2024-03-01",
        )
        assertThat(listed.path("totalElements").asInt()).isEqualTo(4)
        val publicFebruary = mapper.readTree(http.get("/holidays?year=2024&month=2").body)
        assertThat(names(publicFebruary)).containsExactly("LeapDay")
        assertThat(publicFebruary.get(0).has("kind")).isFalse()

        val december = schedule(2026, 12, user.access)
        assertThat(december.path("ddays").size()).isZero()
        assertThat(december.path("holidays").size()).isZero()
    }

    @Test
    fun `december keeps the first and last day and drops the adjacent months`() {
        val user = signIn()
        create(user, "November", "2026-11-30")
        create(user, "NewYearEve", "2026-12-31")
        create(user, "First", "2026-12-01")
        create(user, "NextYear", "2027-01-01")
        holidays.replaceYear(
            2026,
            listOf(
                KoreanHoliday(20261130, 1, "NovemberDay", true, "01", SpecialDaySource.REST),
                KoreanHoliday(20261201, 1, "Opening", false, "02", SpecialDaySource.ANNIVERSARY),
                KoreanHoliday(20261225, 1, "Christmas", true, "01", SpecialDaySource.REST),
                KoreanHoliday(20261231, 1, "Closing", false, "01", SpecialDaySource.NATIONAL),
            ),
        )
        holidays.replaceYear(
            2027,
            listOf(KoreanHoliday(20270101, 1, "NewYear", true, "01", SpecialDaySource.REST)),
        )

        val body = schedule(2026, 12, user.access)
        assertThat(dates(body.path("ddays"))).containsExactly("2026-12-01", "2026-12-31")
        assertThat(names(body.path("ddays"))).containsExactly("First", "NewYearEve")
        assertThat(names(body.path("holidays"))).containsExactly("Opening", "Christmas", "Closing")
        assertThat(dates(body.path("holidays"))).containsExactly("2026-12-01", "2026-12-25", "2026-12-31")
        assertThat(
            body
                .path("holidays")
                .get(0)
                .path("kind")
                .asString(),
        ).isEqualTo("anniversary")
        assertThat(
            body
                .path("holidays")
                .get(1)
                .path("isHoliday")
                .booleanValue(),
        ).isTrue()
        assertThat(
            body
                .path("holidays")
                .get(2)
                .path("kind")
                .asString(),
        ).isEqualTo("national")
        assertThat(
            body
                .path("holidays")
                .get(2)
                .path("isHoliday")
                .booleanValue(),
        ).isFalse()
        assertThat(body.toString()).doesNotContain("November")
        assertThat(body.toString()).doesNotContain("NextYear")
    }

    @Test
    fun `missing and invalid year or month are rejected`() {
        val user = signIn()
        assertError(http.get("/schedules?month=12", user.access), "year is required")
        assertError(http.get("/schedules?year=2026", user.access), "month is required")
        assertError(http.get("/schedules", user.access), "year is required; month is required")
        assertError(http.get("/schedules?year=2026&month=0", user.access), "month must be between 1 and 12")
        assertError(http.get("/schedules?year=2026&month=13", user.access), "month must be between 1 and 12")
        assertError(http.get("/schedules?year=2026&month=-1", user.access), "month must be between 1 and 12")
        assertError(
            http.get("/schedules?year=1899&month=1", user.access),
            "year must be between 1900 and 2100",
        )
        assertError(
            http.get("/schedules?year=2101&month=12", user.access),
            "year must be between 1900 and 2100",
        )
        assertError(
            http.get("/schedules?year=1899&month=13", user.access),
            "year must be between 1900 and 2100; month must be between 1 and 12",
        )
        assertError(http.get("/schedules?year=nope&month=1", user.access), "year is invalid")
        assertError(http.get("/schedules?year=2026&month=nope", user.access), "month is invalid")
        assertThat(schedule(1900, 1, user.access).path("ddays").size()).isZero()
        assertThat(schedule(2100, 12, user.access).path("holidays").size()).isZero()
    }

    @Test
    fun `schedules require an access token`() {
        val user = signIn()
        create(user, "Trip", "2026-12-25")

        val missing = http.get("/schedules?year=2026&month=12")
        assertThat(missing.status).isEqualTo(401)
        assertThat(mapper.readTree(missing.body).path("error").asString()).isEqualTo("Authentication is required")
        assertThat(mapper.readTree(missing.body).path("code").asString()).isEqualTo("AUTHENTICATION_REQUIRED")
        assertThat(http.get("/schedules").status).isEqualTo(401)
        assertThat(http.get("/schedules?year=2026&month=12", "not-a-jwt").status).isEqualTo(401)

        val body = schedule(2026, 12, user.access)
        assertThat(names(body.path("ddays"))).containsExactly("Trip")
        assertThat(body.path("holidays").size()).isZero()
    }

    @Test
    fun `weekly parity is anchored on Monday in both directions and boundaries are inclusive`() {
        val owner = signIn()
        val other = signIn()
        val recurring =
            """{"name":"Biweekly","date":"2024-02-14","recurrence":""" +
                """{"frequency":"WEEKLY","interval":2,"weekdays":["MONDAY","WEDNESDAY"]}}"""
        val result = http.post("/ddays", recurring, owner.access)
        assertThat(result.status).isEqualTo(201)
        assertThat(mapper.readTree(result.body).path("date").asString()).isEqualTo("2024-02-14")
        assertThat(dates(schedule(2024, 1, owner.access).path("ddays")))
            .containsExactly("2024-01-01", "2024-01-03", "2024-01-15", "2024-01-17", "2024-01-29", "2024-01-31")
        assertThat(dates(schedule(2024, 2, owner.access).path("ddays")))
            .containsExactly("2024-02-12", "2024-02-14", "2024-02-26", "2024-02-28")
        assertThat(dates(schedule(2024, 3, owner.access).path("ddays")))
            .containsExactly("2024-03-11", "2024-03-13", "2024-03-25", "2024-03-27")
        assertThat(schedule(2024, 2, other.access).path("ddays").size()).isZero()

        val id = mapper.readTree(result.body).path("id").asString()
        val bounded =
            """{"name":"Biweekly","date":"2024-02-14","recurrence":""" +
                """{"frequency":"WEEKLY","interval":2,"weekdays":["MONDAY","WEDNESDAY"],"startDate":"2024-02-14","endDate":"2024-02-26"}}"""
        assertThat(http.put("/ddays/$id", bounded, owner.access).status).isEqualTo(200)
        assertThat(dates(schedule(2024, 2, owner.access).path("ddays"))).containsExactly("2024-02-14", "2024-02-26")
        assertThat(schedule(2024, 1, owner.access).path("ddays").size()).isZero()
        assertThat(schedule(2024, 3, owner.access).path("ddays").size()).isZero()
    }

    @Test
    fun `monthly day and nth or last weekdays and yearly dates skip missing occurrences`() {
        val owner = signIn()
        val rules =
            listOf(
                """{"frequency":"MONTHLY","dayOfMonth":31}""",
                """{"frequency":"MONTHLY","ordinal":5,"weekday":"THURSDAY"}""",
                """{"frequency":"MONTHLY","ordinal":-1,"weekday":"MONDAY"}""",
                """{"frequency":"YEARLY","month":2,"dayOfMonth":29}""",
            )
        for ((index, rule) in rules.withIndex()) {
            assertThat(
                http.post("/ddays", """{"name":"Rule$index","date":"2025-01-01","recurrence":$rule}""", owner.access).status,
            ).isEqualTo(201)
        }
        val february = schedule(2024, 2, owner.access).path("ddays")
        assertThat(dates(february)).containsExactly("2024-02-26", "2024-02-29", "2024-02-29")
        assertThat(names(february)).containsExactlyInAnyOrder("Rule1", "Rule2", "Rule3")
        val march = schedule(2024, 3, owner.access).path("ddays")
        assertThat(dates(march)).containsExactly("2024-03-25", "2024-03-31")
        val nonLeap = schedule(2025, 2, owner.access).path("ddays")
        assertThat(names(nonLeap)).containsExactly("Rule2")
    }

    @Test
    fun `omission preserves recurrence including concurrent legacy writes and explicit null removes it`() {
        val owner = signIn()
        val other = signIn()
        val oldBody = """{"name":"Old","date":"2024-01-01"}"""
        val created = http.post("/ddays", oldBody, owner.access)
        assertThat(created.status).isEqualTo(201)
        val item = mapper.readTree(created.body)
        assertThat(item.has("recurrence")).isFalse()
        val id = item.path("id").asString()
        val series = """{"name":"Series","date":"2024-01-01","recurrence":{"frequency":"MONTHLY","dayOfMonth":1,"endDate":"2024-03-01"}}"""
        assertThat(http.put("/ddays/$id", series, other.access).status).isEqualTo(404)

        // The separate visibility feature is not in main yet. A synthetic independent column
        // exercises its intended narrow SQL update alongside actual recurring and legacy HTTP writes.
        jdbc.sql("ALTER TABLE dday ADD COLUMN visibility_probe BOOLEAN NOT NULL DEFAULT false").update()
        val pool = Executors.newFixedThreadPool(3)
        val ready = CountDownLatch(3)
        val start = CountDownLatch(1)
        try {
            val updates =
                listOf(series, oldBody).map { body ->
                    pool.submit<HttpResult> {
                        ready.countDown()
                        check(start.await(10, TimeUnit.SECONDS))
                        http.patch("/ddays/$id", body, owner.access)
                    }
                }
            val visibility =
                pool.submit<Int> {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    jdbc
                        .sql("UPDATE dday SET visibility_probe = true WHERE id = :id")
                        .param("id", UUID.fromString(id))
                        .update()
                }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue()
            start.countDown()
            updates.forEach { assertThat(it.get(15, TimeUnit.SECONDS).status).isEqualTo(200) }
            assertThat(visibility.get(15, TimeUnit.SECONDS)).isEqualTo(1)
            assertThat(
                jdbc
                    .sql("SELECT visibility_probe FROM dday WHERE id = :id")
                    .param("id", UUID.fromString(id))
                    .query(Boolean::class.java)
                    .single(),
            ).isTrue()
        } finally {
            pool.shutdownNow()
            jdbc.sql("ALTER TABLE dday DROP COLUMN visibility_probe").update()
        }
        assertThat(
            mapper
                .readTree(http.get("/ddays/$id", owner.access).body)
                .path("recurrence")
                .path("frequency")
                .asString(),
        ).isEqualTo("MONTHLY")
        assertThat(dates(schedule(2023, 12, owner.access).path("ddays"))).containsExactly("2023-12-01")
        assertThat(schedule(2024, 4, owner.access).path("ddays").size()).isZero()

        // The previous binary updates only the original columns, so its write cannot erase the rule.
        jdbc
            .sql("UPDATE dday SET target_date = DATE '2024-01-02' WHERE id = :id")
            .param("id", UUID.fromString(id))
            .update()
        assertThat(dates(schedule(2024, 2, owner.access).path("ddays"))).containsExactly("2024-02-01")
        val removed = http.patch("/ddays/$id", """{"name":"Single","date":"2024-01-01","recurrence":null}""", owner.access)
        assertThat(removed.status).isEqualTo(200)
        assertThat(mapper.readTree(removed.body).has("recurrence")).isFalse()
        assertThat(schedule(2024, 2, owner.access).path("ddays").size()).isZero()
    }

    @Test
    fun `invalid recurrence families bounds and fields are rejected`() {
        val owner = signIn()
        val invalid =
            listOf(
                """{}""",
                """{"frequency":"DAILY"}""",
                """{"frequency":0,"weekdays":["MONDAY"]}""",
                """{"frequency":"WEEKLY","weekdays":[1]}""",
                """{"frequency":"WEEKLY","weekdays":["MONDAY"],"interval":"2"}""",
                """{"frequency":"MONTHLY","dayOfMonth":1.5}""",
                """{"frequency":"WEEKLY","weekdays":[]}""",
                """{"frequency":"WEEKLY","weekdays":["MONDAY"],"interval":3}""",
                """{"frequency":"WEEKLY","weekdays":[null]}""",
                """{"frequency":"WEEKLY","weekdays":["FUNDAY"]}""",
                """{"frequency":"MONTHLY","dayOfMonth":32}""",
                """{"frequency":"MONTHLY","ordinal":0,"weekday":"MONDAY"}""",
                """{"frequency":"MONTHLY","dayOfMonth":1,"ordinal":1,"weekday":"MONDAY"}""",
                """{"frequency":"YEARLY","month":2,"dayOfMonth":30}""",
                """{"frequency":"YEARLY","month":13,"dayOfMonth":1}""",
                """{"frequency":"MONTHLY","dayOfMonth":1,"startDate":"2024-02-01","endDate":"2024-01-01"}""",
                """{"frequency":"MONTHLY","dayOfMonth":1,"startDate":"bad"}""",
                """{"frequency":"MONTHLY","dayOfMonth":1,"startDate":"+999999999-01-01"}""",
                """{"frequency":"MONTHLY","dayOfMonth":1,"unexpected":true}""",
            )
        invalid.forEach { rule ->
            val result = http.post("/ddays", """{"name":"Bad","date":"2024-01-01","recurrence":$rule}""", owner.access)
            assertThat(result.status).describedAs(rule).isEqualTo(400)
        }
        assertThat(schedule(2024, 1, owner.access).path("ddays").size()).isZero()
    }

    @Test
    fun `lower bound is independent and out of month candidates never reach decryption`() {
        val owner = signIn()
        val body =
            """{"name":"Future","date":"2025-01-01","recurrence":""" +
                """{"frequency":"MONTHLY","dayOfMonth":1,"startDate":"2024-02-01"}}"""
        val created = http.post("/ddays", body, owner.access)
        assertThat(created.status).isEqualTo(201)
        assertThat(schedule(2024, 1, owner.access).path("ddays").size()).isZero()
        assertThat(dates(schedule(2024, 2, owner.access).path("ddays"))).containsExactly("2024-02-01")
        assertThat(dates(schedule(2029, 8, owner.access).path("ddays"))).containsExactly("2029-08-01")
        val id = UUID.fromString(mapper.readTree(created.body).path("id").asString())
        // Deliberately malformed ciphertext proves nonoverlapping rows are filtered in SQL, not fetched and decrypted.
        jdbc.sql("UPDATE dday SET name = 'invalid' WHERE id = :id").param("id", id).update()
        assertThat(schedule(2024, 1, owner.access).path("ddays").size()).isZero()
    }

    private fun schedule(
        year: Int,
        month: Int,
        token: String,
    ): JsonNode {
        val result = http.get("/schedules?year=$year&month=$month", token)
        assertThat(result.status).isEqualTo(200)
        return mapper.readTree(result.body)
    }

    private fun create(
        session: Session,
        name: String,
        date: String,
    ) {
        val created =
            http.post(
                "/ddays",
                """{"name":${mapper.writeValueAsString(name)},"date":"$date"}""",
                session.access,
            )
        assertThat(created.status).isEqualTo(201)
    }

    private fun assertError(
        result: HttpResult,
        message: String,
    ) {
        assertThat(result.status).isEqualTo(400)
        assertThat(mapper.readTree(result.body).path("error").asString()).isEqualTo(message)
    }

    private fun dates(node: JsonNode): List<String> = (0 until node.size()).map { index -> node.get(index).path("date").asString() }

    private fun names(node: JsonNode): List<String> = (0 until node.size()).map { index -> node.get(index).path("name").asString() }

    private fun signIn(): Session {
        val subject = UUID.randomUUID().toString()
        val result = http.post("/auth/oauth/google", oauthLoginJson(subject, "$subject@example.com"))
        assertThat(result.status).isEqualTo(200)
        val node = mapper.readTree(result.body)
        return Session(access = node.path("accessToken").asString())
    }

    private data class Session(
        val access: String,
    )
}
