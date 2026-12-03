package club.getagrip.dday.holiday.service

import club.getagrip.dday.holiday.client.KasiApiException
import club.getagrip.dday.holiday.client.KasiHolidayApi
import club.getagrip.dday.holiday.client.KasiHolidayParser
import club.getagrip.dday.holiday.client.KasiOperation
import club.getagrip.dday.holiday.config.HOLIDAY_YEAR_MAX
import club.getagrip.dday.holiday.config.HOLIDAY_YEAR_MIN
import club.getagrip.dday.holiday.config.HolidayProperties
import club.getagrip.dday.holiday.domain.KoreanHoliday
import club.getagrip.dday.holiday.domain.deduped
import club.getagrip.dday.holiday.repository.HolidayRepository
import club.getagrip.dday.holiday.repository.replaceYear
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Year

@Service
class HolidaySyncService(
    private val api: KasiHolidayApi,
    private val parser: KasiHolidayParser,
    private val repository: HolidayRepository,
    private val properties: HolidayProperties,
    private val clock: Clock,
) {
    fun syncUpcomingYears(): List<HolidayYearSync> {
        ensureEnabled()
        val start = Year.now(clock).value
        return (0..YEARS_AHEAD).map { offset -> syncYear(start + offset) }
    }

    fun syncYear(year: Int): HolidayYearSync {
        ensureEnabled()
        return try {
            if (year !in HOLIDAY_YEAR_MIN..HOLIDAY_YEAR_MAX) {
                throw IllegalArgumentException(
                    "year must be between $HOLIDAY_YEAR_MIN and $HOLIDAY_YEAR_MAX",
                )
            }
            val fetched = fetchYear(year).filter { it.locdate / 10000 == year }
            if (fetched.isEmpty()) {
                log.info("KASI returned no special days for {}; stored rows were left unchanged", year)
                return HolidayYearSync(year, HolidaySyncStatus.UNCHANGED, count = 0)
            }
            val stored = fetched.deduped()
            repository.replaceYear(year, stored, fetched.map { it.source }.toSet())
            log.info("Synced {} Korean special days for {}", stored.size, year)
            HolidayYearSync(year, HolidaySyncStatus.UPDATED, count = stored.size)
        } catch (ex: HolidaySyncDisabledException) {
            throw ex
        } catch (ex: Exception) {
            log.error("Korean holiday sync failed for {}: {}", year, ex.message)
            HolidayYearSync(year, HolidaySyncStatus.FAILED, error = ex.message ?: "sync failed")
        }
    }

    private fun ensureEnabled() {
        if (!properties.syncEnabled()) {
            throw HolidaySyncDisabledException(
                "Korean holiday sync is disabled because DATA_GO_KR_SERVICE_KEY is not set",
            )
        }
    }

    private fun fetchYear(year: Int): List<KoreanHoliday> = KasiOperation.entries.flatMap { operation -> fetchOperation(year, operation) }

    private fun fetchOperation(
        year: Int,
        operation: KasiOperation,
    ): List<KoreanHoliday> {
        try {
            val yearly = fetchAllPages(operation, year, null)
            if (yearly.isNotEmpty()) {
                return yearly
            }
            log.info("KASI {} returned no rows for {} without solMonth", operation.path, year)
            return emptyList()
        } catch (ex: KasiApiException) {
            if (!isRejectedYearQuery(ex)) {
                throw ex
            }
            log.warn(
                "KASI {} rejected a year-only query for {}: {}",
                operation.path,
                year,
                ex.message,
            )
            return (1..12).flatMap { month -> fetchAllPages(operation, year, month) }
        }
    }

    private fun fetchAllPages(
        operation: KasiOperation,
        year: Int,
        month: Int?,
    ): List<KoreanHoliday> {
        val items = mutableListOf<KoreanHoliday>()
        var page = 1
        while (page <= MAX_PAGES) {
            val parsed = parser.parse(api.fetch(operation, year, month, page))
            items += parsed.items.map { it.copy(source = operation.source) }
            if (parsed.items.isEmpty() || items.size >= parsed.totalCount) {
                return items
            }
            page += 1
        }
        throw KasiApiException("KASI ${operation.path} response for $year exceeded $MAX_PAGES pages")
    }

    private fun isRejectedYearQuery(ex: KasiApiException): Boolean {
        val message = ex.message.orEmpty()
        return message.contains("KASI API error 10:") ||
            message.contains("solMonth", ignoreCase = true)
    }

    private companion object {
        const val YEARS_AHEAD = 2
        const val MAX_PAGES = 20
        val log = LoggerFactory.getLogger(HolidaySyncService::class.java)
    }
}
