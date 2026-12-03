package club.getagrip.dday.holiday.config

import org.springframework.boot.context.properties.ConfigurationProperties

internal const val HOLIDAY_YEAR_MIN = 1900
internal const val HOLIDAY_YEAR_MAX = 2100

@ConfigurationProperties(prefix = "dday.holidays")
class HolidayProperties {
    var serviceKey: String = ""
    var baseUrl: String = DEFAULT_BASE_URL
    var syncCron: String = "0 0 0 * * *"
    var numOfRows: Int = 100

    fun syncEnabled(): Boolean = serviceKey.trim().isNotEmpty()

    companion object {
        const val DEFAULT_BASE_URL =
            "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService"
    }
}
