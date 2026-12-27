package club.getagrip.tring.holiday

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class HolidaySyncServiceTest {
    private val seoul = ZoneId.of("Asia/Seoul")

    @Test
    fun `year query with rows is stored without month requests`() {
        val api =
            FakeKasiApi { _, year, month, pageNo ->
                check(month == null && pageNo == 1)
                page(items = listOf(item(year, 1, 1, "신정")), totalCount = 1)
            }
        val repository = RecordingHolidayRepository()
        val service = service(api, repository, Clock.system(seoul))

        val result = service.syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.UPDATED)
        assertThat(result.count).isEqualTo(1)
        assertThat(api.calls.map { it.operation }).containsExactly(
            KasiOperation.REST,
            KasiOperation.NATIONAL,
            KasiOperation.ANNIVERSARY,
        )
        assertThat(api.calls.map { it.month }).containsOnly(null)
        assertThat(repository.replaced).containsExactly(
            KoreanHoliday(20260101, 1, "신정", true, "01", SpecialDaySource.REST),
        )
        assertThat(repository.refreshedSources).containsExactlyInAnyOrder(
            SpecialDaySource.REST,
            SpecialDaySource.NATIONAL,
            SpecialDaySource.ANNIVERSARY,
        )
    }

    @Test
    fun `rest national and anniversary rows are stored and overlapping names collapse`() {
        val api =
            FakeKasiApi { operation, year, month, pageNo ->
                check(month == null && pageNo == 1)
                when (operation) {
                    KasiOperation.REST -> {
                        page(
                            items =
                                listOf(
                                    item(year, 1, 1, "신정"),
                                    item(year, 3, 1, "삼일절"),
                                ),
                            totalCount = 2,
                        )
                    }

                    KasiOperation.NATIONAL -> {
                        page(
                            items =
                                listOf(
                                    item(year, 3, 1, "삼일절"),
                                    item(year, 7, 17, "제헌절", holiday = false),
                                ),
                            totalCount = 2,
                        )
                    }

                    KasiOperation.ANNIVERSARY -> {
                        page(
                            items = listOf(item(year, 4, 5, "식목일", holiday = false, kind = "02")),
                            totalCount = 1,
                        )
                    }
                }
            }
        val repository = RecordingHolidayRepository()

        val result = service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.UPDATED)
        assertThat(result.count).isEqualTo(4)
        assertThat(repository.replaced).containsExactly(
            KoreanHoliday(20260101, 1, "신정", true, "01", SpecialDaySource.REST),
            KoreanHoliday(20260301, 1, "삼일절", true, "01", SpecialDaySource.REST),
            KoreanHoliday(20260405, 1, "식목일", false, "02", SpecialDaySource.ANNIVERSARY),
            KoreanHoliday(20260717, 1, "제헌절", false, "01", SpecialDaySource.NATIONAL),
        )
    }

    @Test
    fun `a day off wins when catalogs disagree`() {
        val merged =
            listOf(
                KoreanHoliday(20260606, 1, "현충일", true, "01", SpecialDaySource.REST),
                KoreanHoliday(20260606, 2, "현충일", false, "02", SpecialDaySource.ANNIVERSARY),
            ).deduped()

        assertThat(merged).containsExactly(
            KoreanHoliday(20260606, 1, "현충일", true, "01", SpecialDaySource.REST),
        )
    }

    @Test
    fun `pages until totalCount is reached`() {
        val api =
            FakeKasiApi { operation, year, month, pageNo ->
                check(month == null)
                if (operation != KasiOperation.REST) {
                    return@FakeKasiApi page(items = emptyList(), totalCount = 0)
                }
                when (pageNo) {
                    1 -> page(items = listOf(item(year, 1, 1, "신정")), totalCount = 2)
                    2 -> page(items = listOf(item(year, 3, 1, "삼일절")), totalCount = 2, pageNo = 2)
                    else -> error("unexpected page $pageNo")
                }
            }
        val repository = RecordingHolidayRepository()

        service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(api.calls.filter { it.operation == KasiOperation.REST }.map { it.pageNo })
            .containsExactly(1, 2)
        assertThat(api.calls.map { it.operation }).containsExactly(
            KasiOperation.REST,
            KasiOperation.REST,
            KasiOperation.NATIONAL,
            KasiOperation.ANNIVERSARY,
        )
        assertThat(checkNotNull(repository.replaced).map { it.dateName }).containsExactly("신정", "삼일절")
    }

    @Test
    fun `incomplete and inconsistent upstream pages preserve stored holidays`() {
        val first = item(2026, 1, 1, "신정")
        val second = item(2026, 3, 1, "삼일절")
        val invalidPages =
            listOf(
                page(emptyList(), totalCount = 2, pageNo = 2),
                page(listOf(second), totalCount = 1, pageNo = 2),
                page(listOf(second), totalCount = 2, pageNo = 1),
                page(listOf(first), totalCount = 2, pageNo = 2),
                page(listOf(item(2027, 3, 1, "삼일절")), totalCount = 2, pageNo = 2),
            )
        for (invalid in invalidPages) {
            val api =
                FakeKasiApi { _, _, _, pageNo ->
                    if (pageNo == 1) page(listOf(first), totalCount = 2) else invalid
                }
            val repository = RecordingHolidayRepository()
            val result = service(api, repository, Clock.system(seoul)).syncYear(2026)
            assertThat(result.status).isEqualTo(HolidaySyncStatus.FAILED)
            assertThat(repository.replaced).isNull()
        }
    }

    @Test
    fun `duplicate rows in one page or missing metadata preserve the stored year`() {
        val first = item(2026, 1, 1, "신정")
        val invalid =
            listOf(
                page(listOf(first, first), totalCount = 2),
                page(listOf(first), totalCount = 1).replace(",\"totalCount\":1", ""),
                page(listOf(first), totalCount = 1).replace("\"totalCount\":1", "\"totalCount\":1.9"),
                page(listOf(first), totalCount = 1).replace("\"totalCount\":1", "\"totalCount\":2147483648"),
                page(listOf(first), totalCount = 1).replace(",\"pageNo\":1", ""),
            )
        for (response in invalid) {
            val api = FakeKasiApi { _, _, _, _ -> response }
            val repository = RecordingHolidayRepository()
            val result = service(api, repository, Clock.system(seoul)).syncYear(2026)
            assertThat(result.status).isEqualTo(HolidaySyncStatus.FAILED)
            assertThat(repository.replaced).isNull()
        }
    }

    @Test
    fun `parameter error falls back to each month`() {
        val api =
            FakeKasiApi { operation, year, month, _ ->
                if (operation != KasiOperation.REST) {
                    return@FakeKasiApi page(items = emptyList(), totalCount = 0)
                }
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
        assertThat(api.calls.filter { it.operation == KasiOperation.REST }.map { it.month }).containsExactly(
            null,
            1,
            2,
            3,
            4,
            5,
            6,
            7,
            8,
            9,
            10,
            11,
            12,
        )
        assertThat(api.calls.filter { it.operation != KasiOperation.REST }.map { it.month }).containsOnly(null)
        assertThat(repository.replaced).containsExactly(
            KoreanHoliday(20260924, 1, "추석", true, "01", SpecialDaySource.REST),
        )
        assertThat(repository.refreshedSources).containsExactly(SpecialDaySource.REST)
    }

    @Test
    fun `empty year query leaves stored rows unchanged`() {
        val api =
            FakeKasiApi { _, _, month, _ ->
                check(month == null)
                page(items = emptyList(), totalCount = 0)
            }
        val repository = RecordingHolidayRepository()

        val result = service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.UNCHANGED)
        assertThat(result.count).isZero()
        assertThat(api.calls.map { it.operation }).containsExactly(
            KasiOperation.REST,
            KasiOperation.NATIONAL,
            KasiOperation.ANNIVERSARY,
        )
        assertThat(repository.replaced).isNull()
    }

    @Test
    fun `xml auth error does not fall back and does not write`() {
        val api =
            FakeKasiApi { _, _, _, _ ->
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
        assertThat(result.error).isEqualTo("KASI holiday API request failed")
        assertThat(api.calls).hasSize(1)
        assertThat(api.calls.single().operation).isEqualTo(KasiOperation.REST)
        assertThat(repository.replaced).isNull()
    }

    @Test
    fun `a later catalog failure does not write a partial year`() {
        val api =
            FakeKasiApi { operation, year, month, _ ->
                check(month == null)
                when (operation) {
                    KasiOperation.REST -> page(items = listOf(item(year, 1, 1, "신정")), totalCount = 1)
                    KasiOperation.NATIONAL -> throw KasiApiException("KASI API error 30: SERVICE_KEY")
                    KasiOperation.ANNIVERSARY -> error("should not be called")
                }
            }
        val repository = RecordingHolidayRepository()

        val result = service(api, repository, Clock.system(seoul)).syncYear(2026)

        assertThat(result.status).isEqualTo(HolidaySyncStatus.FAILED)
        assertThat(repository.replaced).isNull()
        assertThat(api.calls.map { it.operation }).containsExactly(KasiOperation.REST, KasiOperation.NATIONAL)
    }

    @Test
    fun `blank service key does not call the api`() {
        val api = FakeKasiApi { _, _, _, _ -> error("should not be called") }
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
        val api =
            FakeKasiApi { operation, year, month, _ ->
                check(month == null)
                if (year == 2028) {
                    throw KasiApiException("KASI holiday API request failed (timeout)", retryable = true)
                }
                if (operation != KasiOperation.REST) {
                    return@FakeKasiApi page(items = emptyList(), totalCount = 0)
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
            parser =
                KasiHolidayParser(
                    tools.jackson.databind.json.JsonMapper
                        .builder()
                        .build(),
                ),
            repository = repository,
            properties = properties,
            clock = clock,
        )
    }

    private fun item(
        year: Int,
        month: Int,
        day: Int,
        name: String,
        holiday: Boolean = true,
        kind: String = "01",
    ): String {
        val locdate = year * 10000 + month * 100 + day
        val flag = if (holiday) "Y" else "N"
        return """
            {"dateKind":"$kind","dateName":"$name","isHoliday":"$flag","locdate":$locdate,"seq":1}
            """.trimIndent()
    }

    private fun page(
        items: List<String>,
        totalCount: Int,
        pageNo: Int = 1,
    ): String {
        val itemsJson =
            when (items.size) {
                0 -> "\"\""
                1 -> """{"item":${items.single()}}"""
                else -> """{"item":[${items.joinToString(",")}]}"""
            }
        return """
            {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":$itemsJson,"numOfRows":100,"pageNo":$pageNo,"totalCount":$totalCount}}}
            """.trimIndent()
    }

    private fun errorPage(
        code: String,
        message: String,
    ): String = """{"response":{"header":{"resultCode":"$code","resultMsg":"$message"}}}"""

    private data class Call(
        val operation: KasiOperation,
        val year: Int,
        val month: Int?,
        val pageNo: Int,
    )

    private class FakeKasiApi(
        private val handler: (operation: KasiOperation, year: Int, month: Int?, pageNo: Int) -> String,
    ) : KasiHolidayApi {
        val calls = mutableListOf<Call>()

        override fun fetch(
            operation: KasiOperation,
            year: Int,
            month: Int?,
            pageNo: Int,
        ): String {
            calls += Call(operation, year, month, pageNo)
            return handler(operation, year, month, pageNo)
        }
    }

    private class RecordingHolidayRepository : HolidayRepository {
        var replaced: List<KoreanHoliday>? = null
        var refreshedSources: Set<SpecialDaySource> = emptySet()

        val yearsWritten = mutableListOf<Int>()

        override fun replaceYear(
            year: Int,
            holidays: List<KoreanHoliday>,
            refreshedSources: Set<SpecialDaySource>,
        ) {
            yearsWritten += year
            replaced = holidays
            this.refreshedSources = refreshedSources
        }

        override fun find(
            year: Int,
            month: Int?,
        ): List<KoreanHoliday> = emptyList()

        override fun findAll(
            year: Int,
            month: Int?,
        ): List<KoreanHoliday> = emptyList()
    }
}
