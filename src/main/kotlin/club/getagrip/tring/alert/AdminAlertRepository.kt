package club.getagrip.tring.alert

import club.getagrip.tring.time.StoredInstants
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

enum class AlertDeliveryStatus {
    PENDING,
    SENT,
    FAILED,
    DISABLED,
}

@Repository
class AdminAlertRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun insert(
        id: UUID,
        kind: ErrorAlertKind,
        occurredAt: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO admin_alert (id, kind, occurred_at, delivery_status)
                VALUES (:id, :kind, :occurredAt, 'PENDING')
                """.trimIndent(),
            ).param("id", id)
            .param("kind", kind.name)
            .param("occurredAt", instants.bind(occurredAt))
            .update()
    }

    fun finish(
        id: UUID,
        status: AlertDeliveryStatus,
        finishedAt: Instant,
    ) {
        check(status != AlertDeliveryStatus.PENDING)
        jdbc
            .sql(
                """
                UPDATE admin_alert
                SET delivery_status = :status, finished_at = :finishedAt
                WHERE id = :id AND delivery_status = 'PENDING'
                """.trimIndent(),
            ).param("id", id)
            .param("status", status.name)
            .param("finishedAt", instants.bind(finishedAt))
            .update()
    }
}
