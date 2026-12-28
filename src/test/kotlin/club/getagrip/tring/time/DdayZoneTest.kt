package club.getagrip.tring.time

import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.oauthLoginJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.main.allow-bean-definition-overriding=true"],
)
class DdayZoneTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val calendar: SeoulClock,
) {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @BeforeEach
    fun clear() {
        calendar.stepOnRead = false
        calendar.current = BEFORE_MIDNIGHT
        jdbc.sql("DELETE FROM dday").update()
        jdbc.sql("DELETE FROM refresh_token").update()
        jdbc.sql("DELETE FROM social_account").update()
        jdbc.sql("DELETE FROM app_user").update()
    }

    @Test
    fun `responses use seoul and the database keeps utc`() {
        val subject = UUID.randomUUID().toString()
        val created =
            http.post(
                "/auth/oauth/google",
                oauthLoginJson(subject, "$subject@example.com", "Ada"),
            )
        assertThat(created.status).isEqualTo(200)
        val user = mapper.readTree(created.body).path("user")
        val access = mapper.readTree(created.body).path("accessToken").asString()
        assertOffset(user.path("createdAt").asString())

        val dday =
            http.post(
                "/ddays",
                """{"name":"Boundary","date":"2026-11-30"}""",
                access,
            )
        assertThat(dday.status).isEqualTo(201)
        val item = mapper.readTree(dday.body)
        val id = UUID.fromString(item.path("id").asString())
        assertThat(item.path("days").asLong()).isEqualTo(1)
        val createdAt = assertOffset(item.path("createdAt").asString())
        assertThat(assertOffset(item.path("updatedAt").asString())).isEqualTo(createdAt)

        val stored =
            jdbc
                .sql("SELECT created_at FROM dday WHERE id = :id")
                .param("id", id)
                .query(OffsetDateTime::class.java)
                .single()
        assertThat(stored.offset).isEqualTo(ZoneOffset.UTC)
        assertThat(stored.toInstant()).isEqualTo(createdAt)
        val columnType =
            jdbc
                .sql(
                    """
                    SELECT data_type FROM information_schema.columns
                    WHERE table_schema = current_schema() AND upper(table_name) = 'DDAY' AND upper(column_name) = 'CREATED_AT'
                    """.trimIndent(),
                ).query(String::class.java)
                .single()
        assertThat(columnType.uppercase()).isEqualTo("TIMESTAMP WITH TIME ZONE")
        val versions = jdbc.sql("""SELECT "version" FROM "flyway_schema_history"""").query(String::class.java).list()
        assertThat(versions).contains("8")

        calendar.current = MIDNIGHT
        val onTheDay = mapper.readTree(http.get("/ddays/$id", access).body)
        assertThat(onTheDay.path("days").asLong()).isEqualTo(0)
        assertThat(Instant.parse(onTheDay.path("createdAt").asString())).isEqualTo(createdAt)

        calendar.current = NEXT_MIDNIGHT
        val after = mapper.readTree(http.get("/schedules?year=2026&month=11", access).body)
        val scheduled = after.path("ddays").get(0)
        assertThat(scheduled.path("date").asString()).isEqualTo("2026-11-30")
        assertThat(scheduled.path("days").asLong()).isEqualTo(-1)
        assertOffset(scheduled.path("createdAt").asString())
    }

    @Test
    fun `one list or calendar response uses the same day even at midnight`() {
        val subject = UUID.randomUUID().toString()
        val session = http.post("/auth/oauth/google", oauthLoginJson(subject))
        val access = mapper.readTree(session.body).path("accessToken").asString()
        repeat(2) { index ->
            assertThat(http.post("/ddays", """{"name":"Item $index","date":"2026-11-30"}""", access).status).isEqualTo(201)
        }
        for (path in listOf("/ddays", "/ddays?sort=name,asc", "/schedules?year=2026&month=11")) {
            calendar.current = BEFORE_MIDNIGHT
            calendar.stepOnRead = true
            val result = http.get(path, access)
            assertThat(result.status).isEqualTo(200)
            val items = mapper.readTree(result.body).path(if (path.startsWith("/schedules")) "ddays" else "content")
            assertThat(items.size()).isEqualTo(2)
            assertThat((0 until items.size()).map { items.get(it).path("days").asLong() }).containsExactly(1L, 1L)
        }
    }

    private fun assertOffset(text: String): Instant {
        assertThat(text).matches("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?\+09:00""")
        return Instant.parse(text)
    }

    @TestConfiguration
    class FixedCalendar {
        @Bean
        @Primary
        fun holidayClock(): SeoulClock = SeoulClock(BEFORE_MIDNIGHT)
    }

    private companion object {
        val BEFORE_MIDNIGHT: Instant = Instant.parse("2026-11-29T14:59:59Z")
        val MIDNIGHT: Instant = Instant.parse("2026-11-29T15:00:00Z")
        val NEXT_MIDNIGHT: Instant = Instant.parse("2026-11-30T15:00:00Z")
    }
}

class SeoulClock(
    initial: Instant,
) : Clock() {
    private val zone: ZoneId = ZoneId.of("Asia/Seoul")
    var current: Instant = initial
    var stepOnRead = false

    override fun getZone(): ZoneId = zone

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = current.also { if (stepOnRead) current = current.plusSeconds(1) }
}
