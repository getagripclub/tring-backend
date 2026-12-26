package club.getagrip.tring.holiday

import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class KoreanHoliday(
    val locdate: Int,
    val seq: Int,
    val dateName: String,
    val isHoliday: Boolean,
    val dateKind: String,
    val source: SpecialDaySource = SpecialDaySource.REST,
)

/**
 * Which KASI catalog a row came from.
 * [kind] is the value returned to schedule clients.
 */
enum class SpecialDaySource(
    val kind: String,
) {
    REST("rest"),
    NATIONAL("national"),
    ANNIVERSARY("anniversary"),
    ;

    companion object {
        fun fromStored(value: String): SpecialDaySource =
            entries.firstOrNull { it.kind == value }
                ?: throw IllegalArgumentException("Unknown special-day source: $value")
    }
}

enum class KasiOperation(
    val path: String,
    val source: SpecialDaySource,
) {
    REST("getRestDeInfo", SpecialDaySource.REST),
    NATIONAL("getHoliDeInfo", SpecialDaySource.NATIONAL),
    ANNIVERSARY("getAnniversaryInfo", SpecialDaySource.ANNIVERSARY),
}

data class KasiHolidayPage(
    val items: List<KoreanHoliday>,
    val pageNo: Int,
    val numOfRows: Int,
    val totalCount: Int,
)

class KasiApiException(
    message: String,
    cause: Throwable? = null,
    val retryable: Boolean = false,
) : RuntimeException(message, cause)

enum class HolidaySyncStatus {
    UPDATED,
    UNCHANGED,
    FAILED,
}

data class HolidayYearSync(
    val year: Int,
    val status: HolidaySyncStatus,
    val count: Int = 0,
    val error: String? = null,
)

class HolidaySyncDisabledException(
    message: String,
) : RuntimeException(message)

internal fun KoreanHoliday.observedOn(): LocalDate = LocalDate.parse(locdate.toString(), DateTimeFormatter.BASIC_ISO_DATE)

/**
 * One row per date and name. The same day is often returned by more than one
 * catalog (삼일절 is both a rest day and a national holiday). A rest-day row wins
 * so GET /holidays stays the public day-off list. isHoliday is true when any
 * catalog says the day is off.
 */
internal fun List<KoreanHoliday>.deduped(): List<KoreanHoliday> {
    val merged = linkedMapOf<Pair<Int, String>, KoreanHoliday>()
    for (holiday in this) {
        val key = holiday.locdate to holiday.dateName
        val existing = merged[key]
        merged[key] = if (existing == null) holiday else mergeSpecialDays(existing, holiday)
    }
    return merged.values.sortedWith(compareBy({ it.locdate }, { it.seq }, { it.dateName }))
}

private fun mergeSpecialDays(
    current: KoreanHoliday,
    incoming: KoreanHoliday,
): KoreanHoliday {
    val winner = if (sourceRank(current) <= sourceRank(incoming)) current else incoming
    return winner.copy(
        seq = minOf(current.seq, incoming.seq),
        isHoliday = current.isHoliday || incoming.isHoliday,
    )
}

private fun sourceRank(holiday: KoreanHoliday): Int =
    when (holiday.source) {
        SpecialDaySource.REST -> 0
        SpecialDaySource.NATIONAL -> 1
        SpecialDaySource.ANNIVERSARY -> 2
    }
