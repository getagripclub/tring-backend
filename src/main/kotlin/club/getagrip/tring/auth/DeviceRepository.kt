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
        device: DeviceRegistration,
        now: Instant,
    ): UUID =
        jdbc
            .sql(
                """
                INSERT INTO device (id, installation_id, platform, created_at, last_login_at, last_token_issued_at)
                VALUES (:id, :installationId, CAST(:platform AS device_platform), :now, :now, :now)
                ON CONFLICT (platform, installation_id)
                DO UPDATE SET last_login_at = GREATEST(device.last_login_at, EXCLUDED.last_login_at),
                              last_token_issued_at = GREATEST(device.last_token_issued_at, EXCLUDED.last_token_issued_at)
                RETURNING id
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("installationId", device.installationId)
            .param("platform", device.platform.name)
            .param("now", instants.bind(now))
            .query(UUID::class.java)
            .single()

    fun markTokenIssued(
        userId: UUID,
        sessionId: UUID,
        now: Instant,
    ) {
        jdbc
            .sql(
                """
                UPDATE device d
                SET last_token_issued_at = GREATEST(d.last_token_issued_at, :now)
                FROM login_session s
                WHERE s.id = :sessionId AND s.user_id = :userId AND s.device_id = d.id
                """.trimIndent(),
            ).param("userId", userId)
            .param("sessionId", sessionId)
            .param("now", instants.bind(now))
            .update()
    }
}
