package club.getagrip.dday.auth

import club.getagrip.dday.time.StoredInstants
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
class WebSessionRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun insertHandoff(
        codeHash: String,
        challenge: String,
        userId: UUID,
        expiresAt: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO web_auth_handoff (code_hash, challenge, user_id, expires_at)
                VALUES (:codeHash, :challenge, :userId, :expiresAt)
                """.trimIndent(),
            ).param("codeHash", codeHash)
            .param("challenge", challenge)
            .param("userId", userId)
            .param("expiresAt", instants.bind(expiresAt))
            .update()
    }

    fun findHandoffUser(
        codeHash: String,
        challenge: String,
        now: Instant,
    ): UUID? =
        activeHandoff("SELECT user_id FROM", codeHash, challenge, now)
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    fun consumeHandoff(
        codeHash: String,
        challenge: String,
        now: Instant,
    ): Boolean = activeHandoff("DELETE FROM", codeHash, challenge, now).update() == 1

    private fun activeHandoff(
        operation: String,
        codeHash: String,
        challenge: String,
        now: Instant,
    ): JdbcClient.StatementSpec =
        jdbc
            .sql(
                """
                $operation web_auth_handoff
                WHERE code_hash = :codeHash AND challenge = :challenge AND expires_at > :now
                """.trimIndent(),
            ).param("codeHash", codeHash)
            .param("challenge", challenge)
            .param("now", instants.bind(now))

    fun insertSession(
        tokenHash: String,
        userId: UUID,
        expiresAt: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO web_auth_session (token_hash, user_id, expires_at)
                VALUES (:tokenHash, :userId, :expiresAt)
                """.trimIndent(),
            ).param("tokenHash", tokenHash)
            .param("userId", userId)
            .param("expiresAt", instants.bind(expiresAt))
            .update()
    }

    fun findSessionUser(
        tokenHash: String,
        now: Instant,
    ): UUID? =
        jdbc
            .sql("SELECT user_id FROM web_auth_session WHERE token_hash = :tokenHash AND expires_at > :now")
            .param("tokenHash", tokenHash)
            .param("now", instants.bind(now))
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    fun deleteSession(tokenHash: String) {
        jdbc
            .sql("DELETE FROM web_auth_session WHERE token_hash = :tokenHash")
            .param("tokenHash", tokenHash)
            .update()
    }

    fun deleteExpiredHandoffs(now: Instant) {
        jdbc
            .sql("DELETE FROM web_auth_handoff WHERE expires_at <= :now")
            .param("now", instants.bind(now))
            .update()
    }

    fun deleteExpiredSessions(now: Instant) {
        jdbc
            .sql("DELETE FROM web_auth_session WHERE expires_at <= :now")
            .param("now", instants.bind(now))
            .update()
    }
}
