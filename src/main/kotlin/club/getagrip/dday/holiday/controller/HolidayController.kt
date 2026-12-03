package club.getagrip.dday.holiday.controller

import club.getagrip.dday.auth.config.BEARER_SCHEME
import club.getagrip.dday.holiday.client.KasiApiException
import club.getagrip.dday.holiday.config.HOLIDAY_YEAR_MAX
import club.getagrip.dday.holiday.config.HOLIDAY_YEAR_MIN
import club.getagrip.dday.holiday.domain.KoreanHoliday
import club.getagrip.dday.holiday.domain.observedOn
import club.getagrip.dday.holiday.dto.HolidayResponse
import club.getagrip.dday.holiday.dto.HolidaySyncReport
import club.getagrip.dday.holiday.dto.HolidayYearSyncResponse
import club.getagrip.dday.holiday.repository.HolidayRepository
import club.getagrip.dday.holiday.service.HolidaySyncDisabledException
import club.getagrip.dday.holiday.service.HolidaySyncService
import club.getagrip.dday.holiday.service.HolidayYearSync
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

@RestController
@Tag(name = "Holidays")
class HolidayController(
    private val repository: HolidayRepository,
    private val syncService: HolidaySyncService,
) {
    @GetMapping("/holidays")
    @Operation(summary = "List Korean public rest days stored for a year")
    fun list(
        @RequestParam year: Int,
        @RequestParam(required = false) month: Int?,
    ): List<HolidayResponse> {
        validateYear(year)
        if (month != null && month !in 1..12) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "month must be between 1 and 12")
        }
        return repository.find(year, month).map { it.toResponse() }
    }

    @PostMapping("/admin/holidays/sync")
    @Operation(
        summary = "Sync Korean public holidays",
        description = "Requires Authorization: Bearer ADMIN_API_TOKEN. A user access JWT is not accepted.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun sync(
        @RequestParam(required = false) year: Int?,
    ): HolidaySyncReport {
        val results =
            if (year == null) {
                syncService.syncUpcomingYears()
            } else {
                validateYear(year)
                listOf(syncService.syncYear(year))
            }
        return HolidaySyncReport(results.map { it.toResponse() })
    }

    private fun validateYear(year: Int) {
        if (year !in HOLIDAY_YEAR_MIN..HOLIDAY_YEAR_MAX) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "year must be between $HOLIDAY_YEAR_MIN and $HOLIDAY_YEAR_MAX",
            )
        }
    }
}

private fun HolidayYearSync.toResponse(): HolidayYearSyncResponse =
    HolidayYearSyncResponse(
        year = year,
        status = status.name.lowercase(),
        count = count,
        error = error,
    )

private fun KoreanHoliday.toResponse(): HolidayResponse =
    HolidayResponse(
        date = observedOn(),
        name = dateName,
        isHoliday = isHoliday,
    )

@RestControllerAdvice
class HolidayExceptionHandler {
    @ExceptionHandler(HolidaySyncDisabledException::class)
    fun disabled(ex: HolidaySyncDisabledException): ResponseEntity<Map<String, String>> =
        ResponseEntity
            .status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(mapOf("error" to (ex.message ?: "Holiday sync is disabled")))

    @ExceptionHandler(KasiApiException::class)
    fun kasi(ex: KasiApiException): ResponseEntity<Map<String, String>> =
        ResponseEntity
            .status(HttpStatus.BAD_GATEWAY)
            .body(mapOf("error" to (ex.message ?: "KASI holiday API request failed")))
}
