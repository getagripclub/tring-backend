package club.getagrip.tring.schedule

import club.getagrip.tring.auth.AuthRejectedException
import club.getagrip.tring.auth.AuthService
import club.getagrip.tring.dday.DdayService
import club.getagrip.tring.holiday.HOLIDAY_YEAR_MAX
import club.getagrip.tring.holiday.HOLIDAY_YEAR_MIN
import club.getagrip.tring.holiday.HolidayQueryService
import club.getagrip.tring.holiday.KoreanHoliday
import club.getagrip.tring.holiday.observedOn
import org.springframework.http.HttpStatus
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
        val errors = mutableListOf<String>()
        val checkedYear = validatedYear(year, errors)
        val checkedMonth = validatedMonth(month, errors)
        if (errors.isNotEmpty() || checkedYear == null || checkedMonth == null) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, errors.joinToString("; "))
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
        errors: MutableList<String>,
    ): Int? {
        if (year == null) {
            errors += "year is required"
            return null
        }
        if (year !in HOLIDAY_YEAR_MIN..HOLIDAY_YEAR_MAX) {
            errors += "year must be between $HOLIDAY_YEAR_MIN and $HOLIDAY_YEAR_MAX"
            return null
        }
        return year
    }

    private fun validatedMonth(
        month: Int?,
        errors: MutableList<String>,
    ): Int? {
        if (month == null) {
            errors += "month is required"
            return null
        }
        if (month !in 1..12) {
            errors += "month must be between 1 and 12"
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
