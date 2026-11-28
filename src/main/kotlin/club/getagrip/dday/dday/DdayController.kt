package club.getagrip.dday.dday

import club.getagrip.dday.auth.BEARER_SCHEME
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
@Tag(name = "D-Days")
class DdayController(
    private val ddays: DdayService,
) {
    @PostMapping("/ddays")
    @Operation(summary = "Create a D-Day for the signed-in user")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun create(@Valid @RequestBody request: DdayWriteRequest): ResponseEntity<DdayResponse> =
        ResponseEntity.status(HttpStatus.CREATED).body(ddays.create(request))

    @GetMapping("/ddays")
    @Operation(summary = "List the signed-in user's D-Days, earliest date first")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun list(): List<DdayResponse> = ddays.list()

    @GetMapping("/ddays/{id}")
    @Operation(summary = "Get one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun get(@PathVariable id: UUID): DdayResponse = ddays.get(id)

    @PutMapping("/ddays/{id}")
    @Operation(summary = "Replace the name and date of one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun replace(@PathVariable id: UUID, @Valid @RequestBody request: DdayWriteRequest): DdayResponse =
        ddays.update(id, request)

    @PatchMapping("/ddays/{id}")
    @Operation(summary = "Replace the name and date of one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun update(@PathVariable id: UUID, @Valid @RequestBody request: DdayWriteRequest): DdayResponse =
        ddays.update(id, request)

    @DeleteMapping("/ddays/{id}")
    @Operation(summary = "Delete one of the signed-in user's D-Days")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun delete(@PathVariable id: UUID): ResponseEntity<Void> {
        ddays.delete(id)
        return ResponseEntity.noContent().build()
    }
}
