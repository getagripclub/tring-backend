package club.getagrip.tring.auth

import club.getagrip.tring.time.StoredInstants
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Types
import java.time.Instant
import java.util.UUID

@Repository
class LoginSessionRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun start(
        userId: UUID,
        deviceId: UUID?,
        now: Instant,
    ): UUID {
        val id = UUID.randomUUID()
        jdbc
            .sql(
                """
                INSERT INTO login_session (id, user_id, device_id, created_at, revoked_at)
                VALUES (:id, :userId, :deviceId, :now, NULL)
                """.trimIndent(),
            ).param("id", id)
            .param("userId", userId)
            .param("deviceId", deviceId, Types.OTHER)
            .param("now", instants.bind(now))
            .update()
        return id
    }

    fun isActive(
        userId: UUID,
        sessionId: UUID,
        now: Instant,
    ): Boolean =
        jdbc
            .sql(
                """
                SELECT EXISTS (
                    SELECT 1 FROM login_session s
                    WHERE s.user_id = :userId AND s.id = :sessionId AND s.revoked_at IS NULL
                      AND EXISTS (
                          SELECT 1 FROM refresh_token rt
                          WHERE rt.user_id = s.user_id AND rt.family_id = s.id
                            AND rt.revoked_at IS NULL AND rt.expires_at > :now
                      )
                )
                """.trimIndent(),
            ).param("userId", userId)
            .param("sessionId", sessionId)
            .param("now", instants.bind(now))
            .query(Boolean::class.java)
            .single()

    fun revoke(
        userId: UUID,
        sessionId: UUID,
        now: Instant,
    ) {
        jdbc
            .sql(
                """
                UPDATE login_session SET revoked_at = :now
                WHERE id = :sessionId AND user_id = :userId AND revoked_at IS NULL
                """.trimIndent(),
            ).param("userId", userId)
            .param("sessionId", sessionId)
            .param("now", instants.bind(now))
            .update()
    }
}
