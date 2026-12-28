package club.getagrip.tring.auth

import club.getagrip.tring.time.StoredInstants
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
class AccountDeviceRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun link(
        userId: UUID,
        deviceId: UUID,
        now: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO account_device (user_id, device_id, linked_at, last_login_at)
                VALUES (:userId, :deviceId, :now, :now)
                ON CONFLICT (user_id, device_id)
                DO UPDATE SET last_login_at = GREATEST(account_device.last_login_at, EXCLUDED.last_login_at)
                """.trimIndent(),
            ).param("userId", userId)
            .param("deviceId", deviceId)
            .param("now", instants.bind(now))
            .update()
    }
}
