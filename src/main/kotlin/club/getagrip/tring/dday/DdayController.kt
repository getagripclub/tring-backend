package club.getagrip.tring.dday

import club.getagrip.tring.auth.BEARER_SCHEME
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest
import java.util.UUID

@RestController
@RequestMapping("/ddays")
@Tag(name = "D-Days")
class DdayController(
    private val ddays: DdayService,
) {
    @PostMapping
    @Operation(
        summary = "Create a D-Day for the signed-in user",
        description =
            "Optional recurrence defines a series. targetTime is a Korean local schedule time. " +
                "Notifications are opt-in and use midnight if time is omitted.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun create(
        @Valid @RequestBody request: DdayWriteRequest,
    ): ResponseEntity<DdayResponse> = ResponseEntity.status(HttpStatus.CREATED).body(ddays.create(request))

    @GetMapping
    @Operation(
        summary = "List one page of the signed-in user's D-Days",
        description =
            "page is zero-based and defaults to 0. size defaults to 20 and is capped at 100. " +
                "sort is field,direction. Allowed fields are date, name, createdAt, and updatedAt. " +
                "Direction is asc or desc and defaults to asc. Repeat sort to combine fields. " +
                "The default order is date ascending, then id ascending as a stable tiebreaker.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    @Parameter(
        name = "sort",
        `in` = ParameterIn.QUERY,
        required = false,
        description =
            "Sort as field,direction. Allowed fields: date, name, createdAt, updatedAt. " +
                "Direction is asc or desc (default asc). Repeat the parameter to sort by more than one field. " +
                "An unknown field is rejected. id ascending is always applied last.",
        array = ArraySchema(schema = Schema(type = "string", example = "date,asc")),
    )
    fun list(
        @Parameter(
            description = "Zero-based page index.",
            schema = Schema(type = "integer", minimum = "0", defaultValue = "0"),
        )
        @RequestParam(name = "page", defaultValue = "0")
        page: Int,
        @Parameter(
            description = "Page size. Defaults to 20. Values above 100 are capped at 100.",
            schema = Schema(type = "integer", minimum = "1", maximum = "100", defaultValue = "20"),
        )
        @RequestParam(name = "size", defaultValue = "20")
        size: Int,
        @Parameter(
            description = "Filter before counting, sorting, and pagination.",
            schema = Schema(type = "string", allowableValues = ["visible", "hidden", "all"], defaultValue = "visible"),
        )
        @RequestParam(name = "visibility", required = false)
        visibility: String?,
        @Parameter(description = "Optional owned tag ID; filters before counting, sorting, and pagination.")
        @RequestParam(name = "tagId", required = false)
        tagId: UUID?,
        request: WebRequest,
    ): DdayPageResponse {
        // List<String> would split "date,asc" on the comma. Raw values keep field and direction together.
        val sort = request.getParameterValues("sort")?.toList()
        return ddays.list(page, size, sort, visibility ?: "visible", tagId)
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun get(
        @PathVariable id: UUID,
    ): DdayResponse = ddays.get(id)

    @PutMapping("/{id}")
    @Operation(
        summary = "Replace the name and date of one of the signed-in user's D-Days",
        description = "Omit recurrence, targetTime or notificationEnabled to preserve them. Null removes recurrence or targetTime.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun replace(
        @PathVariable id: UUID,
        @Valid @RequestBody request: DdayWriteRequest,
    ): DdayResponse = ddays.update(id, request)

    @PatchMapping("/{id}")
    @Operation(
        summary = "Replace the name and date of one of the signed-in user's D-Days",
        description = "Omit recurrence, targetTime or notificationEnabled to preserve them. Null removes recurrence or targetTime.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun update(
        @PathVariable id: UUID,
        @Valid @RequestBody request: DdayWriteRequest,
    ): DdayResponse = ddays.update(id, request)

    @PatchMapping("/{id}/hide")
    @Operation(summary = "Hide one of the signed-in user's D-Days")
    @ApiResponse(responseCode = "204", description = "D-Day is hidden, including if already hidden.")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun hide(
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        ddays.hide(id)
        return ResponseEntity.noContent().build()
    }

    @PatchMapping("/{id}/show")
    @Operation(summary = "Show one of the signed-in user's D-Days")
    @ApiResponse(responseCode = "204", description = "D-Day is visible, including if already visible.")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun show(
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        ddays.show(id)
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun delete(
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        ddays.delete(id)
        return ResponseEntity.noContent().build()
    }
}
