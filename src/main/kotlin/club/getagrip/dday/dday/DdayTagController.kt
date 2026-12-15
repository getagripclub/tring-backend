package club.getagrip.dday.dday

import club.getagrip.dday.auth.BEARER_SCHEME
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
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

data class DdayTagResponse(
    val id: UUID,
    val name: String,
)

data class DdayTagWriteRequest(
    val name: String? = null,
)

data class DdayTagAssignmentRequest(
    val tagIds: List<UUID?>? = null,
)

@RestController
@Tag(name = "D-Day Tags")
@SecurityRequirement(name = BEARER_SCHEME)
class DdayTagController(
    private val tags: DdayTagService,
) {
    @GetMapping("/dday-tags")
    fun list(): List<DdayTagResponse> = tags.list()

    @PostMapping("/dday-tags")
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: DdayTagWriteRequest,
    ): DdayTagResponse = tags.create(request.name)

    @PatchMapping("/dday-tags/{id}")
    fun rename(
        @PathVariable id: UUID,
        @RequestBody request: DdayTagWriteRequest,
    ): DdayTagResponse = tags.rename(id, request.name)

    @DeleteMapping("/dday-tags/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) {
        tags.delete(id)
    }

    @GetMapping("/ddays/{id}/tags")
    fun assigned(
        @PathVariable id: UUID,
    ): List<DdayTagResponse> = tags.assigned(id)

    @PutMapping("/ddays/{id}/tags")
    fun assign(
        @PathVariable id: UUID,
        @RequestBody request: DdayTagAssignmentRequest,
    ): List<DdayTagResponse> = tags.assign(id, request.tagIds)
}
