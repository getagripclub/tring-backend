package club.getagrip.dday.schedule.controller

import club.getagrip.dday.auth.config.BEARER_SCHEME
import club.getagrip.dday.schedule.dto.HomeResponse
import club.getagrip.dday.schedule.service.HomeService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@Tag(name = "Home")
class HomeController(
    private val home: HomeService,
) {
    @GetMapping("/home")
    @Operation(
        summary = "Load the signed-in home screen",
        description =
            "Returns the current user together with that month's D-Days and special days. " +
                "year and month are optional and default to today in Asia/Seoul. " +
                "Sending only one of them is rejected. The same items remain available from " +
                "GET /users/me and GET /schedules.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun home(
        @Parameter(description = "Calendar year, from 1900 through 2100. Defaults to today in Asia/Seoul.")
        @RequestParam(required = false)
        year: Int?,
        @Parameter(description = "Month, from 1 through 12. Defaults to today in Asia/Seoul.")
        @RequestParam(required = false)
        month: Int?,
    ): HomeResponse = home.home(year, month)
}
