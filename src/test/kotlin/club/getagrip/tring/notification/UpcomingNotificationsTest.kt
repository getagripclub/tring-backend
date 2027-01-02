package club.getagrip.tring.notification

import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.oauthLoginJson
import club.getagrip.tring.time.StorageClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doReturn
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UpcomingNotificationsTest(
    @Autowired private val jdbc: JdbcClient,
) {
    @MockitoSpyBean lateinit var clock: StorageClock

    @field:LocalServerPort var port: Int = 0
    private val http by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()
    private val today = LocalDate.now(pushZone)
    private val now = today.atTime(12, 0).atZone(pushZone).toInstant()

    @BeforeEach
    fun clear() {
        jdbc.sql("DELETE FROM app_user").update()
        doReturn(now).`when`(clock).instant()
    }

    @Test
    fun `snapshot only contains owned enabled future occurrences in the requested window`() {
        val owner = login()
        val other = login()
        val tomorrow = today.plusDays(1)
        create(owner, """{"name":"past","date":"$today","notificationEnabled":true,"targetTime":"08:00"}""")
        create(owner, """{"name":"off","date":"$tomorrow"}""")
        create(other, """{"name":"other","date":"$tomorrow","notificationEnabled":true}""")
        val timed = create(owner, """{"name":"timed","date":"$today","notificationEnabled":true,"targetTime":"13:00"}""")
        val hidden = create(owner, """{"name":"hidden","date":"$tomorrow","notificationEnabled":true}""")
        assertThat(http.patch("/ddays/$hidden/hide", token = owner).status).isEqualTo(204)
        create(owner, """{"name":"boundary","date":"$tomorrow","notificationEnabled":true,"targetTime":"12:00"}""")

        assertThat(http.get("/notifications").status).isEqualTo(401)
        assertThat(http.get("/notifications?days=0", owner).status).isEqualTo(400)
        assertThat(http.get("/notifications?days=31", owner).status).isEqualTo(400)
        val snapshot = http.get("/notifications?days=1", owner)
        assertThat(snapshot.status).isEqualTo(200)
        assertThat(snapshot.cacheControl).contains("no-store")
        val json = mapper.readTree(snapshot.body)
        assertThat(OffsetDateTime.parse(json.path("from").asString()).toInstant()).isEqualTo(now)
        assertThat(OffsetDateTime.parse(json.path("until").asString()).toInstant()).isEqualTo(now.plusSeconds(86400))
        val items = json.path("notifications")
        assertThat(items.size()).isEqualTo(2)
        assertThat(items.get(0).path("ddayId").asString()).isEqualTo(timed)
        assertThat(items.get(0).path("name").asString()).isEqualTo("timed")
        assertThat(items.get(1).path("ddayId").asString()).isEqualTo(hidden)
        assertThat(items.get(1).path("occurrenceDate").asString()).isEqualTo(tomorrow.toString())
        assertThat(OffsetDateTime.parse(items.get(1).path("scheduledAt").asString()).toInstant())
            .isEqualTo(tomorrow.atStartOfDay(pushZone).toInstant())
    }

    @Test
    fun `recurrence snapshots preserve identity and reflect updates disabling and deletion`() {
        val access = login()
        val date = today.plusDays(1)
        val end = date.plusDays(14)
        val rule = """"recurrence":{"frequency":"WEEKLY","weekdays":["${date.dayOfWeek}"],"startDate":"$date","endDate":"$end"}"""
        val id = create(access, """{"name":"initial","date":"$date","notificationEnabled":true,$rule}""")

        fun dates(): List<String> {
            val response = http.get("/notifications", access)
            assertThat(response.status).isEqualTo(200)
            val list = mapper.readTree(response.body).path("notifications")
            return (0 until list.size()).map { i ->
                val item = list.get(i)
                assertThat(item.path("ddayId").asString()).isEqualTo(id)
                item.path("occurrenceDate").asString()
            }
        }
        val expected = listOf(date, date.plusDays(7), end).map { it.toString() }
        assertThat(dates()).isEqualTo(expected)
        assertThat(dates()).isEqualTo(expected)
        assertThat(
            http.put("/ddays/$id", """{"name":"edited","date":"$date","targetTime":"15:30"}""", access).status,
        ).isEqualTo(200)
        assertThat(dates()).isEqualTo(expected)
        val first = mapper.readTree(http.get("/notifications", access).body).path("notifications").get(0)
        assertThat(first.path("name").asString()).isEqualTo("edited")
        assertThat(OffsetDateTime.parse(first.path("scheduledAt").asString()).toInstant())
            .isEqualTo(date.atTime(15, 30).atZone(pushZone).toInstant())
        assertThat(
            http.put("/ddays/$id", """{"name":"edited","date":"$date","notificationEnabled":false}""", access).status,
        ).isEqualTo(200)
        assertThat(dates()).isEmpty()
        assertThat(
            http.put("/ddays/$id", """{"name":"edited","date":"$date","notificationEnabled":true}""", access).status,
        ).isEqualTo(200)
        assertThat(dates()).isEqualTo(expected)
        assertThat(http.delete("/ddays/$id", access).status).isEqualTo(204)
        assertThat(dates()).isEmpty()
    }

    private fun create(
        access: String,
        body: String,
    ): String {
        val response = http.post("/ddays", body, access)
        assertThat(response.status).isEqualTo(201)
        return mapper.readTree(response.body).path("id").asString()
    }

    private fun login(): String {
        val response = http.post("/auth/oauth/google", oauthLoginJson(UUID.randomUUID().toString()))
        assertThat(response.status).isEqualTo(200)
        return mapper.readTree(response.body).path("accessToken").asString()
    }
}
