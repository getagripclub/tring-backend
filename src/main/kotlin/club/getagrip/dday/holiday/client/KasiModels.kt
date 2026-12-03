package club.getagrip.dday.holiday.client

import club.getagrip.dday.holiday.domain.KoreanHoliday
import club.getagrip.dday.holiday.domain.SpecialDaySource
import java.time.LocalDate
import java.time.format.DateTimeFormatter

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
