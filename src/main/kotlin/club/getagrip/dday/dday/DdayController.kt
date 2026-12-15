package club.getagrip.dday.dday

import club.getagrip.dday.auth.BEARER_SCHEME
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest
import java.util.UUID

@RestController
@Tag(name = "D-Days")
class DdayController(
    private val ddays: DdayService,
) {
    @PostMapping("/ddays")
    @Operation(summary = "Create a D-Day for the signed-in user")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun create(
        @Valid @RequestBody request: DdayWriteRequest,
    ): ResponseEntity<DdayResponse> = ResponseEntity.status(HttpStatus.CREATED).body(ddays.create(request))

    @GetMapping("/ddays")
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
            description = "Filter visibility before paging (visible by default).",
            schema = Schema(type = "string", allowableValues = ["visible", "hidden", "all"], defaultValue = "visible"),
        )
        @RequestParam(name = "visibility", required = false)
        visibility: String?,
        @Parameter(description = "Compatibility flag: include hidden rows when visibility is omitted.")
        @RequestParam(name = "includeHidden", defaultValue = "false")
        includeHidden: Boolean,
        @RequestParam(required = false)
        tagId: UUID?,
        request: WebRequest,
    ): DdayPageResponse {
        // List<String> would split "date,asc" on the comma. Raw values keep field and direction together.
        val sort = request.getParameterValues("sort")?.toList()
        return ddays.list(page, size, sort, visibility, includeHidden, tagId)
    }

    @GetMapping("/ddays/{id}")
    @Operation(summary = "Get one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun get(
        @PathVariable id: UUID,
    ): DdayResponse = ddays.get(id)

    @PutMapping("/ddays/{id}")
    @Operation(summary = "Update the name, date and optional visibility of one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun replace(
        @PathVariable id: UUID,
        @Valid @RequestBody request: DdayWriteRequest,
    ): DdayResponse = ddays.update(id, request)

    @PatchMapping("/ddays/{id}")
    @Operation(summary = "Update the name, date and optional visibility of one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun update(
        @PathVariable id: UUID,
        @Valid @RequestBody request: DdayWriteRequest,
    ): DdayResponse = ddays.update(id, request)

    @DeleteMapping("/ddays/{id}")
    @Operation(summary = "Delete one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun delete(
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        ddays.delete(id)
        return ResponseEntity.noContent().build()
    }
}
