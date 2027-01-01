package club.getagrip.tring.holiday

import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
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
    private val moduleStatus: ModuleStatusRegistry? = null,
) {
    init {
        if (properties.syncEnabled()) {
            moduleStatus?.configure(ModuleId.HOLIDAY_SYNC, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        } else {
            moduleStatus?.configure(ModuleId.HOLIDAY_SYNC, ConfigurationState.MISSING, ConfigurationReason.MISSING_SETTING)
        }
    }

    fun syncUpcomingYears(): List<HolidayYearSync> {
        ensureEnabled()
        val start = Year.now(clock).value
        return (0..YEARS_AHEAD).map { offset -> syncYearInternal(start + offset) }.also { results ->
            report(results.any { it.status == HolidaySyncStatus.FAILED })
        }
    }

    fun syncYear(year: Int): HolidayYearSync =
        syncYearInternal(year).also { result ->
            // An invalid administrative input is not an upstream outage.
            if (year in HOLIDAY_YEAR_MIN..HOLIDAY_YEAR_MAX) report(result.status == HolidaySyncStatus.FAILED)
        }

    private fun report(failed: Boolean) {
        moduleStatus?.observe(
            ModuleId.HOLIDAY_SYNC,
            if (failed) RuntimeState.DOWN else RuntimeState.UP,
            if (failed) RuntimeReason.OPERATION_FAILED else RuntimeReason.SUCCEEDED,
        )
    }

    private fun syncYearInternal(year: Int): HolidayYearSync {
        ensureEnabled()
        return try {
            if (year !in HOLIDAY_YEAR_MIN..HOLIDAY_YEAR_MAX) {
                throw IllegalArgumentException(
                    "year must be between $HOLIDAY_YEAR_MIN and $HOLIDAY_YEAR_MAX",
                )
            }
            val fetched = fetchYear(year)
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
            val message = if (ex is KasiApiException) "KASI holiday API request failed" else "Holiday sync failed"
            log.error("Korean holiday sync failed for {} ({})", year, ex.javaClass.simpleName)
            HolidayYearSync(year, HolidaySyncStatus.FAILED, error = message)
        }
    }

    private fun ensureEnabled() {
        if (!properties.syncEnabled()) {
            throw HolidaySyncDisabledException()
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
                "KASI {} rejected a year-only query for {}",
                operation.path,
                year,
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
        val seen = mutableSetOf<KoreanHoliday>()
        var expectedTotal: Int? = null
        var page = 1
        while (page <= MAX_PAGES) {
            val parsed = parser.parse(api.fetch(operation, year, month, page))
            val total = expectedTotal ?: parsed.totalCount.also { expectedTotal = it }
            // Never replace the stored year with a partial or inconsistent upstream snapshot.
            if (parsed.pageNo != page || total < 0 || parsed.totalCount != total ||
                parsed.items.any { it.locdate / 10000 != year || (month != null && it.locdate / 100 % 100 != month) || !seen.add(it) }
            ) {
                throw KasiApiException("KASI ${operation.path} response for $year had inconsistent pagination")
            }
            items += parsed.items.map { it.copy(source = operation.source) }
            if (items.size == total) return items
            if (items.size > total || parsed.items.isEmpty()) {
                throw KasiApiException("KASI ${operation.path} response for $year was incomplete")
            }
            page += 1
        }
        throw KasiApiException("KASI ${operation.path} response for $year exceeded $MAX_PAGES pages")
    }

    private fun isRejectedYearQuery(ex: KasiApiException): Boolean {
        val message = ex.message.orEmpty()
        return message.startsWith("KASI API error 10:")
    }

    private companion object {
        const val YEARS_AHEAD = 2
        const val MAX_PAGES = 20
        val log = LoggerFactory.getLogger(HolidaySyncService::class.java)
    }
}
