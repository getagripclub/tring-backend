package club.getagrip.dday.holiday

import java.time.Clock
import java.time.Year
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class HolidaySyncService(
    private val api: KasiHolidayApi,
    private val parser: KasiHolidayParser,
    private val repository: HolidayRepository,
    private val properties: HolidayProperties,
    private val clock: Clock,
) {
    fun syncCurrentAndNextYear(): Int {
        val year = Year.now(clock).value
        return syncYear(year) + syncYear(year + 1)
    }

    fun syncYear(year: Int): Int {
        if (year !in HOLIDAY_YEAR_MIN..HOLIDAY_YEAR_MAX) {
            throw IllegalArgumentException(
                "year must be between $HOLIDAY_YEAR_MIN and $HOLIDAY_YEAR_MAX",
            )
        }
        if (!properties.syncEnabled()) {
            throw HolidaySyncDisabledException(
                "Korean holiday sync is disabled because DATA_GO_KR_SERVICE_KEY is not set",
            )
        }
        val holidays = fetchYear(year)
            .filter { it.locdate / 10000 == year }
            .associateBy { it.locdate to it.seq }
            .values
            .toList()
        repository.replaceYear(year, holidays)
        log.info("Synced {} Korean public holiday rows for {}", holidays.size, year)
        return holidays.size
    }

    private fun fetchYear(year: Int): List<KoreanHoliday> {
        val yearly = try {
            fetchAllPages(year, null)
        } catch (ex: KasiApiException) {
            if (!isRejectedYearQuery(ex)) {
                throw ex
            }
            log.warn(
                "KASI getRestDeInfo rejected a year-only query for {}: {}",
                year,
                ex.message,
            )
            return fetchByMonth(year)
        }
        if (yearly.isNotEmpty()) {
            return yearly
        }
        log.info(
            "Year-only Korean holiday query for {} returned no rows; requesting each month",
            year,
        )
        return fetchByMonth(year)
    }

    private fun fetchByMonth(year: Int): List<KoreanHoliday> =
        (1..12).flatMap { month -> fetchAllPages(year, month) }

    private fun fetchAllPages(year: Int, month: Int?): List<KoreanHoliday> {
        val items = mutableListOf<KoreanHoliday>()
        var page = 1
        while (page <= MAX_PAGES) {
            val parsed = parser.parse(api.fetchRestDeInfo(year, month, page))
            items += parsed.items
            if (parsed.items.isEmpty() || items.size >= parsed.totalCount) {
                return items
            }
            page += 1
        }
        throw KasiApiException("KASI holiday response for $year exceeded $MAX_PAGES pages")
    }

    private fun isRejectedYearQuery(ex: KasiApiException): Boolean {
        val message = ex.message.orEmpty()
        return message.contains("KASI API error 10:") ||
            message.contains("solMonth", ignoreCase = true)
    }

    private companion object {
        const val MAX_PAGES = 20
        val log = LoggerFactory.getLogger(HolidaySyncService::class.java)
    }
}
