package club.getagrip.dday.schedule.service

import club.getagrip.dday.auth.service.AuthService
import club.getagrip.dday.common.error.RequestRejectedException
import club.getagrip.dday.dday.dto.toApiResponse
import club.getagrip.dday.dday.repository.DdayRepository
import club.getagrip.dday.holiday.config.HOLIDAY_YEAR_MAX
import club.getagrip.dday.holiday.config.HOLIDAY_YEAR_MIN
import club.getagrip.dday.holiday.domain.KoreanHoliday
import club.getagrip.dday.holiday.domain.observedOn
import club.getagrip.dday.holiday.repository.HolidayRepository
import club.getagrip.dday.schedule.dto.ScheduleHolidayResponse
import club.getagrip.dday.schedule.dto.ScheduleResponse
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate

@Service
class ScheduleService(
    private val ddays: DdayRepository,
    private val holidays: HolidayRepository,
    private val auth: AuthService,
    @Qualifier("holidayClock") private val calendar: Clock,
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
            throw RequestRejectedException(HttpStatus.BAD_REQUEST, errors.joinToString("; "))
        }
        val start = LocalDate.of(checkedYear, checkedMonth, 1)
        val end = start.withDayOfMonth(start.lengthOfMonth())
        val userId = auth.currentUserId()
        return ScheduleResponse(
            year = checkedYear,
            month = checkedMonth,
            ddays = ddays.listOwnedBetween(userId, start, end).map { it.toApiResponse(calendar) },
            holidays =
                holidays
                    .findAll(checkedYear, checkedMonth)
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
