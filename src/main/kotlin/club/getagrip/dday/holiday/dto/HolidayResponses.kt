package club.getagrip.dday.holiday.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate

data class HolidayResponse(
    val date: LocalDate,
    val name: String,
    @get:JsonProperty("isHoliday")
    @param:JsonProperty("isHoliday")
    val isHoliday: Boolean,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class HolidayYearSyncResponse(
    val year: Int,
    val status: String,
    val count: Int,
    val error: String? = null,
)

data class HolidaySyncReport(
    val years: List<HolidayYearSyncResponse>,
)
