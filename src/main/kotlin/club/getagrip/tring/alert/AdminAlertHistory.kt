package club.getagrip.tring.alert

import club.getagrip.tring.time.StorageClock
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

@Service
class AdminAlertHistory(
    private val repository: AdminAlertRepository,
    private val clock: StorageClock,
) {
    fun record(
        kind: ErrorAlertKind,
        occurredAt: Instant,
    ): UUID = UUID.randomUUID().also { repository.insert(it, kind, occurredAt) }

    fun finish(
        id: UUID,
        status: AlertDeliveryStatus,
    ) {
        repository.finish(id, status, clock.instant())
    }
}
