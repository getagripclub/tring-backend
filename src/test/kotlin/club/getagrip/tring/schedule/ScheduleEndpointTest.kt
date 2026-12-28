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
