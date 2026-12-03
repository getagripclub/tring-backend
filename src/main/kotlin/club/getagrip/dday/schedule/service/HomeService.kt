package club.getagrip.dday.schedule.service

import club.getagrip.dday.auth.service.AuthService
import club.getagrip.dday.schedule.dto.HomeResponse
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate

@Service
class HomeService(
    private val auth: AuthService,
    private val schedules: ScheduleService,
    @Qualifier("holidayClock") private val calendar: Clock,
) {
    @Transactional(readOnly = true)
    fun home(
        year: Int?,
        month: Int?,
    ): HomeResponse {
        val user = auth.currentUser()
        val today = LocalDate.now(calendar)
        val resolvedYear = year ?: today.year.takeIf { month == null }
        val resolvedMonth = month ?: today.monthValue.takeIf { year == null }
        return HomeResponse(
            user = user,
            schedule = schedules.month(resolvedYear, resolvedMonth),
        )
    }
}
