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
    ): Boolean {
        val inserted =
            jdbc
                .sql(
                    """
                    INSERT INTO account_device (user_id, device_id, linked_at, last_login_at)
                    VALUES (:userId, :deviceId, :now, :now)
                    ON CONFLICT (user_id, device_id) DO NOTHING
                    """.trimIndent(),
                ).param("userId", userId)
                .param("deviceId", deviceId)
                .param("now", instants.bind(now))
                .update() == 1
        if (!inserted) {
            jdbc
                .sql(
                    """
                    UPDATE account_device
                    SET last_login_at = GREATEST(last_login_at, :now)
                    WHERE user_id = :userId AND device_id = :deviceId
                    """.trimIndent(),
                ).param("userId", userId)
                .param("deviceId", deviceId)
                .param("now", instants.bind(now))
                .update()
        }
        return inserted
    }

    fun hasAtLeast(
        userId: UUID,
        threshold: Int,
    ): Boolean =
        jdbc
            .sql(
                """
                SELECT EXISTS (
                    SELECT 1 FROM account_device
                    WHERE user_id = :userId
                    ORDER BY device_id
                    OFFSET :offset LIMIT 1
                )
                """.trimIndent(),
            ).param("userId", userId)
            .param("offset", threshold - 1)
            .query(Boolean::class.java)
            .single()
}
