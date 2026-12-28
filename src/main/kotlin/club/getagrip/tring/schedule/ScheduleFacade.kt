package club.getagrip.tring.schedule

import club.getagrip.tring.auth.AuthService
import club.getagrip.tring.dday.DdayService
import club.getagrip.tring.holiday.CalendarPeriodProblem
import club.getagrip.tring.holiday.HOLIDAY_YEAR_MAX
import club.getagrip.tring.holiday.HOLIDAY_YEAR_MIN
import club.getagrip.tring.holiday.HolidayQueryService
import club.getagrip.tring.holiday.InvalidCalendarPeriodException
import club.getagrip.tring.holiday.KoreanHoliday
import club.getagrip.tring.holiday.observedOn
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class ScheduleFacade(
    private val ddays: DdayService,
    private val holidays: HolidayQueryService,
    private val auth: AuthService,
) {
    @Transactional(readOnly = true)
    fun month(
        year: Int?,
        month: Int?,
    ): ScheduleResponse {
        val errors = mutableListOf<CalendarPeriodProblem>()
        val checkedYear = validatedYear(year, errors)
        val checkedMonth = validatedMonth(month, errors)
        if (errors.isNotEmpty() || checkedYear == null || checkedMonth == null) {
            throw InvalidCalendarPeriodException(errors)
        }
        val start = LocalDate.of(checkedYear, checkedMonth, 1)
        val end = start.withDayOfMonth(start.lengthOfMonth())
        val userId = auth.currentUser().id
        return ScheduleResponse(
            year = checkedYear,
            month = checkedMonth,
            ddays = ddays.listOwnedBetween(userId, start, end),
            holidays =
                holidays
                    .listSpecialDays(checkedYear, checkedMonth)
                    .map { it.toScheduleHoliday() }
                    .sortedWith(compareBy({ it.date }, { it.name }, { it.kind })),
        )
    }

    private fun validatedYear(
        year: Int?,
        errors: MutableList<CalendarPeriodProblem>,
    ): Int? {
        if (year == null) {
            errors += CalendarPeriodProblem.YEAR_REQUIRED
            return null
        }
        if (year !in HOLIDAY_YEAR_MIN..HOLIDAY_YEAR_MAX) {
            errors += CalendarPeriodProblem.YEAR_OUT_OF_RANGE
            return null
        }
        return year
    }

    private fun validatedMonth(
        month: Int?,
        errors: MutableList<CalendarPeriodProblem>,
    ): Int? {
        if (month == null) {
            errors += CalendarPeriodProblem.MONTH_REQUIRED
            return null
        }
        if (month !in 1..12) {
            errors += CalendarPeriodProblem.MONTH_OUT_OF_RANGE
            return null
        }
        return month
    }

    private fun KoreanHoliday.toScheduleHoliday(): ScheduleHolidayResponse =
        ScheduleHolidayResponse(
            date = observedOn(),
            name = dateName,
            isHoliday = isHoliday,
            kind = source.kind,
        )
}
