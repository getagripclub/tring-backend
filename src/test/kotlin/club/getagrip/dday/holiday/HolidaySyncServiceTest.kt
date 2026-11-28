package club.getagrip.dday.holiday

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class HolidaySyncServiceTest {
    private val seoul = ZoneId.of("Asia/Seoul")

    @Test
    fun `year query with rows is stored without month requests`() {
        val api = FakeKasiApi { year, month, pageNo ->
            check(month == null && pageNo == 1)
            page(items = listOf(item(year, 1, 1, "신정")), totalCount = 1)
        }
        val repository = RecordingHolidayRepository()
        val service = service(api, repository, Clock.system(seoul))

        val result = service.syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.UPDATED)
        assertThat(result.count).isEqualTo(1)
        assertThat(api.calls).containsExactly(Call(2026, null, 1))
        assertThat(repository.replaced).containsExactly(
            KoreanHoliday(20260101, 1, "신정", true, "01"),
        )
    }

    @Test
    fun `pages until totalCount is reached`() {
        val api = FakeKasiApi { year, month, pageNo ->
            check(month == null)
            when (pageNo) {
                1 -> page(items = listOf(item(year, 1, 1, "신정")), totalCount = 2)
                2 -> page(items = listOf(item(year, 3, 1, "삼일절")), totalCount = 2)
                else -> error("unexpected page $pageNo")
            }
        }
        val repository = RecordingHolidayRepository()

        service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(api.calls.map { it.pageNo }).containsExactly(1, 2)
        assertThat(checkNotNull(repository.replaced).map { it.dateName }).containsExactly("신정", "삼일절")
    }

    @Test
    fun `parameter error falls back to each month`() {
        val api = FakeKasiApi { year, month, _ ->
            if (month == null) {
                errorPage(code = "10", message = "INVALID REQUEST PARAMETER ERROR.")
            } else if (month == 9) {
                page(items = listOf(item(year, 9, 24, "추석")), totalCount = 1)
            } else {
                page(items = emptyList(), totalCount = 0)
            }
        }
        val repository = RecordingHolidayRepository()

        val result = service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.UPDATED)
        assertThat(result.count).isEqualTo(1)
        assertThat(api.calls.first()).isEqualTo(Call(2026, null, 1))
        assertThat(api.calls.map { it.month }).containsExactly(
            null,
            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12,
        )
        assertThat(repository.replaced).containsExactly(
            KoreanHoliday(20260924, 1, "추석", true, "01"),
        )
    }

    @Test
    fun `empty year query leaves stored rows unchanged`() {
        val api = FakeKasiApi { _, month, _ ->
            check(month == null)
            page(items = emptyList(), totalCount = 0)
        }
        val repository = RecordingHolidayRepository()

        val result = service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.UNCHANGED)
        assertThat(result.count).isZero()
        assertThat(api.calls).containsExactly(Call(2026, null, 1))
        assertThat(repository.replaced).isNull()
    }

    @Test
    fun `xml auth error does not fall back and does not write`() {
        val api = FakeKasiApi { _, _, _ ->
            """
            <OpenAPI_ServiceResponse>
              <cmmMsgHeader>
                <returnAuthMsg>SERVICE_KEY_IS_NOT_REGISTERED_ERROR</returnAuthMsg>
                <returnReasonCode>30</returnReasonCode>
              </cmmMsgHeader>
            </OpenAPI_ServiceResponse>
            """.trimIndent()
        }
        val repository = RecordingHolidayRepository()

        val result = service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.FAILED)
        assertThat(result.error).contains("30")
        assertThat(api.calls).hasSize(1)
        assertThat(repository.replaced).isNull()
    }

    @Test
    fun `blank service key does not call the api`() {
        val api = FakeKasiApi { _, _, _ -> error("should not be called") }
        val repository = RecordingHolidayRepository()
        val service = service(api, repository, Clock.system(seoul), serviceKey = "   ")

        assertThatThrownBy { service.syncYear(2026) }
            .isInstanceOf(HolidaySyncDisabledException::class.java)
        assertThat(api.calls).isEmpty()
        assertThat(repository.replaced).isNull()
    }

    @Test
    fun `scheduled range is the seoul year through two years ahead`() {
        val clock = Clock.fixed(Instant.parse("2026-12-31T15:00:00Z"), seoul)
        val api = FakeKasiApi { year, month, _ ->
            check(month == null)
            if (year == 2028) {
                throw KasiApiException("KASI holiday API request failed (timeout)", retryable = true)
            }
            page(items = listOf(item(year, 1, 1, "신정")), totalCount = 1)
        }
        val repository = RecordingHolidayRepository()

        val results = service(api, repository, clock).syncUpcomingYears()

        assertThat(results.map { it.year }).containsExactly(2027, 2028, 2029)
        assertThat(results.map { it.status }).containsExactly(
            HolidaySyncStatus.UPDATED,
            HolidaySyncStatus.FAILED,
            HolidaySyncStatus.UPDATED,
        )
        assertThat(repository.yearsWritten).containsExactly(2027, 2029)
    }

    private fun service(
        api: KasiHolidayApi,
        repository: HolidayRepository,
        clock: Clock,
        serviceKey: String = "test-key",
    ): HolidaySyncService {
        val properties = HolidayProperties().apply { this.serviceKey = serviceKey }
        return HolidaySyncService(
            api = api,
            parser = KasiHolidayParser(tools.jackson.databind.json.JsonMapper.builder().build()),
            repository = repository,
            properties = properties,
            clock = clock,
        )
    }

    private fun item(year: Int, month: Int, day: Int, name: String): String {
        val locdate = year * 10000 + month * 100 + day
        return """
            {"dateKind":"01","dateName":"$name","isHoliday":"Y","locdate":$locdate,"seq":1}
        """.trimIndent()
    }

    private fun page(items: List<String>, totalCount: Int): String {
        val itemsJson = when (items.size) {
            0 -> "\"\""
            1 -> """{"item":${items.single()}}"""
            else -> """{"item":[${items.joinToString(",")}]}"""
        }
        return """
            {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":$itemsJson,"numOfRows":100,"pageNo":1,"totalCount":$totalCount}}}
        """.trimIndent()
    }

    private fun errorPage(code: String, message: String): String =
        """{"response":{"header":{"resultCode":"$code","resultMsg":"$message"}}}"""

    private data class Call(val year: Int, val month: Int?, val pageNo: Int)

    private class FakeKasiApi(
        private val handler: (year: Int, month: Int?, pageNo: Int) -> String,
    ) : KasiHolidayApi {
        val calls = mutableListOf<Call>()

        override fun fetchRestDeInfo(year: Int, month: Int?, pageNo: Int): String {
            calls += Call(year, month, pageNo)
            return handler(year, month, pageNo)
        }
    }

    private class RecordingHolidayRepository : HolidayRepository {
        var replaced: List<KoreanHoliday>? = null

        val yearsWritten = mutableListOf<Int>()

        override fun replaceYear(year: Int, holidays: List<KoreanHoliday>) {
            yearsWritten += year
            replaced = holidays
        }

        override fun find(year: Int, month: Int?): List<KoreanHoliday> = emptyList()
    }
}
