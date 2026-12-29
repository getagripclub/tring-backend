package club.getagrip.tring.dday

import club.getagrip.tring.auth.BEARER_SCHEME
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/dday-tags")
@Tag(name = "D-Day Tags")
@SecurityRequirement(name = BEARER_SCHEME)
class DdayTagController(
    private val tags: DdayTagService,
) {
    @GetMapping
    @Operation(summary = "List the signed-in user's tags")
    fun list(): List<DdayTagResponse> = tags.list()

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a tag with a name and RGB color")
    fun create(
        @RequestBody request: DdayTagCreateRequest,
    ): DdayTagResponse = tags.create(request)

    @PatchMapping("/{id}")
    @Operation(summary = "Update the name, color, or both; omitted fields are preserved")
    fun update(
        @PathVariable id: UUID,
        @RequestBody request: DdayTagPatchRequest,
    ): DdayTagResponse = tags.update(id, request)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a tag and its assignments without deleting D-Days")
    fun delete(
        @PathVariable id: UUID,
    ) = tags.delete(id)
}

@RestController
@RequestMapping("/ddays/{id}/tags")
@Tag(name = "D-Day Tags")
@SecurityRequirement(name = BEARER_SCHEME)
class DdayTagAssignmentController(
    private val tags: DdayTagService,
) {
    @GetMapping
    @Operation(summary = "List a D-Day's assigned tags")
    fun assigned(
        @PathVariable id: UUID,
    ): List<DdayTagResponse> = tags.assigned(id)

    @PutMapping
    @Operation(summary = "Replace a D-Day's tag IDs; an empty array removes all assignments")
    fun assign(
        @PathVariable id: UUID,
        @RequestBody request: DdayTagAssignmentRequest,
    ): List<DdayTagResponse> = tags.assign(id, request.tagIds)
}
