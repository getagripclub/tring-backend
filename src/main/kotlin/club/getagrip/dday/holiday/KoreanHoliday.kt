package club.getagrip.dday.holiday

data class KoreanHoliday(
    val locdate: Int,
    val seq: Int,
    val dateName: String,
    val isHoliday: Boolean,
    val dateKind: String,
)

data class KasiHolidayPage(
    val items: List<KoreanHoliday>,
    val pageNo: Int,
    val numOfRows: Int,
    val totalCount: Int,
)

class KasiApiException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class HolidaySyncDisabledException(
    message: String,
) : RuntimeException(message)
