package club.getagrip.dday.holiday

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.http.HttpMethod
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "dday.holidays.service-key=test-key",
        "dday.holidays.http-client=false",
    ],
)
class HolidaySyncEndpointTest(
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
    fun `sync stores the year returned by KASI`() {
        val synced = exchange(HttpMethod.POST, "/holidays/sync?year=2026")
        assertThat(synced.status).isEqualTo(200)
        val syncBody = mapper.readTree(synced.body)
        assertThat(syncBody.path("year").asInt()).isEqualTo(2026)
        assertThat(syncBody.path("count").asInt()).isEqualTo(1)

        val listed = exchange(HttpMethod.GET, "/holidays?year=2026")
        val items = mapper.readTree(listed.body)
        assertThat(items.size()).isEqualTo(1)
        assertThat(items.get(0).path("date").asString()).isEqualTo("2026-01-01")
        assertThat(items.get(0).path("name").asString()).isEqualTo("신정")
        assertThat(items.get(0).path("isHoliday").asBoolean()).isTrue()
    }

    private fun exchange(method: HttpMethod, path: String): HttpResult =
        http.method(method).uri(path).exchange { _, response ->
            HttpResult(
                status = response.statusCode.value(),
                body = response.bodyTo(String::class.java) ?: "",
            )
        }

    private data class HttpResult(val status: Int, val body: String)

    @TestConfiguration
    class FakeKasiConfig {
        @Bean
        fun kasiHolidayApi(): KasiHolidayApi = KasiHolidayApi { year, month, pageNo ->
            check(month == null) { "expected a year-only fetch, was month=$month page=$pageNo" }
            check(pageNo == 1)
            """
            {
              "response": {
                "header": {"resultCode": "00", "resultMsg": "NORMAL SERVICE."},
                "body": {
                  "items": {
                    "item": {
                      "dateKind": "01",
                      "dateName": "신정",
                      "isHoliday": "Y",
                      "locdate": ${year}0101,
                      "seq": 1
                    }
                  },
                  "numOfRows": 100,
                  "pageNo": 1,
                  "totalCount": 1
                }
              }
            }
            """.trimIndent()
        }
    }
}
