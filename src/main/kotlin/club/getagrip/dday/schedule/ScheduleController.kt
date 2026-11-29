package club.getagrip.dday.schedule

import club.getagrip.dday.auth.BEARER_SCHEME
import club.getagrip.dday.dday.DdayResponse
import com.fasterxml.jackson.annotation.JsonProperty
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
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

@RestController
@Tag(name = "Schedules")
class ScheduleController(
    private val schedules: ScheduleService,
) {
    @GetMapping("/schedules")
    @Operation(
        summary = "List the signed-in user's D-Days and special days for one month",
        description =
            "Returns every D-Day owned by the caller whose date falls in the month, " +
                "and every stored special day in that month: public rest days, national holidays, " +
                "and anniversaries. Holidays are sorted by date. Each holiday has isHoliday " +
                "(true when the day is a day off) and kind (rest, national, or anniversary). " +
                "There is no paging. year is required and must be from 1900 through 2100. " +
                "month is required and must be from 1 through 12.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun list(
        @Parameter(description = "Calendar year, from 1900 through 2100", required = true)
        @RequestParam(required = false)
        year: Int?,
        @Parameter(description = "Month, from 1 through 12", required = true)
        @RequestParam(required = false)
        month: Int?,
    ): ScheduleResponse = schedules.month(year, month)
}
