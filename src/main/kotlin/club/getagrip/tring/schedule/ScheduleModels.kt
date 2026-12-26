package club.getagrip.tring.schedule

import club.getagrip.tring.dday.DdayResponse
import com.fasterxml.jackson.annotation.JsonProperty
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate

data class ScheduleHolidayResponse(
    val date: LocalDate,
    val name: String,
    @get:JsonProperty("isHoliday")
    @param:JsonProperty("isHoliday")
    val isHoliday: Boolean,
    @field:Schema(
        description = "rest (public day off), national (국경일), or anniversary (기념일)",
        allowableValues = ["rest", "national", "anniversary"],
    )
    val kind: String,
)

data class ScheduleResponse(
    val year: Int,
    val month: Int,
    val ddays: List<DdayResponse>,
    val holidays: List<ScheduleHolidayResponse>,
)
