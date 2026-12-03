package club.getagrip.dday.support

import club.getagrip.dday.auth.AuthHttp
import club.getagrip.dday.auth.oauthLoginJson
import club.getagrip.dday.holiday.domain.KoreanHoliday
import club.getagrip.dday.holiday.domain.SpecialDaySource
import club.getagrip.dday.holiday.repository.HolidayRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(QueryCountConfig::class)
class QueryCountTest(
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
    fun `dday page is one query and keeps the total past the last page`() {
        val user = signIn()
        repeat(3) { index ->
            read(
                http.post(
                    "/ddays",
                    """{"name":"Item $index","date":"2026-12-2$index"}""",
                    user.access,
                ),
                201,
            )
        }
        QueryLog.reset()
        val page = read(http.get("/ddays?page=0&size=2", user.access))
        val sql = QueryLog.snapshot()
        assertThat(page.path("totalElements").asInt()).isEqualTo(3)
        assertThat(page.path("content").size()).isEqualTo(2)
        assertThat(page.path("hasNext").asBoolean()).isTrue()
        assertThat(sql.filter { it.contains("dday", ignoreCase = true) }).hasSize(1)
        assertThat(sql.single { it.contains("dday", ignoreCase = true) }.lowercase()).contains("total_count")
        assertThat(sql.filter { it.contains("app_user", ignoreCase = true) }).isEmpty()

        QueryLog.reset()
        val past = read(http.get("/ddays?page=5&size=2", user.access))
        assertThat(past.path("content").size()).isEqualTo(0)
        assertThat(past.path("totalElements").asInt()).isEqualTo(3)
        assertThat(past.path("hasNext").asBoolean()).isFalse()
        assertThat(QueryLog.snapshot().filter { it.contains("dday", ignoreCase = true) }).hasSize(1)
    }

    @Test
    fun `home returns the user and the month in one response`() {
        val user = signIn()
        val created = read(http.post("/ddays", """{"name":"Trip","date":"2026-12-25"}""", user.access), 201)
        holidays.replaceYear(
            2026,
            listOf(KoreanHoliday(20261225, 1, "Christmas", true, "01", SpecialDaySource.REST)),
            setOf(SpecialDaySource.REST),
        )
        QueryLog.reset()
        val body = read(http.get("/home?year=2026&month=12", user.access))
        val sql = QueryLog.snapshot()
        assertThat(body.path("user").path("id").asString()).isEqualTo(user.id.toString())
        assertThat(body.path("user").path("nickname").asString()).isEqualTo("Ada")
        assertThat(body.path("user").path("createdAt").asString()).contains("+09:00")
        assertThat(body.path("schedule").path("year").asInt()).isEqualTo(2026)
        assertThat(body.path("schedule").path("month").asInt()).isEqualTo(12)
        assertThat(body.path("schedule").path("ddays").size()).isEqualTo(1)
        assertThat(
            body
                .path("schedule")
                .path("ddays")
                .get(0)
                .path("id")
                .asString(),
        ).isEqualTo(created.path("id").asString())
        assertThat(
            body
                .path("schedule")
                .path("holidays")
                .get(0)
                .path("name")
                .asString(),
        ).isEqualTo("Christmas")
        assertThat(
            body
                .path("schedule")
                .path("holidays")
                .get(0)
                .path("kind")
                .asString(),
        ).isEqualTo("rest")
        assertThat(sql.count { it.contains("app_user", ignoreCase = true) }).isEqualTo(1)
        assertThat(sql.count { it.contains("dday", ignoreCase = true) }).isEqualTo(1)
        assertThat(sql.count { it.contains("holiday", ignoreCase = true) }).isEqualTo(1)

        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        val defaults = read(http.get("/home", user.access))
        assertThat(defaults.path("schedule").path("year").asInt()).isEqualTo(today.year)
        assertThat(defaults.path("schedule").path("month").asInt()).isEqualTo(today.monthValue)

        assertThat(http.get("/home?year=2026", user.access).status).isEqualTo(400)
        assertThat(http.get("/home?month=12", user.access).status).isEqualTo(400)
        assertThat(http.get("/home").status).isEqualTo(401)
    }

    @Test
    fun `a repeat login and a refresh do not load the user twice`() {
        val subject = UUID.randomUUID().toString()
        val body = oauthLoginJson(subject, "$subject@example.com", "Ada")
        assertThat(http.post("/auth/oauth/google", body).status).isEqualTo(200)
        QueryLog.reset()
        val again = read(http.post("/auth/oauth/google", body))
        val loginSql = QueryLog.snapshot()
        assertThat(loginSql.count { it.contains("social_account", ignoreCase = true) && it.contains("app_user", ignoreCase = true) })
            .isEqualTo(1)
        assertThat(loginSql.filter { it.contains("app_user", ignoreCase = true) && !it.contains("social_account", ignoreCase = true) })
            .isEmpty()

        QueryLog.reset()
        val refreshed = read(http.post("/auth/refresh", """{"refreshToken":"${again.path("refreshToken").asString()}"}"""))
        val refreshSql = QueryLog.snapshot()
        assertThat(refreshed.path("accessToken").asString()).isNotBlank()
        assertThat(
            refreshSql.count { it.contains("refresh_token", ignoreCase = true) && it.contains("app_user", ignoreCase = true) },
        ).isEqualTo(1)
        assertThat(
            refreshSql.filter {
                it.contains("FROM app_user", ignoreCase = true) && !it.contains("refresh_token", ignoreCase = true)
            },
        ).isEmpty()
    }

    @Test
    fun `holiday replace writes and deletes in one statement each`() {
        val rows =
            (1..25).map { day ->
                KoreanHoliday(20260100 + day, 1, "Day $day", true, "01", SpecialDaySource.REST)
            }
        QueryLog.reset()
        holidays.replaceYear(2026, rows, setOf(SpecialDaySource.REST))
        val first = QueryLog.snapshot()
        assertThat(first.count { it.contains("MERGE", ignoreCase = true) }).isEqualTo(1)
        assertThat(first.count { it.contains("DELETE", ignoreCase = true) }).isEqualTo(1)
        val merge = first.single { it.contains("MERGE", ignoreCase = true) }
        assertThat(merge.split("(?, ?, ?, ?, ?, ?)").size - 1).isEqualTo(25)

        QueryLog.reset()
        holidays.replaceYear(2026, listOf(rows.first()), setOf(SpecialDaySource.REST))
        val second = QueryLog.snapshot()
        assertThat(second.count { it.contains("MERGE", ignoreCase = true) }).isEqualTo(1)
        assertThat(second.count { it.contains("DELETE", ignoreCase = true) }).isEqualTo(1)
        val names =
            jdbc
                .sql("SELECT date_name FROM holiday ORDER BY locdate")
                .query(String::class.java)
                .list()
        assertThat(names).containsExactly("Day 1")

        QueryLog.reset()
        holidays.replaceYear(2026, emptyList(), emptySet())
        assertThat(QueryLog.snapshot()).isEmpty()
        assertThat(jdbc.sql("SELECT COUNT(*) FROM holiday").query(Long::class.java).single()).isEqualTo(1)
    }

    private fun signIn(): Session {
        val subject = UUID.randomUUID().toString()
        val result = http.post("/auth/oauth/google", oauthLoginJson(subject, "$subject@example.com", "Ada"))
        assertThat(result.status).isEqualTo(200)
        val node = mapper.readTree(result.body)
        return Session(node.path("accessToken").asString(), UUID.fromString(node.path("user").path("id").asString()))
    }

    private fun read(
        result: club.getagrip.dday.auth.HttpResult,
        status: Int = 200,
    ): JsonNode {
        assertThat(result.status).isEqualTo(status)
        return mapper.readTree(result.body)
    }

    private data class Session(
        val access: String,
        val id: UUID,
    )
}
