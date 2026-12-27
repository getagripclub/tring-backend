package club.getagrip.tring.holiday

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
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "tring.holidays.service-key=test-key",
        "tring.holidays.http-client=false",
        "tring.admin.token=test-admin-token",
        "spring.main.allow-bean-definition-overriding=true",
    ],
)
class HolidaySyncEndpointTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val kasi: ScriptedKasi,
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
        kasi.calls.clear()
        kasi.response = { _, year, month, pageNo ->
            check(month == null) { "expected a year-only fetch, was month=$month page=$pageNo" }
            check(pageNo == 1)
            holidayJson(year)
        }
    }

    @Test
    fun `admin sync stores one year`() {
        val synced = post("/admin/holidays/sync?year=2026", TOKEN)
        assertThat(synced.status).isEqualTo(200)
        val year = mapper.readTree(synced.body).path("years").get(0)
        assertThat(year.path("year").asInt()).isEqualTo(2026)
        assertThat(year.path("status").asString()).isEqualTo("updated")
        assertThat(year.path("count").asInt()).isEqualTo(1)
        assertThat(kasi.calls.map { it.year }).containsExactly(2026, 2026, 2026)
        assertThat(kasi.calls.map { it.operation }).containsExactly(
            KasiOperation.REST,
            KasiOperation.NATIONAL,
            KasiOperation.ANNIVERSARY,
        )

        val item = mapper.readTree(get("/holidays?year=2026").body).get(0)
        assertThat(item.path("date").asString()).isEqualTo("2026-01-01")
        assertThat(item.path("name").asString()).isEqualTo("신정")
        assertThat(item.path("isHoliday").asBoolean()).isTrue()
    }

    @Test
    fun `admin sync without a year covers the seoul year through two years ahead`() {
        val synced = post("/admin/holidays/sync", TOKEN)
        assertThat(synced.status).isEqualTo(200)
        val years = mapper.readTree(synced.body).path("years")
        assertThat(years.texts { it.path("year").asInt().toString() }).containsExactly("2026", "2027", "2028")
        assertThat(years.texts { it.path("status").asString() }).containsExactly("updated", "updated", "updated")
        assertThat(kasi.calls.map { it.year }).containsExactly(
            2026,
            2026,
            2026,
            2027,
            2027,
            2027,
            2028,
            2028,
            2028,
        )
    }

    @Test
    fun `empty response leaves the stored year untouched`() {
        insert(20260101, "기존")
        kasi.response = { _, _, month, _ ->
            check(month == null)
            EMPTY_PAGE
        }

        val synced = post("/admin/holidays/sync?year=2026", TOKEN)
        val year = mapper.readTree(synced.body).path("years").get(0)
        assertThat(year.path("status").asString()).isEqualTo("unchanged")
        assertThat(year.path("count").asInt()).isZero()

        val items = mapper.readTree(get("/holidays?year=2026").body)
        assertThat(items.size()).isEqualTo(1)
        assertThat(items.get(0).path("name").asString()).isEqualTo("기존")
    }

    @Test
    fun `incomplete catalog response does not delete stored records`() {
        insert(20260301, "기존")
        kasi.response = { _, year, _, pageNo ->
            if (pageNo == 1) {
                holidayJson(year).replace("\"totalCount\": 1", "\"totalCount\": 2")
            } else {
                EMPTY_PAGE
            }
        }
        val synced = post("/admin/holidays/sync?year=2026", TOKEN)
        val result = mapper.readTree(synced.body).path("years").get(0)
        assertThat(result.path("status").asString()).isEqualTo("failed")
        val items = mapper.readTree(get("/holidays?year=2026").body)
        assertThat(items.size()).isEqualTo(1)
        assertThat(items.get(0).path("name").asString()).isEqualTo("기존")
    }

    @Test
    fun `a failed year is reported and its stored rows stay`() {
        insert(20270101, "기존")
        kasi.response = { _, year, month, pageNo ->
            check(month == null && pageNo == 1)
            if (year == 2027) {
                throw KasiApiException("private-upstream-marker", retryable = true)
            }
            holidayJson(year)
        }

        val synced = post("/admin/holidays/sync", TOKEN)
        assertThat(synced.status).isEqualTo(200)
        val years = mapper.readTree(synced.body).path("years")
        assertThat(years.texts { it.path("status").asString() }).containsExactly("updated", "failed", "updated")
        assertThat(years.get(1).path("error").asString()).isEqualTo("KASI holiday API request failed")
        assertThat(synced.body).doesNotContain("private-upstream-marker")

        assertThat(
            mapper
                .readTree(get("/holidays?year=2027").body)
                .get(0)
                .path("name")
                .asString(),
        ).isEqualTo("기존")
        assertThat(
            mapper
                .readTree(get("/holidays?year=2026").body)
                .get(0)
                .path("name")
                .asString(),
        ).isEqualTo("신정")
        assertThat(
            mapper
                .readTree(get("/holidays?year=2028").body)
                .get(0)
                .path("name")
                .asString(),
        ).isEqualTo("신정")
    }

    @Test
    fun `missing or wrong token is rejected`() {
        assertThat(post("/admin/holidays/sync", token = null).status).isEqualTo(401)
        assertThat(post("/admin/holidays/sync", token = "wrong-token").status).isEqualTo(401)
        assertThat(kasi.calls).isEmpty()
    }

    @Test
    fun `national holidays and anniversaries are stored without joining the rest-day list`() {
        insert(20260405, "옛 식목일", source = "anniversary")
        kasi.response = { operation, year, month, pageNo ->
            check(year == 2026 && month == null && pageNo == 1)
            when (operation) {
                KasiOperation.REST -> {
                    holidayJson(year)
                }

                KasiOperation.NATIONAL -> {
                    page(
                        item(20260301, "삼일절", holiday = true),
                        item(20260717, "제헌절", holiday = false),
                    )
                }

                KasiOperation.ANNIVERSARY -> {
                    EMPTY_PAGE
                }
            }
        }

        val synced = post("/admin/holidays/sync?year=2026", TOKEN)
        val year = mapper.readTree(synced.body).path("years").get(0)
        assertThat(year.path("status").asString()).isEqualTo("updated")
        assertThat(year.path("count").asInt()).isEqualTo(3)

        val restDays = mapper.readTree(get("/holidays?year=2026").body)
        assertThat(restDays.size()).isEqualTo(1)
        assertThat(restDays.get(0).path("name").asString()).isEqualTo("신정")
        assertThat(restDays.get(0).has("kind")).isFalse()
        assertThat(mapper.readTree(get("/holidays?year=2026&month=7").body).size()).isZero()

        val stored =
            jdbc
                .sql(
                    "SELECT date_name, is_holiday, source FROM holiday WHERE locdate BETWEEN 20260101 AND 20261231 ORDER BY locdate",
                ).query { rs, _ ->
                    Triple(rs.getString("date_name"), rs.getBoolean("is_holiday"), rs.getString("source"))
                }.list()
        assertThat(stored).containsExactly(
            Triple("신정", true, "rest"),
            Triple("삼일절", true, "national"),
            Triple("옛 식목일", false, "anniversary"),
            Triple("제헌절", false, "national"),
        )
    }

    @Test
    fun `invalid year is rejected`() {
        assertThat(post("/admin/holidays/sync?year=1899", TOKEN).status).isEqualTo(400)
        assertThat(kasi.calls).isEmpty()
    }

    private fun insert(
        locdate: Int,
        name: String,
        source: String = "rest",
    ) {
        jdbc
            .sql(
                """
                INSERT INTO holiday (locdate, seq, date_name, is_holiday, date_kind, source)
                VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).params(locdate, 1, name, false, "01", source)
            .update()
    }

    private fun JsonNode.texts(transform: (JsonNode) -> String): List<String> = iterator().asSequence().map(transform).toList()

    private fun get(path: String): HttpResult = exchange(HttpMethod.GET, path, token = null)

    private fun post(
        path: String,
        token: String?,
    ): HttpResult = exchange(HttpMethod.POST, path, token)

    private fun exchange(
        method: HttpMethod,
        path: String,
        token: String?,
    ): HttpResult =
        http
            .method(method)
            .uri(path)
            .headers { headers ->
                if (token != null) {
                    headers.set("Authorization", "Bearer $token")
                }
            }.exchange { _, response ->
                HttpResult(
                    status = response.statusCode.value(),
                    body = response.bodyTo(String::class.java) ?: "",
                )
            }

    private data class HttpResult(
        val status: Int,
        val body: String,
    )

    private companion object {
        const val TOKEN = "test-admin-token"
        const val EMPTY_PAGE =
            """{"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":"","numOfRows":100,"pageNo":1,"totalCount":0}}}"""

        fun item(
            locdate: Int,
            name: String,
            holiday: Boolean,
        ): String {
            val flag = if (holiday) "Y" else "N"
            return """
                {"dateKind":"01","dateName":"$name","isHoliday":"$flag","locdate":$locdate,"seq":1}
                """.trimIndent()
        }

        fun page(vararg items: String): String =
            """
            {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":{"item":[${items.joinToString(
                ",",
            )}]},"numOfRows":100,"pageNo":1,"totalCount":${items.size}}}}
            """.trimIndent()

        fun holidayJson(year: Int) =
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

    @TestConfiguration
    class FakeKasiConfig {
        @Bean
        fun holidayClock(): Clock = Clock.fixed(Instant.parse("2026-06-15T03:00:00Z"), ZoneId.of("Asia/Seoul"))

        @Bean
        fun kasiHolidayApi(): ScriptedKasi = ScriptedKasi()
    }
}

data class KasiCall(
    val operation: KasiOperation,
    val year: Int,
    val month: Int?,
    val pageNo: Int,
)

class ScriptedKasi : KasiHolidayApi {
    val calls = mutableListOf<KasiCall>()
    var response: (KasiOperation, Int, Int?, Int) -> String = { _, _, _, _ -> "{}" }

    override fun fetch(
        operation: KasiOperation,
        year: Int,
        month: Int?,
        pageNo: Int,
    ): String {
        calls += KasiCall(operation, year, month, pageNo)
        return response(operation, year, month, pageNo)
    }
}

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "tring.admin.token=test-admin-token",
        "tring.holidays.service-key=",
    ],
)
class AdminSyncDisabledTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http: RestClient by lazy {
        RestClient.builder().baseUrl("http://localhost:$port").build()
    }

    @Test
    fun `admin sync without a service key is unavailable`() {
        val response =
            http
                .post()
                .uri("/admin/holidays/sync")
                .header("Authorization", "Bearer test-admin-token")
                .exchange { _, incoming ->
                    incoming.statusCode.value() to (incoming.bodyTo(String::class.java) ?: "")
                }
        assertThat(response.first).isEqualTo(503)
        assertThat(response.second).contains("Holiday sync is disabled").doesNotContain("DATA_GO_KR_SERVICE_KEY")
    }
}
