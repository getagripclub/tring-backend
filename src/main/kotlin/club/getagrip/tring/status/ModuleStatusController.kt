package club.getagrip.tring.status

import club.getagrip.tring.auth.BEARER_SCHEME
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@Tag(name = "Admin System")
@RequestMapping("/admin/system")
class ModuleStatusController(
    private val registry: ModuleStatusRegistry,
) {
    @GetMapping("/status")
    @Operation(
        summary = "Read the current instance module status",
        description = "Requires Authorization: Bearer ADMIN_API_TOKEN. A user access JWT is not accepted.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun status(): ModuleStatusView = registry.snapshot()
}
