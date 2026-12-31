package club.getagrip.tring.notification

import club.getagrip.tring.auth.AuthService
import club.getagrip.tring.auth.AuthenticationRequiredException
import club.getagrip.tring.auth.BEARER_SCHEME
import club.getagrip.tring.auth.TransactionUserScope
import club.getagrip.tring.error.ApiException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

enum class PushTargetKind { FID, TOKEN }

data class PushSubscriptionRequest(
    @field:NotBlank @field:Size(max = 4096) val target: String = "",
    @field:NotNull val kind: PushTargetKind? = null,
) {
    override fun toString(): String = "PushSubscriptionRequest([redacted])"
}

class PushRegistrationConflict : ApiException(HttpStatus.CONFLICT, "현재 기기의 알림 등록을 확인할 수 없습니다.", "PUSH_REGISTRATION_CONFLICT")

@Service
class PushSubscriptionService(
    private val auth: AuthService,
    private val scope: TransactionUserScope,
    private val subscriptions: PushSubscriptionRepository,
) {
    @Transactional
    fun register(request: PushSubscriptionRequest) {
        scope.bind(auth.currentUserId())
        val session = currentSession()
        val target = request.target
        if (target.isBlank() || target.length > 4096 ||
            target.any { it.isWhitespace() || it.isISOControl() }
        ) {
            throw PushRegistrationConflict()
        }
        if (!subscriptions.register(session, target, checkNotNull(request.kind))) throw PushRegistrationConflict()
    }

    @Transactional
    fun unregister() {
        val owner = scope.bind(auth.currentUserId())
        subscriptions.unregister(owner, currentSession())
    }

    private fun currentSession(): UUID =
        SecurityContextHolder.getContext().authentication?.details as? UUID ?: throw AuthenticationRequiredException()
}

@Repository
class PushSubscriptionRepository(
    private val jdbc: JdbcClient,
) {
    fun register(
        session: UUID,
        target: String,
        kind: PushTargetKind,
    ): Boolean =
        jdbc
            .sql("SELECT register_device_push(:session, :target, CAST(:kind AS varchar))")
            .param("session", session)
            .param("target", target)
            .param("kind", kind.name)
            .query(Boolean::class.java)
            .single()

    fun unregister(
        owner: UUID,
        session: UUID,
    ) {
        jdbc
            .sql("DELETE FROM device_push_subscription WHERE user_id = :owner AND session_id = :session")
            .param("owner", owner)
            .param("session", session)
            .update()
    }
}

@RestController
@RequestMapping("/devices/push-subscription")
class PushSubscriptionController(
    private val subscriptions: PushSubscriptionService,
) {
    @PutMapping
    @Operation(summary = "Register the current authenticated installation for FCM notifications")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "204", description = "Push registration updated"),
            ApiResponse(responseCode = "400", description = "Invalid registration body"),
            ApiResponse(responseCode = "401", description = "Authentication required"),
            ApiResponse(responseCode = "409", description = "Current installation or target cannot be registered"),
        ],
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun register(
        @Valid @RequestBody request: PushSubscriptionRequest,
    ): ResponseEntity<Void> {
        subscriptions.register(request)
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping
    @Operation(summary = "Remove this session’s push registration")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "204", description = "Registration absent or removed"),
            ApiResponse(responseCode = "401", description = "Authentication required"),
        ],
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun unregister(): ResponseEntity<Void> {
        subscriptions.unregister()
        return ResponseEntity.noContent().build()
    }
}
