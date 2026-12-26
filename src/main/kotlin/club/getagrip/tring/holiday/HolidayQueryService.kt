package club.getagrip.tring.holiday

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class HolidayQueryService(
    private val holidays: HolidayRepository,
) {
    fun listPublicHolidays(
        year: Int,
        month: Int?,
    ): List<KoreanHoliday> = holidays.find(year, month)

    fun listSpecialDays(
        year: Int,
        month: Int,
    ): List<KoreanHoliday> = holidays.findAll(year, month)
}
