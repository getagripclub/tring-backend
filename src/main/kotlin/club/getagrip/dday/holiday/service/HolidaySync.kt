package club.getagrip.dday.holiday.service

import java.time.LocalDate
import java.time.format.DateTimeFormatter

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
