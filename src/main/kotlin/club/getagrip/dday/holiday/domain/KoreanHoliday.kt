package club.getagrip.dday.holiday.domain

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

internal fun KoreanHoliday.observedOn(): LocalDate = LocalDate.parse(locdate.toString(), DateTimeFormatter.BASIC_ISO_DATE)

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
