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
