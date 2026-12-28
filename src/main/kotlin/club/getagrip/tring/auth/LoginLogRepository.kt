package club.getagrip.tring.auth

import club.getagrip.tring.time.StoredInstants
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
class LoginLogRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun record(
        userId: UUID,
        sessionId: UUID,
        provider: OAuthProvider,
        now: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO login_log (id, user_id, session_id, provider, logged_in_at)
                VALUES (:id, :userId, :sessionId, :provider, :now)
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("userId", userId)
            .param("sessionId", sessionId)
            .param("provider", provider.path)
            .param("now", instants.bind(now))
            .update()
    }
}
