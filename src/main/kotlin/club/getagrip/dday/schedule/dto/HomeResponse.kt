package club.getagrip.dday.schedule.dto

import club.getagrip.dday.auth.dto.UserResponse

data class HomeResponse(
    val user: UserResponse,
    val schedule: ScheduleResponse,
)
