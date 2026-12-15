package club.getagrip.dday.dday

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

enum class DdayRepeat {
    NONE,
    WEEKLY,
    BIWEEKLY,
    MONTHLY,
    YEARLY,
}

internal fun StoredDday.durationDays(): Long = startDate?.let { ChronoUnit.DAYS.between(it, date) } ?: 0L

internal fun StoredDday.occurrences(
    from: LocalDate,
    to: LocalDate,
): List<StoredDday> {
    if (repeat == DdayRepeat.NONE) return listOf(this)
    val anchor = startDate ?: date
    val span = durationDays()
    val first = maxOf(from.minusDays(span), anchor)
    if (first.isAfter(to)) return emptyList()

    val dates =
        when (repeat) {
            DdayRepeat.WEEKLY, DdayRepeat.BIWEEKLY -> {
                val interval = if (repeat == DdayRepeat.WEEKLY) 7L else 14L
                val days = ChronoUnit.DAYS.between(anchor, first)
                val firstOccurrence = first.plusDays((interval - days % interval) % interval)
                generateSequence(firstOccurrence) { it.plusDays(interval) }.takeWhile { !it.isAfter(to) }
            }

            DdayRepeat.MONTHLY, DdayRepeat.YEARLY -> {
                generateSequence(YearMonth.from(first)) { it.plusMonths(1) }
                    .takeWhile { it <= YearMonth.from(to) }
                    .filter { repeat != DdayRepeat.YEARLY || it.month == anchor.month }
                    .filter { it.isValidDay(anchor.dayOfMonth) }
                    .map { it.atDay(anchor.dayOfMonth) }
                    .filter { it >= first && it <= to }
            }

            DdayRepeat.NONE -> {
                error("Non-repeating dates were handled above")
            }
        }
    return dates
        .map { occurrence -> copy(startDate = startDate?.let { occurrence }, date = occurrence.plusDays(span)) }
        .toList()
}
