package club.getagrip.tring.holiday

import club.getagrip.tring.error.ApiException
import org.springframework.http.HttpStatus

internal enum class CalendarPeriodProblem(
    val message: String,
) {
    YEAR_REQUIRED("year is required"),
    YEAR_OUT_OF_RANGE("year must be between $HOLIDAY_YEAR_MIN and $HOLIDAY_YEAR_MAX"),
    MONTH_REQUIRED("month is required"),
    MONTH_OUT_OF_RANGE("month must be between 1 and 12"),
}

internal class InvalidCalendarPeriodException(
    problems: List<CalendarPeriodProblem>,
) : ApiException(
        HttpStatus.BAD_REQUEST,
        problems.joinToString("; ") { it.message },
        "INVALID_CALENDAR_PERIOD",
    )

class HolidaySyncDisabledException :
    ApiException(
        HttpStatus.SERVICE_UNAVAILABLE,
        "Holiday sync is disabled",
        "HOLIDAY_SYNC_DISABLED",
    )
