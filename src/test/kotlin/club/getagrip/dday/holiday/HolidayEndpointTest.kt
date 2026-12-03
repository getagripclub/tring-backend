package club.getagrip.dday.holiday

import club.getagrip.dday.auth.HttpResult
import club.getagrip.dday.holiday.domain.KoreanHoliday
import club.getagrip.dday.holiday.domain.SpecialDaySource
import club.getagrip.dday.holiday.repository.HolidayRepository
import club.getagrip.dday.holiday.repository.replaceYear
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpMethod
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HolidayEndpointTest(
    @Autowired private val repository: HolidayRepository,
    @Autowired private val jdbc: JdbcClient,
) {
    @field:LocalServerPort
    var port: Int = 0

    private val http: RestClient by lazy {
        RestClient.builder().baseUrl("http://localhost:$port").build()
    }
    private val mapper = JsonMapper.builder().build()

    @BeforeEach
    fun clear() {
        jdbc.sql("DELETE FROM holiday").update()
    }

    @Test
    fun `lists holidays for a year and a month`() {
        repository.replaceYear(
            2026,
            listOf(
                KoreanHoliday(20260301, 1, "삼일절", true, "01"),
                KoreanHoliday(20260301, 2, "대체공휴일", true, "01"),
                KoreanHoliday(20260924, 1, "추석", true, "01"),
                KoreanHoliday(20270101, 1, "신정", true, "01"),
            ),
        )

        val year = mapper.readTree(get("/holidays?year=2026").body)
        assertThat(dates(year)).containsExactly(
            "2026-03-01",
            "2026-03-01",
            "2026-09-24",
        )
        assertThat(year.get(0).path("name").asString()).isEqualTo("삼일절")
        assertThat(year.get(0).path("isHoliday").asBoolean()).isTrue()
        assertThat(year.get(0).has("isHoliday")).isTrue()

        val september = mapper.readTree(get("/holidays?year=2026&month=9").body)
        assertThat(september.size()).isEqualTo(1)
        assertThat(september.get(0).path("name").asString()).isEqualTo("추석")
        assertThat(september.get(0).path("date").asString()).isEqualTo("2026-09-24")
    }

    @Test
    fun `upsert updates the name and drops holidays missing from the sync`() {
        repository.replaceYear(
            2026,
            listOf(
                KoreanHoliday(20260101, 1, "사라질 공휴일", true, "01"),
                KoreanHoliday(20260924, 1, "옛 이름", true, "01"),
            ),
        )
        repository.replaceYear(
            2026,
            listOf(KoreanHoliday(20260924, 1, "추석", false, "01")),
        )

        val body = mapper.readTree(get("/holidays?year=2026").body)
        assertThat(body.size()).isEqualTo(1)
        assertThat(body.get(0).path("name").asString()).isEqualTo("추석")
        assertThat(body.get(0).path("isHoliday").asBoolean()).isFalse()
    }

    @Test
    fun `rest days stay on the public list and other catalogs are left in place`() {
        repository.replaceYear(
            2026,
            listOf(
                KoreanHoliday(20260101, 1, "신정", true, "01", SpecialDaySource.REST),
                KoreanHoliday(20260717, 1, "제헌절", false, "01", SpecialDaySource.NATIONAL),
                KoreanHoliday(20260405, 1, "식목일", false, "02", SpecialDaySource.ANNIVERSARY),
            ),
        )

        val listed = mapper.readTree(get("/holidays?year=2026").body)
        assertThat(listed.size()).isEqualTo(1)
        assertThat(listed.get(0).path("name").asString()).isEqualTo("신정")
        assertThat(listed.get(0).path("isHoliday").asBoolean()).isTrue()
        assertThat(listed.get(0).has("kind")).isFalse()
        assertThat(repository.findAll(2026, null).map { it.dateName })
            .containsExactly("신정", "식목일", "제헌절")

        repository.replaceYear(
            2026,
            listOf(KoreanHoliday(20260924, 1, "추석", true, "01")),
        )

        assertThat(repository.findAll(2026, null).map { it.dateName })
            .containsExactly("식목일", "제헌절", "추석")
        val after = mapper.readTree(get("/holidays?year=2026").body)
        assertThat(after.size()).isEqualTo(1)
        assertThat(after.get(0).path("name").asString()).isEqualTo("추석")
        assertThat(after.get(0).path("isHoliday").asBoolean()).isTrue()
    }

    @Test
    fun `empty year is an empty array`() {
        val response = get("/holidays?year=2024")

        assertThat(response.status).isEqualTo(200)
        assertThat(response.body).isEqualTo("[]")
    }

    @Test
    fun `invalid month and year are rejected`() {
        assertThat(get("/holidays?year=2026&month=13").status).isEqualTo(400)
        assertThat(get("/holidays?year=1800").status).isEqualTo(400)
        assertThat(get("/holidays").status).isEqualTo(400)
    }

    @Test
    fun `public sync is removed and admin sync is disabled without a token`() {
        assertThat(post("/holidays/sync?year=2026").status).isEqualTo(404)

        val admin = post("/admin/holidays/sync")
        assertThat(admin.status).isEqualTo(404)
        assertThat(admin.body).contains("disabled")
    }

    @Test
    fun `ping still responds`() {
        val response = get("/ping")

        assertThat(response.status).isEqualTo(200)
        assertThat(response.body).contains("ok")
    }

    private fun get(path: String): HttpResult = exchange(HttpMethod.GET, path)

    private fun post(path: String): HttpResult = exchange(HttpMethod.POST, path)

    private fun exchange(
        method: HttpMethod,
        path: String,
    ): HttpResult =
        http.method(method).uri(path).exchange { _, response ->
            HttpResult(
                status = response.statusCode.value(),
                body = response.bodyTo(String::class.java) ?: "",
            )
        }

    private fun dates(node: tools.jackson.databind.JsonNode): List<String> =
        (0 until node.size()).map { index -> node.get(index).path("date").asString() }

    private data class HttpResult(
        val status: Int,
        val body: String,
    )
}
