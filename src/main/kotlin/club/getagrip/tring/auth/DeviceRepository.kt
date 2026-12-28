package club.getagrip.tring.auth

import club.getagrip.tring.time.StoredInstants
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
class DeviceRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun register(
        userId: UUID,
        device: DeviceRegistration,
        now: Instant,
    ): UUID =
        jdbc
            .sql(
                """
                INSERT INTO device (id, user_id, installation_id, platform, created_at, last_login_at)
                VALUES (:id, :userId, :installationId, :platform, :now, :now)
                ON CONFLICT (user_id, platform, installation_id)
                DO UPDATE SET last_login_at = GREATEST(device.last_login_at, EXCLUDED.last_login_at)
                RETURNING id
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("userId", userId)
            .param("installationId", device.installationId)
            .param("platform", device.platform.name)
            .param("now", instants.bind(now))
            .query(UUID::class.java)
            .single()
}
