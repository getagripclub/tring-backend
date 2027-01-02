package club.getagrip.tring.notification

import club.getagrip.tring.auth.BEARER_SCHEME
import club.getagrip.tring.dday.DdayService
import club.getagrip.tring.error.ApiException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class NotificationOccurrence(
    val ddayId: UUID,
    val occurrenceDate: LocalDate,
    val scheduledAt: Instant,
    val name: String,
) {
    override fun toString(): String = "NotificationOccurrence([redacted])"
}

data class NotificationSnapshot(
    val from: Instant,
    val until: Instant,
    val notifications: List<NotificationOccurrence>,
) {
    override fun toString(): String = "NotificationSnapshot([redacted])"
}

class InvalidNotificationWindow :
    ApiException(HttpStatus.BAD_REQUEST, "Notification window must be between 1 and 30 days", "INVALID_NOTIFICATION_WINDOW")

@RestController
@RequestMapping("/notifications")
class NotificationController(
    private val ddays: DdayService,
) {
    @GetMapping
    @Operation(
        summary = "List the signed-in user's upcoming notification occurrences",
        description =
            "Complete snapshot for [from, until), starting at server time. days defaults to 30 (range 1-30). " +
                "Use ddayId and occurrenceDate as the local identifier. Hidden schedules retain their notification setting.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    fun list(
        @RequestParam(defaultValue = "30") days: Int,
    ): ResponseEntity<NotificationSnapshot> {
        if (days !in 1..30) throw InvalidNotificationWindow()
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ddays.upcomingNotifications(days))
    }
}
